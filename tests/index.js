// Loads every *.test.js under tests/, so that "node --test tests/" runs them:
// node 22 and later take that argument as a file, not as a directory to search.
'use strict';

const fs = require('node:fs');
const path = require('node:path');

for (const f of fs.readdirSync(__dirname, { recursive: true }).sort()) {
  if (f.endsWith('.test.js')) require(path.join(__dirname, f));
}
