// Tests of the file list of a model card in site/js/models.js. The file runs
// unchanged in a sandbox, with stubs for the page and for Hugging Face. Run
// from the repo root: node --test tests/
'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const Fit = require('../../site/js/fit.js');

const SOURCE = fs.readFileSync(path.join(__dirname, '..', '..', 'site', 'js', 'models.js'), 'utf8');

const tick = () => new Promise((resolve) => setImmediate(resolve));
const reply = (data) => Promise.resolve({ ok: true, status: 200, headers: { get: () => '' }, json: () => Promise.resolve(data) });
const entry = (name, size) => ({ type: 'file', path: name, size, lfs: { oid: 'x' } });

// The models component with one repository: names = its .gguf files in
// repository order, tree = what the file tree call of the API returns, hash =
// the fragment of the app link.
async function load(names, tree, hash = '', compat = [], rec = [], extra = [], id = 'acme/model', navigator = undefined) {
  let alpineInit;
  let make;
  const repo = {
    id,
    tags: ['license:mit'],
    gguf: { architecture: 'whisper', total: 6e8 },
    siblings: names.map((rfilename) => ({ rfilename })),
    downloads: 1
  };
  vm.runInNewContext(SOURCE, {
    Fit,
    URLSearchParams,
    navigator,
    location: { hash, search: '' },
    localStorage: { getItem: () => null, setItem: () => {} },
    document: { addEventListener: (type, fn) => { alpineInit = fn; } },
    window: { Alpine: { data: (name, fn) => { make = fn; } } },
    fetch: (url) => reply(/\/compat\//.test(url) ? compat : /\/tree\/main/.test(url) ? tree : /\/api\/models\?/.test(url) ? [repo].concat(extra) : /recommended/.test(url) ? rec : [])
  });
  alpineInit();
  const app = make();
  app.init();
  await tick();
  return app;
}

// Opens the Files section of a card, as Alpine calls the handler, and waits
// until the files have loaded.
async function openFiles(app, m) {
  app.opened.call({ m, ram: 8 }, { target: { open: true } });
  await tick();
}

test('Other sizes lists the other files, not the file behind Download, each with a label, quant and size', async () => {
  const app = await load(
    ['a-Q4_K_M.gguf', 'b-Q4_K_M.gguf', 'c-Q8_0.gguf', 'd-Q2_K.gguf'],
    [entry('a-Q4_K_M.gguf', 900), entry('b-Q4_K_M.gguf', 400), entry('c-Q8_0.gguf', 1700), entry('d-Q2_K.gguf', 300)]
  );
  const m = app.all[0];
  assert.equal(m.file, 'a-Q4_K_M.gguf');
  // The Version line and the default row of More versions, from the estimates.
  assert.equal(m.versionText, 'Balanced - Q4_K_M');
  await openFiles(app, m);
  assert.equal(m.rec.path, 'a-Q4_K_M.gguf');
  assert.equal(m.versionText, 'Balanced - Q4_K_M');
  assert.equal(m.files.map((f) => f.path).join(), 'd-Q2_K.gguf,b-Q4_K_M.gguf,c-Q8_0.gguf');
  assert.equal(m.versions, true);
  assert.equal(m.files[0].text, 'Smallest, fastest - Q2_K');
  assert.equal(m.files[1].text, 'Balanced - Q4_K_M');
  assert.equal(m.files[2].text, 'Most accurate, slowest - Q8_0');
  assert.equal(m.error, '');
});

test('Labels: smallest, largest, single file, IQ and unknown quant', async () => {
  const text = async (tree) => {
    const app = await load(tree.map((e) => e.path), tree);
    await openFiles(app, app.all[0]);
    return app.all[0].files.map((f) => f.text).join('|');
  };
  assert.equal(await text([entry('a-Q4_K_M.gguf', 900), entry('b-IQ4_XS.gguf', 400)]), 'Smallest, fastest - IQ4_XS');
  assert.equal(await text([entry('a-Q4_K_M.gguf', 900), entry('b-Q8_0.gguf', 1700)]), 'Most accurate, slowest - Q8_0');
  assert.equal(await text([entry('a-Q4_K_M.gguf', 900), entry('model.gguf', 400)]), 'Smallest, fastest');
  assert.equal(await text([entry('a-Q4_K_M.gguf', 900)]), '');
  const big = await load(['a-Q4_K_M.gguf', 'b-Q2_K.gguf'], [entry('a-Q4_K_M.gguf', 900), entry('b-Q2_K.gguf', 400)]);
  await openFiles(big, big.all[0]);
  assert.equal(big.all[0].versionText, 'Most accurate, slowest - Q4_K_M');
  const odd = await load(['model.gguf'], [entry('model.gguf', 900)]);
  assert.equal(odd.all[0].versionText, 'model.gguf');
});

test('Each version row has a line of accuracy, RAM and speed; unknown values are left out', async () => {
  const p = {
    id: 'zed/p', tags: ['en'], gguf: { architecture: 'parakeet', total: 1e8 }, downloads: 1,
    siblings: ['p-Q4_K_M.gguf', 'p-Q8_0.gguf', 'p-F16.gguf'].map((rfilename) => ({ rfilename })),
    cardData: { transcribe_cpp: { rtf_ryzen_4750u: { cpu: 50 }, wer_fleurs_en: { q8_0: 4.7, q4_k_m: 5.1 } } }
  };
  const MIB = 1048576;
  const tree = [entry('p-Q4_K_M.gguf', 80 * MIB), entry('p-Q8_0.gguf', 110 * MIB), entry('p-F16.gguf', 200 * MIB)];
  const app = await load(['model.gguf'], tree, '#e=0.4.0&ram=8', { archs: ['parakeet'] }, [], [p]);
  const m = app.all.find((x) => x.id === 'zed/p');
  const text = (line) => line.map((x) => x.text).join(' - ');
  // Before the files load: the default row, with the estimated size.
  assert.equal(text(m.line), '94.9% - 30.0x - ~' + Fit.sizeText(Fit.memoryOf(m.dlSize)) + ' RAM');
  app.m = m;
  app.opened({ target: { open: true } });
  await tick();
  assert.equal(text(m.line), '94.9% - 30.0x - ~246 MB RAM');
  assert.equal(m.line.map((x) => x.cls).join(' '), 'small vsmall vsmall');
  const row = (q) => text(m.files.find((f) => f.path === 'p-' + q + '.gguf').line);
  const x = (q) => (30.018 * Fit.estimateSize(1e8, 'p-Q4_K_M.gguf') / Fit.estimateSize(1e8, 'p-' + q + '.gguf')).toFixed(1) + 'x';
  assert.equal(row('Q8_0'), '95.3% - ' + x('Q8_0') + ' - ~282 MB RAM');
  // No published WER of F16: the estimate for that quant.
  assert.match(row('F16'), new RegExp('^~\\d+\\.\\d% - ' + x('F16').replace('.', '\\.') + ' - ~390 MB RAM$'));
  // A file of unknown quant has no size estimate: no RAM; the speed of the card stays.
  const none = app.all.find((y) => y.id === 'acme/model');
  assert.equal(none.line.length, 2);
  assert.match(text(none.line), /^~\d+\.\d% - \d+\.\dx$/);
});

test('The card and its default row show the same accuracy, anchored to the published quant', async () => {
  // Multitalker: only Q8_0 is published (93.5%); the default file is Q4_K_M.
  const p = {
    id: 'zed/mt', tags: ['en'], gguf: { architecture: 'parakeet', total: 6e8 }, downloads: 1,
    siblings: ['mt-Q4_K_M.gguf', 'mt-Q8_0.gguf'].map((rfilename) => ({ rfilename })),
    cardData: { transcribe_cpp: { wer_fleurs_en: { q8_0: 6.5 } } }
  };
  const app = await load(['model.gguf'], [], '#e=0.4.0', { archs: ['parakeet'] }, [], [p]);
  const m = app.all.find((x) => x.id === 'zed/mt');
  assert.equal(m.file, 'mt-Q4_K_M.gguf');
  assert.ok(m.accEst && 100 - m.accWer <= 93.5);
  assert.equal(m.accText, 'Medium (~' + Math.round(100 - m.accWer) + '%)');
  assert.equal(m.line[0].text, '~' + (100 - m.accWer).toFixed(1) + '%');
  assert.equal(m.line[0].cls, m.accCls);
});

test('An estimate anchored to a published quant counts as published for the Recommended picks; a modeled one does not', async () => {
  const model = (id, cpu, wer) => ({
    id, tags: ['en'], gguf: { architecture: 'parakeet', total: 1e8 }, downloads: 1,
    siblings: [{ rfilename: id.split('/')[1] + '-Q4_K_M.gguf' }],
    cardData: { transcribe_cpp: Object.assign({ rtf_ryzen_4750u: { cpu } }, wer ? { wer_fleurs_en: { q8_0: wer } } : {}) }
  });
  // anc publishes only Q8_0 and downloads Q4_K_M; mod publishes no WER at all and is faster.
  const app = await load(['model.gguf'], [], '#e=0.4.0', { archs: ['parakeet'] }, [], [model('zed/anc', 20, 5), model('zed/mod', 50, 0)]);
  await tick();
  const anc = app.all.find((x) => x.id === 'zed/anc');
  assert.match(anc.accText, / \(~\d+%\)$/);
  assert.deepEqual(repos(app), ['zed/anc', 'zed/mod']);
});

test('A card without a FLEURS WER of its own takes the one another repository of the same base model publishes', async () => {
  const q = (id, file, base, wer) => ({
    id, tags: ['en', 'base_model:quantized:' + base], gguf: { architecture: 'parakeet', total: 6e8 }, downloads: 1,
    siblings: [{ rfilename: file }], cardData: wer ? { transcribe_cpp: { wer_fleurs_en: wer } } : {}
  });
  const app = await load(['model.gguf'], [], '#e=0.4.0', { archs: ['parakeet'] }, [], [
    q('zed/pub', 'p-Q8_0.gguf', 'org/Base', { q8_0: 5, q4_k_m: 6 }),
    q('yan/same', 's-Q4_K_M.gguf', 'org/base'), q('yan/near', 'n-Q5_K_M.gguf', 'org/base'),
    q('yan/other', 'o-Q4_K_M.gguf', 'org/other')
  ]);
  const card = (id) => app.all.find((x) => x.id === id);
  // The same quant: published, not an estimate.
  assert.equal(card('yan/same').accWer, 6);
  assert.equal(card('yan/same').accText, 'Medium (94%)');
  assert.equal(card('yan/same').accPub, true);
  // Another quant: anchored to the nearest published one, as published.
  assert.equal(card('yan/near').accWer, Fit.anchorWer({ q8_0: 5, q4_k_m: 6 }, 'Q5_K_M').wer);
  assert.equal(card('yan/near').accEst, true);
  assert.equal(card('yan/near').accPub, true);
  // Another base model: a modeled estimate.
  assert.equal(card('yan/other').accPub, false);
  assert.match(card('yan/other').accText, / \(~\d+%\)$/);
});

test('A pure estimate takes a fine-tune penalty and never beats a model of the same arch with as many parameters or more', async () => {
  const q = (id, file, base, total, wer) => ({
    id, tags: ['en', 'base_model:quantized:' + base], gguf: { architecture: 'parakeet', total }, downloads: 1,
    siblings: [{ rfilename: file }], cardData: wer ? { transcribe_cpp: { wer_fleurs_en: wer } } : {}
  });
  // big publishes a high WER for Q8_0 only; the small models would get a far lower estimate from it.
  const app = await load(['model.gguf'], [], '#e=0.4.0', { archs: ['parakeet'] }, [], [
    q('yan/tune', 't-Q4_K_M.gguf', 'org/tune', 2e9),
    q('zed/big', 'b-Q4_K_M.gguf', 'org/big', 2e9, { q8_0: 5 }),
    q('zed/ref', 'r-Q4_K_M.gguf', 'org/ref', 1e8, { q4_k_m: 2 }),
    q('yan/tiny', 'y-Q4_K_M.gguf', 'org/tiny', 1e8)
  ]);
  const card = (id) => app.all.find((x) => x.id === id);
  const big = card('zed/big');
  const tune = card('yan/tune');
  // Anchored to the Q4_K_M file of the estimate, as anchorWer does.
  assert.equal(tune.accWer, Fit.anchorWer({ q8_0: 5 }, 'Q4_K_M').wer);
  assert.ok(tune.accWer >= big.accWer);
  // The estimate times 1.07, at least the lowest WER of the models as large or larger (ref).
  const refs = [{ params: 2e9, wer: 5 }, { params: 1e8, wer: 2 }];
  assert.equal(card('yan/tiny').accWer, Math.max(Fit.estimateWer(1e8, 'Q4_K_M', refs) * 1.07, 2));
  // At equal parameters and WER the published card comes first.
  const order = app.filtered.map((x) => x.id);
  assert.ok(order.indexOf('zed/big') < order.indexOf('yan/tune'));
});

test('Other sizes picks from its own tree when the tree lacks the file that Download gives', async () => {
  const app = await load(['a-Q4_K_M.gguf', 'b-Q8_0.gguf'], [entry('b-Q8_0.gguf', 700), entry('c.gguf', 300)]);
  const m = app.all[0];
  assert.equal(m.file, 'a-Q4_K_M.gguf');
  await openFiles(app, m);
  assert.equal(m.rec.path, 'b-Q8_0.gguf');
  assert.equal(m.error, '');
});

test('A card shows a size text, and More versions only for a model with 2 or more files', async () => {
  const one = (await load(['a-Q4_K_M.gguf'], [])).all[0];
  assert.equal(one.versions, false);
  assert.equal(one.sizeText, '~' + Fit.sizeText(Fit.estimateSize(6e8, 'a-Q4_K_M.gguf')));
  assert.ok(one.sizeText);
  const two = (await load(['a-Q4_K_M.gguf', 'b-Q8_0.gguf'], [])).all[0];
  assert.equal(two.versions, true);
});

test('Expand holds the family, parameters, Source link and all languages', async () => {
  const m = (await load(['a-Q4_K_M.gguf'], [])).all[0];
  assert.equal(m.name, 'Model');
  assert.equal(m.paramsText, 'Parameters: 0.6B');
  assert.equal(m.familyText, 'Family: Whisper');
  assert.equal(m.pageUrl, 'https://huggingface.co/acme/model');
  assert.equal(m.extras.length, 0);
});

test('A file gone from the repository gives no row, and Download moves to a file that exists', async () => {
  const app = await load(['a-Q4_K_M.gguf', 'b-Q8_0.gguf', 'c-Q2_K.gguf'], [entry('b-Q8_0.gguf', 700)]);
  const m = app.all[0];
  await openFiles(app, m);
  assert.equal(m.files.length, 0);
  assert.match(m.fileUrl, /\/b-Q8_0\.gguf\?download=true$/);
  assert.equal(m.versionText, 'Q8_0');
  assert.equal(m.recSizeText, Fit.sizeText(700));
  const none = await load(['a-Q4_K_M.gguf'], [entry('x.bin', 5)]);
  await openFiles(none, none.all[0]);
  assert.equal(none.all[0].fileUrl, '');
  assert.match(none.all[0].error, /No \.gguf file/);
});

test('The size and RAM text of a card stay the estimate; only its row in More versions shows the exact size', async () => {
  const app = await load(['a-Q4_K_M.gguf', 'b-Q8_0.gguf'], [entry('a-Q4_K_M.gguf', 900), entry('b-Q8_0.gguf', 700)], '#ram=8');
  const m = app.all[0];
  const before = [m.sizeText, m.ramText, m.ramCls];
  assert.equal(m.sizeText, '~' + Fit.sizeText(Fit.estimateSize(6e8, 'a-Q4_K_M.gguf')));
  await openFiles(app, m);
  assert.deepEqual([m.sizeText, m.ramText, m.ramCls], before);
  assert.equal(m.recSizeText, Fit.sizeText(900));
});

test('The Parameters filter is an under limit', async () => {
  const app = await load(['a-Q4_K_M.gguf'], []); // 6e8 parameters
  const n = (v) => { app.setParams({ target: { value: v } }); return app.filtered.length; };
  assert.equal(n(''), 1);
  assert.equal(n('300000000'), 0);
  assert.equal(n('1000000000'), 1);
  assert.equal(n('3000000000'), 1);
  app.all[0].params = 3e9;
  assert.equal(n('3000000000'), 0);
  app.all[0].params = 0;
  assert.equal(n('3000000000'), 0);
});

test('Streaming only and Sort by change the list', async () => {
  const app = await load(['a-Q4_K_M.gguf'], []);
  const m = app.all[0];
  app.setStreamOnly({ target: { checked: true } });
  assert.equal(app.filtered.length, m.streaming ? 1 : 0);
  m.streaming = true;
  assert.equal(app.filtered.length, 1);
  app.setOrder({ target: { value: 'ram' } });
  assert.equal(app.filtered.length, 1);
});

test('The Download size filter uses the estimate, also after the files load', async () => {
  const app = await load(['a-Q4_K_M.gguf', 'b-Q8_0.gguf'], [entry('a-Q4_K_M.gguf', 900e6), entry('b-Q8_0.gguf', 700)]);
  const m = app.all[0];
  const est = Fit.estimateSize(6e8, 'a-Q4_K_M.gguf');
  assert.equal(m.dlSize, est);
  const n = (v) => { app.setDl({ target: { value: v } }); return app.filtered.length; };
  const under = (hi) => (est < hi ? 1 : 0);
  assert.equal(n(''), 1);
  assert.equal(n('314572800'), under(300 * 2 ** 20));
  assert.equal(n('1073741824'), under(2 ** 30));
  assert.equal(n('2147483648'), under(2 ** 31));
  await openFiles(app, m);
  assert.equal(m.dlSize, est);
  assert.equal(n('314572800'), under(300 * 2 ** 20));
  m.dlSize = 0;
  assert.equal(n('2147483648'), 0);
});

test('Opening Other sizes keeps the card in its place and its files in the card', async () => {
  // Two copies with the same parameters: the order then goes by download size.
  const app = await load(['a-Q4_K_M.gguf', 'b-Q8_0.gguf'], [entry('a-Q4_K_M.gguf', 900e6), entry('b-Q8_0.gguf', 700)], '', [], [],
    [copy('zed/other', 1)]);
  const ids = () => app.filtered.map((x) => x.id).join();
  const before = ids();
  assert.equal(before, 'acme/model,zed/other');
  const m = app.all.find((x) => x.id === 'acme/model');
  await openFiles(app, m);
  assert.equal(m.recSizeText, Fit.sizeText(900e6));
  assert.equal(ids(), before);
  assert.equal(app.all.length, 2);
  assert.equal(m.files.map((f) => f.path).join(), 'b-Q8_0.gguf');
  await openFiles(app, m); // a second tap loads nothing more
  assert.equal(ids(), before);
  assert.equal(m.files.length, 1);
});

test('A direct visit has no device message and no device presets', async () => {
  const app = await load(['a-Q4_K_M.gguf'], []);
  assert.equal(app.banner, '');
  assert.equal(app.memory, '');
  assert.equal(app.ram, 0);
});

test('A visit from the app presets RAM required to the largest limit under 30% of the device RAM and shows one device message', async () => {
  const app = await load(['a-Q4_K_M.gguf'], [], '#e=0.4.0&ram=8&bench=42');
  assert.equal(app.banner, 'Your device has 8 GB RAM, and its CPU score (42) likely needs models that are "Medium" or better.');
  assert.equal(app.memory, '2');
  assert.equal(app.ram, 8);
  assert.equal((await load(['a-Q4_K_M.gguf'], [], '#e=0.4.0&ram=16')).memory, '4');
  assert.equal((await load(['a-Q4_K_M.gguf'], [], '#e=0.4.0&ram=1')).memory, '0.5');
  app.setMemory({ target: { value: '' } });
  assert.equal(app.memory, '');
});

test('The RAM required filter is an up-to limit on the model memory', async () => {
  const app = await load(['a-Q4_K_M.gguf'], []); // about 0.7 GB of memory
  const m = app.all[0];
  assert.equal(m.memBytes, Fit.memoryOf(Fit.estimateSize(6e8, 'a-Q4_K_M.gguf')));
  const n = (v) => { app.setMemory({ target: { value: v } }); return app.filtered.length; };
  assert.equal(n(''), 1);
  assert.equal(n('0.5'), 0);
  assert.equal(n('1'), 1);
  assert.equal(n('4'), 1);
  m.memBytes = 0;
  assert.equal(n(''), 1);
  assert.equal(n('4'), 0);
  assert.match(m.ramText, /^~\d+ MB$/);
  assert.equal(m.ramCls, '');
  const known = (await load(['a-Q4_K_M.gguf'], [], '#ram=8')).all[0];
  assert.match(known.ramText, /^Small \(~\d+ MB\)$/);
  assert.equal(known.ramCls, 'small');
});

test('The Language filter is English unless the link names one, and Any when no model lists it', async () => {
  const run = async (search, langs) => {
    let alpineInit;
    let make;
    const repo = { id: 'acme/model', tags: ['license:mit'].concat(langs), gguf: { architecture: 'whisper', total: 6e8 },
      siblings: [{ rfilename: 'a-Q4_K_M.gguf' }], downloads: 1 };
    vm.runInNewContext(SOURCE, {
      Fit, URLSearchParams,
      location: { hash: '', search },
      localStorage: { getItem: () => null, setItem: () => {} },
      document: { addEventListener: (type, fn) => { alpineInit = fn; } },
      window: { Alpine: { data: (name, fn) => { make = fn; } } },
      fetch: (url) => reply(/\/api\/models\?/.test(url) ? [repo] : [])
    });
    alpineInit();
    const app = make();
    app.init();
    await tick();
    return app;
  };
  const en = await run('', ['en', 'de']);
  assert.equal(en.lang, 'en');
  assert.equal(en.languages.filter((l) => l.selected).map((l) => l.code).join(), 'en');
  assert.equal((await run('?lang=de', ['en', 'de'])).lang, 'de');
  assert.equal((await run('?lang=', ['en', 'de'])).lang, '');
  assert.equal((await run('', ['de'])).lang, '');
});

test('A card shows the speed class, and the Model speed filter is at-least', async () => {
  const app = await load(['a-Q4_K_M.gguf'], []); // 6e8 whisper Q4_K_M: needs about 233
  const m = app.all[0];
  assert.equal(m.speedLevel, 4);
  assert.equal(m.speedText, 'Very slow');
  assert.equal(m.speedCls, 'too');
  assert.equal(app.speed, '');
  const n = (v) => { app.setSpeed({ target: { value: v } }); return app.filtered.length; };
  assert.equal(n(''), 1);
  assert.equal(n('3'), 0);
  m.speedLevel = 1;
  assert.equal(n('3'), 1);
  assert.equal(n('0'), 0);
  m.speedLevel = -1;
  assert.equal(n(''), 1);
  assert.equal(n('3'), 0);
});

test('With a device score, the Model speed filter is preset and cards show no per-device speed', async () => {
  const cal = { archs: ['whisper'] };
  const app = await load(['a-Q4_K_M.gguf'], [], '#e=0.4.0&ram=16&bench=27', cal);
  assert.equal(app.speed, '2');
  assert.equal(app.banner, 'Your device has 16 GB RAM, and its CPU score (27) likely needs models that are "Medium" or better.');
  assert.equal(app.all[0].speedText, 'Very slow');
  const none = await load(['a-Q4_K_M.gguf'], [], '#e=0.4.0&ram=16', cal);
  assert.equal(none.speed, '');
});

const copy = (id, downloads, file = 'm-Q4_K_M.gguf', total = 6e8) => ({
  id,
  tags: ['license:mit'],
  gguf: { architecture: 'whisper', total },
  siblings: [{ rfilename: file }],
  downloads
});

test('Copies of one repository name from other owners give one card, the official one, and no source line', async () => {
  const app = await load(['m-Q4_K_M.gguf'], [], '', [], [], [copy('handy-computer/Model', 1), copy('zed/model', 99), copy('acme/other', 5, 'o-Q4_K_M.gguf')]);
  assert.equal(app.all.length, 2);
  const m = app.all.find((x) => x.id.toLowerCase().endsWith('/model'));
  assert.equal(m.id, 'handy-computer/Model');
  assert.equal(m.extras.length, 0);
  assert.equal(m.others, undefined);
  assert.equal(m.versions, false);
});

test('Copies under other repository names with the same arch, parameters and main file give one card', async () => {
  const app = await load(['m-Q4_K_M.gguf'], [], '', [], [], [
    copy('zed/m-gguf', 3, 'z-Q4_K_M.gguf'), copy('handy-computer/m-gguf', 1),
    copy('xix3r/voxix-m-gguf', 9, 'sub/M-Q4_K_M.gguf'), copy('acme/big', 5, 'm-Q4_K_M.gguf', 9e8)
  ]);
  // acme/model and xix3r share the file with handy-computer, zed shares the
  // name, so handy-computer joins two groups into one.
  assert.equal(app.all.map((x) => x.id).sort().join(), 'acme/big,handy-computer/m-gguf');
  assert.equal(app.all.find((x) => x.id === 'handy-computer/m-gguf').extras.length, 0);
});

test('A repository with a file of the same name that quantizes the same model with the same arch gives no card of its own', async () => {
  const q = (id, downloads, files, bases, total = 7e8) => ({ ...copy(id, downloads, files[0], total), siblings: files.map((rfilename) => ({ rfilename })), tags: ['license:mit'].concat(bases.map((b) => 'base_model:quantized:' + b)) });
  const app = await load(['m-Q4_K_M.gguf'], [], '', [], [], [
    q('handy-computer/nemotron-gguf', 1, ['n-Q4_K_M.gguf', 'n-Q8_0.gguf'], ['nvidia/Nemotron']),
    q('glimpse/Nemotron-coreml', 9, ['n-Q8_0-decoder.gguf', 'N-Q8_0.gguf'], ['nvidia/nemotron']),
    q('zed/other', 5, ['n-Q8_0.gguf'], ['nvidia/other'], 6e8),
    q('yan/bundle', 5, ['n-Q8_0.gguf'], ['nvidia/nemotron', 'nvidia/other'], 8e8)
  ]);
  assert.equal(app.all.map((x) => x.id).sort().join(), 'acme/model,handy-computer/nemotron-gguf,yan/bundle,zed/other');
});

test('Other owners give rows only for the versions the original lacks, from the copy with more downloads', async () => {
  const app = await load(['m-Q4_K_M.gguf'], [entry('m-Q4_K_M.gguf', 400e6)], '', [], [], [
    { ...copy('zed/model', 3), siblings: [{ rfilename: 'm-Q4_K_M.gguf' }, { rfilename: 'm-Q8_0.gguf' }] },
    { ...copy('yan/model', 7), siblings: [{ rfilename: 'x-Q8_0.gguf' }, { rfilename: 'x-Q2_K.gguf' }] },
    copy('official/model', 1)
  ]);
  assert.equal(app.all.length, 1);
  const m = app.all[0];
  assert.equal(m.id, 'yan/model'); // most downloads, no official copy
  assert.equal(m.extras.map((x) => x.owner + ':' + x.path).join(), 'zed:m-Q4_K_M.gguf');
  assert.equal(m.versions, true);
  assert.match(m.extras[0].text, / - Q4_K_M - from zed$/);
  assert.equal(m.extras[0].url, 'https://huggingface.co/zed/model/resolve/main/m-Q4_K_M.gguf?download=true');
});

test('A version the original has gives no other-owner row', async () => {
  const app = await load(['m-Q4_K_M.gguf'], [], '', [], [], [
    { ...copy('handy-computer/model', 1), siblings: [{ rfilename: 'a-Q4_K_M.gguf' }, { rfilename: 'a-Q8_0.gguf' }] },
    { ...copy('zed/model', 9), siblings: [{ rfilename: 'z-Q8_0.gguf' }, { rfilename: 'z-Q5_K_M.gguf' }] }
  ]);
  const m = app.all[0];
  assert.equal(m.id, 'handy-computer/model');
  assert.equal(m.extras.map((x) => x.owner + ':' + x.path).join(), 'zed:z-Q5_K_M.gguf');
});

test('Parts of a split model are never a version or the file behind Download', async () => {
  const app = await load(['m-Q8_0-decoder.gguf', 'm-Q4_K_M-encoder.gguf', 'llama.cpp/mmproj-m-Q4_K_M.gguf', 'm-BF16enc-Q4Kdec.gguf', 'm-Q8_0.gguf'],
    [entry('m-Q8_0-decoder.gguf', 300), entry('m-Q4_K_M-encoder.gguf', 200), entry('llama.cpp/mmproj-m-Q4_K_M.gguf', 100), entry('m-BF16enc-Q4Kdec.gguf', 800), entry('m-Q8_0.gguf', 900)], '', [], [], [
      { ...copy('zed/model', 3), siblings: [{ rfilename: 'z-Q2_K-decoder.gguf' }] }
    ]);
  const m = app.all[0];
  assert.deepEqual(m.ggufs, ['m-BF16enc-Q4Kdec.gguf', 'm-Q8_0.gguf']);
  assert.equal(m.file, 'm-Q8_0.gguf');
  assert.equal(m.extras.length, 0);
  await openFiles(app, m);
  assert.deepEqual(m.files.map((f) => f.path), ['m-BF16enc-Q4Kdec.gguf']);
  assert.equal(m.rec.path, 'm-Q8_0.gguf');
});

test('Gated, private and disabled repositories are not listed', async () => {
  const app = await load(['m-Q4_K_M.gguf'], [], '', [], [], [
    { ...copy('g/gated', 1), gated: 'manual' }, { ...copy('p/private', 1), private: true },
    { ...copy('d/disabled', 1), disabled: true }, { ...copy('handy-computer/model', 1), gated: 'auto' },
    { ...copy('ok/open', 1, 'o-Q8_0.gguf'), gated: false, private: false, disabled: false }
  ]);
  assert.equal(app.all.map((x) => x.id).sort().join(), 'acme/model,ok/open');
});

test('A short name comes from the repository name', async () => {
  const name = async (id) => (await load(['a-Q4_K_M.gguf'], [], '', [], [], [], id)).all[0].name;
  assert.equal(await name('acme/moonshine-streaming-small-gguf'), 'Moonshine streaming small');
  assert.equal(await name('handy-computer/nemotron-3.5-asr-streaming-0.6b-gguf'), 'Nemotron 3.5 ASR streaming 0.6B');
  assert.equal(await name('handy-computer/parakeet-tdt_ctc-110m-gguf'), 'Parakeet TDT CTC 110M');
  assert.equal(await name('handy-computer/SenseVoiceSmall-GGUF'), 'SenseVoiceSmall');
  assert.equal(await name('x/whisper_large_v3.gguf'), 'Whisper large v3');
});

test('A card shows the published accuracy, else an estimate from the measured models of its arch; the Accuracy filter is at-least', async () => {
  const card = (wer) => ({ transcribe_cpp: { wer_fleurs_en: { q4_k_m: wer } } });
  const app = await load(['a-Q4_K_M.gguf'], [], '', [], [], [
    { ...copy('acme/measured', 1, 'x-Q4_K_M.gguf', 3e8), cardData: card(4.5) },
    { ...copy('acme/other', 1, 'y-Q4_K_M.gguf', 6e7), cardData: card(9) }
  ]);
  const m = app.all.find((x) => x.id === 'acme/measured');
  assert.equal(m.accText, 'Very high (96%)');
  assert.equal(m.accCls, 'vsmall');
  const est = app.all.find((x) => x.id === 'acme/model');
  assert.equal(est.wer, 0);
  assert.equal(est.accWer, Fit.estimateWer(6e8, 'Q4_K_M', [{ params: 3e8, wer: 4.5 }, { params: 6e7, wer: 9 }]) * 1.07);
  assert.match(est.accText, / \(~\d+%\)$/);
  const n = (v) => { app.setAccuracy({ target: { value: v } }); return app.filtered.length; };
  assert.equal(n(''), 3);
  assert.equal(n('0'), app.all.filter((x) => x.accLevel === 0).length);
  assert.equal(n('2'), app.all.filter((x) => x.accLevel >= 0 && x.accLevel <= 2).length);
});

test('The accuracy of a card is that of the chosen language: published, else an estimate', async () => {
  const card = (en, de) => ({ transcribe_cpp: Object.assign({ wer_fleurs_en: { q4_k_m: en } }, de ? { wer_fleurs_de: { q4_k_m: de } } : {}) });
  const app = await load(['a-Q4_K_M.gguf'], [], '', [], [], [
    { ...copy('acme/both', 1, 'x-Q4_K_M.gguf', 3e8), tags: ['en', 'de'], cardData: card(3, 11) },
    { ...copy('acme/en', 1, 'y-Q4_K_M.gguf', 3e8), tags: ['en', 'de'], cardData: card(4) }
  ]);
  const both = app.all.find((x) => x.id === 'acme/both');
  const en = app.all.find((x) => x.id === 'acme/en');
  assert.equal(app.lang, 'en');
  assert.equal(both.accText, 'Very high (97%)');
  assert.equal(en.accText, 'Very high (96%)');
  app.setLang({ target: { value: 'de' } });
  assert.equal(both.accText, 'Low (89%)');
  assert.equal(both.accWer, 11);
  // No German WER: an estimate from the models with one, marked (est.).
  assert.equal(en.accWer, Fit.estimateWer(3e8, 'Q4_K_M', [{ params: 3e8, wer: 11 }]) * 1.07);
  assert.match(en.accText, / \(~\d+%\)$/);
  app.setLang({ target: { value: 'en' } });
  assert.equal(en.accText, 'Very high (96%)');
});

test('Opening a card without a published WER shows the WER of its base model in the Accuracy line only', async () => {
  let alpineInit;
  let make;
  const repo = { id: 'acme/model', tags: [], gguf: { architecture: 'whisper', total: 6e8 }, siblings: [{ rfilename: 'a-Q4_K_M.gguf' }],
    downloads: 1, cardData: { base_model: ['org/base'] } };
  // Only the FLEURS WER of the base model counts, not the lower LibriSpeech one.
  const index = [{ results: [{ dataset: { name: 'LibriSpeech', args: { language: 'en' } }, metrics: [{ type: 'wer', value: 1.7 }] },
    { dataset: { name: 'FLEURS', type: 'google/fleurs', config: 'en_us' }, metrics: [{ type: 'wer', value: 3 }] }] }];
  vm.runInNewContext(SOURCE, {
    Fit, URLSearchParams,
    location: { hash: '', search: '?lang=' },
    localStorage: { getItem: () => null, setItem: () => {} },
    document: { addEventListener: (type, fn) => { alpineInit = fn; } },
    window: { Alpine: { data: (name, fn) => { make = fn; } } },
    fetch: (url) => reply(/\/api\/models\?/.test(url) ? [repo] : /\/api\/models\/org\/base\?/.test(url) ? { 'model-index': index } : [])
  });
  alpineInit();
  const app = make();
  app.init();
  await tick();
  const m = app.all[0];
  assert.equal(m.base, 'org/base');
  assert.equal(m.accText, '');
  const level = m.accLevel;
  await openFiles(app, m);
  await tick();
  assert.equal(m.accText, 'Very high (97%)');
  assert.equal(m.accLevel, level);
});

test('Opening a card with an estimate anchored to its own published quant keeps that accuracy, not the base model WER', async () => {
  let alpineInit;
  let make;
  const repo = { id: 'acme/model', tags: ['en'], gguf: { architecture: 'whisper', total: 6e8 }, siblings: [{ rfilename: 'a-Q4_K_M.gguf' }],
    downloads: 1, cardData: { base_model: ['org/base'], transcribe_cpp: { wer_fleurs_en: { q8_0: 4 } } } };
  const index = [{ results: [{ dataset: { name: 'LibriSpeech', args: { language: 'en' } }, metrics: [{ type: 'wer', value: 1.7 }] }] }];
  vm.runInNewContext(SOURCE, {
    Fit, URLSearchParams,
    location: { hash: '', search: '?lang=en' },
    localStorage: { getItem: () => null, setItem: () => {} },
    document: { addEventListener: (type, fn) => { alpineInit = fn; } },
    window: { Alpine: { data: (name, fn) => { make = fn; } } },
    fetch: (url) => reply(/\/api\/models\?/.test(url) ? [repo] : /\/api\/models\/org\/base\?/.test(url) ? { 'model-index': index } : [])
  });
  alpineInit();
  const app = make();
  app.init();
  await tick();
  const m = app.all[0];
  const text = m.accText;
  assert.match(text, / \(~\d+%\)$/);
  await openFiles(app, m);
  await tick();
  assert.equal(m.accText, text);
});

test('Languages value: one language only, else a count; Expand lists two or more', async () => {
  const pill = async (langs) => {
    const repo = { id: 'acme/x', tags: ['license:mit', 'ctc'].concat(langs), gguf: { architecture: 'whisper', total: 3e8 }, siblings: [{ rfilename: 'x-Q4_K_M.gguf' }], downloads: 1 };
    const m = (await load(['a-Q4_K_M.gguf'], [], '', [], [], [repo])).all.filter((x) => x.id === 'acme/x')[0];
    return [m.langValue, m.langText];
  };
  assert.deepEqual(await pill(['en']), ['English only', '']);
  assert.deepEqual(await pill(['en', 'zh', 'ja']), ['3', 'English, Chinese, Japanese']);
  assert.deepEqual(await pill(['en', 'zh', 'ja', 'ko']), ['4', 'English, Chinese, Japanese, Korean']);
  assert.deepEqual(await pill(['de']), ['German only', '']);
  assert.deepEqual(await pill([]), ['', '']);
});

test('Search: short non-language tags are not languages; family tags are searchable; real codes stay', async () => {
  const repo = (id, arch, tags) => ({ id, tags, gguf: { architecture: arch, total: 3e8 }, siblings: [{ rfilename: 'x-Q4_K_M.gguf' }], downloads: 1 });
  const app = await load(['a-Q4_K_M.gguf'], [], '', [], [], [
    repo('acme/sravaani', 'fastconformer', ['en', 'tdt', 'parakeet']),
    repo('acme/tiny', 'zapformer', ['en', 'whisper']),
    repo('acme/cantonese', 'whisper', ['en', 'yue'])
  ]);
  const by = (id) => app.all.find((m) => m.id === id);
  assert.equal(by('acme/sravaani').langs.join(), 'en');
  assert.equal(by('acme/cantonese').langs.join(), 'en,yue');
  const ids = (q) => { app.q = q; return app.filtered.map((m) => m.id).sort().join(); };
  assert.equal(ids('parakeet tdt'), '');
  assert.equal(ids('parakeet'), 'acme/sravaani');
  assert.equal(ids('whisper'), 'acme/cantonese,acme/tiny');
  assert.equal(ids('yue'), 'acme/cantonese');
});

test('A tap on a Languages value with a list shows and hides the languages; a single language gives plain text', async () => {
  const app = await load(['a-Q4_K_M.gguf'], [], '', [], [], [{ id: 'acme/x', tags: ['en', 'de'], gguf: { architecture: 'whisper', total: 3e8 }, siblings: [{ rfilename: 'x-Q4_K_M.gguf' }], downloads: 1 },
    { id: 'acme/y', tags: ['en'], gguf: { architecture: 'whisper', total: 4e8 }, siblings: [{ rfilename: 'y-Q4_K_M.gguf' }], downloads: 1 }]);
  const x = app.all.find((m) => m.id === 'acme/x');
  const y = app.all.find((m) => m.id === 'acme/y');
  assert.equal(x.langOne, '');
  assert.equal(y.langOne, 'English only');
  assert.equal(x.langsOpen, false);
  app.toggleLangs.call({ m: x });
  assert.equal(x.langsOpen, true);
  app.toggleLangs.call({ m: x });
  assert.equal(x.langsOpen, false);
});

test('A published speed sets the speed class of a card and of its recommended card', async () => {
  const fast = { ...copy('zed/x', 1, 'z-Q8_0.gguf'), cardData: { transcribe_cpp: { rtf_ryzen_4750u: { cpu: 50 } } } };
  const app = await load(['a-Q4_K_M.gguf'], [], '', [], [], [{ ...fast, tags: ['en'] }]);
  await tick();
  const m = app.all.filter((x) => x.id === 'zed/x')[0];
  assert.equal(m.speed, 30);
  assert.equal(m.speedText, 'Very fast (30.0x speech)');
  assert.equal(app.recommended[0].speedText, 'Very fast (30.0x speech)');
  assert.equal(app.recommended[0].speedCls, 'vsmall');
  // Without a published speed the estimate stays: 6e8 whisper is Very slow.
  assert.equal(app.all.filter((x) => x.id === 'acme/model')[0].speedText, 'Very slow');
});

// A parakeet model in the list: speed = published cpu speed of the reference device, wer = published English WER.
const asr = (id, speed, wer, o = {}) => ({
  id,
  tags: ['en'].concat(o.streaming ? ['streaming'] : [], o.tags || []),
  gguf: { architecture: o.arch || 'parakeet', total: o.total || 1e8 },
  siblings: [{ rfilename: id.split('/')[1] + '-Q4_K_M.gguf' }],
  cardData: { transcribe_cpp: { rtf_ryzen_4750u: { cpu: speed }, wer_fleurs_en: { q4_k_m: wer } } },
  downloads: 1
});
// S: streaming, Very fast, Fair accuracy (score 8). M: Medium speed, Very high (8). F1: Fast, Medium (8).
// F2: Very fast, Fair (7). huge: Very fast, Very high (10), about 2 GB of RAM. bad: WER 120, so it does not cover English.
// whisper: not in compat. de: German only.
const liveList = [
  asr('handy-computer/s', 50, 9, { streaming: true }), asr('zed/m', 20, 3), asr('zed/f1', 30, 6), asr('zed/f2', 50, 10),
  asr('zed/huge', 50, 3, { total: 2e9 }), asr('zed/bad', 50, 120), asr('zed/whisper', 50, 2, { arch: 'whisper' }),
  { ...asr('zed/de', 50, 2), tags: ['de'] }
];
const liveRec = [
  { name: 'S', note: 'Shows text while you speak.', repo: 'handy-computer/s', file: 's-Q4_K_M.gguf', size: 1e8, arch: 'parakeet', streaming: true, languages: ['en'], for: ['en'] },
  { name: 'M', note: 'Most accurate Russian.', repo: 'zed/m', file: 'm-Q4_K_M.gguf', size: 1e8, arch: 'parakeet', streaming: false, languages: ['en', 'ru'], for: ['ru'] }
];
const live = async (hash) => {
  const app = await load(['a-Q4_K_M.gguf'], [], hash, { archs: ['parakeet'] }, liveRec, liveList);
  await tick();
  return app;
};
const repos = (app) => app.recommended.map((r) => r.repo);

test('Recommended cards are chosen live from the list: streaming first, then the best score; the look of the list cards', async () => {
  const app = await live('#e=0.4.0');
  assert.deepEqual(repos(app), ['handy-computer/s', 'zed/m', 'zed/f1']);
  const [s, m] = app.recommended;
  const card = app.all.find((x) => x.id === 'zed/m');
  for (const k of ['name', 'sizeText', 'typeText', 'typeCls', 'speedText', 'speedCls', 'accText', 'accCls', 'ramText', 'ramCls', 'versionText', 'langOne', 'langText', 'familyText', 'pageUrl']) assert.equal(m[k], card[k], k);
  assert.equal(s.typeText, 'Streaming');
  // A cache-aware streaming model: 0.6 of the published 30.0x.
  assert.equal(s.speedText, 'Very fast (18.0x speech)');
  assert.equal(m.speedText, 'Medium (12.0x speech)');
  assert.equal(m.accText, 'Very high (97%)');
  assert.match(m.ramText, /^~\d+ MB$/);
  assert.equal(m.url, 'https://huggingface.co/zed/m/resolve/main/m-Q4_K_M.gguf?download=true');
  // The note comes from recommended.json, only when its entry is for the language: M is for Russian only.
  assert.equal(s.note, 'Shows text while you speak.');
  assert.equal(m.note, '');
  assert.equal(app.recommended[2].note, '');
  assert.equal(s.langsOpen, false);
});

test('With device info, the bar is the banner speed and the device RAM; models that miss it fill the last slots', async () => {
  // The bar is Medium or better: huge fits 16 GB.
  assert.deepEqual(repos(await live('#e=0.4.0&ram=16&bench=31')), ['handy-computer/s', 'zed/huge', 'zed/m']);
  // At 10 M and F1 are Slow and huge is too big for 4 GB: only S and F2 meet the bar; the best of the rest fills.
  assert.deepEqual(repos(await live('#e=0.4.0&ram=4&bench=10')), ['handy-computer/s', 'zed/f2', 'zed/huge']);
  const app = await live('#e=0.4.0&ram=16&bench=31');
  assert.equal(app.recommended[1].speedText, 'Very fast (34.4x speech)');
  assert.match(app.recommended[1].ramText, /^Medium \(~[\d.]+ GB\)$/);
});

test('Without device info the bar is Medium or better and 1 GB of RAM or less', async () => {
  // huge has the best score but needs more than 1 GB; F2 meets the bar but scores less.
  assert.deepEqual(repos(await live('#e=0.4.0')), ['handy-computer/s', 'zed/m', 'zed/f1']);
  // Without an app link the compat file of the current app applies.
  assert.deepEqual(repos(await live('')), ['handy-computer/s', 'zed/m', 'zed/f1']);
});

test('No streaming model meets the bar: the three best that meet it; none at all gives three others', async () => {
  const slow = [asr('handy-computer/s', 3, 9, { streaming: true }), asr('zed/m', 15, 3), asr('zed/f1', 30, 6), asr('zed/f2', 50, 10)];
  const app = await load(['a-Q4_K_M.gguf'], [], '#e=0.4.0&ram=16&bench=31', [], [], slow);
  await tick();
  assert.deepEqual(repos(app), ['zed/m', 'zed/f1', 'zed/f2']);
  const none = await load(['a-Q4_K_M.gguf'], [], '', [], [], slow.slice(1));
  await tick();
  // M (9x) is Slow: it misses the bar and fills the last slot.
  assert.deepEqual(repos(none), ['zed/f1', 'zed/f2', 'zed/m']);
});

test('Only a model that lists the language covers it; no language data never counts as English', async () => {
  const none = { ...asr('zed/none', 50, 2), tags: [] };
  const ru = { ...asr('zed/ru', 50, 2, { streaming: true }), tags: ['ru', 'streaming'] };
  const app = await load(['a-Q4_K_M.gguf'], [], '#e=0.4.0', [], [], [none, ru, asr('zed/f1', 30, 6)]);
  await tick();
  assert.deepEqual(repos(app), ['zed/f1']);
});

test('Recommended cards follow the language of the app link, else of the browser; the Language filter too', async () => {
  const run = (hash, nav) => load(['a-Q4_K_M.gguf'], [], hash, [], [], liveList, 'acme/model', nav);
  const de = await run('#e=0.4.0&lang=de', { languages: ['zh-CN'] });
  await tick();
  assert.equal(de.lang, 'de');
  assert.deepEqual(repos(de), ['zed/de']);
  const br = await run('', { languages: ['de-DE'], language: 'de-DE' });
  await tick();
  assert.deepEqual(repos(br), ['zed/de']);
  assert.equal(br.lang, 'de');
  const en = await run('', { languages: ['en-US'] });
  await tick();
  assert.ok(en.recommended.length === 3 && en.recommended.every((r) => r.languages.includes('en')));
  assert.equal(en.recommended[1].langOne, 'English only');
});

test('A variant the engine cannot load, such as GigaAM v4 (zapformer), is never listed or recommended', async () => {
  // The compat file of the site, and the tags of the repositories on Hugging Face.
  const compat = JSON.parse(fs.readFileSync(path.join(__dirname, '..', '..', 'site', 'compat', 'transcribe-cpp-0.4.0.json'), 'utf8'));
  const v4 = asr('handy-computer/gigaam-v4-e2e-rnnt-gguf', 50, 2, { arch: 'gigaam', tags: ['gigaam', 'zapformer', 'rnnt', 'base_model:ai-sage/GigaAM-v4'] });
  const dev = asr('zed/GigaAM-Dev-GGUF', 50, 2, { arch: 'gigaam', tags: ['gigaam', 'gigaam-v4', 'base_model:ai-sage/GigaAM-v4'] });
  const v3 = asr('zed/gigaam-v3-e2e-rnnt-gguf', 50, 3, { arch: 'gigaam', tags: ['gigaam', 'conformer', 'base_model:ai-sage/GigaAM-v3'] });
  // A CrispASR file has its own format, though its arch name is one the engine knows.
  const crisp = asr('zed/gigaam-kk-ru-mix-gguf', 50, 2, { arch: 'gigaam', tags: ['gigaam', 'transcribe.cpp', 'crispasr'] });
  const app = await load(['a-Q4_K_M.gguf'], [], '#e=0.4.0', compat, [], [v4, dev, v3, crisp]);
  await tick();
  const ids = app.filtered.map((m) => m.id);
  assert.ok(!ids.includes(v4.id) && !ids.includes(dev.id) && !ids.includes(crisp.id));
  assert.ok(ids.includes(v3.id));
  assert.ok(!repos(app).includes(v4.id) && !repos(app).includes(dev.id) && !repos(app).includes(crisp.id));
  assert.ok(repos(app).includes(v3.id));
});

test('Without an app link the compat file of the current app hides GigaAM v4 (zapformer)', async () => {
  const compat = JSON.parse(fs.readFileSync(path.join(__dirname, '..', '..', 'site', 'compat', 'transcribe-cpp-0.4.0.json'), 'utf8'));
  const v4 = asr('handy-computer/gigaam-v4-e2e-rnnt-gguf', 50, 2, { arch: 'gigaam', tags: ['gigaam', 'zapformer', 'rnnt', 'base_model:ai-sage/GigaAM-v4'] });
  const v3 = asr('zed/gigaam-v3-e2e-rnnt-gguf', 50, 3, { arch: 'gigaam', tags: ['gigaam', 'conformer', 'base_model:ai-sage/GigaAM-v3'] });
  const app = await load(['a-Q4_K_M.gguf'], [], '', compat, [], [v4, v3]);
  await tick();
  const ids = app.filtered.map((m) => m.id);
  assert.ok(!ids.includes(v4.id) && !repos(app).includes(v4.id));
  assert.ok(ids.includes(v3.id));
  assert.equal(app.engineNote, '');
});
