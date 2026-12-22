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
const entry = (name, size) => ({ type: 'file', path: name, size, lfs: { oid: 'sha-' + name } });

// The models component with one repository: names = its .gguf files in
// repository order, tree = what the file tree call of the API returns.
async function load(names, tree) {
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
    location: { hash: '', search: '' },
    localStorage: { getItem: () => null, setItem: () => {} },
    document: { addEventListener: (type, fn) => { alpineInit = fn; } },
    window: { Alpine: { data: (name, fn) => { make = fn; } } },
    fetch: (url) => reply(/\/tree\/main/.test(url) ? tree : /\/api\/models\?/.test(url) ? [repo] : [])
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

test('Files lists each file once, the file that Download gives first and marked, not the smallest of several Q4_K_M files', async () => {
  const app = await load(
    ['a-Q4_K_M.gguf', 'b-Q4_K_M.gguf', 'c-Q8_0.gguf'],
    [entry('a-Q4_K_M.gguf', 900), entry('b-Q4_K_M.gguf', 400), entry('c-Q8_0.gguf', 700)]
  );
  const m = app.all[0];
  assert.equal(m.file, 'a-Q4_K_M.gguf');
  await openFiles(app, m);
  assert.equal(m.rec.path, 'a-Q4_K_M.gguf');
  assert.equal(m.rec.url, m.fileUrl);
  assert.equal(m.rec.sha256, 'sha-a-Q4_K_M.gguf');
  assert.equal(m.files.map((f) => f.path).join(), 'a-Q4_K_M.gguf,b-Q4_K_M.gguf,c-Q8_0.gguf');
  assert.equal(m.files.map((f) => f.label).join(), 'Recommended,,');
  assert.equal(new Set(m.files.map((f) => f.path)).size, m.files.length);
  assert.equal(m.error, '');
});

test('Files picks from its own tree when the tree lacks the file that Download gives', async () => {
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
