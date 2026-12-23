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

// A candidate of pickLive: speed and accuracy class indexes (0 = best), size class, memory, streaming, WER.
const cand = (name, speedLevel, accLevel, o = {}) => ({ name, speedLevel, accLevel, xSpeech: 50 / (speedLevel + 1), ramCls: 'small', memBytes: 500 * MIB, streaming: false, wer: accLevel + 3, est: false, ...o });
const picked = (cands, ram, bench) => Fit.pickLive(cands, ram, bench).map((c) => c.name);

test('meetsBar: Medium or better and the RAM class; without a device at most 1 GB', () => {
  const c = (speedLevel, o) => cand('x', speedLevel, 0, o);
  assert.equal(Fit.meetsBar(c(2), 16, 31), true);
  assert.equal(Fit.meetsBar(c(3), 16, 31), false);
  assert.equal(Fit.meetsBar(c(0), 4, 10), true);
  assert.equal(Fit.meetsBar(c(0, { ramCls: 'too' }), 4, 10), false);
  assert.equal(Fit.meetsBar(c(0, { ramCls: '' }), 4, 10), false);
  assert.equal(Fit.meetsBar(c(-1), 16, 31), false);
  // No device: Medium or better, and 1 GB of memory or less.
  assert.equal(Fit.meetsBar(c(2), 0, 0), true);
  assert.equal(Fit.meetsBar(c(3), 0, 0), false);
  assert.equal(Fit.meetsBar(c(2, { memBytes: GIB }), 0, 0), true);
  assert.equal(Fit.meetsBar(c(2, { memBytes: GIB + 1 }), 0, 0), false);
  assert.equal(Fit.meetsBar(c(2, { memBytes: 0, ramCls: 'too' }), 0, 0), false);
  // One part known: that part from the device, the other part as without a device.
  assert.equal(Fit.meetsBar(c(2, { memBytes: GIB + 1, ramCls: 'too' }), 0, 31), false);
  assert.equal(Fit.meetsBar(c(2, { ramCls: 'too' }), 16, 0), false);
  assert.equal(Fit.meetsBar(c(2), 16, 0), true);
});

// A candidate of pickLive from real values: accuracy %, x speech, RAM MB.
const live = (name, acc, x, mb, o = {}) => {
  const streaming = !!o.streaming;
  return { name, streaming, wer: 100 - acc, xSpeech: x, memBytes: mb * MIB, speedLevel: Fit.speedLevel(x, streaming), ramCls: 'small', published: true, est: false, ...o };
};

test('liveScore: 0.6 accuracy from 90%, 0.3 log speed from Slow to Very fast, 0.1 RAM under 1500 MB', () => {
  const near = (a, b) => assert.ok(Math.abs(a - b) < 1e-9, a + ' ~ ' + b);
  near(Fit.liveScore(live('a', 99, 30, 0.001)), 0.6 * 0.9 + 0.3 + 0.1 * (1 - 0.001 / 1500));
  near(Fit.liveScore(live('a', 95, 4, 750)), 0.6 * 0.5 + 0 + 0.1 * 0.5);
  // The speed is on a log scale between the band ends of its type.
  near(Fit.liveScore(live('a', 90, Math.sqrt(4 * 30), 1500)), 0.3 * 0.5);
  near(Fit.liveScore(live('s', 90, Math.sqrt(1.3 * 6), 1500, { streaming: true })), 0.3 * 0.5);
  // Clamped to 0..1; unknown values give 0.
  near(Fit.liveScore(live('a', 80, 100, 3000)), 0.3);
  near(Fit.liveScore({ wer: 0, xSpeech: 0, memBytes: 0 }), 0);
});

test('pickLive ranks by score, then less RAM, then the lower WER, then the faster model', () => {
  assert.deepEqual(picked([live('a', 93, 12, 500), live('b', 97, 12, 500), live('c', 95, 12, 500)], 0, 0), ['b', 'c', 'a']);
  // Accuracy weighs more than speed: 3 points of accuracy beat 12x vs 30x.
  assert.deepEqual(picked([live('fast', 94, 30, 500), live('acc', 97, 12, 500)], 0, 0), ['acc', 'fast']);
  // Ties: less RAM, then lower WER, then faster.
  // Clamped parts give equal scores (0.3): less RAM, then lower WER, then faster.
  assert.deepEqual(picked([live('big', 85, 40, 2000), live('small', 80, 40, 1600)], 0, 0), ['small', 'big']);
  assert.deepEqual(picked([live('a', 80, 40, 1600), live('b', 85, 40, 1600)], 0, 0), ['b', 'a']);
  assert.deepEqual(picked([live('a', 85, 40, 1600), live('b', 85, 50, 1600)], 0, 0), ['b', 'a']);
  assert.deepEqual(picked([], 0, 0), []);
  assert.deepEqual(picked(null, 0, 0), []);
});

