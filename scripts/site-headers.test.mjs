// Security headers in vercel.json. Run: node --test scripts/site-headers.test.mjs
// The CSP is Report-Only for now: it blocks nothing, the browser only logs what it would block.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';

const root = new URL('../', import.meta.url);
const config = JSON.parse(readFileSync(new URL('vercel.json', root), 'utf8'));
// Git stores LF and Vercel serves that; a Windows checkout has CRLF, so hash the LF text.
const html = readFileSync(new URL('site/index.html', root), 'utf8').replace(/\r\n/g, '\n');

const headers = Object.fromEntries(
  config.headers.find((h) => h.source === '/(.*)').headers.map((h) => [h.key.toLowerCase(), h.value])
);
const csp = headers['content-security-policy-report-only'];
const directive = (name) => (csp.split(';').map((d) => d.trim().split(/\s+/)).find((d) => d[0] === name) || []).slice(1);

test('every inline script is allowed by its hash', () => {
  const scripts = [...html.matchAll(/<script\b[^>]*>([\s\S]*?)<\/script>/g)].map((m) => m[1]);
  assert.ok(scripts.length > 0);
  const allowed = directive('script-src');
  for (const s of scripts) {
    const hash = `'sha256-${createHash('sha256').update(s, 'utf8').digest('base64')}'`;
    assert.ok(allowed.includes(hash), `index.html changed: put ${hash} in script-src in vercel.json`);
  }
  assert.ok(!allowed.includes("'unsafe-inline'"), 'scripts must not need unsafe-inline');
});

test('the page can still reach what it uses', () => {
  assert.ok(directive('script-src').includes('https://cdn.jsdelivr.net'), 'three.js comes from jsDelivr');
  assert.ok(directive('connect-src').includes('https://api.github.com'), 'download links come from the GitHub API');
  assert.ok(directive('font-src').includes('data:'), 'the pixel font is a data: URL');
  for (const d of ['frame-ancestors', 'object-src']) assert.deepEqual(directive(d), ["'none'"]);
});

test('the plain security headers are set', () => {
  assert.equal(headers['x-content-type-options'], 'nosniff');
  assert.equal(headers['x-frame-options'], 'DENY');
  assert.equal(headers['referrer-policy'], 'strict-origin-when-cross-origin');
  assert.match(headers['permissions-policy'], /camera=\(\)/);
  assert.equal(headers['content-security-policy'], undefined, 'enforce only after the report-only run is clean');
});
