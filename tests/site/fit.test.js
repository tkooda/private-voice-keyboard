// Tests of site/js/fit.js. Run from the repo root: node --test tests/
'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const Fit = require('../../site/js/fit.js');

const SITE = path.join(__dirname, '..', '..', 'site');
const GIB = 1073741824;
const MIB = 1048576;
const NONE = { e: '', ram: 0, bench: 0 };

test('parseHash reads the app link', () => {
  assert.deepEqual(Fit.parseHash('#e=0.4.0&ram=8&bench=42'), { e: '0.4.0', ram: 8, bench: 42 });
  assert.deepEqual(Fit.parseHash('#bench=42&ram=8&e=0.4.0'), { e: '0.4.0', ram: 8, bench: 42 });
  assert.deepEqual(Fit.parseHash('e=1.2&ram=64&bench=9999'), { e: '1.2', ram: 64, bench: 9999 });
  assert.deepEqual(Fit.parseHash('#e=0.4.0&ram=1&bench=1'), { e: '0.4.0', ram: 1, bench: 1 });
});

test('parseHash leaves missing parts empty', () => {
  assert.deepEqual(Fit.parseHash('#e=0.4.0'), { e: '0.4.0', ram: 0, bench: 0 });
  assert.deepEqual(Fit.parseHash('#e=0.4.0&ram=8'), { e: '0.4.0', ram: 8, bench: 0 });
  assert.deepEqual(Fit.parseHash('#e=0.4.0&bench=42'), { e: '0.4.0', ram: 0, bench: 42 });
  assert.deepEqual(Fit.parseHash('#ram=8&bench=42'), { e: '', ram: 8, bench: 42 });
  assert.deepEqual(Fit.parseHash(''), NONE);
  assert.deepEqual(Fit.parseHash('#'), NONE);
  assert.deepEqual(Fit.parseHash('#e=&ram=&bench='), NONE);
});

test('parseHash ignores garbage', () => {
  for (const bad of ['0', '65', '-1', '8.5', '1e1', '0x8', ' 8', '+8', '8 ', 'abc', '\uff18', '99999']) {
    assert.equal(Fit.parseHash('#ram=' + encodeURIComponent(bad)).ram, 0, 'ram=' + bad);
  }
  for (const bad of ['0', '10000', '-5', '4.2', 'NaN', 'Infinity', '42abc']) {
    assert.equal(Fit.parseHash('#bench=' + encodeURIComponent(bad)).bench, 0, 'bench=' + bad);
  }
  for (const bad of ['abc', '.4', '0.4.', '0..4', '1.2.3.4.5', '12345', 'v0.4.0', '0.4.0-rc1', '0.4.0/../x', '../compat']) {
    assert.equal(Fit.parseHash('#e=' + encodeURIComponent(bad)).e, '', 'e=' + bad);
  }
  assert.deepEqual(Fit.parseHash('#E=0.4.0&RAM=8&Bench=42'), NONE);
  assert.equal(Fit.parseHash('#e=0.4.0&ram=8&bench=42&x=1').bench, 42);
  assert.deepEqual(Fit.parseHash('#ram=8&ram=16'), { e: '', ram: 8, bench: 0 });
});

test('parseHash survives hostile input', () => {
  for (const bad of [undefined, null, 42, {}, [], { toString() { throw new Error('x'); } }]) {
    assert.deepEqual(Fit.parseHash(bad), NONE);
  }
  assert.deepEqual(Fit.parseHash('#e=%E0%A4%A&ram=%&bench=%%'), NONE);
  assert.deepEqual(Fit.parseHash('#e=<script>alert(1)</script>&ram=8%00'), NONE);
  assert.deepEqual(Fit.parseHash('#__proto__=1&constructor=2&ram=8'), { e: '', ram: 8, bench: 0 });
  assert.deepEqual(Fit.parseHash('#ram=' + '9'.repeat(100000)), NONE);
  assert.deepEqual(Fit.parseHash('#' + 'a&'.repeat(100000) + 'ram=8'), { e: '', ram: 8, bench: 0 });
  assert.equal(Fit.parseHash('#ram=%38').ram, 8);
});