test('pickLive: slot 1 is the best streaming model only at 90% or more and over the bar; else the best model', () => {
  const b1 = live('b1', 97, 30, 500);
  const b2 = live('b2', 96, 30, 500);
  // The best streaming model is first even with a lower score.
  assert.deepEqual(picked([b1, b2, live('s', 92, 6, 500, { streaming: true })], 16, 31), ['s', 'b1', 'b2']);
  // Under 90%: no streaming slot, the order is by score.
  assert.deepEqual(picked([b1, b2, live('s', 85, 6, 500, { streaming: true })], 16, 31), ['b1', 'b2', 's']);
  // Only the best streaming model counts: a worse one at 90% or more does not take the slot.
  assert.deepEqual(picked([b1, b2, live('s1', 89, 20, 500, { streaming: true }), live('s2', 91, 2, 500, { streaming: true })], 16, 31), ['b1', 'b2', 's1']);
  // A streaming model under the bar (Slow) does not take the slot.
  assert.deepEqual(picked([b1, b2, live('s', 99, 1.5, 500, { streaming: true })], 16, 31), ['b1', 'b2', 's']);
});

test('pickLive: a Low accuracy model is never picked, in any group; unknown accuracy stays', () => {
  const lowBar = cand('low', 0, 4);
  const lowMiss = cand('lowmiss', 5, 4);
  const ok = cand('ok', 0, 1);
  assert.deepEqual(picked([lowBar, lowMiss, ok], 16, 31), ['ok']);
  assert.deepEqual(picked([lowBar, lowMiss], 16, 31), []);
  assert.deepEqual(picked([cand('unk', 0, -1), lowBar], 16, 31), ['unk']);
});

test('pickLive: the floor, then published first; the others fill', () => {
  const pub = live('pub', 92, 12, 500);
  // An estimated model never displaces a published one over the bar.
  assert.deepEqual(picked([live('e', 99, 30, 100, { published: false }), pub], 0, 0), ['pub', 'e']);
  // Order: published over the bar, others over the bar, published under it, the rest.
  const l = [live('pu', 99, 5, 100), live('eu', 99, 5, 100, { published: false }), live('eo', 91, 10, 900, { published: false }), pub];
  assert.deepEqual(picked(l, 0, 0), ['pub', 'eo', 'pu']);
  // RAM too big misses the bar.
  assert.deepEqual(picked([live('big', 99, 30, 500, { ramCls: 'too' }), pub], 16, 31), ['pub', 'big']);
});




test('pickLive: models that miss the bar fill up to three, best first; a slower pick is dropped', () => {
  const l = [cand('s', 0, 1, { streaming: true }), cand('medium', 2, 0), cand('big', 0, 0, { ramCls: 'too' }), cand('ok', 1, 2), cand('slow', 3, 0)];
  // medium meets the bar (Medium or better); big misses the RAM and slow the speed.
  assert.deepEqual(picked(l, 16, 31), ['s', 'medium', 'ok']);
  // With s and ok only meeting it, the best of the others fills the last slot.
  assert.deepEqual(picked(l.filter((c) => c.name !== 'medium'), 16, 31), ['s', 'ok', 'big']);
  // No device: medium meets the bar (Medium or better), big too (500 MB).
  assert.deepEqual(picked(l, 0, 0), ['s', 'big', 'medium']);
  assert.deepEqual(picked([cand('slow', 4, 3)], 16, 31), ['slow']);
  // A model of unknown memory is never picked, not even as a fill.
  assert.deepEqual(picked([cand('unknown', 0, 0, { memBytes: 0, ramCls: '', streaming: true }), cand('slow', 4, 3)], 4, 10), ['slow']);
  assert.deepEqual(picked([cand('unknown', 0, 0, { memBytes: 0 })], 0, 0), []);
});

