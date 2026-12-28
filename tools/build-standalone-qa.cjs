const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const repository = path.resolve(root, '../Android-Eklentiler');
const indexFile = 'filmmerkezi-android-repository.json';
const read = file => JSON.parse(fs.readFileSync(file, 'utf8'));
const sha = bytes => crypto.createHash('sha256').update(bytes).digest('hex');
const initialSiteVersion = '3.0.0';
const validVersion = /^(?:0|[1-9]\d{0,3})\.(?:0|[1-9]\d{0,3})\.(?:0|[1-9]\d{0,3})$/;

function build({ output, keyFile, artifact, minApp, revision, version, ids }) {
  const reports = fs.realpathSync(path.join(root, 'tools/Derleme ve Deneme Çıktıları/Test ve Doğrulama'));
  if (fs.realpathSync(path.dirname(output)) !== reports || fs.existsSync(output)) {
    throw new Error('Use a new local reports directory');
  }
  if (!Number.isInteger(minApp) || minApp < 1 || !Number.isInteger(revision) || revision < 1 ||
      !validVersion.test(version) || Number(version.split('.')[0]) < 3) throw new Error('Invalid revision or site version below 3.0.0');
  const signingKey = crypto.createPrivateKey(fs.readFileSync(keyFile));
  if (signingKey.asymmetricKeyType !== 'rsa' || signingKey.asymmetricKeyDetails.modulusLength < 2048) {
    throw new Error('Use a separate RSA QA publisher key of at least 2048 bits');
  }
  const publicKey = crypto.createPublicKey(signingKey).export({ type: 'spki', format: 'der' }).toString('base64');
  const production = read(path.join(repository, indexFile));
  if (production.publicKey === publicKey) throw new Error('Use a separate QA key');
  const allowed = new Set([...production.packages.map(item => item.id), 'p024', 'p025', 'p026', 'c001', 'c002']);
  if (!ids.length || new Set(ids).size !== ids.length || ids.some(id => !allowed.has(id))) {
    throw new Error('Invalid QA package list');
  }
  const sourceSpecs = new Map();
  const workingScope=read(path.join(root,'docs/eklenti-calisma-kapsami.json'));
  if(workingScope.schemaVersion!==1||!Array.isArray(workingScope.excluded))throw Error('Review current user scope');
  for (const id of ids) {
    if(workingScope.excluded.includes(id))throw new Error('Kullanıcı talimatıyla çalışma kapsamı dışında: '+id);
    const spec = read(path.join(repository, 'single-packages', id, 'source.json'));
    if (spec.id !== id) throw new Error('Package source mismatch: ' + id);
    if (spec.retired === true) throw new Error('Package is retired: ' + id);
    sourceSpecs.set(id, spec);
  }
  const jar = fs.readFileSync(artifact);
  const youtubeSites = new Set(['p006', 'p012', 'p013', 'p017', 'p020', 'p025']);
  for(const [id,spec] of sourceSpecs)if(spec.requiresYoutube===false)youtubeSites.delete(id);
  const youtubeArtifact = process.env.FM_QA_YOUTUBE_JAR;
  const youtubeJar = youtubeArtifact ? fs.readFileSync(youtubeArtifact) : null;
  for (const bytes of [jar, youtubeJar].filter(Boolean)) {
    if (!bytes.length || bytes.length > 4 * 1024 * 1024) throw new Error('Invalid standalone adapter size');
  }
  if (!youtubeJar && ids.some(id => youtubeSites.has(id))) throw new Error('Supply FM_QA_YOUTUBE_JAR for YouTube providers');
  const localPolicy = process.env.FM_QA_NETWORK_POLICY_SOURCE;
  const policySource = localPolicy ? fs.realpathSync(localPolicy) : path.join(repository, 'shared/network-policy.source.json');
  if (localPolicy && !policySource.startsWith(reports + path.sep)) throw new Error('Use a local QA policy under reports');
  const policy = read(policySource);
  for (const [id, spec] of sourceSpecs) {
    if (spec.minNetworkPolicyRevision > policy.revision) throw new Error('Package source mismatch: ' + id);
  }
  fs.mkdirSync(output);
  function write(relative, bytes) {
    const file = path.join(output, relative);
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, bytes);
  }
  function sign(relative, object) {
    const bytes = Buffer.from(JSON.stringify(object, null, 2) + '\n');
    write(relative, bytes);
    write(relative.replace(/\.json$/, '.sig'), crypto.sign('sha256', bytes, signingKey).toString('base64') + '\n');
    return { path: relative, sha256: sha(bytes), size: bytes.length };
  }
  const networkPolicy = {
    ...sign('network-policy/' + policy.revision + '/network-policy.json', policy),
    revision: policy.revision,
  };
  const packages = [];
  let inheritedPackageStates;
  if (process.env.FM_QA_BASE_REPOSITORY) {
    const base = fs.realpathSync(process.env.FM_QA_BASE_REPOSITORY);
    if (path.dirname(base) !== reports) throw new Error('Use a local QA base repository');
    const raw = fs.readFileSync(path.join(base, indexFile));
    const previous = JSON.parse(raw);
    inheritedPackageStates = previous.packageStates;
    const priorSignature = Buffer.from(fs.readFileSync(path.join(base, indexFile.replace('.json', '.sig')), 'utf8'), 'base64');
    if (previous.id !== 'qa-standalone' || previous.publicKey !== publicKey || previous.schemaVersion !== 3 ||
        previous.revision >= revision || !crypto.verify('sha256', raw, crypto.createPublicKey(signingKey), priorSignature)) {
      throw new Error('Invalid local QA base repository');
    }
    const replaced = new Set(ids);
    if (ids.some(id => youtubeSites.has(id))) replaced.add('component-youtube');
    for (const entry of previous.packages) {
      if (replaced.has(entry.id)) continue;
      if (!/^[a-z0-9-]+$/.test(entry.id) || !validVersion.test(entry.version)) throw new Error('Invalid base package');
      const prefix = 'packages/' + entry.id + '/' + entry.version + '/';
      if (entry.manifest !== prefix + 'manifest.json') throw new Error('Invalid base manifest path');
      const manifest = fs.readFileSync(path.join(base, entry.manifest));
      const signature = fs.readFileSync(path.join(base, prefix + 'manifest.sig'));
      const artifact = fs.readFileSync(path.join(base, prefix + 'plugin.jar'));
      const described = JSON.parse(manifest).artifact;
      if (sha(manifest) !== entry.manifestSha256 || sha(artifact) !== described.sha256 || artifact.length !== described.size ||
          !crypto.verify('sha256', manifest, crypto.createPublicKey(signingKey), Buffer.from(signature.toString(), 'base64'))) {
        throw new Error('Invalid base package bytes: ' + entry.id);
      }
      write(entry.manifest, manifest);
      write(prefix + 'manifest.sig', signature);
      write(prefix + 'plugin.jar', artifact);
      packages.push(entry);
    }
  }
  let managedYoutube;
  if (ids.some(id => youtubeSites.has(id))) {
    const componentId = 'component-youtube';
    const componentVersion = process.env.FM_QA_YOUTUBE_VERSION || '0.0.13';
    if (!/^0\.0\.[1-9]\d{0,3}$/.test(componentVersion)) throw new Error('Invalid QA component version');
    const minPolicy = Number(process.env.FM_QA_YOUTUBE_MIN_POLICY || 8);
    const componentMinApp = Number(process.env.FM_QA_YOUTUBE_MIN_APP || minApp);
    if (!Number.isInteger(minPolicy) || minPolicy < 1 || minPolicy > policy.revision) throw new Error('Invalid component network policy');
    if (!Number.isInteger(componentMinApp) || componentMinApp < 1 || componentMinApp > minApp) throw new Error('Invalid component app version');
    const prefix = 'packages/' + componentId + '/' + componentVersion + '/';
    write(prefix + 'plugin.jar', youtubeJar);
    const manifest = sign(prefix + 'manifest.json', {
      id: componentId, type: 'resolver', name: 'YouTube', schemaVersion: 3, platform: 'android', runtime: 'kotlin-dex-v3',
      sdkMin: 3, sdkMax: 4, minSdk: 23, minAppVersionCode: componentMinApp, minNetworkPolicyRevision: minPolicy,
      version: componentVersion, entryClass: 'app.filmmerkezi.addon.YoutubeComponent', dependencies: [],
      extensionApi:{version:1,requires:{network:1,media:1}},
      artifact: { path: prefix + 'plugin.jar', size: youtubeJar.length, sha256: sha(youtubeJar) },
    });
    packages.push({ id: componentId, version: componentVersion, name: 'YouTube', type: 'resolver', manifest: manifest.path,
      manifestSha256: manifest.sha256, minAppVersionCode: componentMinApp });
    managedYoutube = { publisher: sha(Buffer.from(publicKey, 'base64')), id: componentId, minVersion: '0.0.1', maxVersion: '0.1.0' };
  }
  for (const id of ids.sort()) {
    const directory = path.join(repository, 'single-packages', id);
    const spec = sourceSpecs.get(id);
    const site = { ...spec.site };
    if (site.embeddedPlayback?.profile === 'interactive-episode-hls-v1') {
      if (id !== 'p018' || minApp < 52) throw new Error('Interactive P018 playback requires QA APK 52');
    } else if (site.embeddedPlayback) {
      const { mediaPathPrefix, playlistQuery, scriptFile, episodeNumbering, ...recipe } = read(path.join(directory, 'playback-v3.json'));
      if (episodeNumbering) site.episodeNumbering = episodeNumbering;
      if (!/^[A-Za-z0-9-]+\.js$/.test(scriptFile)) throw new Error('Invalid recipe asset');
      const script = fs.readFileSync(path.join(directory, scriptFile), 'utf8');
      if (!script.trim() || Buffer.byteLength(script) > 16 * 1024) throw new Error('Invalid browser script');
      site.embeddedPlayback = {
        profile: 'browser-hls-v1', commonNetwork: true, mediaPathPrefix, playlistQuery, recipe: { ...recipe, script },
      };
    }
    const prefix = 'packages/' + id + '/' + version + '/';
    write(prefix + 'plugin.jar', jar);
    const sections=Object.keys(site.catalogSections||{});
    const extensionApi={...spec.extensionApi,version:1,requires:{...spec.extensionApi?.requires,network:1,media:1},
      ...(sections.length?{operations:{...spec.extensionApi?.operations,'catalog.section':35000},catalogSections:sections}:{})};
    const manifest = sign(prefix + 'manifest.json', {
      ...spec, site, extensionApi, schemaVersion: 3, platform: 'android', runtime: 'kotlin-dex-v3',
      sdkMin: 3, sdkMax: 4, minAppVersionCode: minApp, version,
      entryClass: 'app.filmmerkezi.addon.StandaloneEntry', dependencies: youtubeSites.has(id) ? [managedYoutube] : [],
      artifact: { path: prefix + 'plugin.jar', size: jar.length, sha256: sha(jar) },
    });
    packages.push({ id, version, name: id.toUpperCase(), type: 'site', manifest: manifest.path,
      manifestSha256: manifest.sha256, minAppVersionCode: minApp });
  }
  packages.sort((a, b) => a.id.localeCompare(b.id));
  sign(indexFile, { schemaVersion: 3, platform: 'android', runtime: 'kotlin-dex-v3',
    id: 'qa-standalone', name: 'Film Merkezi bağımsız eklenti QA', publicKey, revision, networkPolicy, packages,
    ...(inheritedPackageStates ? { packageStates: inheritedPackageStates } : {}),
    ...(process.env.FM_QA_PUBLIC_LIVE_MEDIA === '1' ? { publicLiveMedia: true } : {}) });
  console.log('QA repository:', packages.map(item => item.id).join(', '), 'index', revision, 'policy', policy.revision);
}

const [output, keyFile, artifact, app, rev, ...siteArguments] = process.argv.slice(2);
if (!siteArguments.length) throw new Error('Usage: node tools/build-standalone-qa.cjs <new reports directory> <QA key> <plugin.jar> <min app code> <revision> [site version, default 3.0.0] <P code> ...');
const version = /^[pc]\d{3}$/.test(siteArguments[0]) ? initialSiteVersion : siteArguments.shift();
const ids = siteArguments;
build({ output, keyFile, artifact, minApp: Number(app), revision: Number(rev), version, ids });