test('engineName names the compat file of the engine', () => {
  assert.equal(Fit.engineName('0.4.0'), 'transcribe-cpp-0.4.0');
  assert.equal(Fit.engineName(Fit.parseHash('#e=0.4.0').e), 'transcribe-cpp-0.4.0');
  for (const bad of ['', 'abc', '../x', '0.4.0/x', undefined, null, 4]) {
    assert.equal(Fit.engineName(bad), '');
  }
  const file = path.join(SITE, 'compat', Fit.engineName('0.4.0') + '.json');
  assert.equal(JSON.parse(fs.readFileSync(file, 'utf8')).engine, 'transcribe-cpp-0.4.0');
});

test('quantOf finds the label in a file name', () => {
  assert.equal(Fit.quantOf('parakeet-tdt-0.6b-v3-Q4_K_M.gguf'), 'Q4_K_M');
  assert.equal(Fit.quantOf('whisper-large-v3-turbo-q8_0.gguf'), 'Q8_0');
  assert.equal(Fit.quantOf('dir/model_Q5_K_S.gguf'), 'Q5_K_S');
  assert.equal(Fit.quantOf('model.F16.gguf'), 'F16');
  assert.equal(Fit.quantOf('model-bf16.gguf'), 'BF16');
  assert.equal(Fit.quantOf('model-fp32.gguf'), 'FP32');
  assert.equal(Fit.quantOf('model.gguf'), '');
  assert.equal(Fit.quantOf('modelQ4_K_M.gguf'), '');
  assert.equal(Fit.quantOf('model-IQ4_XS.gguf'), '');
  assert.equal(Fit.quantOf(null), '');
  assert.equal(Fit.quantOf(42), '');
});

test('estimateSize uses the bits per weight of the label', () => {
  assert.equal(Fit.estimateSize(1e9, 'x-Q4_K_M.gguf'), 812500000);
  assert.equal(Fit.estimateSize(1e9, 'x-Q8_0.gguf'), 1087500000);
  assert.equal(Fit.estimateSize(1e9, 'x-f16.gguf'), 2e9);
  assert.equal(Fit.estimateSize(1e9, 'x-F32.gguf'), 4e9);
  assert.equal(Fit.estimateSize(1e9, 'x.gguf'), 0);
  for (const bad of [0, -1, NaN, Infinity, '1000', null, undefined]) {
    assert.equal(Fit.estimateSize(bad, 'x-Q4_K_M.gguf'), 0);
  }
  // Within 10% of a curated file: Parakeet TDT 0.6B v3 Q4_K_M, 485425504 bytes.
  const est = Fit.estimateSize(6e8, 'parakeet-tdt-0.6b-v3-Q4_K_M.gguf');
  assert.ok(Math.abs(est - 485425504) / 485425504 < 0.1, String(est));
});

test('memoryOf is 1.2 times the size + 150 MB', () => {
  assert.equal(Fit.memoryOf(1000), 1200 + 150 * MIB);
  assert.equal(Fit.memoryOf(5 * GIB), 6 * GIB + 150 * MIB);
  for (const bad of [0, -1, NaN, Infinity, '1000', null, undefined]) {
    assert.equal(Fit.memoryOf(bad), 0);
  }
});

