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
const NONE = { e: '', ram: 0, bench: 0, lang: '' };

test('parseHash reads the app link', () => {
  assert.deepEqual(Fit.parseHash('#e=0.4.0&ram=8&bench=42'), { e: '0.4.0', ram: 8, bench: 42, lang: '' });
  assert.deepEqual(Fit.parseHash('#bench=42&ram=8&e=0.4.0'), { e: '0.4.0', ram: 8, bench: 42, lang: '' });
  assert.deepEqual(Fit.parseHash('e=1.2&ram=64&bench=9999'), { e: '1.2', ram: 64, bench: 9999, lang: '' });
  assert.deepEqual(Fit.parseHash('#e=0.4.0&ram=1&bench=1'), { e: '0.4.0', ram: 1, bench: 1, lang: '' });
});

test('parseHash leaves missing parts empty', () => {
  assert.deepEqual(Fit.parseHash('#e=0.4.0'), { e: '0.4.0', ram: 0, bench: 0, lang: '' });
  assert.deepEqual(Fit.parseHash('#e=0.4.0&ram=8'), { e: '0.4.0', ram: 8, bench: 0, lang: '' });
  assert.deepEqual(Fit.parseHash('#e=0.4.0&bench=42'), { e: '0.4.0', ram: 0, bench: 42, lang: '' });
  assert.deepEqual(Fit.parseHash('#ram=8&bench=42'), { e: '', ram: 8, bench: 42, lang: '' });
  assert.deepEqual(Fit.parseHash(''), NONE);
  assert.deepEqual(Fit.parseHash('#'), NONE);
  assert.deepEqual(Fit.parseHash('#e=&ram=&bench='), NONE);
});

test('parseHash reads the language of the app', () => {
  assert.equal(Fit.parseHash('#e=0.4.0&lang=de').lang, 'de');
  assert.equal(Fit.parseHash('#lang=zh-TW').lang, 'zh');
  assert.equal(Fit.parseHash('#lang=pt_BR').lang, 'pt');
  for (const bad of ['', 'x', 'english', '12', '-de']) assert.equal(Fit.parseHash('#lang=' + bad).lang, '', 'lang=' + bad);
});

test('userLang: the language of the app link, else the first browser language with a code', () => {
  assert.equal(Fit.userLang('de', ['en-US']), 'de');
  assert.equal(Fit.userLang('', ['zh-CN', 'en']), 'zh');
  assert.equal(Fit.userLang('', ['', 'fr-CA']), 'fr');
  assert.equal(Fit.userLang('', []), '');
  assert.equal(Fit.userLang('', undefined), '');
});

