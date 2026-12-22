// Checks site/models/index.html against the Alpine.js CSP build, which
// evaluates only bare property paths. Run from the repo root: node --test tests/
'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const PAGE = path.join(__dirname, '..', '..', 'site', 'models', 'index.html');
const PATH = '[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*';
const BARE = new RegExp('^' + PATH + '$');
const FOR = new RegExp('^[A-Za-z_$][\\w$]* in ' + PATH + '$');

// Every Alpine attribute (x-*, @*, :*) in the tags of html, as [name, value]
// with value null when the attribute has none.
function alpineAttrs(html) {
  const out = [];
  const tags = html.replace(/<!--[\s\S]*?-->/g, '').match(/<[a-zA-Z][^>]*>/g) || [];
  for (const tag of tags) {
    const attr = /\s([^\s=/>]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?/g;
    let m;
    while ((m = attr.exec(tag))) {
      if (/^(x-|@|:)/.test(m[1])) out.push([m[1], m[2] ?? m[3] ?? m[4] ?? null]);
    }
  }
  return out;
}

test('every Alpine attribute of the models page holds a bare property path', () => {
  const attrs = alpineAttrs(fs.readFileSync(PAGE, 'utf8'));
  assert.ok(attrs.length > 30, 'found only ' + attrs.length);
  for (const [name, value] of attrs) {
    const shown = name + '="' + value + '"';
    assert.notEqual(name, 'x-html', shown);
    if (name === 'x-cloak') assert.equal(value, null, shown);
    else if (name === 'x-for') assert.match(value ?? '', FOR, shown);
    else assert.match(value ?? '', BARE, shown);
  }
});

test('the check finds expressions that are not bare paths', () => {
  const bad = '<p x-show="!loading"></p><p x-text="a + b"></p><b @click="more()"></b><i :class="{ ok: m.ok }"></i>' +
    '<p x-text="\'text\'"></p><p x-show></p><template x-for="m in all.slice(0, 5)"></template>';
  const attrs = alpineAttrs(bad);
  assert.equal(attrs.length, 7);
  for (const [name, value] of attrs) {
    assert.doesNotMatch(value ?? '', name === 'x-for' ? FOR : BARE, name + '="' + value + '"');
  }
});

test('the page loads fit.js and models.js before Alpine, with no inline script', () => {
  const html = fs.readFileSync(PAGE, 'utf8');
  const scripts = [...html.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script>/g)];
  assert.deepEqual(scripts.map((s) => /\ssrc="([^"]*)"/.exec(s[1])?.[1]), ['/js/fit.js', '/js/models.js', '/js/alpine.min.js']);
  for (const s of scripts) {
    assert.match(s[1], /\sdefer\b/);
    assert.equal(s[2].trim(), '');
  }
});
