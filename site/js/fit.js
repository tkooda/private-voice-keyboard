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

  // The language code of a language tag ("zh-TW" -> "zh"), or ''.
  function primaryLang(tag) {
    var l = typeof tag === 'string' ? tag.toLowerCase().split(/[-_]/)[0] : '';
    return /^[a-z]{2,3}$/.test(l) ? l : '';
  }

  // The device from the fragment "#e=0.4.0&ram=8&bench=42&lang=de": e =
  // engine version (digits and dots), ram = GB (1..64), bench = speed score
  // (1..9999), lang = language of the app. A missing or bad part is '' or 0.
  function parseHash(hash) {
    var p = new URLSearchParams(typeof hash === 'string' ? hash.replace(/^#/, '') : '');
    var e = p.get('e') || '';
    return { e: VERSION.test(e) ? e : '', ram: whole(p.get('ram'), 64), bench: whole(p.get('bench'), 9999), lang: primaryLang(p.get('lang')) };
  }

  // The language of the user: the language of the app link, else the first
  // browser language that has a code; '' when none has.
  function userLang(appLang, browserLangs) {
    return [appLang].concat(browserLangs || []).map(primaryLang).filter(Boolean)[0] || '';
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

  // The speed of a model in x speech (audio time / run time), from the app's
  // speed score alone (the CPU bench number; no test results leave the
  // device), and the published speed of the model card when there is one
  // (below). The estimated speed on a device with score bench is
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
  var SPEED_C = 1.2e8;
  var AR_COST = 4;
  var NON_AR = ['parakeet', 'sensevoice', 'gigaam', 'medasr', 'granite_speech5_ctc', 'granite_speech_nar'];

  // Published speed. The official model cards give the measured speed in
  // cardData.transcribe_cpp.rtf_<device>: { cpu: x, metal or vulkan: x }, x =
  // audio time / run time of the Q8_0 file (the mean of the two samples of
  // the transcribe.cpp model page). Only cpu is used: the app runs on the CPU.
  // The page tables show Q4_K_M within 10% of Q8_0 on the CPU, so the speed
  // is taken for every quant of the model.
  // A reference device maps to the calibration device (score CAL_BENCH, the
  // data above) by the factor of REF_DEVICES, tried in order:
  //   ryzen_4750u  0.6   geometric mean of 27.2/50.03, 14.4/19.73 and
  //                      7.2/13.66 (the three measured models; 0.54 to 0.73);
  //                      whisper turbo gives 0.6 * 1.43 = 0.86x, under the
  //                      stop line as measured
  //   m4_max       0.22  the same fit (0.18 to 0.29)
  //   m4           0.25  0.6 * the median ratio ryzen/m4 of the cards with
  //   m1           0.47  both (0.42 of 7 cards; 0.79 of 5 cards)
  // An other device, or a card without cpu, gives no published speed, and
  // the estimate above applies.
  var CAL_BENCH = 27;
  var REF_DEVICES = [['rtf_ryzen_4750u', 0.6], ['rtf_m4_max', 0.22], ['rtf_m4', 0.25], ['rtf_m1', 0.47]];

  // The published speed of a model card (the API cardData) as x on the
  // calibration device; 0 when the card has none.
  function publishedSpeed(card) {
    var t = card && card.transcribe_cpp;
    if (!t || typeof t !== 'object') return 0;
    for (var i = 0; i < REF_DEVICES.length; i++) {
      var d = t[REF_DEVICES[i][0]];
      if (d && num(d.cpu)) return d.cpu * REF_DEVICES[i][1];
    }
    return 0;
  }

  // Live dictation speed of a streaming model as a part of its offline
  // speed (the published speed and the estimate are both offline figures).
  // Measured on the calibration device: a buffered model (re-encodes its
  // left context at every chunk) 1.35x live vs 7.8x offline; a cache-aware
  // model 3.8x vs 6.4x.
  var STREAM_BUFFERED = 0.17;
  var STREAM_CACHE_AWARE = 0.6;

  // The factor of a model's offline speed for live dictation: 1 for a batch
  // model; STREAM_BUFFERED for a streaming model whose name (repository id
  // and base model) says "unified"; else STREAM_CACHE_AWARE.
  function streamFactor(streaming, name) {
    if (!streaming) return 1;
    return /unified/i.test(name || '') ? STREAM_BUFFERED : STREAM_CACHE_AWARE;
  }

  // The speed of a model in x speech: the published speed (publishedSpeed),
  // else the estimate above, times factor (streamFactor, default 1), times
  // bench / CAL_BENCH for a known device score bench (else on the
  // calibration device); 0 without a published speed, a parameter count
  // and a size.
  function xSpeech(params, size, arch, speed, factor, bench) {
    var cost = num(size) ? size * 8 / BPW.Q8_0 : num(params) ? params : 0;
    var x = num(speed) ? speed : cost ? SPEED_C * CAL_BENCH / (cost * (NON_AR.indexOf(arch) >= 0 ? 1 : AR_COST)) : 0;
    return x * (num(factor) ? factor : 1) * (num(bench) ? bench / CAL_BENCH : 1);
  }

  // Speed classes by x speech, as the app rates a measured speed
  // (ModelTest.speedLevel): Very fast from 3 times the Medium limit, Fast
  // from 1.5 times, Medium from the limit, Slow from the Slow limit, each
  // limit included. Streaming: Medium 2x, Slow 1.3x; batch: 10x and 4x.
  var STREAMING_MEDIUM = 2;
  var STREAMING_SLOW = 1.3;
  var BATCH_MEDIUM = 10;
  var BATCH_SLOW = 4;
  var SPEED_LABELS = ['Very fast', 'Fast', 'Medium', 'Slow', 'Very slow'];

  // Index of the class in SPEED_LABELS of a model with speed x (xSpeech);
  // -1 without a speed.
  function speedLevel(x, streaming) {
    if (!num(x)) return -1;
    var medium = streaming ? STREAMING_MEDIUM : BATCH_MEDIUM;
    var slow = streaming ? STREAMING_SLOW : BATCH_SLOW;
    return x >= 3 * medium ? 0 : 2 * x >= 3 * medium ? 1 : x >= medium ? 2 : x >= slow ? 3 : 4;
  }

  // The label of a class index, or '' for none.
  function speedLabel(level) {
    return SPEED_LABELS[level] || '';
  }

  // The Model speed filter preset for a device with speed score bench: the
  // slowest class a model needs to be usable there. The classes already
  // rate the speed on the device (xSpeech), so that is Medium (2), the limit
  // at which the app rates a speed as keeping up; -1 without a score.
  function speedPreset(bench) {
    return num(bench) ? 2 : -1;
  }

  // Accuracy classes by the word error rate (WER, percent) a model card
  // publishes: under 5 is Very high, under 8 High, under 12 Medium, under 20
  // Fair, else Low. Same 5 steps as the RAM and speed classes.
  var WER_LIMITS = [5, 8, 12, 20];
  var ACCURACY_LABELS = ['Very high', 'High', 'Medium', 'Fair', 'Low'];
  // Estimate without a published WER: WER = c * params^-WER_EXP, with c the
  // median of the measured models of the same arch (else of all of them).
  // 0.3 fits the published FLEURS English WER of the Whisper sizes (tiny to
  // large). Q4 and smaller quants add 7%, as in the per-quant WER of the
  // model cards; Q5 and up add nothing.
  var WER_EXP = 0.3;
  var LOW_QUANT = 1.07;

  function wers(v) {
    if (num(v)) return [v];
    if (!v || typeof v !== 'object') return [];
    return Object.keys(v).map(function (k) { return v[k]; }).filter(num);
  }

  function lowest(l) { return l.length ? Math.min.apply(null, l) : 0; }
  function mean(l) { return l.length ? l.reduce(function (a, b) { return a + b; }, 0) / l.length : 0; }

  // Only FLEURS counts as a published WER, per language: the other sets (such
  // as LibriSpeech test-clean) give WER that do not compare with it. FLEURS_KEY
  // matches a key wer_<set>_<lang> (or cer_) of cardData.transcribe_cpp whose
  // set is fleurs; fleurs() tells a model-index dataset of FLEURS (name, type
  // or config), such as google/fleurs.
  var FLEURS_KEY = /^(wer|cer)_fleurs(?:_.*)?_([a-z]{2,3})$/;
  function fleurs(d) {
    return /fleurs/i.test([d.name, d.type, d.config].join(' '));
  }

  // The published WER of a model card (the API cardData and model-index) for
  // a file with quant (Fit.quantOf, or ''): the lowest English WER, else the
  // mean of the WER of the other languages; 0 when the card has none.
  // cardData.transcribe_cpp holds { wer_<set>_<lang>: { <quant>: WER } },
  // measured per quant: the value of quant when listed, else the lowest.
  // model-index holds results with a dataset and wer metrics.
  function werOf(card, index, quant) {
    var en = [];
    var other = [];
    var cer = [];
    var t = card && card.transcribe_cpp;
    if (t && typeof t === 'object') {
      var q = String(quant || '').toLowerCase();
      Object.keys(t).forEach(function (k) {
        var m = FLEURS_KEY.exec(k);
        if (!m) return;
        var v = t[k] && num(t[k][q]) ? t[k][q] : lowest(wers(t[k]));
        if (!v) return;
        if (m[1] === 'cer') cer.push(v);
        else (m[2] === 'en' ? en : other).push(v);
      });
    }
    (Array.isArray(index) ? index : []).forEach(function (entry) {
      ((entry && entry.results) || []).forEach(function (r) {
        var d = (r && r.dataset) || {};
        if (!fleurs(d)) return;
        var isEn = (d.args && d.args.language === 'en') || /^en([_-]|$)/i.test(d.config || '') || /english/i.test(d.name || '');
        ((r && r.metrics) || []).forEach(function (mt) {
          if (mt && /^wer$/i.test(mt.type || '') && num(mt.value)) (isEn ? en : other).push(mt.value);
        });
      });
    });
    return lowest(en) || mean(other) || mean(cer);
  }

  // The published WER of each language of a model card (cardData.transcribe_cpp,
  // read as in werOf, and the model-index results whose language is known)
  // for a file with quant: { <lang>: WER }, the lowest of the sets of a
  // language; {} when the card has none.
  function werByLang(card, quant, index) {
    var out = {};
    var add = function (l, v) { if (l && v && !(out[l] <= v)) out[l] = v; };
    var t = card && card.transcribe_cpp;
    if (t && typeof t === 'object') {
      var q = String(quant || '').toLowerCase();
      Object.keys(t).forEach(function (k) {
        var m = FLEURS_KEY.exec(k);
        if (m) add(m[2], t[k] && num(t[k][q]) ? t[k][q] : lowest(wers(t[k])));
      });
    }
    (Array.isArray(index) ? index : []).forEach(function (entry) {
      ((entry && entry.results) || []).forEach(function (r) {
        var d = (r && r.dataset) || {};
        if (!fleurs(d)) return;
        var a = d.args && typeof d.args.language === 'string' ? d.args.language.toLowerCase() : '';
        var c = /^([a-z]{2,3})([_-]|$)/i.exec(d.config || '');
        var l = /^[a-z]{2,3}$/.test(a) ? a : c ? c[1].toLowerCase() : /english/i.test(d.name || '') ? 'en' : '';
        ((r && r.metrics) || []).forEach(function (mt) {
          if (mt && /^wer$/i.test(mt.type || '') && num(mt.value)) add(l, mt.value);
        });
      });
    });
    return out;
  }

  // The published WER of each quant and language of a model card
  // (cardData.transcribe_cpp, the sets read as in werByLang): { <quant>:
  // { <lang>: WER } }, the quant in lower case; only the quants it lists.
  function werByQuant(card) {
    var out = {};
    var t = card && card.transcribe_cpp;
    if (!t || typeof t !== 'object') return out;
    Object.keys(t).forEach(function (k) {
      var m = FLEURS_KEY.exec(k);
      if (!m || !t[k] || typeof t[k] !== 'object') return;
      Object.keys(t[k]).forEach(function (q) {
        var v = t[k][q];
        if (!num(v)) return;
        var b = out[q.toLowerCase()] = out[q.toLowerCase()] || {};
        if (!(b[m[2]] <= v)) b[m[2]] = v;
      });
    });
    return out;
  }

  // The estimated WER of a model with params parameters and a file with quant
  // (Fit.quantOf), from refs ({ params, wer } of measured models of the same
  // arch, else of all); 0 without params or refs.
  function estimateWer(params, quant, refs) {
    var c = (refs || []).filter(function (r) { return num(r.params) && num(r.wer); }).map(function (r) {
      return r.wer * Math.pow(r.params, WER_EXP);
    }).sort(function (a, b) { return a - b; });
    if (!num(params) || !c.length) return 0;
    var mid = c.length % 2 ? c[(c.length - 1) / 2] : (c[c.length / 2 - 1] + c[c.length / 2]) / 2;
    var low = /^(Q[234]|IQ[1234])/.test(String(quant || '').toUpperCase());
    return mid * Math.pow(params, -WER_EXP) * (low ? LOW_QUANT : 1);
  }

  // Relative accuracy classes of a language. The pool is the models of the
  // language with an accuracy (100 - WER) of at least ACC_FLOOR: those with
  // a published WER, and the estimates too when fewer than ACC_PUBLISHED are
  // published. Its quintiles give the lower edges c1 > c2 > c3 > c4 of the
  // first four classes; from the top down, c1 is at most 100 - ACC_STEP and
  // each next edge at most the one above - ACC_STEP, so every class is at
  // least ACC_STEP wide. Under ACC_FLOOR is always Low. A pool of fewer than
  // ACC_POOL models gives no edges: the fixed WER_LIMITS apply.
  var ACC_FLOOR = 90;
  var ACC_STEP = 1;
  var ACC_PUBLISHED = 10;
  var ACC_POOL = 5;

  // The edges [c1, c2, c3, c4] (accuracy, percent) of list ({ wer, est, pub },
  // the models of a language; an estimate with pub counts as published), or
  // null for the fixed limits.
  function accuracyEdges(list) {
    var ok = (Array.isArray(list) ? list : []).filter(function (c) { return c && num(c.wer) && 100 - c.wer >= ACC_FLOOR; });
    var pub = ok.filter(function (c) { return c.pub || !c.est; });
    var a = (pub.length < ACC_PUBLISHED ? ok : pub).map(function (c) { return 100 - c.wer; }).sort(function (x, y) { return x - y; });
    if (a.length < ACC_POOL) return null;
    var top = 100;
    return [0.8, 0.6, 0.4, 0.2].map(function (q) {
      var p = q * (a.length - 1);
      var i = Math.floor(p);
      var v = i + 1 < a.length ? a[i] + (a[i + 1] - a[i]) * (p - i) : a[i];
      top = Math.min(v, top - ACC_STEP);
      return top;
    });
  }

  // The WER of a file with quant (quantOf) from the published WER of the
  // quants of the same model (byQuant: { <quant, lower case>: WER }): the
  // one of quant when listed, else an estimate anchored to the nearest
  // listed quant (bits per weight): its WER times the quant penalty ratio
  // of estimateWer (LOW_QUANT for Q4 and smaller), so a smaller quant never
  // gets a lower WER, nor a larger one a higher. A file of unknown quant
  // takes the lowest listed WER as an estimate. { wer, est }; null when
  // byQuant lists none.
  function anchorWer(byQuant, quant) {
    var b = byQuant || {};
    var keys = Object.keys(b).filter(function (k) { return num(b[k]); });
    var q = String(quant || '').toUpperCase();
    if (!keys.length) return null;
    if (num(b[q.toLowerCase()])) return { wer: b[q.toLowerCase()], est: false };
    var pen = function (x) { return /^(Q[234]|IQ[1234])/.test(x) ? LOW_QUANT : 1; };
    var dist = function (k) {
      var x = BPW[k.toUpperCase()];
      return BPW[q] && x ? Math.abs(Math.log(x / BPW[q])) : Infinity;
    };
    var near = keys.slice().sort(function (x, y) { return dist(x) - dist(y) || b[x] - b[y]; })[0];
    if (!BPW[q]) return { wer: b[near], est: true };
    return { wer: b[near] * pen(q) / pen(near.toUpperCase()), est: true };
  }

  // Index of the class in ACCURACY_LABELS; -1 without a WER. edges
  // (accuracyEdges) gives the relative classes, else the fixed WER_LIMITS apply.
  function accuracyLevel(wer, edges) {
    if (!num(wer)) return -1;
    if (Array.isArray(edges)) {
      var acc = 100 - wer;
      if (acc < ACC_FLOOR) return edges.length;
      for (var j = 0; j < edges.length; j++) if (acc >= edges[j]) return j;
      return edges.length;
    }
    for (var i = 0; i < WER_LIMITS.length; i++) if (wer < WER_LIMITS[i]) return i;
    return WER_LIMITS.length;
  }

  // "High (94%)" for a published WER (100 - WER, rounded), "High (est.)" for
  // an estimate; '' for none.
  function accuracyText(level, est, wer) {
    var label = ACCURACY_LABELS[level];
    if (!label) return '';
    return label + (est ? ' (est.)' : num(wer) ? ' (' + Math.max(0, Math.round(100 - wer)) + '%)' : '');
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

  // Higher first; unknown values (0 or less) sort after known ones.
  function desc(x, y) {
    var kx = x > 0, ky = y > 0;
    return kx && ky ? y - x : kx ? -1 : ky ? 1 : 0;
  }

  // 1 for a pure estimate of the WER (not anchored to a published one), else 0.
  function pure(c) {
    return c.accEst && !c.accPub ? 1 : 0;
  }

  // A speed class of -1 (unknown) sorts last.
  function speedAsc(a, b) {
    return asc(a.speedLevel + 1, b.speedLevel + 1);
  }

  // The comparator of a sort order: 'fastest' (speed class, then the higher
  // x speech), 'ram' (estimated memory), else best first (more
  // parameters, then lower WER, then a WER that is not a pure estimate,
  // then faster class, then smaller download). Ties go to the
  // more downloaded model.
  function comparator(order) {
    return function (a, b) {
      var d = 0;
      if (order === 'fastest') d = speedAsc(a, b) || desc(a.xSpeech, b.xSpeech);
      else if (order === 'ram') d = asc(a.memBytes, b.memBytes);
      else d = (a.params > 0 && b.params > 0 ? b.params - a.params : asc(a.params, b.params)) || asc(a.accWer, b.accWer) || pure(a) - pure(b) || speedAsc(a, b) || asc(a.dlSize, b.dlSize);
      return d || b.downloads - a.downloads;
    };
  }

  // The bar of a live recommended model: with a device speed score (bench),
  // a speed class of speedPreset(bench) or better, else Medium or better; with a
  // device RAM (GB), a known size class that is not 'too', else an estimated
  // memory of at most 1 GB.
  function meetsBar(c, ram, bench) {
    var top = num(bench) ? speedPreset(bench) : 2;
    var speedOk = c.speedLevel >= 0 && c.speedLevel <= top;
    var ramOk = num(ram) ? !!c.ramCls && c.ramCls !== 'too' : num(c.memBytes) && c.memBytes <= GIB;
    return speedOk && ramOk;
  }

  // The score of a live recommended model, 0 to 1: SCORE_W_ACC * the
  // accuracy (100 - wer) from SCORE_ACC_MIN (0) to 100 (1), plus
  // SCORE_W_SPEED * the speed (xSpeech) on a log scale from the Slow limit
  // (0) to the Very fast limit (1) of its type, plus SCORE_W_RAM * the
  // memory from SCORE_RAM_MB MB (0) to none (1). Each part is clamped to 0..1;
  // an unknown value gives 0.
  var SCORE_W_ACC = 0.6;
  var SCORE_W_SPEED = 0.3;
  var SCORE_W_RAM = 0.1;
  var SCORE_ACC_MIN = 90;
  var SCORE_RAM_MB = 1500;

  function clamp01(v) { return Math.min(1, Math.max(0, v)); }

  function liveScore(c) {
    var acc = num(c.wer) ? clamp01((100 - c.wer - SCORE_ACC_MIN) / (100 - SCORE_ACC_MIN)) : 0;
    var slow = c.streaming ? STREAMING_SLOW : BATCH_SLOW;
    var top = 3 * (c.streaming ? STREAMING_MEDIUM : BATCH_MEDIUM);
    var speed = num(c.xSpeech) ? clamp01(Math.log(c.xSpeech / slow) / Math.log(top / slow)) : 0;
    var ram = num(c.memBytes) ? clamp01(1 - c.memBytes / MIB / SCORE_RAM_MB) : 0;
    return SCORE_W_ACC * acc + SCORE_W_SPEED * speed + SCORE_W_RAM * ram;
  }

  // The recommended models chosen live from cands, the models that cover the
  // language: { streaming, speedLevel, xSpeech, ramCls, memBytes, accLevel,
  // wer (the WER of the language), est (wer is an estimate), published (a
  // published WER, or one anchored to a published quant, and a published
  // speed) }, up to three. Best first: the higher score
  // (liveScore), then the less memory, then the lower WER, then the faster
  // model. The order: the models with a published accuracy and speed
  // (published) that meet the bar (meetsBar), then the others that meet it,
  // then the published ones that miss it, then the rest. The first slot
  // goes to the best streaming model of the first non-empty group that meets
  // the bar, only when its accuracy is at least SCORE_ACC_MIN; else to the
  // best model. A model of unknown memory is never picked: the RAM bar cannot
  // check it. A model of the lowest accuracy class (Low) is never picked, so
  // fewer than three may come back.
  function pickLive(cands, ram, bench) {
    var l = (Array.isArray(cands) ? cands : []).filter(function (c) { return num(c.memBytes) && c.accLevel !== ACCURACY_LABELS.length - 1; }).sort(function (a, b) {
      return liveScore(b) - liveScore(a) || asc(a.memBytes, b.memBytes) || asc(a.wer, b.wer) || desc(a.xSpeech, b.xSpeech);
    });
    var bar = function (c) { return meetsBar(c, ram, bench); };
    var pub = function (c) { return !!c.published; };
    var groups = [
      l.filter(function (c) { return pub(c) && bar(c); }),
      l.filter(function (c) { return !pub(c) && bar(c); }),
      l.filter(function (c) { return pub(c) && !bar(c); }),
      l.filter(function (c) { return !pub(c) && !bar(c); })
    ];
    var main = groups[0].length ? groups[0] : groups[1];
    var first = main.filter(function (c) { return c.streaming; })[0];
    var out = first && num(first.wer) && 100 - first.wer >= SCORE_ACC_MIN ? [first] : [];
    groups.forEach(function (g) {
      g.forEach(function (c) { if (out.length < 3 && out.indexOf(c) < 0) out.push(c); });
    });
    return out;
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

  // The value of the RAM line of a card. With the class (known device RAM):
  // "Small (0.9 GB)"; else the amount of memory in bytes: "~922 MB"; '' when
  // both are unknown.
  function ramText(cls, memory) {
    var label = SIZE_LABELS[CLASSES.indexOf(cls)];
    if (label) return label + (num(memory) ? ' (~' + sizeText(memory) + ')' : '');
    return num(memory) ? '~' + sizeText(memory) : '';
  }

  // The value of the Speed line of a card: the class, with the published
  // speed (publishedSpeed) when there is one: "Very fast (36.2x speech)".
  // A known device score (bench > 0) scales the number from CAL_BENCH.
  function speedText(level, speed, bench) {
    var label = speedLabel(level);
    if (!label || !num(speed)) return label;
    var x = bench > 0 ? speed * bench / CAL_BENCH : speed;
    return label + ' (' + x.toFixed(1) + 'x speech)';
  }

  // The color class of a Speed or Accuracy level on the 5-step ramp of the
  // RAM classes: 0 (best) = vsmall ... 4 = too; '' for none.
  function levelClass(level) {
    return CLASSES[level] || '';
  }

  return {
    parseHash: parseHash,
    userLang: userLang,
    meetsBar: meetsBar,
    liveScore: liveScore,
    pickLive: pickLive,
    engineName: engineName,
    quantOf: quantOf,
    estimateSize: estimateSize,
    memoryOf: memoryOf,
    sizeClass: sizeClass,
    ramPreset: ramPreset,
    ramFilter: ramFilter,
    publishedSpeed: publishedSpeed,
    streamFactor: streamFactor,
    xSpeech: xSpeech,
    speedLevel: speedLevel,
    speedLabel: speedLabel,
    speedText: speedText,
    levelClass: levelClass,
    speedPreset: speedPreset,
    levelFilter: levelFilter,
    comparator: comparator,
    sizeText: sizeText,
    showingText: showingText,
    bannerText: bannerText,
    ramText: ramText,
    werOf: werOf,
    werByLang: werByLang,
    werByQuant: werByQuant,
    estimateWer: estimateWer,
    anchorWer: anchorWer,
    accuracyEdges: accuracyEdges,
    accuracyLevel: accuracyLevel,
    accuracyText: accuracyText
  };
})();

if (typeof module === 'object' && module.exports) module.exports = Fit;
