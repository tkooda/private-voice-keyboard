// Device fit for the models page: the device from the URL fragment of the app
// link, the estimated size, memory and speed of a model on it, and the order of
// the list. Pure functions: the page loads this file before models.js, and the
// tests load it in node.
'use strict';

var Fit = (function () {
  var MIB = 1048576;
  var GIB = 1073741824;
  var VERSION = /^\d{1,4}(\.\d{1,4}){0,3}$/;
  var CLASSES = ['ok', 'likely', 'too'];
  var REL = ['fastest', 'fast', 'slower'];

  // Bits per weight of a whole .gguf file by the quantization label in its
  // name. Q4_K_M and Q8_0 match the curated files; the others are their
  // nominal bits with the same share of tensors left at 16 bits as those
  // (about 15% for K-quants, 3% for the others).
  var BPW = {
    F32: 32, FP32: 32, F16: 16, FP16: 16, BF16: 16,
    Q8_0: 8.7, Q6_K: 8, Q5_K_M: 7.2, Q5_K_S: 7.1, Q5_1: 6.3, Q5_0: 5.8,
    Q4_K_M: 6.5, Q4_K_S: 6.3, Q4_1: 5.3, Q4_0: 4.8,
    Q3_K_L: 6, Q3_K_M: 5.7, Q3_K_S: 5.4, Q2_K: 5.2
  };
  var LABEL = new RegExp('(?:^|[^A-Z0-9])(' + Object.keys(BPW).join('|') + ')(?![A-Z0-9])');

  function num(n) {
    return typeof n === 'number' && isFinite(n) && n > 0;
  }

  function whole(s, max) {
    var n = /^\d{1,4}$/.test(s || '') ? Number(s) : 0;
    return n >= 1 && n <= max ? n : 0;
  }

  // The device from the fragment "#e=0.4.0&ram=8&bench=42": e = engine
  // version (digits and dots), ram = GB (1..64), bench = speed score
  // (1..9999). A missing or bad part is '' or 0.
  function parseHash(hash) {
    var p = new URLSearchParams(typeof hash === 'string' ? hash.replace(/^#/, '') : '');
    var e = p.get('e') || '';
    return { e: VERSION.test(e) ? e : '', ram: whole(p.get('ram'), 64), bench: whole(p.get('bench'), 9999) };
  }

  // The engine name of the compat files, or '' for a bad version.
  function engineName(e) {
    return typeof e === 'string' && VERSION.test(e) ? 'transcribe-cpp-' + e : '';
  }

  // The quantization label in a file name ("x-Q4_K_M.gguf" -> "Q4_K_M"), or ''.
  function quantOf(name) {
    var m = typeof name === 'string' ? LABEL.exec(name.toUpperCase()) : null;
    return m ? m[1] : '';
  }

  // Estimated file size in bytes from the parameter count and the label in
  // the file name; 0 when either is unknown.
  function estimateSize(params, name) {
    var bpw = BPW[quantOf(name)];
    return num(params) && bpw ? Math.round(params * bpw / 8) : 0;
  }

  // Memory to run a model file, as the app estimates it: 1.2 times its size
  // + 150 MB; 0 when the size is unknown.
  function memoryOf(size) {
    return num(size) ? size + size / 5 + 150 * MIB : 0;
  }

  // 'ok' when the memory is up to 15% of the device RAM (ram GB of 2^30
  // bytes), 'likely' (too big) up to 30%, else 'too'; '' when unknown.
  function sizeClass(memory, ram) {
    if (!num(memory) || !num(ram)) return '';
    var total = ram * GIB;
    return memory * 100 <= total * 15 ? 'ok' : memory * 100 <= total * 30 ? 'likely' : 'too';
  }

  // Speed scores a model needs, from the app's speed score alone (the CPU
  // bench number; no test results leave the device). The estimated speed on
  // a device with score bench is
  //   x = SPEED_C * bench / (cost * archCost)
  // x is audio time / run time. cost is the weight count at Q8_0 bits: the
  // estimated file size * 8 / BPW.Q8_0, else the parameter count (taken as
  // Q8_0). CPU inference of these models is bound by reading the weights, so
  // run time follows the bytes, and Q4_K_M (6.5 bits) costs 0.75 of Q8_0 and
  // F16 1.84 times; the measured Q4_K_M point below agrees (0.66).
  // archCost is 1 for the non-autoregressive archs (CTC, TDT, transducer and
  // SenseVoice), which emit the text in about one pass over the audio, and
  // AR_COST for every other arch: an autoregressive decoder runs once per
  // token. An unknown arch takes AR_COST, so new models are not overrated.
  // Data: one device with score 27 (arm64, 16 GB), app model test:
  //   parakeet-tdt_ctc-110m Q8_0      0.11B  27.2x  (fit 29.5x, +8%)
  //   SenseVoiceSmall Q8_0            0.23B  14.4x  (fit 14.1x, -2%)
  //   parakeet-tdt-0.6b-v3 Q4_K_M     0.63B   7.2x  (fit 6.9x, -4%)
  //   whisper-large-v3-turbo Q8_0     0.81B  stopped at 10 s, so under 1.09x
  //                                          (fit 1.0x)
  //   nemotron streaming 473 MB       parakeet arch, works live (fit 7.1x)
  // SPEED_C is the least squares fit in log space of the first three (1.195e8,
  // rounded). AR_COST is the smallest round factor that puts whisper turbo
  // under the app's stop line.
  // Solved for bench at the limits of the app's Speed colors
  // (ModelTest.speedColor: streaming green from 2x, orange from 1.3x; batch
  // 10x and 4x), x gives the score each limit needs. WINDOW widens the
  // orange band by 10% on both sides, so a score near a limit rates the
  // cautious 'likely': the largest fit error above is 8%.
  var SPEED_C = 1.2e8;
  var AR_COST = 4;
  var WINDOW = 0.1;
  var NON_AR = ['parakeet', 'sensevoice', 'gigaam', 'medasr', 'granite_speech5_ctc', 'granite_speech_nar'];

  // {ok, likely}: the lowest speed score for 'ok' and for 'likely', windows
  // included; null without a parameter count and a size.
  function benchNeeded(params, size, arch, streaming) {
    var cost = num(size) ? size * 8 / BPW.Q8_0 : num(params) ? params : 0;
    if (!cost) return null;
    var bench1x = cost * (NON_AR.indexOf(arch) >= 0 ? 1 : AR_COST) / SPEED_C;
    return {
      ok: bench1x * (streaming ? 2 : 10) * (1 + WINDOW),
      likely: bench1x * (streaming ? 1.3 : 4) * (1 - WINDOW)
    };
  }

  // Speed class on a device with speed score bench, from benchNeeded; ''
  // without a score or a needed score.
  function speedClass(need, bench) {
    if (!need || !num(bench)) return '';
    return bench >= need.ok ? 'ok' : bench >= need.likely ? 'likely' : 'too';
  }

  // The card note for a visit without a score: "Needs speed score 20+", the
  // score for 'ok'; '' without a needed score.
  function needText(need) {
    return need ? 'Needs speed score ' + Math.ceil(need.ok) + '+' : '';
  }

  // Relative speed without device data, from the model size alone. The size
  // is the estimated file size, else the parameter count at Q4_K_M bits; a
  // streaming model counts as STREAMING_FACTOR of its size.
  var FASTEST_MAX = 250 * MIB;
  var FAST_MAX = GIB;
  var STREAMING_FACTOR = 0.5;
  var Q4_BYTES_PER_PARAM = BPW.Q4_K_M / 8;

  // 'fastest' under FASTEST_MAX, 'fast' under FAST_MAX, else 'slower'; ''
  // when the size and the parameter count are unknown.
  function relSpeed(params, size, streaming) {
    var s = num(size) ? size : num(params) ? params * Q4_BYTES_PER_PARAM : 0;
    if (!s) return '';
    if (streaming) s *= STREAMING_FACTOR;
    return s < FASTEST_MAX ? 'fastest' : s < FAST_MAX ? 'fast' : 'slower';
  }

  function relSpeedPill(cls) {
    return ['Fastest', 'Fast', 'Slower'][REL.indexOf(cls)] || '';
  }

  function level(cls) {
    return cls === 'ok' ? 0 : cls === 'likely' ? 1 : cls === 'too' ? 3 : 2;
  }

  // Sort rank: Size OK and Speed OK first, then likely, then an unknown size,
  // then too big or too slow. A missing speed class counts as OK.
  function rank(size, speed) {
    return Math.max(level(size), speed ? level(speed) : 0);
  }

  // List order: rank, then downloads.
  function byFit(a, b) {
    return a.rank - b.rank || b.downloads - a.downloads;
  }

  // "Fits my device": when on, a model is hidden only when it is too big.
  function fitsFilter(on, size) {
    return !on || size !== 'too';
  }

  // The text of a file size in binary units, as in the app (MB of 2^20 bytes):
  // "473 MB", "1.40 GB".
  function sizeText(bytes) {
    if (bytes >= GIB) return (bytes / GIB).toFixed(2) + ' GB';
    return Math.round(bytes / MIB) + ' MB';
  }

  function showingText(n, total) {
    return 'Showing ' + n + ' of ' + total;
  }

  // The message for a visit from the app; '' without device data. rating is
  // the text of a calibrated speed rating ("Fast"), or '' while none exists.
  function bannerText(ram, rating) {
    if (!num(ram)) return '';
    return 'Your device: ' + ram + ' GB memory' + (rating ? ', speed ' + rating : '') + '. Filters for your device are on.';
  }

  function sizePill(cls) {
    return ['Size OK', 'Likely too big', 'Too big'][CLASSES.indexOf(cls)] || '';
  }

  function speedPill(cls) {
    return ['Speed OK', 'Likely too slow', 'Too slow'][CLASSES.indexOf(cls)] || '';
  }

  return {
    parseHash: parseHash,
    engineName: engineName,
    quantOf: quantOf,
    estimateSize: estimateSize,
    memoryOf: memoryOf,
    sizeClass: sizeClass,
    benchNeeded: benchNeeded,
    speedClass: speedClass,
    needText: needText,
    relSpeed: relSpeed,
    relSpeedPill: relSpeedPill,
    rank: rank,
    byFit: byFit,
    fitsFilter: fitsFilter,
    sizeText: sizeText,
    showingText: showingText,
    bannerText: bannerText,
    sizePill: sizePill,
    speedPill: speedPill
  };
})();

if (typeof module === 'object' && module.exports) module.exports = Fit;
