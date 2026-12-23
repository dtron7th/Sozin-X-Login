// The PDF417 scanner for the login app, based on the one from sozin-x.com.
// It reads the barcode here on the device. Nothing is saved or sent anywhere.
(function () {
    var win = document.querySelector('.PDF417_Scanner_Window');
    var video = win.querySelector('.PDF417_Scanner_Video');
    var status = win.querySelector('.PDF417_Scanner_Status');
    var light = win.querySelector('.PDF417_Scanner_Light_Button');
    var focusRing = win.querySelector('.PDF417_Scanner_Focus');
    var scanning = false;
    var audio = null;
    var track = null;
    var caps = {};
    var frameIndex = 0;
    var scanStart = 0;
    var lastSeen = 0;        // when a barcode was last spotted, even if it could not be read yet
    var note = '';           // a message that matters more than the tips
    var noteUntil = 0;
    var canvas = document.createElement('canvas');
    var ctx = canvas.getContext('2d', { willReadFrequently: true });
    var smallCanvas = document.createElement('canvas');
    var smallCtx = smallCanvas.getContext('2d', { willReadFrequently: true });
    var MAX_SIDE = 1920;

    var READY = 'Fit the barcode inside the corners';
    var TIPS = [
        'Hold the ID about 6 inches (15 cm) away',
        'Tap the picture to focus',
        'Tilt the ID a little to get rid of glare',
        'Use the wide barcode on the back of the ID'
    ];

    // short beep that tells the user the barcode was read
    var beep = function () {
        if (navigator.vibrate) { try { navigator.vibrate(60); } catch (e) {} }
        if (!audio) { return; }
        try {
            var osc = audio.createOscillator();
            var gain = audio.createGain();
            osc.type = 'square';
            osc.frequency.value = 1900;
            gain.gain.setValueAtTime(0.2, audio.currentTime);
            gain.gain.exponentialRampToValueAtTime(0.001, audio.currentTime + 0.15);
            osc.connect(gain);
            gain.connect(audio.destination);
            osc.start();
            osc.stop(audio.currentTime + 0.15);
        } catch (e) {}
    };

    // pull the fields out of the ID's barcode (AAMVA standard: 3-letter codes like DAQ, DCS, DAC, DAD, DBB)
    var readFields = function (raw) {
        var f = {};
        var keys = /^(DAQ|DCS|DAC|DAD|DCT|DAA|DAB|DBB)$/;
        raw.split(/[\n\r\x1e]+/).forEach(function (line) {
            var m = line.match(/^(D[A-Z]{2})(.*)$/);
            // the first field of a block sits right after "DL" / "ID" (sometimes on the header line)
            if (!m || !keys.test(m[1])) { m = line.match(/(?:DL|ID)(D[A-Z]{2})(.*)$/); }
            if (m && keys.test(m[1]) && f[m[1]] === undefined) { f[m[1]] = m[2].trim(); }
        });
        return f;
    };
    var clean = function (v) {
        if (!v) { return ''; }
        v = v.replace(/\s+/g, ' ').trim();
        return /^(NONE|UNAVL|UNAVAIL|UNAVAILABLE|N\/A|NMN|NA)$/i.test(v) ? '' : v;
    };
    // ID names are printed in capitals; show them as "John Michael Sample"
    var title = function (v) {
        return v.toLowerCase().replace(/(^|[\s\-'])([a-z])/g, function (a, p, c) { return p + c.toUpperCase(); });
    };
    var fullName = function (f) {
        var first = clean(f.DAC), middle = clean(f.DAD), last = clean(f.DCS || f.DAB);
        // older cards: DCT holds first and middle together
        if (!first && f.DCT) {
            var parts = clean(f.DCT).split(/[ ,]+/);
            first = parts.shift() || '';
            middle = middle || parts.join(' ');
        }
        // oldest cards: DAA holds "LAST,FIRST,MIDDLE"
        if (!first && !last && f.DAA) {
            var p = clean(f.DAA).split(/\s*,\s*/);
            last = p[0] || ''; first = p[1] || ''; middle = p.slice(2).join(' ');
        }
        return title([first, middle, last].filter(Boolean).join(' '));
    };
    // US cards write the date MMDDCCYY, Canadian cards CCYYMMDD
    var birthDate = function (v) {
        v = (v || '').replace(/\D/g, '');
        if (v.length !== 8) { return ''; }
        var mm, dd, yy;
        if (/^(19|20)\d\d(0[1-9]|1[0-2])/.test(v) && !/^(0[1-9]|1[0-2])/.test(v)) {
            yy = v.slice(0, 4); mm = v.slice(4, 6); dd = v.slice(6, 8);
        } else {
            mm = v.slice(0, 2); dd = v.slice(2, 4); yy = v.slice(4, 8);
        }
        return mm + '/' + dd + '/' + yy;
    };

    // glare can make a barcode "read" as garbled text, so every value has to look right
    var garbled = function (text) { return /[^\n\r\x1c-\x1f\x20-\x7e\u00a0-\u00ff]/.test(text); };
    var goodNumber = function (dn) { return /^[A-Z0-9][A-Z0-9 \-*.]{2,24}$/i.test(dn); };
    var goodDate = function (dob) {
        var p = dob.split('/').map(Number);
        var d = new Date(p[2], p[0] - 1, p[1]);
        return d.getMonth() === p[0] - 1 && d.getDate() === p[1] && p[2] >= 1900 && d < new Date();
    };
    var goodName = function (name) { return /^[A-Za-z\u00c0-\u00ff][A-Za-z\u00c0-\u00ff '\-.,]+$/.test(name); };
    // an ID only counts when two different camera pictures give exactly the same 3 values
    var reads = {};
    var checkText = function (text, time) {
        if (!scanning || garbled(text)) { return; }
        var f = readFields(text);
        var id = { dn: clean(f.DAQ), dob: birthDate(f.DBB), name: fullName(f) };
        if (id.dn && id.dob && id.name) {
            if (!goodNumber(id.dn) || !goodDate(id.dob) || !goodName(id.name)) { return; }
            var key = [id.dn, id.dob, id.name].join('|');
            if (reads[key] === undefined) { reads[key] = time; return; }
            if (reads[key] !== time) { onDetected(id); }
            return;
        }
        var missing = [];
        if (!id.dn) { missing.push('DN'); }
        if (!id.dob) { missing.push('DOB'); }
        if (!id.name) { missing.push('name'); }
        note = missing.length === 3 ? 'That barcode is not from an ID' : 'Could not read the ' + missing.join(' or ') + '. Hold still...';
        noteUntil = Date.now() + 2000;
    };
    var onDetected = function (id) {
        scanning = false;
        beep();
        win.classList.remove('PDF417_Scanner_Seen');
        win.classList.add('PDF417_Scanner_Success');
        status.textContent = 'ID scanned';
        setTimeout(function () { SozinApp.scanned(id.dn, id.dob, id.name); }, 450);
    };

    // ---- what the user is told while scanning ----
    var showStatus = function () {
        if (!scanning) { return; }
        var now = Date.now(), waited = now - scanStart;
        var seen = now - lastSeen < 1200;
        win.classList.toggle('PDF417_Scanner_Seen', seen);
        var text = now < noteUntil ? note
            : seen ? 'Barcode found. Hold still...'
            : waited < 5000 ? READY
            : TIPS[Math.floor((waited - 5000) / 3500) % TIPS.length];
        if (status.textContent !== text) { status.textContent = text; }
    };

    // ---- pictures for the reader ----
    var toGray = function (image) {
        var d = image.data, n = image.width * image.height, g = new Float32Array(n);
        for (var i = 0; i < n; i++) { g[i] = d[i * 4] * 0.299 + d[i * 4 + 1] * 0.587 + d[i * 4 + 2] * 0.114; }
        return g;
    };
    // measure how far the bars are tilted, in degrees: the strongest edge direction in the middle of the frame
    var estimateTilt = function (image) {
        var w = image.width, h = image.height, g = toGray(image);
        var x0 = Math.round(w * 0.1), x1 = Math.round(w * 0.9), y0 = Math.round(h * 0.1), y1 = Math.round(h * 0.9);
        // edge angles folded into 0..90 (bars and their rows are 90 degrees apart, so both vote for the same tilt), 0.5 degree bins
        var bins = new Float32Array(180), total = 0;
        for (var y = y0; y < y1; y += 2) {
            for (var x = x0; x < x1; x += 2) {
                var i = y * w + x;
                var gx = (g[i + 1 - w] + 2 * g[i + 1] + g[i + 1 + w]) - (g[i - 1 - w] + 2 * g[i - 1] + g[i - 1 + w]);
                var gy = (g[i + w - 1] + 2 * g[i + w] + g[i + w + 1]) - (g[i - w - 1] + 2 * g[i - w] + g[i - w + 1]);
                var m = Math.sqrt(gx * gx + gy * gy);
                if (m < 60) { continue; }
                var a = Math.atan2(gy, gx) * 180 / Math.PI;
                a = ((a % 90) + 90) % 90;
                bins[Math.min(179, (a * 2) | 0)] += m;
                total += m;
            }
        }
        if (!total) { return 0; }
        // smooth the histogram (it wraps around) and take the peak
        var best = 0, bestV = -1;
        for (var b = 0; b < 180; b++) {
            var v = 0;
            for (var k = -3; k <= 3; k++) { v += bins[(b + k + 180) % 180] * (4 - Math.abs(k)); }
            if (v > bestV) { bestV = v; best = b; }
        }
        var deg = (best + 0.5) / 2;
        return deg > 45 ? deg - 90 : deg;
    };
    // the part of the camera picture that shows in the window, plus a little around it
    var visiblePart = function (margin) {
        var vw = video.videoWidth, vh = video.videoHeight;
        var scale = Math.max(win.clientWidth / vw, win.clientHeight / vh);
        return { w: Math.min(vw, win.clientWidth / scale * margin), h: Math.min(vh, win.clientHeight / scale * margin) };
    };
    // `part` of the camera picture around its middle, turned by `angle` degrees
    var grab = function (part, angle) {
        var fit = Math.min(1, MAX_SIDE / Math.max(part.w, part.h));
        var w = Math.round(part.w * fit), h = Math.round(part.h * fit);
        var vw = video.videoWidth * fit, vh = video.videoHeight * fit;
        canvas.width = w;
        canvas.height = h;
        ctx.fillStyle = '#808080';
        ctx.fillRect(0, 0, w, h);
        ctx.imageSmoothingQuality = 'high';
        ctx.translate(w / 2, h / 2);
        ctx.rotate(angle * Math.PI / 180);
        ctx.drawImage(video, -vw / 2, -vh / 2, vw, vh);
        ctx.setTransform(1, 0, 0, 1, 0, 0);
        return ctx.getImageData(0, 0, w, h);
    };
    // finds the busiest patch of bars. g: small gray picture (w x h), tilt in degrees. Answers in the small picture's pixels.
    var locateBars = function (g, w, h, tilt) {
        var B = 8, bw = Math.floor(w / B), bh = Math.floor(h / B), e = new Float32Array(bw * bh);
        var c = Math.cos(tilt * Math.PI / 180), s = Math.sin(tilt * Math.PI / 180);
        for (var y = 1; y < bh * B - 1; y++) {
            for (var x = 1; x < bw * B - 1; x++) {
                var i = y * w + x;
                var gx = g[i + 1] - g[i - 1], gy = g[i + w] - g[i - w];
                // changes along the rows of the barcode count, changes across them count against
                var along = Math.abs(gx * c + gy * s), across = Math.abs(gy * c - gx * s);
                e[((y / B) | 0) * bw + ((x / B) | 0)] += Math.min(60, Math.max(0, along - 0.5 * across));
            }
        }
        var smooth = new Float32Array(e.length), peak = 0, at = 0;
        for (var by = 0; by < bh; by++) {
            for (var bx = 0; bx < bw; bx++) {
                var sum = 0, n = 0;
                for (var dy = -1; dy <= 1; dy++) {
                    for (var dx = -2; dx <= 2; dx++) {
                        var yy = by + dy, xx = bx + dx;
                        if (yy >= 0 && yy < bh && xx >= 0 && xx < bw) { sum += e[yy * bw + xx]; n++; }
                    }
                }
                var v = smooth[by * bw + bx] = sum / n;
                if (v > peak) { peak = v; at = by * bw + bx; }
            }
        }
        if (peak < B * B * 3) { return null; }
        // everything joined to the peak that is at least a third as busy
        var limit = peak * 0.35, done = new Uint8Array(e.length), stack = [at], minU = 1e9, maxU = -1e9, minV = 1e9, maxV = -1e9;
        done[at] = 1;
        while (stack.length) {
            var k = stack.pop(), px = (k % bw + 0.5) * B, py = (((k / bw) | 0) + 0.5) * B;
            var u = px * c + py * s, t = py * c - px * s;
            if (u < minU) { minU = u; } if (u > maxU) { maxU = u; } if (t < minV) { minV = t; } if (t > maxV) { maxV = t; }
            var kx = k % bw, ky = (k / bw) | 0;
            [[1, 0], [-1, 0], [0, 1], [0, -1]].forEach(function (d) {
                var nx = kx + d[0], ny = ky + d[1], j = ny * bw + nx;
                if (nx >= 0 && nx < bw && ny >= 0 && ny < bh && !done[j] && smooth[j] >= limit) { done[j] = 1; stack.push(j); }
            });
        }
        var long = maxU - minU + B, tall = maxV - minV + B, mu = (minU + maxU) / 2, mv = (minV + maxV) / 2;
        if (long < w * 0.12 || long < tall * 1.3) { return null; }
        return { x: mu * c - mv * s, y: mu * s + mv * c, w: long, h: tall };
    };
    // looks at a small copy of the camera picture: how far the bars are tilted, and where the barcode is
    var SMALL = 640;
    var look = function () {
        var vw = video.videoWidth, vh = video.videoHeight, k = SMALL / Math.max(vw, vh);
        var w = smallCanvas.width = Math.round(vw * k), h = smallCanvas.height = Math.round(vh * k);
        smallCtx.drawImage(video, 0, 0, w, h);
        var image = smallCtx.getImageData(0, 0, w, h);
        var tilt = estimateTilt(image);
        var box = locateBars(toGray(image), w, h, tilt);
        return { tilt: tilt, box: box && { x: box.x / k, y: box.y / k, w: box.w / k, h: box.h / k } };
    };
    // only the barcode, straightened, at full sharpness
    var grabBox = function (box, tilt) {
        var bw = box.w * 1.12 + 60, bh = box.h * 1.25 + 60;
        var k = Math.min(1, MAX_SIDE / bw);
        var w = canvas.width = Math.round(bw * k), h = canvas.height = Math.round(bh * k);
        ctx.fillStyle = '#808080';
        ctx.fillRect(0, 0, w, h);
        ctx.imageSmoothingQuality = 'high';
        ctx.translate(w / 2, h / 2);
        ctx.rotate(-tilt * Math.PI / 180);
        ctx.scale(k, k);
        ctx.drawImage(video, -box.x, -box.y, video.videoWidth, video.videoHeight);
        ctx.setTransform(1, 0, 0, 1, 0, 0);
        return ctx.getImageData(0, 0, w, h);
    };
    // every read gets a fresh picture. Most are just the barcode, which is quick;
    // whole pictures, clean-ups and other angles are mixed in for hard ones
    var angles = [2, -2, 4, -4, 8, -8, 14, -14, 20, -20, 28, -28];
    var nextJob = function () {
        var time = video.currentTime;
        var job = pickJob();
        job.time = time;
        return job;
    };
    var pickJob = function () {
        var f = frameIndex++, step = f % 8, round = Math.floor(f / 8);
        var seen = look();
        if (seen.box && step !== 3 && step !== 7) {
            return { image: grabBox(seen.box, seen.tilt), cleanup: step === 2 || step === 5 ? round * 2 + (step === 5 ? 1 : 0) : -1, straight: true };
        }
        var part = visiblePart(1.15);
        if (step === 7) { return { image: grab(part, angles[round % angles.length]), cleanup: -1 }; }
        return { image: grab(part, -seen.tilt), cleanup: step === 5 ? round : -1 };
    };
    var gotResult = function (found, time) {
        if (!scanning) { return; }
        if (found.seen) { lastSeen = Date.now(); }
        for (var i = 0; i < found.texts.length && scanning; i++) { checkText(found.texts[i], time); }
    };

    // ---- readers ----
    // a few workers read different pictures at the same time
    var startWorkers = function () {
        return Promise.all(['zxing-reader.js', 'reader.js'].map(function (file) {
            return fetch(file).then(function (r) { return r.text(); });
        })).then(function (code) {
            var url = URL.createObjectURL(new Blob(['self.window = self;\n', code[0], '\n', code[1]], { type: 'application/javascript' }));
            var count = Math.max(1, Math.min(3, (navigator.hardwareConcurrency || 2) - 1));
            var all = [];
            for (var i = 0; i < count; i++) { all.push(startWorker(url)); }
            return Promise.all(all);
        });
    };
    var startWorker = function (url) {
        return new Promise(function (resolve, reject) {
            var worker = new Worker(url);
            var time = 0;
            var send = function () {
                if (!scanning || !video.videoWidth) { setTimeout(send, 60); return; }
                var job = nextJob();
                time = job.time;
                worker.postMessage({ pixels: job.image.data.buffer, width: job.image.width, height: job.image.height, cleanup: job.cleanup, straight: !!job.straight }, [job.image.data.buffer]);
            };
            worker.onerror = function () { worker.terminate(); reject(new Error('worker')); };
            worker.onmessage = function (event) {
                if (event.data.ready) { resolve(); } else { gotResult(event.data, time); }
                setTimeout(send, 0);
            };
        });
    };
    // devices without workers read on the page itself
    var startOnPage = function () {
        var load = function (file) {
            return new Promise(function (resolve, reject) {
                var tag = document.createElement('script');
                tag.src = file;
                tag.onload = resolve;
                tag.onerror = reject;
                document.head.appendChild(tag);
            });
        };
        return load('zxing-reader.js').then(function () { return load('reader.js'); }).then(function () {
            var loop = function () {
                if (!scanning || !video.videoWidth) { setTimeout(loop, 60); return; }
                var job = nextJob();
                window.SozinReader.read(job.image, job.cleanup, job.straight).then(function (found) { gotResult(found, job.time); setTimeout(loop, 30); });
            };
            loop();
        });
    };
    // Android's own barcode reader, when the device has it: fast, and good with blur
    var startNative = function () {
        if (!window.BarcodeDetector) { return; }
        BarcodeDetector.getSupportedFormats().then(function (formats) {
            if (formats.indexOf('pdf417') === -1) { return; }
            var detector = new BarcodeDetector({ formats: ['pdf417'] });
            var failures = 0;
            var loop = function () {
                if (!scanning) { setTimeout(loop, 60); return; }
                var time = video.currentTime;
                detector.detect(video).then(function (codes) {
                    failures = 0;
                    gotResult({ seen: codes.length > 0, texts: codes.map(function (c) { return c.rawValue; }).filter(Boolean) }, time);
                    setTimeout(loop, 40);
                }).catch(function () { if (++failures < 5) { setTimeout(loop, 300); } });
            };
            loop();
        }).catch(function () {});
    };

    // ---- camera ----
    var set = function (values) {
        return track.applyConstraints({ advanced: [values] }).catch(function () {});
    };
    var has = function (name, value) { return !!caps[name] && caps[name].indexOf && caps[name].indexOf(value) !== -1; };
    // cameras can't focus up close, so zoom in and let the ID be held farther away
    var tuneCamera = function () {
        try { caps = track.getCapabilities ? track.getCapabilities() : {}; } catch (e) { caps = {}; }
        var values = {};
        if (has('focusMode', 'continuous')) { values.focusMode = 'continuous'; }
        if (has('exposureMode', 'continuous')) { values.exposureMode = 'continuous'; }
        if (caps.zoom && caps.zoom.max > 1) { values.zoom = Math.min(caps.zoom.max, 1.8); }
        if (Object.keys(values).length) { set(values); }
        light.hidden = !caps.torch;
    };
    // focus once on a spot (0 to 1 across and down), then go back to continuous
    var focusTimer = 0;
    var focusAt = function (x, y) {
        if (!track || !has('focusMode', 'single-shot')) { return; }
        var values = { focusMode: 'single-shot' };
        if (caps.pointsOfInterest || navigator.mediaDevices.getSupportedConstraints().pointsOfInterest) { values.pointsOfInterest = [{ x: x, y: y }]; }
        set(values);
        clearTimeout(focusTimer);
        focusTimer = setTimeout(function () {
            if (scanning && has('focusMode', 'continuous')) { set({ focusMode: 'continuous' }); }
        }, 2500);
    };
    win.addEventListener('click', function (event) {
        if (!scanning || event.target.closest('button')) { return; }
        focusRing.style.left = event.clientX + 'px';
        focusRing.style.top = event.clientY + 'px';
        focusRing.classList.remove('PDF417_Scanner_Focus_On');
        void focusRing.offsetWidth;
        focusRing.classList.add('PDF417_Scanner_Focus_On');
        var part = visiblePart(1);
        focusAt(0.5 + (event.clientX / win.clientWidth - 0.5) * part.w / video.videoWidth,
            0.5 + (event.clientY / win.clientHeight - 0.5) * part.h / video.videoHeight);
    });
    // nothing spotted for a while usually means the focus is stuck: refocus on the middle
    var refocus = function () {
        if (scanning && Date.now() - Math.max(scanStart, lastSeen) > 2500) { focusAt(0.5, 0.5); }
    };
    var lightOn = false;
    light.addEventListener('click', function () {
        lightOn = !lightOn;
        light.setAttribute('aria-pressed', String(lightOn));
        set({ torch: lightOn });
    });
    document.querySelector('.PDF417_Scanner_Close_Button').addEventListener('click', function () { SozinApp.closed(); });

    // the readers load as soon as the app opens, so scanning can start the moment the camera does
    var readers = (window.Worker ? startWorkers() : Promise.reject()).catch(startOnPage);
    readers.catch(function () {});
    // the app calls this when Scan ID is tapped
    var started = false;
    window.SozinScan = function () {
        if (started) { return; }
        started = true;
        try { audio = new (window.AudioContext || window.webkitAudioContext)(); } catch (e) { audio = null; }
        // high resolution so the thin bars stay readable when the ID is held farther away
        navigator.mediaDevices.getUserMedia({ video: { facingMode: { ideal: 'environment' }, width: { ideal: 2560 }, height: { ideal: 1440 } }, audio: false })
            .then(function (s) {
                track = s.getVideoTracks()[0];
                tuneCamera();
                video.srcObject = s;
                return video.play();
            })
            .then(function () {
                scanning = true;
                scanStart = Date.now();
                showStatus();
                setInterval(showStatus, 200);
                setInterval(refocus, 3000);
                startNative();
                return readers.catch(function () {
                    if (!window.BarcodeDetector) { status.textContent = 'The scanner could not start'; scanning = false; }
                });
            })
            .catch(function () { status.textContent = 'The camera could not start'; });
    };
    SozinApp.loaded();
})();
