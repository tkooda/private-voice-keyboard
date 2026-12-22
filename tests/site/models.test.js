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
async function load(names, tree, hash = '', compat = [], rec = [], extra = []) {
  let alpineInit;
  let make;
  const repo = {
    id: 'acme/model',
    tags: ['license:mit'],
    gguf: { architecture: 'whisper', total: 6e8 },
    siblings: names.map((rfilename) => ({ rfilename })),
    downloads: 1
  };
  vm.runInNewContext(SOURCE, {
    Fit,
    URLSearchParams,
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
  await openFiles(app, m);
  assert.equal(m.rec.path, 'a-Q4_K_M.gguf');
  assert.equal(m.files.map((f) => f.path).join(), 'd-Q2_K.gguf,b-Q4_K_M.gguf,c-Q8_0.gguf');
  assert.equal(m.mainText, 'Balanced - Q4_K_M - ' + Fit.sizeText(900));
  assert.equal(m.files[0].text, 'Smallest, fastest - Q2_K - ' + Fit.sizeText(300));
  assert.equal(m.files[1].text, 'Balanced - Q4_K_M - ' + Fit.sizeText(400));
  assert.equal(m.files[2].text, 'Most accurate, slowest - Q8_0 - ' + Fit.sizeText(1700));
  assert.equal(m.error, '');
});

test('Labels: smallest, largest, single file, IQ and unknown quant', async () => {
  const two = (await load(['a-Q4_K_M.gguf', 'b-Q8_0.gguf'], [entry('a-Q4_K_M.gguf', 900), entry('b-Q8_0.gguf', 1700)])).all[0];
  // Before the files load, the label uses the estimates of the file names.
  assert.match(two.mainText, /^Smallest, fastest - Q4_K_M - ~/);
  const big = (await load(['a-Q8_0.gguf', 'b-Q2_K.gguf'], [])).all[0];
  assert.match(big.mainText, /^Most accurate, slowest - Q8_0 - ~/);
  const one = (await load(['a-IQ4_XS.gguf'], [])).all[0];
  assert.equal(one.mainText, 'IQ4_XS');
  const none = (await load(['model.gguf'], [])).all[0];
  assert.equal(none.mainText, '');
});

test('Other sizes picks from its own tree when the tree lacks the file that Download gives', async () => {
  const app = await load(['a-Q4_K_M.gguf', 'b-Q8_0.gguf'], [entry('b-Q8_0.gguf', 700), entry('c.gguf', 300)]);
  const m = app.all[0];
  assert.equal(m.file, 'a-Q4_K_M.gguf');
  await openFiles(app, m);
  assert.equal(m.rec.path, 'b-Q8_0.gguf');
  assert.equal(m.error, '');
});

test('A card shows a size text, and Files only for a model with 2 or more files', async () => {
  const one = (await load(['a-Q4_K_M.gguf'], [])).all[0];
  assert.equal(one.showFiles, false);
  assert.equal(one.sizeText, '~' + Fit.sizeText(Fit.estimateSize(6e8, 'a-Q4_K_M.gguf')));
  assert.ok(one.sizeText);
  const two = (await load(['a-Q4_K_M.gguf', 'b-Q8_0.gguf'], [])).all[0];
  assert.equal(two.showFiles, true);
});

test('The size text of a card becomes the exact size of the file behind Download', async () => {
  const app = await load(['a-Q4_K_M.gguf', 'b-Q8_0.gguf'], [entry('a-Q4_K_M.gguf', 900), entry('b-Q8_0.gguf', 700)]);
  const m = app.all[0];
  await openFiles(app, m);
  assert.equal(m.sizeText, Fit.sizeText(900));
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
  assert.equal(m.sizeText, Fit.sizeText(900e6));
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
  assert.equal(app.banner, 'Your device has 8 GB RAM, and its CPU score (42) likely needs models that are "Fast" or better.');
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
  assert.match(m.sizePill, /^RAM: ~\d+ MB$/);
  const known = (await load(['a-Q4_K_M.gguf'], [], '#ram=8')).all[0];
  assert.match(known.sizePill, /^RAM: Small \(0\.\d GB\)$/);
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

test('A card shows the speed class pill, and the Model speed filter is at-least', async () => {
  const app = await load(['a-Q4_K_M.gguf'], []); // 6e8 whisper Q4_K_M: needs about 233
  const m = app.all[0];
  assert.equal(m.speedLevel, 4);
  assert.equal(m.speedPill, 'Speed: Very slow');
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

test('With a device score, the Model speed filter is preset and cards show no per-device speed pill', async () => {
  const cal = { archs: ['whisper'] };
  const app = await load(['a-Q4_K_M.gguf'], [], '#e=0.4.0&ram=16&bench=27', cal);
  assert.equal(app.speed, '1');
  assert.equal(app.banner, 'Your device has 16 GB RAM, and its CPU score (27) likely needs models that are "Fast" or better.');
  assert.equal(app.all[0].speedCls, 'too');
  assert.equal(app.all[0].speedPill, 'Speed: Very slow');
  const none = await load(['a-Q4_K_M.gguf'], [], '#e=0.4.0&ram=16', cal);
  assert.equal(none.speed, '');
});

test('Recommended cards show Streaming, Speed and RAM pills; RAM amount when the device RAM is unknown', async () => {
  const list = JSON.parse(fs.readFileSync(path.join(__dirname, '..', '..', 'site', 'recommended.json'), 'utf8'));
  assert.deepEqual(list.map((r) => r.name), ['Nemotron 3.5 Streaming 0.6B', 'SenseVoice Small', 'Parakeet TDT 110M']);
  const unknown = await load(['a-Q4_K_M.gguf'], [], '', [], list);
  const [n, s, p] = unknown.recommended;
  assert.equal(n.streamPill, 'Streaming');
  assert.equal(s.streamPill, '');
  assert.match(n.sizePill, /^RAM: ~\d+ MB$/);
  assert.equal(p.speedPill, 'Speed: Very fast');
  assert.equal(p.speedCls, 'vsmall');
  assert.match(n.speedPill, /^Speed: /);
  const known = await load(['a-Q4_K_M.gguf'], [], '#e=0.4.0&ram=8', [], list);
  assert.match(known.recommended[2].sizePill, /^RAM: Very small \(0\.\d GB\)$/);
});

const copy = (id, downloads, file = 'm-Q4_K_M.gguf', total = 6e8) => ({
  id,
  tags: ['license:mit'],
  gguf: { architecture: 'whisper', total },
  siblings: [{ rfilename: file }],
  downloads
});

test('Copies of one repository name from other owners give one card, the official one', async () => {
  const app = await load(['m-Q4_K_M.gguf'], [], '', [], [], [copy('handy-computer/Model', 1), copy('zed/model', 99), copy('acme/other', 5, 'o-Q4_K_M.gguf')]);
  assert.equal(app.all.length, 2);
  const m = app.all.find((x) => x.id.toLowerCase().endsWith('/model'));
  assert.equal(m.id, 'handy-computer/Model');
  assert.equal(m.others.map((o) => o.owner).join(), 'acme,zed');
  assert.equal(m.others[0].url, 'https://huggingface.co/acme/model');
  assert.equal(m.hasOthers, true);
  assert.equal(app.all.find((x) => x.id === 'acme/other').hasOthers, false);
});

test('Copies under other repository names with the same arch, parameters and main file give one card', async () => {
  const app = await load(['m-Q4_K_M.gguf'], [], '', [], [], [
    copy('zed/m-gguf', 3, 'z-Q4_K_M.gguf'), copy('handy-computer/m-gguf', 1),
    copy('xix3r/voxix-m-gguf', 9, 'sub/M-Q4_K_M.gguf'), copy('acme/big', 5, 'm-Q4_K_M.gguf', 9e8)
  ]);
  // acme/model and xix3r share the file with handy-computer, zed shares the
  // name, so handy-computer joins two groups into one.
  assert.equal(app.all.map((x) => x.id).sort().join(), 'acme/big,handy-computer/m-gguf');
  const m = app.all.find((x) => x.id === 'handy-computer/m-gguf');
  assert.equal(m.others.map((o) => o.owner).sort().join(), 'acme,xix3r,zed');
});

test('Without an official copy, the copy with more downloads stays', async () => {
  const app = await load(['m-Q4_K_M.gguf'], [], '', [], [], [copy('zed/model', 99)]);
  assert.equal(app.all.length, 1);
  assert.equal(app.all[0].id, 'zed/model');
  assert.equal(app.all[0].others.map((o) => o.owner).join(), 'acme');
});
