// Puts the account server on Neon and tells the website where it is. Safe to run again: accounts are kept.
import { spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const PROJECT = 'square-butterfly-14766982';   // the Sozin-X project on Neon (not a secret)
const SLUG = 'accounts';
const here = dirname(fileURLToPath(import.meta.url));
const secretFile = join(here, 'private', 'login-secret.txt');
const site = join(here, '..', '..', 'DaryleCoin');

const stop = (message) => { console.log('\nSTOPPED: ' + message); process.exit(1); };
// one command line, so it works the same on Windows; nothing in it comes from outside this file
const neon = (args, show) => spawnSync(`npx --yes neon@9 ${args}`, {
    cwd: here, shell: true, encoding: 'utf8', stdio: show ? 'inherit' : ['inherit', 'pipe', 'pipe'], maxBuffer: 1 << 26
});
const json = (result) => { try { return JSON.parse(result.stdout.slice(result.stdout.search(/[[{]/))); } catch { return null; } };

if (Number(process.versions.node.split('.')[0]) < 20) { stop('Node.js 20 or newer is needed. Get the LTS version from https://nodejs.org'); }

console.log('1 of 4  Signing in to Neon (your browser may open)...');
if (neon('me', true).status !== 0 && neon('login', true).status !== 0) { stop('Neon sign-in did not finish. Run this again.'); }

console.log('2 of 4  Checking the Sozin-X project...');
const list = neon(`functions list --project-id ${PROJECT} --output json`);
if (list.status !== 0) { stop('Could not open the Sozin-X project. Sign in with the same Neon account that made it.\n' + list.stderr); }
const deployed = list.stdout.includes(`"${SLUG}"`);
let hasSecret = false;
if (deployed) {
    const details = neon(`functions get ${SLUG} --project-id ${PROJECT} --list-env-variables`);
    if (details.status !== 0) { stop('Could not check the server that is already there.\n' + details.stderr); }
    hasSecret = details.stdout.includes('LOGIN_SECRET');
}
// LOGIN_SECRET scrambles the login codes. If it ever changed, nobody could get back into their account,
// so it is made once and never replaced.
let secret = '';
if (!hasSecret) {
    if (existsSync(secretFile)) {
        secret = readFileSync(secretFile, 'utf8').trim();
        if (!/^[0-9a-f]{64}$/.test(secret)) { stop('server\\private\\login-secret.txt is damaged. Put back your backup of it.'); }
    } else {
        secret = randomBytes(32).toString('hex');
        mkdirSync(dirname(secretFile), { recursive: true });
        writeFileSync(secretFile, secret + '\n', { flag: 'wx' });
    }
}

console.log('3 of 4  Putting the server on Neon (about a minute)...');
const deploy = neon(`functions deploy ${SLUG} --project-id ${PROJECT} --src dist/index.mjs --no-bundle${secret ? ` --env LOGIN_SECRET=${secret}` : ''}`, true);
if (deploy.status !== 0) { stop('Neon did not accept the server. Send Claude the message above.'); }

console.log('4 of 4  Testing it...');
const info = neon(`functions get ${SLUG} --project-id ${PROJECT} --output json`);
const find = (value) => {
    if (!value || typeof value !== 'object') { return null; }
    if (typeof value.invocation_url === 'string') { return value.invocation_url; }
    for (const inner of Object.values(value)) { const url = find(inner); if (url) { return url; } }
    return null;
};
const address = (find(json(info)) || '').replace(/\/+$/, '');
if (!/^https:\/\/[a-z0-9.-]+$/.test(address)) { stop('Could not find the server address. Send Claude this:\n' + info.stdout + info.stderr); }
let healthy = false, last = '';
for (let i = 0; i < 10 && !healthy; i++) {
    try {
        const answer = await fetch(address + '/health');
        last = answer.status + ' ' + (await answer.text()).slice(0, 200);
        healthy = answer.ok && last.includes('"ok":true');
    } catch (error) { last = error.message; }
    if (!healthy) { await new Promise((done) => setTimeout(done, 3000)); }
}
if (!healthy) { stop(`The server is up but not answering correctly. Send Claude this: ${last}`); }

if (!existsSync(join(site, 'index.html'))) { stop('The DaryleCoin folder was not found next to Sozin-X-Login. The server address is ' + address); }
writeFileSync(join(site, 'sozin-x-login-config.js'),
    '// Where Sozin-X accounts are kept. Written by "Set Up Accounts.bat" in Sozin-X-Login. This address is public; never put a secret here.\n'
    + `window.SOZIN_X_LOGIN = { server: ${JSON.stringify(address)} };\n`);

console.log('\nDONE. The account server works and the website knows where it is.');
console.log('Next: push the DaryleCoin folder to GitHub.');
if (secret) { console.log('Back up server\\private\\login-secret.txt somewhere safe. Never share it or put it on GitHub.'); }
