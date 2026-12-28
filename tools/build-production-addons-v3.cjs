/* Builds a new signed v3 snapshot; never edits the baseline or published versions. */
'use strict';
const fs=require('node:fs'),path=require('node:path'),crypto=require('node:crypto');
const {validateJar,hash}=require('./android-distribution.cjs');
const args={};for(let i=2;i<process.argv.length;i+=2){if(!process.argv[i].startsWith('--')||!process.argv[i+1])throw Error('Expected --option value');args[process.argv[i].slice(2)]=process.argv[i+1];}
for(const k of ['repository','out','key','artifact','min-app','expected-revision','component-artifact','component-version'])if(!args[k])throw Error('Missing --'+k);
const root=path.resolve(__dirname,'..'),repo=fs.realpathSync(args.repository),baseline=path.join(repo,'v3'),out=path.resolve(args.out),keyPath=fs.realpathSync(args.key);
const reports=fs.realpathSync(path.join(root,'tools/Derleme ve Deneme Çıktıları/Test ve Doğrulama'));
if(path.dirname(out)!==reports||fs.existsSync(out))throw Error('Use a fresh direct reports child');
for(const dir of [root,repo])if(keyPath.toLowerCase().startsWith(dir.toLowerCase()+path.sep))throw Error('Publisher key must be outside repositories');
const minApp=Number(args['min-app']),expectedRevision=Number(args['expected-revision']);
if(!Number.isInteger(minApp)||minApp<58||!Number.isInteger(expectedRevision))throw Error('Invalid release requirements');
const key=crypto.createPrivateKey(fs.readFileSync(keyPath)),pub=crypto.createPublicKey(key),publicKey=pub.export({type:'spki',format:'der'}).toString('base64');
const INDEX='filmmerkezi-android-repository.json';
const read=(file)=>JSON.parse(fs.readFileSync(file,'utf8'));
const rawIndex=fs.readFileSync(path.join(baseline,INDEX)),previous=JSON.parse(rawIndex);
function verify(bytes,signature){if(!crypto.verify('sha256',bytes,pub,Buffer.from(signature.toString().trim(),'base64')))throw Error('Baseline signature mismatch');}
verify(rawIndex,fs.readFileSync(path.join(baseline,INDEX.replace('.json','.sig'))));
if(previous.publicKey!==publicKey||previous.schemaVersion!==3||previous.runtime!=='kotlin-dex-v3'||previous.revision!==expectedRevision)throw Error('Review current published baseline');
function safe(base,relative){if(relative.includes('\\')||relative.startsWith('/')||relative.split('/').some(x=>x==='..'||x==='.'))throw Error('Unsafe path');const file=path.resolve(base,relative);if(!file.startsWith(base+path.sep))throw Error('Path outside repository');return file;}
function baselineSigned(relative,expected){const bytes=fs.readFileSync(safe(baseline,relative));if(hash(bytes)!==expected)throw Error('Baseline hash mismatch: '+relative);verify(bytes,fs.readFileSync(safe(baseline,relative.replace(/\.json$/,'.sig'))));return bytes;}
const oldPolicy=baselineSigned(previous.networkPolicy.path,previous.networkPolicy.sha256);
if(oldPolicy.length!==previous.networkPolicy.size)throw Error('Baseline policy size mismatch');
const modules=new Map();
for(const entry of previous.packages){
 const raw=baselineSigned(entry.manifest,entry.manifestSha256),m=JSON.parse(raw),artifact=fs.readFileSync(safe(baseline,m.artifact.path));
 if(m.id!==entry.id||m.version!==entry.version||m.minAppVersionCode!==entry.minAppVersionCode||artifact.length!==m.artifact.size||hash(artifact)!==m.artifact.sha256)throw Error('Baseline package mismatch: '+entry.id);
 modules.set(entry.id,{entry,module:m,manifest:raw,artifact,signature:fs.readFileSync(safe(baseline,entry.manifest.replace(/\.json$/,'.sig')))});
}
const policy=read(path.join(repo,'shared/network-policy.source.json'));
const samePolicy=policy.revision===previous.networkPolicy.revision&&JSON.stringify(policy)===JSON.stringify(JSON.parse(oldPolicy));
if(policy.schemaVersion!==1||(!samePolicy&&policy.revision!==previous.networkPolicy.revision+1)||new Set(policy.rules.map(x=>x.id)).size!==policy.rules.length)throw Error('Invalid new policy revision');
const adapter=fs.readFileSync(args.artifact);validateJar(adapter,{standalone:true});if(adapter.length>4*1024*1024)throw Error('Adapter exceeds SDK limit');
const sources=fs.readdirSync(path.join(repo,'single-packages')).filter(id=>/^p\d{3}$/.test(id)).sort().map(id=>read(path.join(repo,'single-packages',id,'source.json')));
const scope=read(path.join(root,'docs/eklenti-calisma-kapsami.json'));
if(scope.schemaVersion!==1||!Array.isArray(scope.excluded)||scope.excluded.some(id=>!/^p[0-9]{3}$/.test(id))||new Set(scope.excluded).size!==scope.excluded.length)throw Error('Review current user scope');
const retired=new Set([...sources.filter(s=>s.retired===true).map(s=>s.id),...scope.excluded]);
const expectedRetired=[...retired].sort();
for(const id of expectedRetired)if(!retired.has(id))throw Error('Retirement not prepared: '+id);
const active=sources.filter(s=>!retired.has(s.id));
const expected=previous.packages.filter(p=>p.type==='site'&&!retired.has(p.id)).map(p=>p.id).sort();
if(JSON.stringify(active.map(s=>s.id))!==JSON.stringify(expected))throw Error('Active P code scope changed; review numbering');
fs.mkdirSync(out);
function write(relative,bytes){const file=safe(out,relative);fs.mkdirSync(path.dirname(file),{recursive:true});fs.writeFileSync(file,bytes);}
function sign(relative,value){const bytes=Buffer.from(JSON.stringify(value,null,2)+'\n');write(relative,bytes);write(relative.replace(/\.json$/,'.sig'),crypto.sign('sha256',bytes,key).toString('base64')+'\n');return {path:relative,size:bytes.length,sha256:hash(bytes)};}
let networkPolicy;
if(samePolicy){
 write(previous.networkPolicy.path,oldPolicy);
 write(previous.networkPolicy.path.replace(/\.json$/,'.sig'),fs.readFileSync(safe(baseline,previous.networkPolicy.path.replace(/\.json$/,'.sig'))));
 networkPolicy=previous.networkPolicy;
}else networkPolicy={...sign('network-policy/'+policy.revision+'/network-policy.json',policy),revision:policy.revision};
const packages=[];
const componentId='component-youtube',componentArtifact=fs.readFileSync(args['component-artifact']);
validateJar(componentArtifact,{standalone:true});
const componentVersion=args['component-version'];
if(!/^(?:0|[1-9]\d{0,3})\.(?:0|[1-9]\d{0,3})\.(?:0|[1-9]\d{0,3})$/.test(componentVersion))throw Error('Invalid component version');
const componentBaseline=modules.get(componentId);
if(!componentBaseline||componentVersion.localeCompare(componentBaseline.module.version,'en',{numeric:true})<=0||fs.existsSync(path.join(baseline,'packages',componentId,componentVersion)))throw Error('Review a new immutable component version');
for(const item of modules.values())if(item.module.type!=='site'){
 if(item.module.id===componentId){
  const prefix='packages/'+componentId+'/'+componentVersion+'/';
  const value={...item.module,version:componentVersion,minAppVersionCode:minApp,
   extensionApi:{version:1,requires:{network:1,media:1}},
   artifact:{path:prefix+'plugin.jar',size:componentArtifact.length,sha256:hash(componentArtifact)}};
  write(prefix+'plugin.jar',componentArtifact);const signed=sign(prefix+'manifest.json',value);
  packages.push({...item.entry,version:componentVersion,minAppVersionCode:minApp,manifest:signed.path,manifestSha256:signed.sha256});continue;
 }
 write(item.entry.manifest,item.manifest);write(item.entry.manifest.replace(/\.json$/,'.sig'),item.signature);write(item.module.artifact.path,item.artifact);packages.push(item.entry);
}
const compare=(a,b)=>a.localeCompare(b,'en',{numeric:true});
for(const spec of active){
 const old=modules.get(spec.id);if(!old)throw Error('New site requires explicit version/ID review');
 const versions=fs.readdirSync(path.join(baseline,'packages',spec.id)).filter(v=>/^3\.\d+\.\d+$/.test(v));
 const latest=[old.module.version,...versions].sort(compare).at(-1).split('.').map(Number);latest[2]++;
 const version=latest.join('.'),prefix='packages/'+spec.id+'/'+version+'/';
 const site=JSON.parse(JSON.stringify(spec.site));
 if(site.embeddedPlayback&&site.embeddedPlayback.profile!=='interactive-episode-hls-v1'){
  const directory=path.join(repo,'single-packages',spec.id);
  const {mediaPathPrefix,playlistQuery,scriptFile,episodeNumbering,...recipe}=read(path.join(directory,'playback-v3.json'));
  if(!/^[A-Za-z0-9-]+\.js$/.test(scriptFile))throw Error('Invalid browser asset');
  const script=fs.readFileSync(path.join(directory,scriptFile),'utf8');if(!script.trim()||Buffer.byteLength(script)>16384)throw Error('Invalid browser recipe size');
  if(episodeNumbering)site.episodeNumbering=episodeNumbering;
  site.embeddedPlayback={profile:'browser-hls-v1',commonNetwork:true,mediaPathPrefix,playlistQuery,recipe:{...recipe,script}};
 }
 const dependencies=spec.requiresYoutube===false?[]:old.module.dependencies.map(d=>d.id===componentId?{...d,minVersion:componentVersion}:d);
 const sections=Object.keys(site.catalogSections||{});
 const extensionApi={...spec.extensionApi,version:1,requires:{...spec.extensionApi?.requires,network:1,media:1},
  ...(sections.length?{operations:{...spec.extensionApi?.operations,'catalog.section':35000},catalogSections:sections}:{})};
 const manifest={...spec,site,extensionApi,name:spec.id.toUpperCase(),schemaVersion:3,platform:'android',runtime:'kotlin-dex-v3',sdkMin:3,sdkMax:4,minAppVersionCode:minApp,minNetworkPolicyRevision:policy.revision,version,entryClass:'app.filmmerkezi.addon.StandaloneEntry',dependencies,artifact:{path:prefix+'plugin.jar',size:adapter.length,sha256:hash(adapter)}};
 delete manifest.retired;delete manifest.requiresYoutube;
 write(prefix+'plugin.jar',adapter);const signed=sign(prefix+'manifest.json',manifest);
 packages.push({id:spec.id,name:spec.id.toUpperCase(),type:'site',version,minAppVersionCode:minApp,manifest:signed.path,manifestSha256:signed.sha256});
}
if(args['c001-artifact']){
 const spec=read(path.join(repo,'single-packages/c001/source.json'));
 if(spec.id!=='c001'||spec.site.id!=='c001'||!spec.site.liveCatalog||modules.has('c001'))throw Error('Review C001 identity');
 const artifact=fs.readFileSync(args['c001-artifact']);validateJar(artifact,{standalone:true});
 const version='3.0.0',prefix='packages/c001/'+version+'/';
 const manifest={...spec,schemaVersion:3,platform:'android',runtime:'kotlin-dex-v3',sdkMin:3,sdkMax:4,
  minAppVersionCode:minApp,minNetworkPolicyRevision:policy.revision,version,entryClass:'app.filmmerkezi.addon.StandaloneEntry',
  extensionApi:{version:1,requires:{network:1,media:1}},dependencies:[],
  artifact:{path:prefix+'plugin.jar',size:artifact.length,sha256:hash(artifact)}};
 write(prefix+'plugin.jar',artifact);const signed=sign(prefix+'manifest.json',manifest);
 packages.push({id:'c001',name:'C001',type:'site',version,minAppVersionCode:minApp,manifest:signed.path,manifestSha256:signed.sha256});
}
packages.sort((a,b)=>a.id.localeCompare(b.id));
const decisions=new Map((previous.packageStates||[]).map(d=>[d.id,d]));
for(const id of expectedRetired)decisions.set(id,{id,state:'withdrawn',reason:'Bu eklentinin desteği sona erdi.'});
const index={...previous,revision:previous.revision+1,networkPolicy,packages,packageStates:[...decisions.values()].sort((a,b)=>a.id.localeCompare(b.id))};
sign(INDEX,index);
for(const entry of packages){
 const m=read(safe(out,entry.manifest));
 for(const dep of m.dependencies||[]){const target=packages.find(p=>p.id===dep.id);if(!target||dep.publisher!==hash(Buffer.from(publicKey,'base64'))||compare(target.version,dep.minVersion)<0||compare(target.version,dep.maxVersion)>=0)throw Error('Dependency mismatch: '+m.id);}
}
console.log(JSON.stringify({revision:index.revision,policy:policy.revision,minApp,packages:packages.map(p=>[p.id,p.version]),retired:expectedRetired,artifactSha256:hash(adapter)},null,2));
