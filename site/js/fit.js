// Device fit for the models page: the device from the URL fragment of the app
// link, the estimated size, memory and speed of a model on it, and the order of
// the list. Pure functions: the page loads this file before models.js, and the
// tests load it in node.
'use strict';

var Fit = (function () {
  var MIB = 1048576;
  var GIB = 1073741824;
  var VERSION = /^\d{1,4}(\.\d{1,4}){0,3}$/;
  // Size classes by the memory to run a model as a share of the device RAM.
  // SIZE_LIMITS are the upper limits in percent (inclusive) of the first four
  // classes; above the last one a model is 'too' big. 15% and 30% are the old
  // 'Size OK' and 'Likely too big' limits; the RAM required preset of a
  // visit from the app (Large or less) hides only models over 30%, as the
  // old 'Fits my device' did. The app rates the measured memory of a model test
  // with the same limits and words (ModelTest.MEMORY_LIMITS).
  var CLASSES = ['vsmall', 'small', 'medium', 'large', 'too'];
  var SIZE_LIMITS = [5, 10, 15, 30];
  var SIZE_LABELS = ['Very small', 'Small', 'Medium', 'Large', 'Too big'];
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

  // The size class (CLASSES) of memory bytes on a device with ram GB of 2^30
  // bytes; '' when either is unknown.
  function sizeClass(memory, ram) {
    if (!num(memory) || !num(ram)) return '';
    var total = ram * GIB;
    for (var i = 0; i < SIZE_LIMITS.length; i++) {
      if (memory * 100 <= total * SIZE_LIMITS[i]) return CLASSES[i];
    }
    return 'too';
  }

  // The RAM required filter limits in GB: a model passes when its estimated
  // memory is at most the limit.
  var RAM_LIMITS = [0.5, 1, 2, 4];

  // The RAM required filter value (text of a limit in GB) for a device with ram
  // GB: the largest limit at most the 'Too big' boundary (the last size limit
  // of ram); the smallest limit if none fits; '' (any) without a device RAM.
  function ramPreset(ram) {
    if (!num(ram)) return '';
    var max = ram * SIZE_LIMITS[SIZE_LIMITS.length - 1] / 100;
    var n = RAM_LIMITS[0];
    for (var i = 0; i < RAM_LIMITS.length; i++) if (RAM_LIMITS[i] <= max) n = RAM_LIMITS[i];
    return String(n);
  }

  // The RAM required filter: filter is '' (any) or a limit in GB as text. A
  // model of unknown memory (0) is hidden whenever a limit is set.
  function ramFilter(filter, memory) {
    return filter === '' || (num(memory) && memory <= Number(filter) * GIB);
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
  // Solved for bench at the app's Medium and Slow speed limits
  // (ModelTest.speedLevel: streaming Medium from 2x, Slow from 1.3x; batch
  // 10x and 4x), x gives the score each limit needs. WINDOW widens the
  // Slow band by 10% on both sides, so a score near a limit rates the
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

  // Device-independent speed class of a model, from the score it needs for
  // 'ok' (benchNeeded(...).ok; a lower need is a faster model). SPEED_LIMITS
  // are the upper limits of the first four classes; a need at or above the
  // last limit is 'Very slow'. The app rates a measured speed with the same
  // words (ModelTest.speedLevel).
  var SPEED_LIMITS = [12, 25, 50, 100];
  var SPEED_LABELS = ['Very fast', 'Fast', 'Medium', 'Slow', 'Very slow'];

  // Index of the class in SPEED_LABELS; -1 without a needed score.
  function speedLevel(need) {
    if (!need || !num(need.ok)) return -1;
    for (var i = 0; i < SPEED_LIMITS.length; i++) if (need.ok < SPEED_LIMITS[i]) return i;
    return SPEED_LIMITS.length;
  }

  // The label of a class index, or '' for none.
  function speedLabel(level) {
    return SPEED_LABELS[level] || '';
  }

  // The Model speed filter preset for a device with speed score bench: the index of
  // the slowest class whose upper limit is at most bench, so that class and
  // the faster ones reach Speed OK; 0 below the first limit; -1 without a score.
  function speedPreset(bench) {
    if (!num(bench)) return -1;
    var n = 0;
    for (var i = 1; i < SPEED_LIMITS.length; i++) if (SPEED_LIMITS[i] <= bench) n = i;
    return n;
  }

  // Model speed filter: filter is '' (any) or a class index as text; a model
  // passes when its class is that one or a better one. An unknown class (-1)
  // is hidden whenever a filter is set.
  function levelFilter(filter, level) {
    return filter === '' || (level >= 0 && level <= Number(filter));
  }

  // Unknown values (0 or less) sort after known ones.
  function asc(x, y) {
    var kx = x > 0, ky = y > 0;
    return kx && ky ? x - y : kx ? -1 : ky ? 1 : 0;
  }

  // A speed class of -1 (unknown) sorts last.
  function speedAsc(a, b) {
    return asc(a.speedLevel + 1, b.speedLevel + 1);
  }

  // The comparator of a sort order: 'fastest' (speed class, then the score a
  // model needs), 'ram' (estimated memory), else best first (more
  // parameters, then faster class, then smaller download). Ties go to the
  // more downloaded model.
  function comparator(order) {
    return function (a, b) {
      var d = 0;
      if (order === 'fastest') d = speedAsc(a, b) || asc(a.speedNeed, b.speedNeed);
      else if (order === 'ram') d = asc(a.memBytes, b.memBytes);
      else d = (a.params > 0 && b.params > 0 ? b.params - a.params : asc(a.params, b.params)) || speedAsc(a, b) || asc(a.dlSize, b.dlSize);
      return d || b.downloads - a.downloads;
    };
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

  // The message for a visit from the app; '' without device data.
  function bannerText(ram, bench) {
    if (!num(ram)) return '';
    var text = 'Your device has ' + ram + ' GB RAM';
    if (!num(bench)) return text + '.';
    return text + ', and its CPU score (' + bench + ') likely needs models that are "' +
      speedLabel(speedPreset(bench)) + '" or better.';
  }

  // Pill texts name what they rate, as the app's RAM and Speed lines.
  // With the class (known device RAM): "RAM: Small (0.9 GB)"; else the amount
  // of memory in bytes: "RAM: ~922 MB"; '' when both are unknown.
  function sizePill(cls, memory) {
    var label = SIZE_LABELS[CLASSES.indexOf(cls)];
    if (label) return 'RAM: ' + label + (num(memory) ? ' (' + (memory / GIB).toFixed(1) + ' GB)' : '');
    return num(memory) ? 'RAM: ~' + sizeText(memory) : '';
  }

  function speedPill(level) {
    var label = speedLabel(level);
    return label ? 'Speed: ' + label : '';
  }

  // The pill class (same 5-step ramp as the RAM pill) of a speed level: Very fast = vsmall, Very slow = too.
  function speedClass(level) {
    return CLASSES[level] || '';
  }

  return {
    parseHash: parseHash,
    engineName: engineName,
    quantOf: quantOf,
    estimateSize: estimateSize,
    memoryOf: memoryOf,
    sizeClass: sizeClass,
    ramPreset: ramPreset,
    ramFilter: ramFilter,
    benchNeeded: benchNeeded,
    speedLevel: speedLevel,
    speedLabel: speedLabel,
    speedPill: speedPill,
    speedClass: speedClass,
    speedPreset: speedPreset,
    levelFilter: levelFilter,
    comparator: comparator,
    sizeText: sizeText,
    showingText: showingText,
    bannerText: bannerText,
    sizePill: sizePill
  };
})();

if (typeof module === 'object' && module.exports) module.exports = Fit;