test('recommend: the first three models of the pool that cover the language; English when unknown', () => {
  const pool = JSON.parse(require('node:fs').readFileSync(require('node:path').join(__dirname, '..', '..', 'site', 'recommended.json'), 'utf8'));
  const names = (lang) => Fit.recommend(pool, lang).map((r) => r.name);
  const trio = ['Nemotron 3.5 Streaming 0.6B', 'Granite Speech 5.0 470M', 'Parakeet TDT 110M'];
  assert.deepEqual(names('en'), trio);
  assert.deepEqual(names(''), trio);
  const englishOnly = pool.filter((r) => r.languages.join() === 'en').map((r) => r.name);
  for (const lang of ['zh', 'ja', 'ko', 'yue', 'ru', 'de', 'es', 'fr', 'it', 'pt', 'nl', 'pl', 'uk', 'hi', 'ar', 'tr', 'vi', 'th']) {
    const got = Fit.recommend(pool, lang);
    assert.ok(got.length <= 3, lang);
    for (const r of got) {
      assert.ok(r.languages.includes(lang), lang + ': ' + r.name);
      assert.ok(!englishOnly.includes(r.name), lang + ': ' + r.name);
    }
  }
  assert.ok(names('zh').includes('SenseVoice Small'));
  assert.ok(names('ru').includes('GigaAM v4'));
  // Non-commercial models are recommended too.
  assert.equal(Fit.recommend(pool, 'en')[1].repo, 'handy-computer/granite-speech-5.0-470m-turboctc-nc-gguf');
  assert.deepEqual(names('de'), ['Nemotron Unified 0.6B', 'Parakeet Ultra', 'Whisper Base']);
  assert.deepEqual(names('es'), ['Nemotron Unified 0.6B', 'Parakeet Ultra', 'Whisper Tiny']);
  assert.deepEqual(names('ja'), ['Nemotron 3.5 Streaming 0.6B', 'SenseVoice Small', 'Moonshine Tiny Japanese']);
  // A language with fewer than three ruled picks is filled up to three with the most accurate models that cover it, even when they are Slow or not small.
  assert.deepEqual(names('hi'), ['Nemotron 3.5 Streaming 0.6B', 'Whisper Large v3 Turbo', 'Qwen3-ASR 0.6B']);
  assert.deepEqual(names('tr'), ['Nemotron 3.5 Streaming 0.6B', 'Whisper Large v3 Turbo', 'Whisper Medium']);
  assert.deepEqual(names('ar'), ['Nemotron 3.5 Streaming 0.6B', 'Whisper Large v3 Turbo', 'Whisper Medium']);
  assert.deepEqual(names('id'), ['Whisper Large v3 Turbo', 'Qwen3-ASR 0.6B', 'Fun-ASR MLT Nano']);
  for (const lang of ['nl', 'pl', 'ru']) assert.equal(names(lang)[2], 'GigaAM Multilingual v2', lang);
  const archs = JSON.parse(require('node:fs').readFileSync(require('node:path').join(__dirname, '..', '..', 'site', 'compat', 'transcribe-cpp-0.4.0.json'), 'utf8')).archs;
  for (const r of pool) assert.ok(archs.includes(r.arch), r.name);
  // Every language of the pool has three picks, except these: no compat model of about 1 GB or less covers them well enough (published WER 100 or more, or none).
  const short = ['am', 'as', 'bn', 'fil', 'ga', 'gu', 'ka', 'km', 'ky', 'lo', 'ml', 'mn', 'my', 'nb', 'pa', 'sd', 'sn', 'so'];
  const all = [...new Set(pool.flatMap((r) => r.languages))].filter((l) => l !== 'en');
  assert.deepEqual(all.filter((l) => Fit.recommend(pool, l).length < 3).sort(), short);
  for (const l of ['sv', 'th', 'yue', 'ms', 'ca', 'he', 'fi']) assert.equal(Fit.recommend(pool, l).length, 3, l);
  assert.ok(Fit.recommend(pool, 'de')[0].streaming);
  // "for" limits a model to some of its languages.
  assert.ok(!names('ko').includes('SenseVoice Small'));
  for (const r of pool) for (const l of r.for) assert.ok(r.languages.includes(l), r.name + ': ' + l);
  assert.deepEqual(names('th'), ['Qwen3-ASR 0.6B', 'Fun-ASR MLT Nano', 'Whisper Large v3']);
  assert.deepEqual(Fit.recommend(null, 'en'), []);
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
  assert.deepEqual(Fit.parseHash('#ram=8&ram=16'), { e: '', ram: 8, bench: 0, lang: '' });
});