test('werByLang: the published FLEURS WER of each language, of the quant when listed, else the lowest', () => {
  const card = { transcribe_cpp: { wer_fleurs_en: { q8_0: 6, q4_k_m: 7 }, wer_ls_en: { q8_0: 3 }, wer_librispeech_test_en: { q4_k_m: 1.7 }, cer_fleurs_ja: { q8_0: 9 }, wer_fleurs_am: { q8_0: 146 }, cer_fleurs_zh_opencc_zh: { q8_0: 8 }, rtf_m4: { cpu: 5 } } };
  // Other sets than FLEURS never count.
  assert.deepEqual(Fit.werByLang(card, 'Q4_K_M'), { en: 7, ja: 9, am: 146, zh: 8 });
  assert.deepEqual(Fit.werByQuant(card), { q8_0: { en: 6, ja: 9, am: 146, zh: 8 }, q4_k_m: { en: 7 } });
  assert.deepEqual(Fit.werByLang({ transcribe_cpp: { wer_fleurs_en: { q8_0: 6, q4_k_m: 7 } } }, 'Q4_K_M'), { en: 7 });
  assert.deepEqual(Fit.werByLang({ transcribe_cpp: { wer_fleurs_en: { q8_0: 6, q4_k_m: 7 } } }, ''), { en: 6 });
  assert.deepEqual(Fit.werByLang(null, ''), {});
  assert.deepEqual(Fit.werByLang({}, ''), {});
  // FLEURS results of model-index whose language is known count too.
  const index = [{ results: [
    { dataset: { name: 'LibriSpeech', args: { language: 'en' } }, metrics: [{ type: 'wer', value: 1.4 }] },
    { dataset: { name: 'FLEURS', args: { language: 'en' } }, metrics: [{ type: 'wer', value: 2.4 }] },
    { dataset: { type: 'google/fleurs', config: 'de_de' }, metrics: [{ type: 'WER', value: 5 }] },
    { dataset: { config: 'fr_fr' }, metrics: [{ type: 'WER', value: 4 }] },
    { dataset: { name: 'Other' }, metrics: [{ type: 'wer', value: 9 }] }
  ] }];
  assert.deepEqual(Fit.werByLang({ transcribe_cpp: { wer_fleurs_en: { q8_0: 3 } } }, '', index), { en: 2.4, de: 5 });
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
    { id: 'a', params: 0, speedLevel: -1, xSpeech: 0, memBytes: 0, dlSize: 0, downloads: 1 },
    { id: 'b', params: 2e9, speedLevel: 2, xSpeech: 12, memBytes: 900, dlSize: 700, downloads: 1 },
    { id: 'c', params: 2e9, speedLevel: 1, xSpeech: 16, memBytes: 800, dlSize: 800, downloads: 1 },
    { id: 'd', params: 2e9, speedLevel: 1, xSpeech: 20, memBytes: 700, dlSize: 600, downloads: 1 },
    { id: 'e', params: 5e8, speedLevel: 0, xSpeech: 40, memBytes: 300, dlSize: 200, downloads: 9 }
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

test('speed classes of the measured models, from the estimated x speech', () => {
  const lvl = (params, quant, arch, streaming) =>
    Fit.speedLabel(Fit.speedLevel(Fit.xSpeech(params, Fit.estimateSize(params, 'm-' + quant + '.gguf'), arch), streaming));
  assert.equal(lvl(1.1e8, 'Q8_0', 'parakeet', false), 'Fast'); // 29.5x, measured 27.2x
  assert.equal(lvl(2.3e8, 'Q8_0', 'sensevoice', false), 'Medium'); // 14.1x, measured 14.4x
  assert.equal(lvl(6.3e8, 'Q4_K_M', 'parakeet', false), 'Slow'); // 6.9x, measured 7.2x
  assert.equal(lvl(8.1e8, 'Q8_0', 'whisper', false), 'Very slow'); // 1.0x
  // nemotron streaming 473 MB: 7.1x offline, 4.3x live.
  assert.equal(Fit.speedLabel(Fit.speedLevel(Fit.xSpeech(0, 473 * 1048576, 'parakeet', 0, 0.6), true)), 'Fast');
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

test('xSpeech: a published speed replaces the estimate; the estimate is the fallback', () => {
  const label = (x, streaming) => Fit.speedLabel(Fit.speedLevel(x, streaming));
  const speed = (cpu) => Fit.publishedSpeed({ transcribe_cpp: { rtf_ryzen_4750u: { cpu } } });
  // 50.03 * 0.6 = 30.0x: Very fast.
  assert.ok(Math.abs(Fit.xSpeech(1.1e8, 0, 'parakeet', speed(50.03)) - 30.018) < 1e-9);
  assert.equal(label(Fit.xSpeech(1.1e8, 0, 'parakeet', speed(50.03)), false), 'Very fast');
  // cohere-transcribe-2.0-nano (cohere_v2): estimated 2.6x is Very slow, published 11.4x is Medium.
  assert.equal(label(Fit.xSpeech(4.56e8, 334728224, 'cohere_v2'), false), 'Very slow');
  assert.equal(label(Fit.xSpeech(4.56e8, 334728224, 'cohere_v2', speed(18.93)), false), 'Medium');
  // moonshine-tiny-ja: estimated 24.8x and published 16.2x are Fast.
  assert.equal(label(Fit.xSpeech(2.7e7, 35466976, 'moonshine', speed(27.02)), false), 'Fast');
  // Streaming bands apply to a published speed too: 6.4x is Very fast.
  assert.equal(label(Fit.xSpeech(0, 0, 'parakeet', speed(10.59)), true), 'Very fast');
  // A known device score scales the speed from the calibration device (27).
  assert.ok(Math.abs(Fit.xSpeech(0, 0, '', 10, 1, 54) - 20) < 1e-9);
  // A published speed alone is enough; 0 falls back to the estimate.
  assert.equal(Fit.xSpeech(0, 0, '', 5), 5);
  assert.equal(Fit.xSpeech(0, 0, '', 0), 0);
  assert.equal(Fit.xSpeech(1.1e8, 0, 'parakeet', 0), Fit.xSpeech(1.1e8, 0, 'parakeet'));
});

test('streamFactor: live dictation speed of streaming models', () => {
  const speed = Fit.publishedSpeed({ transcribe_cpp: { rtf_ryzen_4750u: { cpu: 13.01 } } });
  // Buffered (nemotron-labs-unified): 0.17 of the offline speed, about 1.3x.
  const buf = Fit.streamFactor(true, 'handy-computer/nemotron-labs-unified-asr-0.6b-gguf ');
  assert.equal(buf, 0.17);
  assert.equal(Fit.speedText(2, speed * buf, 0), 'Medium (1.3x speech)');
  assert.ok(Math.abs(Fit.xSpeech(0, 0, 'parakeet', speed, buf) - speed * 0.17) < 1e-9);
  // Cache-aware (nemotron streaming), and any other streaming model: 0.6.
  const ca = Fit.streamFactor(true, 'handy-computer/nemotron-speech-streaming-en-0.6b-gguf nvidia/nemotron-speech-streaming-en-0.6b');
  assert.equal(ca, 0.6);
  assert.equal(Fit.streamFactor(true, 'acme/moonshine-streaming-tiny-gguf'), 0.6);
  assert.ok(Math.abs(Fit.xSpeech(0, 0, 'parakeet', speed, ca) - speed * 0.6) < 1e-9);
  // The estimate is scaled too.
  assert.ok(Math.abs(Fit.xSpeech(6e8, 0, 'parakeet', 0, ca) - Fit.xSpeech(6e8, 0, 'parakeet') * 0.6) < 1e-9);
  // A batch model is unchanged, even with "unified" in its name.
  assert.equal(Fit.streamFactor(false, 'acme/parakeet-unified-en-0.6b-gguf'), 1);
  assert.equal(Fit.xSpeech(1.1e8, 0, 'parakeet', speed, 1), Fit.xSpeech(1.1e8, 0, 'parakeet', speed));
});

test('speed class bands on x speech, as the app (ModelTest.speedLevel), limits included', () => {
  const batch = (x) => Fit.speedLevel(x, false);
  const stream = (x) => Fit.speedLevel(x, true);
  assert.deepEqual([100, 30, 29.9, 15, 14.9, 10, 9.9, 4, 3.9, 0.1].map(batch), [0, 0, 1, 1, 2, 2, 3, 3, 4, 4]);
  assert.deepEqual([20, 6, 5.9, 3, 2.9, 2, 1.9, 1.3, 1.29, 0.1].map(stream), [0, 0, 1, 1, 2, 2, 3, 3, 4, 4]);
  assert.equal(Fit.speedLevel(0, false), -1);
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

test('speed preset is Medium with a device score: the classes already rate the device', () => {
  assert.equal(Fit.speedPreset(0), -1);
  assert.equal(Fit.speedPreset(5), 2);
  assert.equal(Fit.speedPreset(31), 2);
  assert.equal(Fit.speedPreset(9999), 2);
});

test('xSpeech falls with the size and the quantization bits', () => {
  let last = Infinity;
  for (const params of [1e7, 1e8, 6e8, 2e9, 8e9]) {
    const x = Fit.xSpeech(params, 0, 'whisper');
    assert.ok(x < last);
    last = x;
  }
  assert.ok(Fit.xSpeech(6e8, Fit.estimateSize(6e8, 'a-Q4_K_M.gguf'), 'parakeet') >
    Fit.xSpeech(6e8, Fit.estimateSize(6e8, 'a-F16.gguf'), 'parakeet'));
  // The size, when known, sets the cost; else the parameter count at Q8_0.
  assert.ok(Math.abs(Fit.xSpeech(6e8, 0, 'parakeet') - Fit.xSpeech(0, 6e8 * 8.7 / 8, 'parakeet')) < 1e-9);
  assert.equal(Fit.xSpeech(0, 0, 'parakeet'), 0);
});

test('xSpeech treats an unknown arch as autoregressive', () => {
  const ar = Fit.xSpeech(6e8, 0, 'whisper');
  assert.equal(Fit.xSpeech(6e8, 0, 'new_arch'), ar);
  assert.equal(Fit.xSpeech(6e8, 0, ''), ar);
  assert.ok(Math.abs(Fit.xSpeech(6e8, 0, 'parakeet') - ar * 4) < 1e-9);
});

test('xSpeech of the estimate: 1.2e9 Q8_0 parakeet parameters run at bench / 10 x', () => {
  assert.ok(Math.abs(Fit.xSpeech(1.2e9, 0, 'parakeet') - 2.7) < 1e-9);
  assert.ok(Math.abs(Fit.xSpeech(1.2e9, 0, 'parakeet', 0, 1, 100) - 10) < 1e-9);
});

test('sizeText uses binary units, as the app', () => {
  assert.equal(Fit.sizeText(495831520), '473 MB');
  assert.equal(Fit.sizeText(MIB), '1 MB');
  assert.equal(Fit.sizeText(GIB), '1.00 GB');
  assert.equal(Fit.sizeText(1500000000), '1.40 GB');
});

test('bannerText with and without device data', () => {
  assert.equal(Fit.bannerText(8), 'Your device has 8 GB RAM.');
  assert.equal(Fit.bannerText(16, 27), 'Your device has 16 GB RAM, and its CPU score (27) likely needs models that are "Medium" or better.');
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

test('accuracyEdges: relative accuracy classes per language, with guardrails', () => {
  const pool = (accs, est = false) => accs.map((a) => ({ wer: 100 - a, est }));
  const close = (a, b) => a.every((x, i) => Math.abs(x - b[i]) < 1e-9);
  const level = (acc, e) => Fit.accuracyLevel(100 - acc, e);
  // Normal spread: quintiles of the pool.
  const spread = Fit.accuracyEdges(pool([91, 92, 93, 94, 95, 96, 97, 98, 99, 99.5]));
  assert.ok(close(spread, [98.2, 96.4, 94.6, 92.8]));
  assert.deepEqual([99, 97, 95, 93, 91].map((a) => level(a, spread)), [0, 1, 2, 3, 4]);
  // All 99% or better: every class stays 1 point wide, from the top down.
  const top = Fit.accuracyEdges(pool([99.1, 99.2, 99.3, 99.5, 99.6, 99.8]));
  assert.deepEqual(top, [99, 98, 97, 96]);
  assert.deepEqual([99.5, 98.5, 97.5, 96.5, 95.5].map((a) => level(a, top)), [0, 1, 2, 3, 4]);
  // A 65% model is Low and does not move the edges.
  const low = Fit.accuracyEdges(pool([91, 92, 93, 94, 95, 96, 97, 98, 99, 99.5, 65]));
  assert.deepEqual(low, spread);
  assert.equal(level(65, low), 4);
  // Under 90% is Low even when the guardrails put an edge below it.
  assert.equal(level(89.5, [99, 98, 97, 89]), 4);
  // Estimates count only when fewer than 10 are published.
  assert.deepEqual(Fit.accuracyEdges(pool([99.1, 99.2]).concat(pool([99.3, 99.5, 99.6, 99.8], true))), [99, 98, 97, 96]);
  assert.deepEqual(Fit.accuracyEdges(pool([91, 92, 93, 94, 95, 96, 97, 98, 99, 99.5]).concat(pool([90, 90], true))), spread);
  // An estimate anchored to a published quant (pub) counts as published.
  const anchored = pool([91, 92, 93, 94, 95, 96, 97, 98, 99, 99.5], true).map((c) => ({ ...c, pub: true }));
  assert.ok(close(Fit.accuracyEdges(anchored.concat(pool([99.6, 99.7, 99.8, 99.9], true))), spread));
  // A small pool falls back to the fixed WER limits (5/8/12/20).
  const small = Fit.accuracyEdges(pool([95, 96, 97, 98]));
  assert.equal(small, null);
  assert.deepEqual([4, 7, 11, 19, 25].map((w) => Fit.accuracyLevel(w, small)), [0, 1, 2, 3, 4]);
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

test('werOf: lowest English FLEURS WER of model-index, else the mean of the others; other sets never count', () => {
  const index = [{ results: [
    { dataset: { name: 'LibriSpeech (other)', args: { language: 'en' } }, metrics: [{ type: 'wer', value: 5.2 }] },
    { dataset: { name: 'LibriSpeech (clean)', args: { language: 'en' } }, metrics: [{ type: 'wer', value: 2.4 }, { type: 'cer', value: 1 }] },
    { dataset: { name: 'MLS', config: 'de' }, metrics: [{ type: 'wer', value: 9 }] }
  ] }];
  assert.equal(Fit.werOf(null, index, ''), 0);
  assert.equal(Fit.werOf({ transcribe_cpp: { wer_librispeech_test_en: { q8_0: 1.7 } } }, null, ''), 0);
  const named = [{ results: [{ dataset: { name: 'FLEURS (English)', config: 'en_us' }, metrics: [{ type: 'wer', value: 7.91 }] },
    { dataset: { name: 'FLEURS (Spanish)', config: 'es_419' }, metrics: [{ type: 'wer', value: 4.11 }] }] }];
  assert.equal(Fit.werOf(null, named, ''), 7.91);
  assert.equal(Fit.werOf(null, [{ results: [{ dataset: { type: 'google/fleurs', config: 'de' }, metrics: [{ type: 'WER', value: 4 }, { type: 'wer', value: 6 }] }] }], ''), 5);
  assert.equal(Fit.werOf({ transcribe_cpp: { wer_fleurs_en: { q8_0: 3 } } }, index, ''), 3);
});

test('anchorWer: published per quant, else anchored to the nearest published quant', () => {
  // Multitalker: only Q8_0 is published (93.5%). Q4_K_M is estimated at or below it; F16 not above it.
  const b = { q8_0: 6.5 };
  assert.deepEqual(Fit.anchorWer(b, 'Q8_0'), { wer: 6.5, est: false });
  const q4 = Fit.anchorWer(b, 'Q4_K_M');
  assert.ok(q4.est && Math.abs(q4.wer - 6.5 * 1.07) < 1e-9 && 100 - q4.wer <= 93.5);
  assert.deepEqual(Fit.anchorWer(b, 'F16'), { wer: 6.5, est: true });
  // The nearest listed quant is the anchor: Q8_0 takes Q6_K, not Q4_K_M.
  assert.deepEqual(Fit.anchorWer({ q4_k_m: 9, q6_k: 7 }, 'Q8_0'), { wer: 7, est: true });
  assert.ok(Math.abs(Fit.anchorWer({ q4_k_m: 9, q6_k: 7 }, 'Q2_K').wer - 9) < 1e-9);
  // A file of unknown quant takes the lowest listed WER as an estimate; none listed gives null.
  assert.deepEqual(Fit.anchorWer({ q4_k_m: 9, q8_0: 7 }, ''), { wer: 7, est: true });
  assert.equal(Fit.anchorWer({}, 'Q4_K_M'), null);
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