test('sizeClass borders are 15% and 30% of ram * 2^30', () => {
  // 8 GB: 15% = 1288490188.8 bytes, 30% = 2576980377.6 bytes.
  assert.equal(Fit.sizeClass(1288490188, 8), 'ok');
  assert.equal(Fit.sizeClass(1288490189, 8), 'likely');
  assert.equal(Fit.sizeClass(2576980377, 8), 'likely');
  assert.equal(Fit.sizeClass(2576980378, 8), 'too');
  // 4 GB: 15% = 644245094.4 bytes, 30% = 1288490188.8 bytes.
  assert.equal(Fit.sizeClass(644245094, 4), 'ok');
  assert.equal(Fit.sizeClass(644245095, 4), 'likely');
  assert.equal(Fit.sizeClass(1288490188, 4), 'likely');
  assert.equal(Fit.sizeClass(1288490189, 4), 'too');
  // 20 GB: 15% is exactly 3 GiB.
  assert.equal(Fit.sizeClass(3 * GIB, 20), 'ok');
  assert.equal(Fit.sizeClass(3 * GIB + 1, 20), 'likely');
  // Binary GB: whisper-large-v3-turbo Q8_0 at 8 GB is 14.2% (15.3% with 10^9).
  assert.equal(Fit.sizeClass(Fit.memoryOf(886381728), 8), 'ok');
  assert.equal(Fit.sizeClass(0, 8), '');
  assert.equal(Fit.sizeClass(1000, 0), '');
  assert.equal(Fit.sizeClass(NaN, 8), '');
  assert.equal(Fit.sizeClass(1000, '8'), '');
});

test('Fits my device hides only models that are too big', () => {
  assert.equal(Fit.fitsFilter(true, 'too'), false);
  assert.equal(Fit.fitsFilter(true, 'likely'), true);
  assert.equal(Fit.fitsFilter(true, 'ok'), true);
  assert.equal(Fit.fitsFilter(true, ''), true);
  assert.equal(Fit.fitsFilter(false, 'too'), true);
});

test('rank puts the best fit first', () => {
  assert.equal(Fit.rank('ok', ''), 0);
  assert.equal(Fit.rank('ok', 'ok'), 0);
  assert.equal(Fit.rank('likely', ''), 1);
  assert.equal(Fit.rank('ok', 'likely'), 1);
  assert.equal(Fit.rank('likely', 'likely'), 1);
  assert.equal(Fit.rank('', ''), 2);
  assert.equal(Fit.rank('', 'likely'), 2);
  assert.equal(Fit.rank('too', ''), 3);
  assert.equal(Fit.rank('ok', 'too'), 3);
  assert.equal(Fit.rank('', 'too'), 3);
});

test('byFit orders by rank, then downloads', () => {
  const list = [
    { id: 'a', rank: 3, downloads: 900 },
    { id: 'b', rank: 0, downloads: 10 },
    { id: 'c', rank: 1, downloads: 500 },
    { id: 'd', rank: 0, downloads: 70 },
    { id: 'e', rank: 2, downloads: 1000 }
  ];
  assert.deepEqual(list.sort(Fit.byFit).map((m) => m.id), ['d', 'b', 'c', 'e', 'a']);
});

test('showingText', () => {
  assert.equal(Fit.showingText(20, 757), 'Showing 20 of 757');
  assert.equal(Fit.showingText(0, 0), 'Showing 0 of 0');
});

test('speedClass is empty without calibration data', () => {
  for (const cal of [undefined, null, 'x', {}, { bench: 42 }, { bench: 42, models: [] },
    { bench: 0, models: [{ params: 6e8, x: 10 }] }, { bench: 42, models: [null, { params: 6e8 }, { x: 10 }, { params: -1, x: 10 }] }]) {
    assert.equal(Fit.speedClass(6e8, false, 42, cal), '');
  }
  const shipped = JSON.parse(fs.readFileSync(path.join(SITE, 'compat', 'transcribe-cpp-0.4.0.json'), 'utf8'));
});

test('speedClass with the shipped calibration, device score 27', () => {
  const shipped = JSON.parse(fs.readFileSync(path.join(SITE, 'compat', 'transcribe-cpp-0.4.0.json'), 'utf8'));
  const c = (params, streaming) => Fit.speedClass(params, streaming, 27, shipped.speed);
  assert.equal(c(1.1e8, false), 'ok');
  assert.equal(c(2.3e8, false), 'ok');
  assert.equal(c(6.3e8, false), 'likely');
  assert.equal(c(6.3e8, true), 'ok');
  assert.equal(c(8.1e8, false), 'likely');
  assert.equal(c(3e9, false), 'too');
});

