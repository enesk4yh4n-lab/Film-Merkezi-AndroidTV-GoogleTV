'use strict';

const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');

const root = path.resolve(process.env.FM_ADDONS_DIR || path.join(__dirname, '../../Android-Eklentiler'));
const iptvRoot = path.resolve(process.env.FM_IPTV_DIR || path.join(__dirname, '../../Android-Eklentiler-IPTV'));
const indexName = 'filmmerkezi-android-repository.json';
const read = (dir, relative) => fs.readFileSync(path.join(dir, relative));
const digest = data => crypto.createHash('sha256').update(data).digest('hex');
const legacy = JSON.parse(read(root, indexName));
const publicKey = crypto.createPublicKey({
  key: Buffer.from(legacy.publicKey, 'base64'), type: 'spki', format: 'der',
});

function signed(dir, relative, expectedHash) {
  const raw = read(dir, relative);
  const signature = read(dir, relative.replace(/\.json$/, '.sig')).toString('ascii');
  assert.equal(crypto.verify('sha256', raw, publicKey, Buffer.from(signature, 'base64')), true, relative);
  if (expectedHash) assert.equal(digest(raw), expectedHash, relative);
  return JSON.parse(raw);
}

function checkPackages(dir, runtime, allowedTypes) {
  const index = signed(dir, indexName);
  assert.equal(index.runtime, runtime);
  assert.equal(index.publicKey, legacy.publicKey);
  const policy = signed(dir, index.networkPolicy.path, index.networkPolicy.sha256);
  assert.equal(policy.revision, index.networkPolicy.revision);
  const modules = index.packages.map(entry => {
    const module = signed(dir, entry.manifest, entry.manifestSha256);
    assert(allowedTypes.includes(entry.type));
    assert.equal(module.id, entry.id);
    assert.equal(module.type, entry.type);
    assert.equal(module.version, entry.version);
    assert.equal(module.minAppVersionCode, entry.minAppVersionCode);
    assert.equal(module.runtime, runtime);
    assert(module.minNetworkPolicyRevision <= policy.revision);
    const data = read(dir, module.artifact.path);
    assert.equal(data.length, module.artifact.size);
    assert.equal(digest(data), module.artifact.sha256);
    return module;
  });
  return { index, modules };
}

test('v3 keeps the signed publisher and existing site codes during migration', () => {
  signed(root, indexName);
  const { index, modules } = checkPackages(path.join(root, 'v3'), 'kotlin-dex-v3', ['site', 'resolver']);
  assert.equal(index.id, legacy.id);
  assert(index.revision >= legacy.revision);
  const ids = new Set(modules.filter(m => m.type === 'site').map(m => m.id));
  for (const entry of legacy.packages.filter(p => p.type === 'site')) assert(ids.has(entry.id), entry.id);
  assert(ids.has('p024') && ids.has('p025'));
  assert(!ids.has('p001') && !ids.has('p010'));
});

test('IPTV uses a separate signed index and data-only package', () => {
  const { index, modules } = checkPackages(iptvRoot, 'iptv-m3u-v1', ['iptv']);
  assert.notEqual(index.id, legacy.id);
  assert.equal(index.id, 'film-merkezi-iptv');
  assert.equal(index.schemaVersion, 1);
  assert(modules.every(m => m.minAppVersionCode >= 54));
  assert(modules.some(m => m.id === 'iptv001'));
  for (const module of modules) {
    assert(/^iptv[0-9]{3}$/.test(module.id));
    assert.equal(module.sdkMin, 1);
    assert.equal(module.sdkMax, 2);
    assert.equal(module.entryClass, undefined);
    assert.equal(module.site, undefined);
    assert.equal((module.dependencies || []).length, 0);
    assert(module.artifact.path.endsWith('/channels.zip'));
  }
});
