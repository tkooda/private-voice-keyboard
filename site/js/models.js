// Model list for the models page. All requests go from the browser to the
// Hugging Face API; results are cached in localStorage for 6 hours.
'use strict';

(function () {
  var HF = 'https://huggingface.co';
  var LIST_URL = HF + '/api/models?filter=transcribe.cpp&pipeline_tag=automatic-speech-recognition&limit=100' +
    ['gguf', 'tags', 'siblings', 'downloads', 'author', 'gated', 'private', 'disabled', 'cardData', 'model-index'].map(function (e) { return '&expand%5B%5D=' + e; }).join('');
  var TTL = 6 * 60 * 60 * 1000;
  var PAGE = 20;
  var OFFICIAL = 'handy-computer';
  // Archs that do not turn speech into text (VAD, diarization, language ID, turn detection).
  var NON_ASR = /vad|diariz|lang.?id|sortformer|ecapa|silero|smart.?turn/i;
  var STREAMING_ARCHS = ['moonshine_streaming', 'voxtral_realtime'];
  // The engine of the current app (the newest file in site/compat/), for a visit without an app link.
  var DEFAULT_ENGINE = 'transcribe-cpp-0.4.0';

  var langNames = null;
  try { langNames = new Intl.DisplayNames(['en'], { type: 'language', fallback: 'none' }); } catch (e) { /* old browser */ }

  function langName(code) {
    if (!langNames) return /^[a-z]{2}$/.test(code) ? code : '';
    try { return langNames.of(code) || ''; } catch (e) { return ''; }
  }

  // The value of the Languages line of a model from its language codes:
  // "English only" for one language, else the count ("40"); '' for none.
  function langValue(codes) {
    var names = codes.map(langName).filter(Boolean);
    if (names.length === 1) return names[0] + ' only';
    return names.length > 1 ? String(names.length) : '';
  }

  // The language names of a model for Details when it has two or more, else ''.
  function langText(codes) {
    var names = codes.map(langName).filter(Boolean);
    return names.length > 1 ? names.join(', ') : '';
  }

  // Whether a .gguf file is a whole model the app can load: not one part of
  // a split model, such as the decoder of a CoreML repository
  // ("x-Q8_0-decoder.gguf") or a llama.cpp projector ("mmproj-x.gguf").
  function whole(path) {
    var n = path.split('/').pop();
    return /\.gguf$/i.test(n) && !/(^|[-_.])(encoder|decoder)\.gguf$/i.test(n) && !/^mmproj[-_.]/i.test(n);
  }

  function cacheGet(key) {
    try {
      var v = JSON.parse(localStorage.getItem(key));
      if (v && Date.now() - v.t < TTL) return v.d;
    } catch (e) { /* storage blocked or bad data */ }
    return null;
  }

  function cacheSet(key, d) {
    try { localStorage.setItem(key, JSON.stringify({ t: Date.now(), d: d })); } catch (e) { /* full or blocked */ }
  }

  function fetchJson(url) {
    return fetch(url, { credentials: 'omit' }).then(function (res) {
      if (res.status === 429) throw new Error('Hugging Face is limiting requests from your network right now. Wait a few minutes, then reload this page.');
      if (!res.ok) throw new Error('Hugging Face returned an error (HTTP ' + res.status + '). Try again later.');
      return res.json().then(function (data) { return { data: data, link: res.headers.get('Link') || '' }; });
    }, function () {
      throw new Error('Could not reach huggingface.co. Check your connection, or try again later.');
    });
  }

  function nextLink(link) {
    var m = /<([^>]+)>;\s*rel="next"/.exec(link);
    return m && m[1].indexOf(HF + '/') === 0 ? m[1] : null;
  }

  function fetchAll(url, acc) {
    return fetchJson(url).then(function (r) {
      acc = acc.concat(r.data.map(function (m) {
        // A gated, private or disabled repository gives no download.
        if (!m || m.gated || m.private || m.disabled) return null;
        try { return slim(m); } catch (e) { return null; } // dropped by valid()
      }));
      var next = nextLink(r.link);
      return next ? fetchAll(next, acc) : acc;
    });
  }

  // Keep only what the page needs, so the cache stays small.
  function slim(m) {
    var tags = m.tags || [];
    var license = '';
    var langs = [];
    var qbase = null;
    tags.forEach(function (t) {
      if (t.indexOf('license:') === 0) license = t.slice(8);
      // A repository of several models (two or more such tags) gives none.
      else if (t.indexOf('base_model:quantized:') === 0) qbase = qbase === null ? t.slice(21).toLowerCase() : '';
      else if (/^[a-z]{2,3}$/.test(t)) langs.push(t);
    });
    var arch = (m.gguf && m.gguf.architecture) || '';
    var ggufs = (m.siblings || []).map(function (s) { return s && s.rfilename; }).filter(function (n) {
      return typeof n === 'string' && whole(n);
    });
    var card = m.cardData || {};
    var base = [].concat(card.base_model || []).filter(function (b) { return typeof b === 'string'; })[0] || '';
    return {
      id: m.id,
      author: m.author || m.id.split('/')[0],
      arch: arch,
      params: (m.gguf && m.gguf.total) || 0,
      license: license,
      langs: langs,
      streaming: tags.indexOf('streaming') >= 0 || STREAMING_ARCHS.indexOf(arch) >= 0,
      ggufs: ggufs,
      // The tags, to match the unsupportedTags of the compat file.
      tags: tags.filter(function (t) { return typeof t === 'string'; }),
      // The published WER of the file behind Download, 0 when unknown.
      wer: Fit.werOf(card, m['model-index'], Fit.quantOf(pickFile(ggufs) || '')),
      // The published WER of each language of that file (Fit.werByLang).
      werByLang: Fit.werByLang(card, Fit.quantOf(pickFile(ggufs) || ''), m['model-index']),
      // The published WER of each quant and language (Fit.werByQuant).
      werQ: Fit.werByQuant(card),
      // The published speed (Fit.publishedSpeed), 0 when unknown.
      speed: Fit.publishedSpeed(card),
      base: base,
      // The model this repository quantizes, from its tags; '' when none.
      qbase: qbase || '',
      downloads: m.downloads || 0
    };
  }

  // Whether a list entry has the shape slim() gives it; any other entry, such
  // as a bad cached one, is dropped.
  function valid(m) {
    var str = function (s) { return typeof s === 'string'; };
    return !!m && [m.id, m.author, m.arch, m.license, m.base, m.qbase].every(str) &&
      Number.isFinite(m.params) && Number.isFinite(m.downloads) && Number.isFinite(m.wer) && Number.isFinite(m.speed) &&
      Array.isArray(m.langs) && m.langs.every(str) && Array.isArray(m.ggufs) && m.ggufs.every(str) &&
      Array.isArray(m.tags) && m.tags.every(str) &&
      !!m.werByLang && typeof m.werByLang === 'object';
  }

  function paramsText(n) {
    if (!n) return '';
    if (n >= 5e8) return 'Parameters: ' + (n / 1e9).toFixed(1) + 'B';
    return 'Parameters: ' + Math.round(n / 1e6) + 'M';
  }

  function repoPath(id) {
    return id.split('/').map(encodeURIComponent).join('/');
  }

  function fileUrl(id, path) {
    return HF + '/' + repoPath(id) + '/resolve/main/' + repoPath(path) + '?download=true';
  }

  // One recommended file (a file name, or a file of the tree sorted by size):
  // Q4_K_M, else Q8_0, else the first.
  function pickFile(files) {
    var byName = function (re) {
      return files.filter(function (f) { return re.test(typeof f === 'string' ? f : f.path); })[0];
    };
    return byName(/q4_k_m/i) || byName(/q8_0/i) || files[0] || null;
  }

  // The quantization of a file for display: a known one, else an IQ one, else ''.
  function quantName(name) {
    var q = Fit.quantOf(name);
    var m = q ? null : /(?:^|[^A-Z0-9])(IQ\d[A-Z0-9_]*)(?![A-Z0-9])/.exec(String(name).toUpperCase());
    return q || (m ? m[1] : '');
  }

  // Sets the Accuracy line of x (a card) for a WER, estimated or not, with
  // the accuracy edges of the language (Fit.accuracyEdges; null = fixed).
  function setAccuracy(x, wer, est, edges) {
    var level = Fit.accuracyLevel(wer, edges);
    x.accText = Fit.accuracyText(level, est, wer);
    x.accCls = Fit.levelClass(level);
    return level;
  }

  // The measured models ({ params, wer }) of an arch in items, else all of them.
  function werRefs(items, arch) {
    var all = items.filter(function (m) { return m.wer > 0 && m.params > 0; });
    var same = all.filter(function (m) { return m.arch === arch; });
    return same.length ? same : all;
  }

  // The published WER of each quant of m (a list entry; file, its file) in
  // language l ('' = any: English, else the mean of the others): { <quant,
  // lower case>: WER }. A card without per-quant values gives its published
  // WER of l (any language: werOf) for the quant of file.
  function quantWers(m, l, file) {
    var byQ = {};
    Object.keys(m.werQ || {}).forEach(function (k) {
      var b = m.werQ[k];
      var vals = Object.keys(b).map(function (x) { return b[x]; });
      var v = l ? b[l] : b.en || (vals.length ? vals.reduce(function (s, x) { return s + x; }, 0) / vals.length : 0);
      if (v > 0) byQ[k] = v;
    });
    var pub = l ? m.werByLang[l] : m.wer;
    if (!Object.keys(byQ).length && pub > 0) byQ[Fit.quantOf(file || '').toLowerCase()] = pub;
    return byQ;
  }

  // A pure estimate (no published WER of its own or of its base model) is
  // most often a fine-tune: its WER times FINE_TUNE.
  var FINE_TUNE = 1.07;

  // Fit.anchorWer, for a file with quant q, of the published WER of each
  // quant of m in l (quantWers). A card without any takes those of the
  // other repositories of raw with the same arch that quantize the same base
  // model (qbase, else base), or are that base: the lowest of each quant.
  // null without any.
  function knownWer(m, l, raw, q) {
    var byQ = quantWers(m, l, m.file || pickFile(m.ggufs));
    var base = (m.qbase || m.base).toLowerCase();
    if (!Object.keys(byQ).length && base) {
      raw.forEach(function (x) {
        if (x.id === m.id || x.arch !== m.arch || ((x.qbase || x.base).toLowerCase() !== base && x.id.toLowerCase() !== base)) return;
        var b = quantWers(x, l, pickFile(x.ggufs));
        Object.keys(b).forEach(function (k) { if (!(byQ[k] <= b[k])) byQ[k] = b[k]; });
      });
    }
    return Fit.anchorWer(byQ, q);
  }

  // The WER of a version of m (path; the file of the card when undefined)
  // in language l ('' = any): knownWer. Without one, an estimate from the
  // models of raw that publish one for l (else from all measured models),
  // times FINE_TUNE, and never lower than the lowest knownWer (for the same
  // quant) of the models of raw with the same arch and as many parameters or
  // more.
  // { wer, est, pub (the WER is published, or anchored to a published quant
  // of the same model) }.
  function werIn(m, l, raw, path) {
    var q = Fit.quantOf(path === undefined ? m.file : path);
    var a = knownWer(m, l, raw, q);
    if (a) return { wer: a.wer, est: a.est, pub: true };
    var refs = !l ? [] : raw.filter(function (x) { return x.werByLang[l] > 0 && x.params > 0; }).map(function (x) {
      return { arch: x.arch, params: x.params, wer: x.werByLang[l] };
    });
    var wer = Fit.estimateWer(m.params, q, werRefs(refs.length ? refs : raw, m.arch)) * FINE_TUNE;
    var best = 0;
    if (wer > 0) {
      raw.forEach(function (x) {
        if (x.id === m.id || x.arch !== m.arch || !(x.params >= m.params)) return;
        var k = knownWer(x, l, raw, q);
        if (k && (!best || k.wer < best)) best = k.wer;
      });
    }
    return { wer: Math.max(wer, best), est: true };
  }

  // The line under the name of a version of m (path, size in bytes; 0 when
  // unknown): [{ text, cls, key, sep (a separator before it) }] of the accuracy in l (acc, edges as in
  // setAccuracy), the RAM on a device with ram GB, and the speed in x
  // speech: that of the card, scaled from its file by the estimated sizes
  // (the quant cost). Unknown values are left out.
  function versionLine(m, path, size, l, acc, edges, ram) {
    var parts = [];
    var w = acc(m, l, path);
    var al = Fit.accuracyLevel(w.wer, edges);
    if (al >= 0) parts.push({ text: Math.max(0, 100 - w.wer).toFixed(1) + '%' + (w.est ? ' (est.)' : ''), cls: Fit.levelClass(al) });
    var mem = Fit.memoryOf(size);
    if (mem > 0) parts.push({ text: '~' + Fit.sizeText(mem) + ' RAM', cls: Fit.sizeClass(mem, ram) });
    var own = Fit.estimateSize(m.params, path);
    var def = Fit.estimateSize(m.params, m.file);
    var x = path === m.file ? m.xSpeech : own > 0 && def > 0 ? m.xSpeech * def / own : 0;
    var sl = Fit.speedLevel(x, m.streaming);
    if (sl >= 0) parts.push({ text: x.toFixed(1) + 'x', cls: Fit.levelClass(sl) });
    parts.forEach(function (p, i) { p.key = String(i); p.sep = i > 0; });
    return parts;
  }

  // Shows the published WER of the base model of m in language l (b, from
  // loadBase) in the Accuracy line, when m has only an estimate that is not
  // anchored to a published quant of m; edges as in setAccuracy.
  function showBase(m, l, edges) {
    var b = m.baseWers;
    var wer = b && m.accEst && !m.accPub ? (l ? b.by[l] : b.all) : 0;
    if (wer > 0) setAccuracy(m, wer, false, edges);
  }

  // The published WER of the base model of m: fetched only when a card opens,
  // and shown in the Accuracy line only, so that the filters and the order keep the
  // value from the list. l is the language of the cards, edges its accuracy edges.
  function loadBase(m, l, edges) {
    if (!m.accEst || m.accPub || !m.base || m.baseLoaded) return;
    m.baseLoaded = true;
    var key = 'pvk-base-2-' + m.base;
    var cached = cacheGet(key);
    var p = cached && typeof cached === 'object' && cached.by ? Promise.resolve(cached) :
      fetchJson(HF + '/api/models/' + repoPath(m.base) + '?expand%5B%5D=cardData&expand%5B%5D=model-index').then(function (r) {
        var q = Fit.quantOf(m.file);
        var b = { all: Fit.werOf(r.data.cardData, r.data['model-index'], q), by: Fit.werByLang(r.data.cardData, q, r.data['model-index']) };
        cacheSet(key, b);
        return b;
      });
    p.then(function (b) { m.baseWers = b; showBase(m, l, edges); }, function () { /* the estimate stays */ });
  }

  // The version of a file: its quant, else its file name.
  function versionKey(name) {
    return quantName(name) || name.split('/').pop().toLowerCase();
  }

  var ACRONYMS = ['asr', 'ctc', 'tdt', 'rnnt'];

  // A short readable name from a repository id:
  // "acme/moonshine-streaming-small-gguf" gives "Moonshine streaming small".
  function modelName(id) {
    var words = id.split('/').pop().replace(/[-_.]?gguf$/i, '').split(/[-_\s]+/).filter(Boolean).map(function (w) {
      return /^\d+(\.\d+)?[kmb]$/i.test(w) || ACRONYMS.indexOf(w.toLowerCase()) >= 0 ? w.toUpperCase() : w;
    });
    var t = words.join(' ');
    return t.charAt(0).toUpperCase() + t.slice(1);
  }

  // A limit filter: limit is '' (any) or a number as text; a value passes
  // when it is known and under the limit.
  function under(v, limit) {
    return !limit || (!!v && v < Number(limit));
  }

  // "<label> - <QUANT>" for a file of a model. The label comes from
  // the size among the sizes of all files of the model (0 = unknown); a model
  // with one file has no label.
  function choiceText(name, size, sizes) {
    var label = '';
    if (sizes.length > 1 && size > 0) {
      var known = sizes.filter(function (s) { return s > 0; });
      if (size <= Math.min.apply(null, known)) label = 'Smallest, fastest';
      else if (size >= Math.max.apply(null, known)) label = 'Most accurate, slowest';
      else label = 'Balanced';
    }
    return [label, quantName(name)].filter(Boolean).join(' - ');
  }

  // The Version text of a file: choiceText, else its file name.
  function versionText(name, size, sizes) {
    return choiceText(name, size, sizes) || name.split('/').pop();
  }

  // One entry per model, whatever the owner: the official one, else the one
  // with more downloads, else the first. Copies from other owners give only
  // the versions (quants) that this entry lacks, as extras. Entries
  // are the same model when they share the repository name, or the arch, the
  // parameter count and the name of the main file (the list has no file
  // hashes), or the arch, the model they quantize (one only) and the name of
  // any of their files.
  function dedupe(items) {
    var groupOf = {};
    var groups = [];
    items.forEach(function (m) {
      var keys = ['n:' + m.id.split('/').pop().toLowerCase()];
      var file = pickFile(m.ggufs);
      if (m.arch && m.params > 0 && file) keys.push('f:' + m.arch + ':' + m.params + ':' + file.split('/').pop().toLowerCase());
      if (m.arch && m.qbase) m.ggufs.forEach(function (n) { keys.push('b:' + m.arch + ':' + m.qbase + ':' + n.split('/').pop().toLowerCase()); });
      var g = null;
      keys.forEach(function (k) {
        var h = groupOf[k];
        if (!h || h === g) return;
        if (!g) { g = h; return; }
        // Both keys name a group: merge the later group into the first.
        h.items.forEach(function (x) { g.items.push(x); });
        h.keys.forEach(function (x) { groupOf[x] = g; g.keys.push(x); });
        groups.splice(groups.indexOf(h), 1);
      });
      if (!g) { g = { items: [], keys: [] }; groups.push(g); }
      g.items.push(m);
      keys.forEach(function (k) { if (groupOf[k] !== g) { groupOf[k] = g; g.keys.push(k); } });
    });
    return groups.map(function (grp) {
      var g = grp.items;
      var best = g[0];
      g.forEach(function (m) {
        var a = m.author === OFFICIAL;
        var b = best.author === OFFICIAL;
        if (a !== b ? a : (!b && m.downloads > best.downloads)) best = m;
      });
      var have = {};
      best.ggufs.forEach(function (n) { have[versionKey(n)] = true; });
      var extras = [];
      g.filter(function (m) { return m !== best; }).sort(function (a, b) { return b.downloads - a.downloads; }).forEach(function (m) {
        m.ggufs.forEach(function (n) {
          var k = versionKey(n);
          if (have[k]) return;
          have[k] = true;
          extras.push({ id: m.id, owner: m.id.split('/')[0], path: n, params: m.params || best.params, url: fileUrl(m.id, n), line: [] });
        });
      });
      return Object.assign({}, best, { extras: extras });
    });
  }

  // The text of each extra version, labelled among sizes (the files of the
  // model) and the sizes of the extras.
  function extrasText(m, sizes) {
    var all = sizes.concat(m.extras.map(function (x) { return x.size; }));
    m.extras.forEach(function (x) {
      x.text = versionText(x.path, x.size, all) + ' - from ' + x.owner;
    });
  }

  function familyText(arch) {
    return arch ? 'Family: ' + arch.charAt(0).toUpperCase() + arch.slice(1) : '';
  }

  function decorate(m) {
    var names = m.langs.map(langName).filter(Boolean);
    var file = pickFile(m.ggufs);
    var extras = m.extras || [];
    var versions = m.ggufs.length > 1 || extras.length > 0;
    var name = modelName(m.id);
    return Object.assign({}, m, {
      name: name,
      pageUrl: HF + '/' + repoPath(m.id),
      extras: extras,
      file: file,
      fileUrl: fileUrl(m.id, file),
      official: m.author === OFFICIAL,
      typeText: m.streaming ? 'Streaming' : 'Batch',
      typeCls: m.streaming ? 'stream' : 'batch',
      familyText: familyText(m.arch),
      paramsText: paramsText(m.params),
      langNames: names,
      langValue: langValue(m.langs),
      langText: langText(m.langs),
      // The Languages value when it gives no list to open, else ''.
      langOne: langText(m.langs) ? '' : langValue(m.langs),
      langsOpen: false,
      search: (name + ' ' + m.id + ' ' + m.arch + ' ' + m.license + ' ' + m.langs.join(' ') + ' ' + names.join(' ')).toLowerCase(),
      versions: versions,
      unsupported: false,
      loading: false,
      error: '',
      files: [],
      line: [],
      rec: null
    });
  }

  function loadFiles(m, ram, done) {
    var key = 'pvk-tree-' + m.id;
    var cached = cacheGet(key);
    var p = Array.isArray(cached) ? Promise.resolve(cached) : fetchJson(HF + '/api/models/' + repoPath(m.id) + '/tree/main?recursive=true').then(function (r) {
      var files = r.data.filter(function (e) {
        return e.type === 'file' && /\.gguf$/i.test(e.path) && e.lfs;
      }).map(function (e) {
        return { path: e.path, size: e.size };
      });
      cacheSet(key, files);
      return files;
    });
    m.loading = true;
    m.error = '';
    p.then(function (files) {
      files = files.filter(function (f) {
        return !!f && typeof f.path === 'string' && Number.isFinite(f.size) && whole(f.path);
      });
      files.sort(function (a, b) { return a.size - b.size; });
      m.files = files.map(function (f) {
        return Object.assign({}, f, { text: '', sizeText: Fit.sizeText(f.size), url: fileUrl(m.id, f.path), line: [] });
      });
      // The featured file is the file behind Download, so that its size is
      // that of the download; the tree sorted by size picks one
      // only when it lacks that file.
      var file = m.files.filter(function (f) { return f.path === m.file; })[0];
      m.rec = file || pickFile(m.files);
      var sizes = m.files.map(function (f) { return f.size; });
      var all = sizes.concat(m.extras.map(function (x) { return x.size; }));
      m.files.forEach(function (f) { f.text = choiceText(f.path, f.size, all); });
      extrasText(m, sizes);
      if (m.rec) m.versionText = versionText(m.rec.path, m.rec.size, all);
      // A main file gone from the repository: Download gives the featured
      // file of the tree, or nothing.
      if (!file) m.fileUrl = m.rec ? m.rec.url : '';
      m.files = m.files.filter(function (f) { return f !== m.rec; });
      if (!m.rec) m.error = 'No .gguf file found in this repository.';
      // The exact size of the file behind Download replaces the estimate in
      // the RAM line only. The filters and the order keep the estimate, so
      // that the card does not move or leave the list while it is open.
      if (m.rec) m.sizeText = m.rec.sizeText;
      if (file) {
        m.ramCls = Fit.sizeClass(Fit.memoryOf(file.size), ram);
        m.ramText = Fit.ramText(m.ramCls, Fit.memoryOf(file.size));
      }
      if (done) done(m);
    }, function (e) {
      m.error = e.message;
    }).then(function () {
      m.loading = false;
    });
  }

  // The recommended cards in the language lang ('' = English) for a device
  // with ram GB and speed score bench (0 = unknown), chosen live from items
  // (the list cards) by Fit.pickLive: the models that list the language and
  // are not unsupported, minus those with a published WER of 100 or more for
  // it. The accuracy is that of the WER of the language (werIn of acc), in
  // the accuracy classes of the language (edges). A card shows the note of its repository in pool
  // (recommended.json) when that entry is for the language ("for", else
  // languages), else none.
  function liveRecs(items, pool, lang, ram, bench, acc, edges) {
    var l = lang || 'en';
    var cands = items.filter(function (m) {
      var v = m.werByLang[l];
      return !m.unsupported && m.langs.indexOf(l) >= 0 && !(Number.isFinite(v) && v >= 100);
    }).map(function (m) {
      var w = acc(m, l);
      return {
        m: m, streaming: m.streaming, speedLevel: m.speedLevel, xSpeech: m.xSpeech, ramCls: m.ramCls,
        memBytes: m.memBytes, wer: w.wer, est: w.est, accLevel: Fit.accuracyLevel(w.wer, edges(l)),
        published: !!w.pub && m.speed > 0
      };
    });
    return Fit.pickLive(cands, ram, bench).map(function (c) {
      var r = (pool || []).filter(function (x) {
        return x && x.repo === c.m.id && [].concat(x.for || x.languages || []).indexOf(l) >= 0;
      })[0];
      return Object.assign({}, c.m, { repo: c.m.id, note: (r && r.note) || '', url: c.m.fileUrl, languages: c.m.langs, langsOpen: false });
    });
  }

  document.addEventListener('alpine:init', function () {
    window.Alpine.data('models', function () {
      return {
        all: [],
        recommended: [],
        languages: [],
        compat: null,
        engineNote: '',
        loading: true,
        error: '',
        q: '',
        lang: '',
        params: '',
        dl: '',
        source: '',
        speed: '',
        memory: '',
        accuracy: '',
        streamOnly: false,
        order: '',
        ram: 0,
        banner: '',
        limit: PAGE,

        init: function () {
          var self = this;
          // The app link (#e=0.4.0&ram=8&bench=42); ram and bench never leave this page.
          var dev = Fit.parseHash(location.hash);
          var engine = Fit.engineName(dev.e) || new URLSearchParams(location.search).get('engine') || (dev.e ? '' : DEFAULT_ENGINE);
          // A visit from the app presets the filters for the device.
          self.ram = dev.ram;
          self.memory = Fit.ramPreset(dev.ram); // the largest limit under the Too big boundary
          // The language of the app link, else of the browser.
          var user = Fit.userLang(dev.lang, typeof navigator === 'object' ? [].concat(navigator.languages || [], navigator.language || []) : []);
          // The user's language unless the link names one (?lang=de; ?lang= for any).
          var lang = new URLSearchParams(location.search).get('lang');
          self.lang = lang === null ? user : lang;
          self.banner = Fit.bannerText(dev.ram, dev.bench);
          if (dev.bench > 0) self.speed = String(Fit.speedPreset(dev.bench));
          // recommended.json gives only the notes of the recommended cards.
          var recs = fetch('/recommended.json').then(function (r) { return r.json(); }).catch(function () { return []; });

          var compat = Promise.resolve(null);
          if (/^[a-z0-9][a-z0-9.-]{0,63}$/.test(engine)) {
            compat = fetch('/compat/' + engine + '.json').then(function (r) {
              if (!r.ok) throw new Error();
              return r.json();
            }).then(function (c) {
              self.compat = c.archs;
              return c;
            }).catch(function () {
              self.engineNote = 'Unknown app version "' + engine + '". Showing all models; some may not load.';
              return null;
            });
          } else if (engine) {
            self.engineNote = 'Unknown app version. Showing all models; some may not load.';
          }

          var cached = cacheGet('pvk-models-12');
          var list = Array.isArray(cached) ? Promise.resolve(cached) : fetchAll(LIST_URL, []).then(function (items) {
            cacheSet('pvk-models-12', items);
            return items;
          });

          Promise.all([list, compat]).then(function (r) {
            var archs = r[1] && r[1].archs;
            // A model of an arch the engine knows can still have a variant it
            // cannot load, such as GigaAM v4 (the zapformer encoder): the
            // compat file names the tags of such variants.
            var noTags = (r[1] && r[1].unsupportedTags) || [];
            var raw = r[0].filter(function (m) {
              return valid(m) && m.ggufs.length > 0 && !NON_ASR.test(m.arch || m.id);
            });
            var items = dedupe(raw).map(decorate);
            items.forEach(function (m) {
              m.unsupported = !!archs && (archs.indexOf(m.arch) < 0 || m.tags.some(function (t) { return noTags.indexOf(t) >= 0; }));
              // The card lines, filter and order use the size estimate (the list has no file sizes).
              var size = Fit.estimateSize(m.params, m.file);
              m.ramCls = Fit.sizeClass(Fit.memoryOf(size), dev.ram);
              m.ramText = Fit.ramText(m.ramCls, Fit.memoryOf(size));
              m.sizeText = size ? '~' + Fit.sizeText(size) : '';
              m.dlSize = size;
              m.extras.forEach(function (x) {
                x.size = Fit.estimateSize(x.params, x.path);
                x.sizeText = x.size ? '~' + Fit.sizeText(x.size) : '';
              });
              var sizes = m.ggufs.map(function (n) { return Fit.estimateSize(m.params, n); });
              extrasText(m, sizes);
              m.versionText = versionText(m.file, size, sizes.concat(m.extras.map(function (x) { return x.size; })));
              var live = Fit.streamFactor(m.streaming, m.id + ' ' + m.base);
              m.xSpeech = Fit.xSpeech(m.params, size, m.arch, m.speed, live, dev.bench);
              m.speedLevel = Fit.speedLevel(m.xSpeech, m.streaming);
              m.memBytes = Fit.memoryOf(size);
              m.speedText = Fit.speedText(m.speedLevel, m.speed * live, dev.bench);
              m.speedCls = Fit.levelClass(m.speedLevel);
            });
            var acc = function (m, l, path) { return werIn(m, l, raw, path); };
            // The accuracy edges of a language, from the loadable models that list it.
            var known = {};
            var edges = function (l) {
              if (!l) return null;
              if (!(l in known)) {
                known[l] = Fit.accuracyEdges(items.filter(function (m) {
                  return !m.unsupported && m.langs.indexOf(l) >= 0;
                }).map(function (m) { return acc(m, l); }));
              }
              return known[l];
            };
            self.acc = acc;
            self.edges = edges;
            recs.then(function (pool) {
              self.recommended = liveRecs(items, pool, user, dev.ram, dev.bench, acc, edges);
            });
            var counts = {};
            items.forEach(function (m) {
              m.langs.forEach(function (c) { if (langName(c)) counts[c] = (counts[c] || 0) + 1; });
            });
            // A user language no model lists gives English; a language no
            // model lists filters on nothing (Any).
            if (lang === null && !counts[self.lang]) self.lang = 'en';
            if (!counts[self.lang]) self.lang = '';
            self.languages = Object.keys(counts).map(function (c) {
              return { code: c, label: langName(c) + ' (' + counts[c] + ')', selected: c === self.lang };
            }).sort(function (a, b) { return a.label.localeCompare(b.label); });
            self.all = items;
            self.relabel();
          }, function (e) {
            self.error = e.message;
          }).catch(function (e) {
            self.error = e.message;
          }).then(function () {
            self.loading = false;
          });
        },

        get filtered() {
          var self = this;
          var words = this.q.toLowerCase().split(/\s+/).filter(Boolean);
          return this.all.filter(function (m) {
            if (m.unsupported) return false;
            if (!Fit.ramFilter(self.memory, m.memBytes)) return false;
            if (self.lang && m.langs.indexOf(self.lang) < 0) return false;
            if (!under(m.params, self.params)) return false;
            if (!under(m.dlSize, self.dl)) return false;
            if (self.source === 'official' && !m.official) return false;
            if (self.source === 'community' && m.official) return false;
            if (self.streamOnly && !m.streaming) return false;
            if (!Fit.levelFilter(self.speed, m.speedLevel)) return false;
            if (!Fit.levelFilter(self.accuracy, m.accLevel)) return false;
            return words.every(function (w) { return m.search.indexOf(w) >= 0; });
          }).sort(Fit.comparator(self.order));
        },

        get shown() { return this.filtered.slice(0, this.limit); },
        get hasMore() { return this.filtered.length > this.limit; },
        get showing() { return Fit.showingText(this.shown.length, this.filtered.length); },

        get countText() {
          if (this.loading || this.error) return '';
          var n = this.filtered.length;
          return n + (n === 1 ? ' model.' : ' models.');
        },

        setQ: function (e) { this.q = e.target.value; this.limit = PAGE; },
        setLang: function (e) { this.lang = e.target.value; this.limit = PAGE; this.relabel(); },
        setParams: function (e) { this.params = e.target.value; this.limit = PAGE; },
        setDl: function (e) { this.dl = e.target.value; this.limit = PAGE; },
        setSource: function (e) { this.source = e.target.value; this.limit = PAGE; },
        setSpeed: function (e) { this.speed = e.target.value; this.limit = PAGE; },
        setStreamOnly: function (e) { this.streamOnly = e.target.checked; this.limit = PAGE; },
        setOrder: function (e) { this.order = e.target.value; this.limit = PAGE; },
        setAccuracy: function (e) { this.accuracy = e.target.value; this.limit = PAGE; },
        setMemory: function (e) { this.memory = e.target.value; this.limit = PAGE; },
        more: function () { this.limit += PAGE; },
        // The accuracy of every card in the language of the cards (werIn).
        relabel: function () {
          var self = this;
          if (!self.acc) return;
          var edges = self.edges(self.lang);
          self.all.forEach(function (m) {
            var w = self.acc(m, self.lang);
            m.accWer = w.wer;
            m.accEst = w.est;
            m.accPub = !!w.pub;
            m.accLevel = setAccuracy(m, w.wer, w.est, edges);
            showBase(m, self.lang, edges);
            self.lines(m);
          });
        },
        // The lines under the version names of m (versionLine).
        lines: function (m) {
          var self = this;
          if (!self.acc) return;
          var edges = self.edges(self.lang);
          var line = function (path, size) { return versionLine(m, path, size, self.lang, self.acc, edges, self.ram); };
          m.line = line(m.rec ? m.rec.path : m.file, m.rec ? m.rec.size : m.dlSize);
          m.files.forEach(function (f) { f.line = line(f.path, f.size); });
          m.extras.forEach(function (x) { x.line = line(x.path, x.size); });
        },
        // A tap on the Languages value of a card shows or hides its languages.
        toggleLangs: function () { this.m.langsOpen = !this.m.langsOpen; },
        toggleRecLangs: function () { this.r.langsOpen = !this.r.langsOpen; },

        opened: function (e) {
          var m = this.m;
          if (e.target.open && !m.rec && !m.loading) loadFiles(m, this.ram, this.lines ? this.lines.bind(this) : null);
          if (e.target.open) loadBase(m, this.lang || '', this.edges ? this.edges(this.lang || '') : null);
        }
      };
    });
  });
})();