test('speedClass with calibration data', () => {
  // A 600M model runs at 10x on a device with score 40.
  const cal = { bench: 40, models: [{ params: 6e8, x: 10 }] };
  assert.equal(Fit.speedClass(6e8, false, 40, cal), 'ok');
  assert.equal(Fit.speedClass(6e8, false, 20, cal), 'likely');
  assert.equal(Fit.speedClass(6e8, false, 12, cal), 'too');
  assert.equal(Fit.speedClass(6e8, true, 12, cal), 'ok');
  assert.equal(Fit.speedClass(6e8, true, 6, cal), 'likely');
  assert.equal(Fit.speedClass(6e8, true, 4, cal), 'too');
  // Twice the parameters, half the speed.
  assert.equal(Fit.speedClass(12e8, false, 40, cal), 'likely');
  assert.equal(Fit.speedClass(3e8, false, 20, cal), 'ok');
  // Two points average: 600M at 12x and 300M at 16x give 600M at 10x.
  const two = { bench: 40, models: [{ params: 6e8, x: 12 }, { params: 3e8, x: 16 }] };
  assert.equal(Fit.speedClass(6e8, false, 40, two), 'ok');
  assert.equal(Fit.speedClass(6e8, false, 39, two), 'likely');
  // No device score or no parameter count.
  assert.equal(Fit.speedClass(6e8, false, 0, cal), '');
  assert.equal(Fit.speedClass(0, false, 40, cal), '');
});

test('sizeText uses binary units, as the app', () => {
  assert.equal(Fit.sizeText(495831520), '473 MB');
  assert.equal(Fit.sizeText(MIB), '1 MB');
  assert.equal(Fit.sizeText(GIB), '1.00 GB');
  assert.equal(Fit.sizeText(1500000000), '1.40 GB');
});

test('bannerText with and without device data', () => {
  assert.equal(Fit.bannerText(8), 'Your device: 8 GB memory. Filters for your device are on.');
  assert.equal(Fit.bannerText(8, 'Fast'), 'Your device: 8 GB memory, speed Fast. Filters for your device are on.');
  assert.equal(Fit.bannerText(0), '');
  assert.equal(Fit.bannerText(0, 'Fast'), '');
});

test('relSpeed borders are 250 MB and 1 GB of size, half for streaming', () => {
  assert.equal(Fit.relSpeed(0, 250 * MIB - 1, false), 'fastest');
  assert.equal(Fit.relSpeed(0, 250 * MIB, false), 'fast');
  assert.equal(Fit.relSpeed(0, GIB - 1, false), 'fast');
  assert.equal(Fit.relSpeed(0, GIB, false), 'slower');
  assert.equal(Fit.relSpeed(0, 499 * MIB, true), 'fastest');
  assert.equal(Fit.relSpeed(0, GIB, true), 'fast');
  assert.equal(Fit.relSpeed(0, 2 * GIB, true), 'slower');
  // The size wins over the parameter count; without a size, params at Q4_K_M.
  assert.equal(Fit.relSpeed(3e9, 100 * MIB, false), 'fastest');
  assert.equal(Fit.relSpeed(2e8, 0, false), 'fastest');
  assert.equal(Fit.relSpeed(6e8, 0, false), 'fast');
  assert.equal(Fit.relSpeed(6e8, 0, true), 'fastest');
  assert.equal(Fit.relSpeed(2e9, 0, false), 'slower');
  assert.equal(Fit.relSpeed(0, 0, false), '');
  assert.equal(Fit.relSpeed(NaN, -1, true), '');
});

test('pill texts', () => {
  assert.deepEqual(['ok', 'likely', 'too', ''].map(Fit.sizePill), ['Size OK', 'Likely too big', 'Too big', '']);
  assert.deepEqual(['ok', 'likely', 'too', ''].map(Fit.speedPill), ['Speed OK', 'Likely too slow', 'Too slow', '']);
  assert.equal(Fit.sizePill('constructor'), '');
  assert.equal(Fit.speedPill(undefined), '');
  assert.deepEqual(['fastest', 'fast', 'slower', ''].map(Fit.relSpeedPill), ['Fastest', 'Fast', 'Slower', '']);
  assert.equal(Fit.relSpeedPill('constructor'), '');
});
