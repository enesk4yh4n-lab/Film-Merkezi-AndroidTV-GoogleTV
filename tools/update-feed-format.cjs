'use strict';

function releaseText(value, max) {
  if (typeof value !== 'string' || !value.trim() || value.length > max ||
      [...value].some(character => character.charCodeAt(0) < 32 && character !== '\n')) {
    throw new Error('Invalid release text');
  }
  return value;
}

function normalizeReleaseNotes(value) {
  return releaseText(value.replace(/^\uFEFF/, '').replace(/\r\n?/g, '\n').trim(), 4000);
}

function validateUpdateFeed(feed) {
  if (feed.schemaVersion !== 1 || feed.packageName !== 'app.filmmerkezi.tv') throw new Error('Invalid release identity');
  for (const name of ['versionCode', 'minSdk', 'size']) {
    if (!Number.isSafeInteger(feed[name]) || feed[name] <= 0) throw new Error('Invalid ' + name);
  }
  if (feed.size > 64 * 1024 * 1024) throw new Error('APK too large');
  releaseText(feed.versionName, 40);
  releaseText(feed.notes, 4000);
  if (typeof feed.url !== 'string' || !feed.url.startsWith('https://github.com/enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV/releases/download/')) {
    throw new Error('Invalid APK URL');
  }
  for (const name of ['sha256', 'certificateSha256']) {
    if (!/^[a-f0-9]{64}$/.test(feed[name])) throw new Error('Invalid ' + name);
  }
  return feed;
}

module.exports = { normalizeReleaseNotes, validateUpdateFeed };
