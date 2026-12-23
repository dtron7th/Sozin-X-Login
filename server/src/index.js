// The Sozin-X account server. It runs on Neon Functions, next to the database.
// The website sends the SHA-256 made by the Sozin-X Login app; whoever has it is let in (scanning the ID is the whole login).
import { createHash, createHmac, randomBytes } from 'node:crypto';
import pg from 'pg';

const SESSION_DAYS = 90;
const MAX_BODY = 150000;       // characters in one request
const MAX_PICTURE = 100000;    // characters in a profile picture (data URL)
const REQUESTS_PER_MINUTE = 60;
const ONLINE_SECONDS = 150;    // the website checks in every 60 seconds while someone has it open
const STATS_MS = 15000;        // the counts are reused this long, so a busy site doesn't wear out the database

const pool = new pg.Pool({ connectionString: process.env.DATABASE_URL, max: 5 });
pool.on('error', () => {});    // Neon closes idle connections; the next query opens a new one

const SCHEMA = `
CREATE TABLE IF NOT EXISTS accounts (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    login_key   text NOT NULL UNIQUE,
    name        text NOT NULL,
    gender      text NOT NULL,
    country     text NOT NULL,
    picture     text NOT NULL DEFAULT '',
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    last_login  timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS sessions (
    token_hash  text PRIMARY KEY,
    account_id  uuid NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    created_at  timestamptz NOT NULL DEFAULT now(),
    expires_at  timestamptz NOT NULL
);
CREATE INDEX IF NOT EXISTS sessions_account ON sessions (account_id);
ALTER TABLE sessions ADD COLUMN IF NOT EXISTS last_seen timestamptz NOT NULL DEFAULT now();
CREATE INDEX IF NOT EXISTS sessions_last_seen ON sessions (last_seen);`;

let ready = null;
const prepare = () => {
    ready ??= (async () => {
        const client = await pool.connect();
        try {
            await client.query('BEGIN');
            await client.query('SELECT pg_advisory_xact_lock(7203141)');   // one server at a time makes the tables
            await client.query(SCHEMA);
            await client.query('COMMIT');
        } catch (error) {
            await client.query('ROLLBACK').catch(() => {});
            throw error;
        } finally {
            client.release();
        }
    })().catch((error) => { ready = null; throw error; });
    return ready;
};

class Refused extends Error {
    constructor(status, message) { super(message); this.status = status; }
}

// The database never holds the SHA-256 itself, only this scrambled version. Without LOGIN_SECRET, a copy of
// the database can't be matched to anyone's ID.
const loginKey = (login) => {
    if (typeof login !== 'string' || !/^[0-9a-f]{64}$/.test(login)) { throw new Refused(400, 'That login code is not valid. Scan your ID again.'); }
    return createHmac('sha256', process.env.LOGIN_SECRET).update(login).digest('hex');
};
const tokenHash = (token) => createHash('sha256').update(token).digest('hex');

const readProfile = (body) => {
    const name = typeof body.name === 'string' ? body.name.replace(/\s+/g, ' ').trim() : '';
    if (!name || [...name].length > 24 || /[\u0000-\u001f\u007f]/.test(name)) { throw new Refused(400, 'Enter a user name of up to 24 characters.'); }
    if (body.gender !== 'Male' && body.gender !== 'Female') { throw new Refused(400, 'Choose male or female.'); }
    if (typeof body.country !== 'string' || !/^[A-Z]{2}$/.test(body.country)) { throw new Refused(400, 'Choose your country.'); }
    const picture = body.picture || '';
    if (typeof picture !== 'string' || picture.length > MAX_PICTURE || (picture && !/^data:image\/jpeg;base64,\/9j\/[A-Za-z0-9+/]+=*$/.test(picture))) {
        throw new Refused(400, 'That picture could not be saved. Try another one.');
    }
    return [name, body.gender, body.country, picture];
};
const FIELDS = 'name, gender, country, picture';
const SHOWN = 'id, ' + FIELDS;    // what the website gets; the id is random and can't be used to log in

const bearer = (request) => {
    const match = /^Bearer ([0-9a-f]{64})$/.exec(request.headers.get('authorization') || '');
    if (!match) { throw new Refused(401, 'Log in first.'); }
    return tokenHash(match[1]);
};

// how many accounts there are, and how many have the website open right now (each person counts once)
let stats = null, statsUntil = 0;
const readStats = () => {
    if (!stats || Date.now() > statsUntil) {
        statsUntil = Date.now() + STATS_MS;
        stats = pool.query(
            `SELECT (SELECT count(*) FROM accounts)::int AS accounts,
                    (SELECT count(DISTINCT account_id) FROM sessions WHERE last_seen > now() - make_interval(secs => $1) AND expires_at > now())::int AS online`,
            [ONLINE_SECONDS]).then((result) => result.rows[0]).catch((error) => { stats = null; throw error; });
    }
    return stats;
};
const forgetStats = () => { stats = null; };