test('parseHash survives hostile input', () => {
  for (const bad of [undefined, null, 42, {}, [], { toString() { throw new Error('x'); } }]) {
    assert.deepEqual(Fit.parseHash(bad), NONE);
  }
  assert.deepEqual(Fit.parseHash('#e=%E0%A4%A&ram=%&bench=%%'), NONE);
  assert.deepEqual(Fit.parseHash('#e=<script>alert(1)</script>&ram=8%00'), NONE);
  assert.deepEqual(Fit.parseHash('#__proto__=1&constructor=2&ram=8'), { e: '', ram: 8, bench: 0, lang: '' });
  assert.deepEqual(Fit.parseHash('#ram=' + '9'.repeat(100000)), NONE);
  assert.deepEqual(Fit.parseHash('#' + 'a&'.repeat(100000) + 'ram=8'), { e: '', ram: 8, bench: 0, lang: '' });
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

test('sizeClass borders are 5%, 10%, 15% and 30% of ram * 2^30', () => {
  // 20 GB: 5% = 1 GiB, 10% = 2 GiB, 15% = 3 GiB, 30% = 6 GiB.
  assert.equal(Fit.sizeClass(1 * GIB, 20), 'vsmall');
  assert.equal(Fit.sizeClass(1 * GIB + 1, 20), 'small');
  assert.equal(Fit.sizeClass(2 * GIB, 20), 'small');
  assert.equal(Fit.sizeClass(2 * GIB + 1, 20), 'medium');
  assert.equal(Fit.sizeClass(3 * GIB, 20), 'medium');
  assert.equal(Fit.sizeClass(3 * GIB + 1, 20), 'large');
  assert.equal(Fit.sizeClass(6 * GIB, 20), 'large');
  assert.equal(Fit.sizeClass(6 * GIB + 1, 20), 'too');
  // 8 GB: 15% = 1288490188.8 bytes, 30% = 2576980377.6 bytes.
  assert.equal(Fit.sizeClass(1288490188, 8), 'medium');
  assert.equal(Fit.sizeClass(1288490189, 8), 'large');
  assert.equal(Fit.sizeClass(2576980377, 8), 'large');
  assert.equal(Fit.sizeClass(2576980378, 8), 'too');
  // 4 GB: 15% = 644245094.4 bytes, 30% = 1288490188.8 bytes.
  assert.equal(Fit.sizeClass(644245094, 4), 'medium');
  assert.equal(Fit.sizeClass(644245095, 4), 'large');
  assert.equal(Fit.sizeClass(1288490188, 4), 'large');
  assert.equal(Fit.sizeClass(1288490189, 4), 'too');
  // Binary GB: whisper-large-v3-turbo Q8_0 at 8 GB is 14.2% (15.3% with 10^9).
  assert.equal(Fit.sizeClass(Fit.memoryOf(886381728), 8), 'medium');
  assert.equal(Fit.sizeClass(0, 8), '');
  assert.equal(Fit.sizeClass(1000, 0), '');
  assert.equal(Fit.sizeClass(NaN, 8), '');
  assert.equal(Fit.sizeClass(1000, '8'), '');
});

test('ramPreset is the largest RAM limit at most 30% of the device RAM', () => {
  assert.equal(Fit.ramPreset(16), '4');
  assert.equal(Fit.ramPreset(14), '4');
  assert.equal(Fit.ramPreset(13), '2');
  assert.equal(Fit.ramPreset(8), '2');
  assert.equal(Fit.ramPreset(4), '1');
  assert.equal(Fit.ramPreset(2), '0.5');
  assert.equal(Fit.ramPreset(1), '0.5');
  assert.equal(Fit.ramPreset(0), '');
  assert.equal(Fit.ramPreset(NaN), '');
});

test('ramFilter keeps models at or under the limit and hides unknown ones only when set', () => {
  assert.equal(Fit.ramFilter('', 0), true);
  assert.equal(Fit.ramFilter('0.5', GIB / 2), true);
  assert.equal(Fit.ramFilter('0.5', GIB / 2 + 1), false);
  assert.equal(Fit.ramFilter('4', 4 * GIB), true);
  assert.equal(Fit.ramFilter('4', 4 * GIB + 1), false);
  assert.equal(Fit.ramFilter('4', 0), false);
});

test('comparator orders best first, fastest and smallest RAM, unknown last', () => {
  const list = [
    { id: 'a', params: 0, speedLevel: -1, speedNeed: 0, memBytes: 0, dlSize: 0, downloads: 1 },
    { id: 'b', params: 2e9, speedLevel: 2, speedNeed: 40, memBytes: 900, dlSize: 700, downloads: 1 },
    { id: 'c', params: 2e9, speedLevel: 1, speedNeed: 20, memBytes: 800, dlSize: 800, downloads: 1 },
    { id: 'd', params: 2e9, speedLevel: 1, speedNeed: 15, memBytes: 700, dlSize: 600, downloads: 1 },
    { id: 'e', params: 5e8, speedLevel: 0, speedNeed: 5, memBytes: 300, dlSize: 200, downloads: 9 }
  ];
  const ids = (o) => list.slice().sort(Fit.comparator(o)).map((m) => m.id).join('');
  assert.equal(ids(''), 'dcbea');
  assert.equal(ids('fastest'), 'edcba');
  assert.equal(ids('ram'), 'edcba');
});

test('showingText', () => {
  assert.equal(Fit.showingText(20, 757), 'Showing 20 of 757');
  assert.equal(Fit.showingText(0, 0), 'Showing 0 of 0');
});

test('speed classes of the measured models, from the needed score', () => {
  const lvl = (params, quant, arch, streaming) =>
    Fit.speedLabel(Fit.speedLevel(Fit.benchNeeded(params, Fit.estimateSize(params, 'm-' + quant + '.gguf'), arch, streaming)));
  assert.equal(lvl(1.1e8, 'Q8_0', 'parakeet', false), 'Very fast'); // 10.1
  assert.equal(lvl(2.3e8, 'Q8_0', 'sensevoice', false), 'Fast'); // 21.1
  assert.equal(lvl(6.3e8, 'Q4_K_M', 'parakeet', false), 'Medium'); // 43.1
  assert.equal(lvl(8.1e8, 'Q8_0', 'whisper', false), 'Very slow'); // 297
  assert.equal(Fit.speedLabel(Fit.speedLevel(Fit.benchNeeded(0, 473 * 1048576, 'parakeet', true))), 'Very fast'); // 8.4
});

test('publishedSpeed: the cpu speed of the first reference device, mapped to the calibration device', () => {
  const card = (t) => ({ transcribe_cpp: t });
  // parakeet-tdt_ctc-110m: ryzen 50.03x * 0.6 = 30.0x on the device with score 27.
  assert.ok(Math.abs(Fit.publishedSpeed(card({ rtf_m4_max: { cpu: 148.56, metal: 457.5 }, rtf_ryzen_4750u: { cpu: 50.03, vulkan: 76.46 } })) - 30.018) < 1e-9);
  assert.ok(Math.abs(Fit.publishedSpeed(card({ rtf_m4_max: { cpu: 10 } })) - 2.2) < 1e-9);
  assert.ok(Math.abs(Fit.publishedSpeed(card({ rtf_m4: { cpu: 10 } })) - 2.5) < 1e-9);
  assert.ok(Math.abs(Fit.publishedSpeed(card({ rtf_m1: { cpu: 10 } })) - 4.7) < 1e-9);
  // No cpu value, an unknown device or no card: none.
  assert.equal(Fit.publishedSpeed(card({ rtf_m4_max: { metal: 2.44 } })), 0);
  assert.equal(Fit.publishedSpeed(card({ rtf_other: { cpu: 9 } })), 0);
  assert.equal(Fit.publishedSpeed(card({ rtf_ryzen_4750u: { cpu: 'x' } })), 0);
  assert.equal(Fit.publishedSpeed({}), 0);
  assert.equal(Fit.publishedSpeed(null), 0);
});

test('benchNeeded: a published speed replaces the estimate; the estimate is the fallback', () => {
  const label = (need) => Fit.speedLabel(Fit.speedLevel(need));
  const speed = (cpu) => Fit.publishedSpeed({ transcribe_cpp: { rtf_ryzen_4750u: { cpu } } });
  // 27 / 30.0 * 10 * 1.1 = 9.9: Very fast.
  const need = Fit.benchNeeded(1.1e8, 0, 'parakeet', false, speed(50.03));
  assert.ok(Math.abs(need.ok - 27 / 30.018 * 11) < 1e-9);
  assert.ok(Math.abs(need.likely - 27 / 30.018 * 3.6) < 1e-9);
  assert.equal(label(need), 'Very fast');
  // cohere-transcribe-2.0-nano (cohere_v2): estimated Very slow, published 18.93x is Medium.
  assert.equal(label(Fit.benchNeeded(4.56e8, 334728224, 'cohere_v2', false)), 'Very slow');
  assert.equal(label(Fit.benchNeeded(4.56e8, 334728224, 'cohere_v2', false, speed(18.93))), 'Medium');
  // moonshine-tiny-ja: estimated Very fast, published 27.02x is Fast.
  assert.equal(label(Fit.benchNeeded(2.7e7, 35466976, 'moonshine', false, speed(27.02))), 'Fast');
  // Streaming limits apply to a published speed too.
  assert.equal(label(Fit.benchNeeded(0, 0, 'parakeet', true, speed(10.59))), 'Very fast');
  // A published speed alone is enough; 0 falls back to the estimate.
  assert.ok(Fit.benchNeeded(0, 0, '', false, 5) !== null);
  assert.equal(Fit.benchNeeded(0, 0, '', false, 0), null);
  assert.deepEqual(Fit.benchNeeded(1.1e8, 0, 'parakeet', false, 0), Fit.benchNeeded(1.1e8, 0, 'parakeet', false));
});

test('speed class bands on the needed score', () => {
  const lvl = (ok) => Fit.speedLevel({ ok });
  assert.deepEqual([0.1, 11.9, 12, 24.9, 25, 49.9, 50, 99.9, 100, 5000].map(lvl), [0, 0, 1, 1, 2, 2, 3, 3, 4, 4]);
  assert.equal(Fit.speedLevel(null), -1);
  assert.equal(Fit.speedLabel(-1), '');
  assert.deepEqual([0, 1, 2, 3, 4].map(Fit.speedLabel), ['Very fast', 'Fast', 'Medium', 'Slow', 'Very slow']);
});

test('speed filter has at-least semantics and hides unknown classes only when set', () => {
  assert.equal(Fit.levelFilter('', -1), true);
  assert.equal(Fit.levelFilter('', 4), true);
  assert.equal(Fit.levelFilter('0', 0), true);
  assert.equal(Fit.levelFilter('0', 1), false);
  assert.equal(Fit.levelFilter('1', 0), true);
  assert.equal(Fit.levelFilter('1', 1), true);
  assert.equal(Fit.levelFilter('1', 2), false);
  assert.equal(Fit.levelFilter('3', 3), true);
  assert.equal(Fit.levelFilter('3', 4), false);
  assert.equal(Fit.levelFilter('3', -1), false);
});

test('speed preset is the slowest class whose limit the device score reaches', () => {
  assert.equal(Fit.speedPreset(0), -1);
  assert.equal(Fit.speedPreset(5), 0);
  assert.equal(Fit.speedPreset(12), 0);
  assert.equal(Fit.speedPreset(24), 0);
  assert.equal(Fit.speedPreset(25), 1);
  assert.equal(Fit.speedPreset(27), 1);
  assert.equal(Fit.speedPreset(49), 1);
  assert.equal(Fit.speedPreset(50), 2);
  assert.equal(Fit.speedPreset(99), 2);
  assert.equal(Fit.speedPreset(100), 3);
  assert.equal(Fit.speedPreset(9999), 3);
});

test('benchNeeded grows with the size and the quantization bits', () => {
  let last = 0;
  for (const params of [1e7, 1e8, 6e8, 2e9, 8e9]) {
    const n = Fit.benchNeeded(params, 0, 'whisper', false);
    assert.ok(n.ok > last && n.likely < n.ok);
    last = n.ok;
  }
  assert.ok(Fit.benchNeeded(6e8, Fit.estimateSize(6e8, 'a-Q4_K_M.gguf'), 'parakeet', false).ok <
    Fit.benchNeeded(6e8, Fit.estimateSize(6e8, 'a-F16.gguf'), 'parakeet', false).ok);
  // The size, when known, sets the cost; else the parameter count at Q8_0.
  assert.deepEqual(Fit.benchNeeded(6e8, 0, 'parakeet', false), Fit.benchNeeded(0, 6e8 * 8.7 / 8, 'parakeet', false));
  assert.equal(Fit.benchNeeded(0, 0, 'parakeet', false), null);
});

test('benchNeeded treats an unknown arch as autoregressive', () => {
  const ar = Fit.benchNeeded(6e8, 0, 'whisper', false);
  assert.deepEqual(Fit.benchNeeded(6e8, 0, 'new_arch', false), ar);
  assert.deepEqual(Fit.benchNeeded(6e8, 0, '', false), ar);
  assert.ok(Fit.benchNeeded(6e8, 0, 'parakeet', false).ok < ar.ok);
});

test('benchNeeded limits as the app colors Speed, with a 10% window', () => {
  // 1.2e9 Q8_0 parameters of parakeet run at bench / 10 x.
  const batch = Fit.benchNeeded(1.2e9, 0, 'parakeet', false);
  const stream = Fit.benchNeeded(1.2e9, 0, 'parakeet', true);
  const near = (a, b) => assert.ok(Math.abs(a - b) < 1e-9, a + ' ~ ' + b);
  near(batch.ok, 100 * 1.1); // 10x
  near(batch.likely, 40 * 0.9); // 4x
  near(stream.ok, 20 * 1.1); // 2x
  near(stream.likely, 13 * 0.9); // 1.3x
});

test('sizeText uses binary units, as the app', () => {
  assert.equal(Fit.sizeText(495831520), '473 MB');
  assert.equal(Fit.sizeText(MIB), '1 MB');
  assert.equal(Fit.sizeText(GIB), '1.00 GB');
  assert.equal(Fit.sizeText(1500000000), '1.40 GB');
});

test('bannerText with and without device data', () => {
  assert.equal(Fit.bannerText(8), 'Your device has 8 GB RAM.');
  assert.equal(Fit.bannerText(16, 27), 'Your device has 16 GB RAM, and its CPU score (27) likely needs models that are "Fast" or better.');
  assert.equal(Fit.bannerText(0), '');
});

test('card line values', () => {
  assert.deepEqual(['vsmall', 'small', 'medium', 'large', 'too', ''].map((c) => Fit.ramText(c)),
    ['Very small', 'Small', 'Medium', 'Large', 'Too big', '']);
  assert.equal(Fit.ramText('small', 0.9 * GIB), 'Small (~922 MB)');
  assert.equal(Fit.ramText('', 0.9 * GIB), '~922 MB');
  assert.equal(Fit.ramText('', 0), '');
  assert.deepEqual([0, 4, -1].map((l) => Fit.speedText(l)), ['Very fast', 'Very slow', '']);
  assert.equal(Fit.speedText(0, 36.24), 'Very fast (36.2x speech)');
  assert.equal(Fit.speedText(-1, 36.24), '');
  // A known device score scales the number; none keeps the reference number.
  assert.equal(Fit.speedText(0, 6.4, 27), 'Very fast (6.4x speech)');
  assert.equal(Fit.speedText(0, 6.4, 54), 'Very fast (12.8x speech)');
  assert.equal(Fit.speedText(0, 6.4, 14), 'Very fast (3.3x speech)');
  assert.equal(Fit.speedText(0, 6.4, 0), 'Very fast (6.4x speech)');
  assert.equal(Fit.ramText('constructor'), '');
  assert.deepEqual([0, 1, 2, 3, 4, -1, 5].map(Fit.levelClass),
    ['vsmall', 'small', 'medium', 'large', 'too', '', '']);
});

test('site.css colors the Type value in light and dark', () => {
  const css = fs.readFileSync(path.join(SITE, 'css', 'site.css'), 'utf8');
  assert.match(css, /--batch: #1565c0;[\s\S]*prefers-color-scheme: dark[\s\S]*--batch: #90caf9;/);
  assert.match(css, /--stream: #2e7d32;[\s\S]*prefers-color-scheme: dark[\s\S]*--stream: #81c784;/);
  assert.match(css, /\.lines \.stream \{ color: var\(--stream\)/);
  assert.match(css, /\.lines \.batch \{ color: var\(--batch\)/);
});

test('werOf: per-quant English WER of transcribe_cpp, else the lowest; else the mean of other languages', () => {
  const card = { transcribe_cpp: { schema_version: 2, wer_fleurs_en: { q8_0: 7.9, q4_k_m: 8.49 }, wer_fleurs_de: { q8_0: 10.33 }, rtf_m4_max: 3 } };
  assert.equal(Fit.werOf(card, null, 'Q4_K_M'), 8.49);
  assert.equal(Fit.werOf(card, null, 'Q8_0'), 7.9);
  assert.equal(Fit.werOf(card, null, ''), 7.9);
  const other = { transcribe_cpp: { wer_fleurs_vi: { q8_0: 10 }, wer_fleurs_uk: { q8_0: 20 }, cer_fleurs_ja: { q8_0: 3 } } };
  assert.equal(Fit.werOf(other, null, 'Q8_0'), 15);
  assert.equal(Fit.werOf({ transcribe_cpp: { cer_fleurs_zh: { q8_0: 6 } } }, null, ''), 6);
  assert.equal(Fit.werOf({ license: 'mit' }, null, ''), 0);
  assert.equal(Fit.werOf(null, null, ''), 0);
  assert.equal(Fit.werOf({ transcribe_cpp: { wer_fleurs_en: 'x' } }, 'bad', ''), 0);
});

test('werOf: lowest English WER of model-index, else the mean of the others', () => {
  const index = [{ results: [
    { dataset: { name: 'LibriSpeech (other)', args: { language: 'en' } }, metrics: [{ type: 'wer', value: 5.2 }] },
    { dataset: { name: 'LibriSpeech (clean)', args: { language: 'en' } }, metrics: [{ type: 'wer', value: 2.4 }, { type: 'cer', value: 1 }] },
    { dataset: { name: 'MLS', config: 'de' }, metrics: [{ type: 'wer', value: 9 }] }
  ] }];
  assert.equal(Fit.werOf(null, index, ''), 2.4);
  const named = [{ results: [{ dataset: { name: 'FLEURS (English)', config: 'en_us' }, metrics: [{ type: 'wer', value: 7.91 }] },
    { dataset: { name: 'FLEURS (Spanish)', config: 'es_419' }, metrics: [{ type: 'wer', value: 4.11 }] }] }];
  assert.equal(Fit.werOf(null, named, ''), 7.91);
  assert.equal(Fit.werOf(null, [{ results: [{ dataset: { config: 'de' }, metrics: [{ type: 'WER', value: 4 }, { type: 'wer', value: 6 }] }] }], ''), 5);
  // The card values come first in the list of English values.
  assert.equal(Fit.werOf({ transcribe_cpp: { wer_fleurs_en: { q8_0: 3 } } }, index, ''), 2.4);
});

test('accuracy bands and text', () => {
  const label = (w, est) => Fit.accuracyText(Fit.accuracyLevel(w), est, w);
  assert.equal(label(4.99), 'Very high (95%)');
  assert.equal(label(4.2), 'Very high (96%)');
  assert.equal(label(5), 'High (95%)');
  assert.equal(label(7.9), 'High (92%)');
  assert.equal(label(11.9), 'Medium (88%)');
  assert.equal(label(19.9), 'Fair (80%)');
  assert.equal(label(20), 'Low (80%)');
  assert.equal(label(6, true), 'High (est.)');
  assert.equal(Fit.accuracyText(1), 'High');
  assert.equal(Fit.accuracyLevel(0), -1);
  assert.equal(label(0), '');
});

test('estimateWer: falls with more parameters, rises a little for Q4 and less', () => {
  const refs = [{ params: 1e9, wer: 4 }, { params: 1e8, wer: 8 }, { params: 0, wer: 99 }, { params: 1e9, wer: 0 }];
  const q8 = Fit.estimateWer(1e9, 'Q8_0', refs);
  // Median of 4 * 1e9^0.3 and 8 * 1e8^0.3.
  const c = (4 * Math.pow(1e9, 0.3) + 8 * Math.pow(1e8, 0.3)) / 2;
  assert.ok(Math.abs(q8 - c * Math.pow(1e9, -0.3)) < 1e-9);
  assert.ok(Fit.estimateWer(1e8, 'Q8_0', refs) > q8);
  assert.ok(Math.abs(Fit.estimateWer(1e9, 'Q4_K_M', refs) / q8 - 1.07) < 1e-9);
  assert.ok(Math.abs(Fit.estimateWer(1e9, 'IQ4_XS', refs) / q8 - 1.07) < 1e-9);
  assert.equal(Fit.estimateWer(1e9, 'F16', refs), q8);
  assert.equal(Fit.estimateWer(0, 'Q8_0', refs), 0);
  assert.equal(Fit.estimateWer(1e9, 'Q8_0', []), 0);
});

test('comparator: best first breaks a parameter tie by lower WER before speed', () => {
  const list = [
    { id: 'a', params: 1e9, accWer: 6, speedLevel: 0, dlSize: 1, downloads: 1 },
    { id: 'b', params: 1e9, accWer: 4, speedLevel: 3, dlSize: 1, downloads: 1 },
    { id: 'c', params: 1e9, accWer: 0, speedLevel: 0, dlSize: 1, downloads: 1 }
  ];
  assert.equal(list.sort(Fit.comparator('')).map((m) => m.id).join(''), 'bac');
});
