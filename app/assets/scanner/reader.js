// Reads one camera picture at a time. Runs in background workers so the camera picture stays smooth.
self.SozinReader = (function () {
    // load the zxing-cpp engine from the base64 wasm embedded in zxing-reader.js
    var prepareEngine = function () {
        if (typeof ZXingWASM === 'undefined' || !window.Sozin_ZXing_Wasm_Base64) { return false; }
        var raw = atob(window.Sozin_ZXing_Wasm_Base64);
        var bytes = new Uint8Array(raw.length);
        for (var i = 0; i < raw.length; i++) { bytes[i] = raw.charCodeAt(i); }
        ZXingWASM.prepareZXingModule({ overrides: { wasmBinary: bytes.buffer }, fireImmediately: true });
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

    prepareEngine();
    return {
        // cleanup: which clean-up pass to use, or -1 for a plain read
        // straight: the picture is already cropped and straightened, so other directions can be skipped
        read: function (image, cleanup, straight) {
            var pass = cleanup < 0 ? [null, 'LocalAverage'] : cleanups[cleanup % cleanups.length];
            var options = { formats: ['PDF417'], tryHarder: true, tryRotate: !straight, tryInvert: false, tryDownscale: true, returnErrors: true, binarizer: pass[1], textMode: 'Plain', maxNumberOfSymbols: 1 };
            return ZXingWASM.readBarcodes(pass[0] ? pass[0](image) : image, options).then(function (results) {
                var texts = results.filter(function (r) { return r.isValid && r.text; }).map(function (r) { return r.text; });
                return { texts: texts, seen: results.length > 0 };
            }).catch(function () { return { texts: [], seen: false }; });
        }
    };
})();
// inside a worker: answer each picture with what was on it
if (typeof document === 'undefined') {
    self.onmessage = function (event) {
        var job = event.data;
        var image = new ImageData(new Uint8ClampedArray(job.pixels), job.width, job.height);
        self.SozinReader.read(image, job.cleanup, job.straight).then(function (found) { self.postMessage(found); });
    };
    // one practice read, so the engine is warmed up before the first real picture
    self.SozinReader.read(new ImageData(320, 120), -1, true).then(function () { self.postMessage({ ready: true }); });
}