const routes = {
    'GET /stats': async () => readStats(),
    // a logged-in browser saying it is still here
    'POST /ping': async (request) => {
        const seen = await pool.query('UPDATE sessions SET last_seen = now() WHERE token_hash = $1 AND expires_at > now()', [bearer(request)]);
        if (!seen.rowCount) { throw new Refused(401, 'You were logged out. Scan your ID again.'); }
        return readStats();
    },
    // is the server working?
    'GET /health': async () => {
        await pool.query('SELECT 1');
        return { ok: true };
    },
    // the account for a login code, or null when it is new
    'POST /lookup': async (request, body) => {
        const found = await pool.query(`SELECT ${SHOWN} FROM accounts WHERE login_key = $1`, [loginKey(body.login)]);
        return { account: found.rows[0] || null };
    },
    // the Login button: makes the account the first time, updates it after that
    'POST /login': async (request, body) => {
        const key = loginKey(body.login);
        const profile = readProfile(body);
        const token = randomBytes(32).toString('hex');
        const client = await pool.connect();
        try {
            await client.query('BEGIN');
            const saved = await client.query(
                `INSERT INTO accounts (login_key, ${FIELDS}) VALUES ($1, $2, $3, $4, $5)
                 ON CONFLICT (login_key) DO UPDATE SET name = $2, gender = $3, country = $4, picture = $5, updated_at = now(), last_login = now()
                 RETURNING ${SHOWN}, (xmax = 0) AS created`, [key, ...profile]);
            const { created, ...account } = saved.rows[0];
            await client.query('DELETE FROM sessions WHERE account_id = $1 AND expires_at < now()', [account.id]);
            await client.query(`INSERT INTO sessions (token_hash, account_id, expires_at) VALUES ($1, $2, now() + make_interval(days => $3))`, [tokenHash(token), account.id, SESSION_DAYS]);
            await client.query('COMMIT');
            forgetStats();
            return { token, account, created };
        } catch (error) {
            await client.query('ROLLBACK').catch(() => {});
            throw error;
        } finally {
            client.release();
        }
    },
    'GET /account': async (request) => {
        const found = await pool.query(
            `SELECT ${SHOWN} FROM accounts WHERE id = (SELECT account_id FROM sessions WHERE token_hash = $1 AND expires_at > now())`, [bearer(request)]);
        if (!found.rows.length) { throw new Refused(401, 'You were logged out. Scan your ID again.'); }
        return { account: found.rows[0] };
    },
    'POST /account': async (request, body) => {
        const session = bearer(request);
        const saved = await pool.query(
            `UPDATE accounts SET name = $2, gender = $3, country = $4, picture = $5, updated_at = now()
             WHERE id = (SELECT account_id FROM sessions WHERE token_hash = $1 AND expires_at > now()) RETURNING ${SHOWN}`, [session, ...readProfile(body)]);
        if (!saved.rows.length) { throw new Refused(401, 'You were logged out. Scan your ID again.'); }
        return { account: saved.rows[0] };
    },
    'POST /logout': async (request) => {
        await pool.query('DELETE FROM sessions WHERE token_hash = $1', [bearer(request)]);
        forgetStats();
        return { ok: true };
    }
};

// slows down anyone hammering the server from one address
let seen = new Map(), minute = 0;
const tooMany = (request) => {
    const address = (request.headers.get('x-forwarded-for') || '').split(',')[0].trim();
    if (!address) { return false; }
    const now = Math.floor(Date.now() / 60000);
    if (now !== minute) { minute = now; seen = new Map(); }
    const count = (seen.get(address) || 0) + 1;
    seen.set(address, count);
    return count > REQUESTS_PER_MINUTE;
};

// Any page may call this server: nothing is trusted from cookies, only from a login code or token that the page has to send.
const HEADERS = {
    'access-control-allow-origin': '*',
    'access-control-allow-methods': 'GET, POST, OPTIONS',
    'access-control-allow-headers': 'authorization, content-type',
    'access-control-max-age': '86400',
    'cache-control': 'no-store',
    'content-type': 'application/json',
    'x-content-type-options': 'nosniff'
};
const reply = (status, data) => new Response(status === 204 ? null : JSON.stringify(data), { status, headers: HEADERS });

export default {
    async fetch(request) {
        if (request.method === 'OPTIONS') { return reply(204); }
        try {
            const path = new URL(request.url).pathname.replace(/\/+$/, '') || '/';
            const name = `${request.method} ${path}`;
            const route = Object.hasOwn(routes, name) ? routes[name] : null;
            if (!route) { throw new Refused(404, 'Not found.'); }
            if (!process.env.LOGIN_SECRET || !process.env.DATABASE_URL) { throw new Error('LOGIN_SECRET or DATABASE_URL is missing'); }
            if (tooMany(request)) { throw new Refused(429, 'Too many tries. Wait a minute and try again.'); }
            let body = {};
            if (request.method === 'POST') {
                if (Number(request.headers.get('content-length')) > MAX_BODY) { throw new Refused(413, 'That is too big.'); }
                const text = await request.text();
                if (text.length > MAX_BODY) { throw new Refused(413, 'That is too big.'); }
                try { body = text ? JSON.parse(text) : {}; } catch { body = null; }
                if (!body || typeof body !== 'object') { throw new Refused(400, 'That request could not be read.'); }
            }
            await prepare();
            return reply(200, await route(request, body));
        } catch (error) {
            if (error instanceof Refused) { return reply(error.status, { error: error.message }); }
            console.error('account server:', error.message);   // never logs what the user sent
            return reply(500, { error: 'The login server had a problem. Try again in a minute.' });
        }
    }
};
