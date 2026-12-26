const { test } = require('node:test');
const assert = require('node:assert/strict');
const { normalizeReleaseNotes, validateUpdateFeed } = require('../tools/update-feed-format.cjs');
const feed = notes => ({ schemaVersion: 1, packageName: 'app.filmmerkezi.tv', versionCode: 59,
  minSdk: 23, size: 100, versionName: '1.0.2',
  url: 'https://github.com/enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV/releases/download/v1.0.2/app.apk',
  sha256: 'a'.repeat(64), certificateSha256: 'b'.repeat(64), notes });

test('Windows release notes become compatible LF text', () => {
  const notes = normalizeReleaseNotes('\uFEFF- First\r\n- Second\r\n');
  assert.equal(notes, '- First\n- Second');
  assert.equal(validateUpdateFeed(feed(notes)).notes, notes);
});
test('Published CRLF is rejected like the existing Android client', () => {
  assert.throws(() => validateUpdateFeed(feed('- First\r\n- Second')), /release text/);
});
test('LF notes remain unchanged', () => assert.equal(normalizeReleaseNotes('First\nSecond'), 'First\nSecond'));
test('Bare carriage returns are normalized', () => assert.equal(normalizeReleaseNotes('First\rSecond'), 'First\nSecond'));
test('Empty, long and other control-bearing notes are rejected', () => {
  for (const value of ['', '   ', 'a'.repeat(4001), 'First\tSecond', 'First' + String.fromCharCode(0) + 'Second']) {
    assert.throws(() => normalizeReleaseNotes(value));
  }
});
