// The PDF417 scanner from sozin-x.com, set up for the login app.
// It reads the barcode here on the device. Nothing is saved or sent anywhere.
(function () {
    var win = document.querySelector('.PDF417_Scanner_Window');
    var video = win.querySelector('.PDF417_Scanner_Video');
    var status = win.querySelector('.PDF417_Scanner_Status');
    var scanning = false;
    var engineReady = false;
    var audio = null;
    var frameIndex = 0;
    var scanStart = 0;
    var hintShown = false;
    var canvas = document.createElement('canvas');
    var ctx = canvas.getContext('2d', { willReadFrequently: true });
    var smallCanvas = document.createElement('canvas');
    var smallCtx = smallCanvas.getContext('2d', { willReadFrequently: true });
    // extra angles tried around the measured tilt, one per frame, in case the measurement is a little off
    var angleOffsets = [0, 1.5, -1.5, 3, -3];
    // a fixed sweep for frames where the tilt can't be measured (glare, busy background)
    var sweepAngles = [4, -4, 8, -8, 12, -12, 16, -16, 20, -20, 25, -25, 30, -30];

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

    // load the zxing-cpp engine from the base64 wasm embedded in zxing-reader.js
    var prepareEngine = function () {
        if (engineReady) { return true; }
        if (typeof ZXingWASM === 'undefined' || !window.Sozin_ZXing_Wasm_Base64) { return false; }
        var raw = atob(window.Sozin_ZXing_Wasm_Base64);
        var bytes = new Uint8Array(raw.length);
        for (var i = 0; i < raw.length; i++) { bytes[i] = raw.charCodeAt(i); }
        ZXingWASM.prepareZXingModule({ overrides: { wasmBinary: bytes.buffer }, fireImmediately: true });
        engineReady = true;
        return true;
    };

    // ---- image clean-up passes for crisp, dirty, blurry, faded and noisy barcodes ----
    var toGray = function (image) {
        var d = image.data, n = image.width * image.height, g = new Float32Array(n);
        for (var i = 0; i < n; i++) { g[i] = d[i * 4] * 0.299 + d[i * 4 + 1] * 0.587 + d[i * 4 + 2] * 0.114; }
        return g;
    };
    var fromGray = function (g, w, h) {
        var out = new ImageData(w, h), od = out.data;
        for (var i = 0; i < g.length; i++) {
            var v = g[i] < 0 ? 0 : g[i] > 255 ? 255 : g[i];
            od[i * 4] = od[i * 4 + 1] = od[i * 4 + 2] = v;
            od[i * 4 + 3] = 255;
        }
        return out;
    };
    // horizontal box blur (r = radius); transposed rows give the vertical one
    var boxBlurH = function (g, w, h, r) {
        var o = new Float32Array(g.length);
        for (var y = 0; y < h; y++) {
            var row = y * w, s = 0;
            for (var k = -r; k <= r; k++) { s += g[row + Math.min(w - 1, Math.max(0, k))]; }
            for (var x = 0; x < w; x++) {
                o[row + x] = s / (2 * r + 1);
                s += g[row + Math.min(w - 1, x + r + 1)] - g[row + Math.max(0, x - r)];
            }
        }
        return o;
    };
    var boxBlurV = function (g, w, h, r) {
        var o = new Float32Array(g.length);
        for (var x = 0; x < w; x++) {
            var s = 0;
            for (var k = -r; k <= r; k++) { s += g[Math.min(h - 1, Math.max(0, k)) * w + x]; }
            for (var y = 0; y < h; y++) {
                o[y * w + x] = s / (2 * r + 1);
                s += g[Math.min(h - 1, y + r + 1) * w + x] - g[Math.max(0, y - r) * w + x];
            }
        }
        return o;
    };
    var blur2D = function (g, w, h, r) { return boxBlurV(boxBlurH(g, w, h, r), w, h, r); };
    // stretch the darkest 2% to black and the brightest 2% to white
    var stretch = function (g) {
        var n = g.length, hist = new Uint32Array(256), i, c = 0, lo = 0, hi = 255;
        for (i = 0; i < n; i++) { hist[g[i] < 0 ? 0 : g[i] > 255 ? 255 : g[i] | 0]++; }
        for (i = 0; i < 256; i++) { c += hist[i]; if (c > n * 0.02) { lo = i; break; } }
        c = 0;
        for (i = 255; i >= 0; i--) { c += hist[i]; if (c > n * 0.02) { hi = i; break; } }
        var scale = 255 / Math.max(1, hi - lo);
        for (i = 0; i < n; i++) { g[i] = (g[i] - lo) * scale; }
        return g;
    };
    // blurry barcodes: unsharp mask (sharpen the bar edges) then full contrast
    var sharpen = function (image, radius, amount) {
        var w = image.width, h = image.height, g = toGray(image);
        var b = blur2D(blur2D(g, w, h, radius), w, h, radius);
        for (var i = 0; i < g.length; i++) { g[i] = g[i] + amount * (g[i] - b[i]); }
        return fromGray(stretch(g), w, h);
    };
    // grainy camera noise: soften, then full contrast
    var smooth = function (image) {
        var w = image.width, h = image.height;
        return fromGray(stretch(blur2D(toGray(image), w, h, 1)), w, h);
    };
    // dirty barcodes: a 3x3 median filter wipes out specks and scratches but keeps the bar edges
    var despeckle = function (image) {
        var w = image.width, h = image.height, g = toGray(image), o = new Float32Array(g.length);
        var a = new Float32Array(9);
        for (var y = 0; y < h; y++) {
            for (var x = 0; x < w; x++) {
                var k = 0;
                for (var dy = -1; dy <= 1; dy++) {
                    var row = Math.min(h - 1, Math.max(0, y + dy)) * w;
                    for (var dx = -1; dx <= 1; dx++) { a[k++] = g[row + Math.min(w - 1, Math.max(0, x + dx))]; }
                }
                // partial sort to the middle value
                for (var p = 0; p <= 4; p++) {
                    var m = p;
                    for (var q = p + 1; q < 9; q++) { if (a[q] < a[m]) { m = q; } }
                    var t = a[p]; a[p] = a[m]; a[m] = t;
                }
                o[y * w + x] = a[4];
            }
        }
        return fromGray(stretch(o), w, h);
    };
    // faded ink and glare: divide out the uneven lighting so the bars are even black on even white
    var flatten = function (image) {
        var w = image.width, h = image.height, g = toGray(image);
        var r = Math.max(8, Math.round(Math.min(w, h) / 24));
        var bg = blur2D(blur2D(g, w, h, r), w, h, r);
        for (var i = 0; i < g.length; i++) { g[i] = 255 * g[i] / Math.max(1, bg[i] + 20); }
        return fromGray(stretch(g), w, h);
    };
    // each entry: [clean-up, binarizer]; one runs per frame in turn
    var cleanups = [
        [null, 'GlobalHistogram'],
        [function (f) { return sharpen(f, 1, 2); }, 'LocalAverage'],
        [despeckle, 'LocalAverage'],
        [smooth, 'LocalAverage'],
        [flatten, 'LocalAverage'],
        [function (f) { return sharpen(f, 2, 3); }, 'LocalAverage'],
        [function (f) { return sharpen(despeckle(f), 1, 1.5); }, 'LocalAverage'],
        [flatten, 'GlobalHistogram']
    ];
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

    // a barcode only counts when it is an ID and all 3 values are on it
    var readId = function (text) {
        if (text.charAt(0) !== '@' || !/ANSI |AAMVA/.test(text.slice(0, 40))) { return null; }
        var f = readFields(text);
        var id = { dn: clean(f.DAQ), dob: birthDate(f.DBB), name: fullName(f) };
        return id.dn && id.dob && id.name ? id : null;
    };
    var decode = function (image, binarizer) {
        var options = { formats: ['PDF417'], tryHarder: true, tryRotate: true, tryInvert: true, tryDownscale: true, tryDenoise: true, binarizer: binarizer, textMode: 'Plain', maxNumberOfSymbols: 4 };
        return ZXingWASM.readBarcodes(image, options).then(function (results) {
            for (var i = 0; i < results.length; i++) {
                var id = results[i].isValid !== false && results[i].text ? readId(results[i].text) : null;
                if (id) { return id; }
            }
            return null;
        }).catch(function () { return null; });
    };
    // the camera frame turned by `angle` degrees and enlarged by `zoom` around its middle
    var grabFrame = function (w, h, angle, zoom) {
        canvas.width = w;
        canvas.height = h;
        ctx.fillStyle = '#808080';
        ctx.fillRect(0, 0, w, h);
        ctx.imageSmoothingQuality = 'high';
        ctx.translate(w / 2, h / 2);
        ctx.rotate(angle * Math.PI / 180);
        ctx.scale(zoom, zoom);
        ctx.drawImage(video, -w / 2, -h / 2, w, h);
        ctx.setTransform(1, 0, 0, 1, 0, 0);
        return ctx.getImageData(0, 0, w, h);
    };
    // tilt is measured on a small copy of the frame to keep it fast
    var measureTilt = function () {
        var vw = video.videoWidth, vh = video.videoHeight;
        var s = 640 / Math.max(vw, vh);
        smallCanvas.width = Math.round(vw * s);
        smallCanvas.height = Math.round(vh * s);
        smallCtx.drawImage(video, 0, 0, smallCanvas.width, smallCanvas.height);
        return estimateTilt(smallCtx.getImageData(0, 0, smallCanvas.width, smallCanvas.height));
    };
    // every frame: the straightened frame, one clean-up pass, and one extra angle / zoom
    var decodeFrame = async function () {
        var vw = video.videoWidth, vh = video.videoHeight;
        if (!vw || !vh) { return null; }
        var f = frameIndex++;
        var result;
        var fit = Math.min(1, 1920 / Math.max(vw, vh));
        var w = Math.round(vw * fit), h = Math.round(vh * fit);
        var tilt = measureTilt();
        var straight = -tilt;
        // 1. straightened frame, plain read
        var frame = grabFrame(w, h, straight, 1);
        result = await decode(frame, 'LocalAverage');
        if (result) { return result; }
        if (!scanning) { return null; }
        // 2. one clean-up pass (dirty / blurry / faded / noisy), a different one each frame
        var c = cleanups[f % cleanups.length];
        result = await decode(c[0] ? c[0](frame) : frame, c[1]);
        if (result) { return result; }
        if (!scanning) { return null; }
        // 3. one extra try: a nearby angle, the fixed sweep, or a zoom into the middle for a small / far away barcode
        var e = f % 4;
        var extra = e === 3
            ? grabFrame(w, h, straight, 1.7)
            : grabFrame(w, h, e === 2 ? sweepAngles[(f >> 2) % sweepAngles.length] : straight + angleOffsets[1 + ((f >> 2) % (angleOffsets.length - 1))], 1);
        result = await decode(extra, 'LocalAverage');
        if (result) { return result; }
        return null;
    };
    var scanLoop = function () {
        if (!scanning) { return; }
        if (!hintShown && Date.now() - scanStart > 6000) {
            hintShown = true;
            status.textContent = 'Move the ID back a little and avoid glare';
        }
        decodeFrame().then(function (id) {
            if (!scanning) { return; }
            if (id) { onDetected(id); return; }
            setTimeout(scanLoop, 30);
        }).catch(function () {
            if (scanning) { setTimeout(scanLoop, 150); }
        });
    };
    var onDetected = function (id) {
        scanning = false;
        beep();
        win.classList.add('PDF417_Scanner_Success');
        status.textContent = 'ID scanned';
        setTimeout(function () { SozinApp.scanned(id.dn, id.dob, id.name); }, 450);
    };
    // continuous focus, and a little zoom when the camera has it so the ID can be held farther away (phones can't focus up close)
    var tuneCamera = function (track) {
        if (!track || !track.getCapabilities) { return; }
        try {
            var caps = track.getCapabilities();
            var adv = {};
            if (caps.focusMode && caps.focusMode.indexOf('continuous') !== -1) { adv.focusMode = 'continuous'; }
            if (caps.zoom && caps.zoom.max >= 1.5) { adv.zoom = Math.min(caps.zoom.max, 1.6); }
            if (caps.exposureMode && caps.exposureMode.indexOf('continuous') !== -1) { adv.exposureMode = 'continuous'; }
            if (Object.keys(adv).length) { track.applyConstraints({ advanced: [adv] }).catch(function () {}); }
        } catch (e) {}
    };

    document.querySelector('.PDF417_Scanner_Close_Button').addEventListener('click', function () { SozinApp.closed(); });

    if (!prepareEngine()) {
        status.textContent = 'The scanner could not start';
        return;
    }
    try { audio = new (window.AudioContext || window.webkitAudioContext)(); } catch (e) { audio = null; }
    // high resolution so the thin bars of the barcode stay readable
    navigator.mediaDevices.getUserMedia({ video: { facingMode: { ideal: 'environment' }, width: { ideal: 1920 }, height: { ideal: 1080 } }, audio: false })
        .then(function (s) {
            tuneCamera(s.getVideoTracks()[0]);
            video.srcObject = s;
            return video.play();
        })
        .then(function () {
            status.textContent = 'Fill the box with the barcode on the back of your ID';
            scanning = true;
            scanStart = Date.now();
            scanLoop();
        })
        .catch(function () { status.textContent = 'The camera could not start'; });
})();
