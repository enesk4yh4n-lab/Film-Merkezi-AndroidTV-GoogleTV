'use strict';
// Builds a production-signed v2 single-package repository into an ignored,
// fresh reports directory. It never writes to the add-on checkout.
const fs=require('node:fs'),path=require('node:path'),cp=require('node:child_process'),crypto=require('node:crypto');
const {validateJar,hash,INDEX}=require('./android-distribution.cjs');
const root=path.resolve(__dirname,'..'),addons=path.resolve(process.env.FM_ADDONS_DIR||path.join(root,'../Android-Eklentiler'));
function arg(name){const i=process.argv.indexOf('--'+name);if(i<0||!process.argv[i+1])throw Error('--'+name+' required');return process.argv[i+1];}
const out=path.resolve(arg('out')),keyFile=fs.realpathSync(arg('key'));
const reports=fs.realpathSync(path.join(root,'reports'));
if(path.dirname(out)!==reports||fs.existsSync(out))throw Error('Output must be a fresh direct child of ignored reports/');
for(const repo of [root,addons])if(keyFile.toLowerCase().startsWith(repo.toLowerCase()+path.sep))throw Error('Publisher key must stay outside both repositories');
const appCode=47,appVersion='0.13.8',packageVersion='2.0.0';
const gradle=fs.readFileSync(path.join(root,'android/native/build.gradle.kts'),'utf8');
if(!gradle.includes('else 47')||!gradle.includes('"0.13.8"'))throw Error('Android release version must be 0.13.8 / 47 before building add-ons');
const key=crypto.createPrivateKey(fs.readFileSync(keyFile)),publicKey=crypto.createPublicKey(key);
const publicDer=publicKey.export({type:'spki',format:'der'}),publicB64=publicDer.toString('base64');
const currentPath=path.join(addons,INDEX),currentRaw=fs.readFileSync(currentPath),current=JSON.parse(currentRaw);
const currentKey=crypto.createPublicKey({key:Buffer.from(current.publicKey,'base64'),format:'der',type:'spki'});
if(!crypto.verify('sha256',currentRaw,currentKey,Buffer.from(fs.readFileSync(currentPath.replace(/\.json$/,'.sig'),'utf8').trim(),'base64')))throw Error('Current published add-on index signature is invalid');
if(publicB64!==current.publicKey)throw Error('Production key does not match the published add-on publisher');
if(current.schemaVersion!==1||current.runtime!=='kotlin-dex-v1'||current.revision!==102)throw Error('Published repository changed; review its new revision before migration');
const sourceDir=path.join(addons,'single-packages'),sourceIds=fs.readdirSync(sourceDir).filter(x=>/^p\d{3}$/.test(x)).sort();
const expected=['p002','p003','p004','p005','p006','p007','p008','p009','p011','p012','p013','p014','p015','p016','p017','p018','p019','p020','p021','p022'];
if(JSON.stringify(sourceIds)!==JSON.stringify(expected))throw Error('Single-package list/order differs from the approved Android P-code sequence');
const sdk=process.env.ANDROID_HOME||process.env.ANDROID_SDK_ROOT;if(!sdk)throw Error('ANDROID_HOME is required');
const platform=['android-37.0','android-37'].map(p=>path.join(sdk,'platforms',p,'android.jar')).find(fs.existsSync);if(!platform)throw Error('Android 37 platform is required');
const nativeClasses=path.join(root,'android/native/build/intermediates/compile_app_classes_jar/debug/bundleDebugClassesToCompileJar/classes.jar');
const apiJar=path.join(root,'android/pluginApi/build/libs/pluginApi.jar');
const aar=path.join(addons,'runtime/build/outputs/aar/addonRuntime-debug.aar');
for(const f of [nativeClasses,apiJar,aar])if(!fs.existsSync(f))throw Error('Build prerequisite missing: '+path.relative(root,f));
fs.mkdirSync(out,{recursive:false});
const build=path.join(root,'android/native/build/production-addon-v2');fs.mkdirSync(build,{recursive:true});
const classes=path.join(build,'classes.jar'),dex=path.join(build,'plugin.jar');
cp.execFileSync('python',['-c','from pathlib import Path; from zipfile import ZipFile; import sys; Path(sys.argv[2]).write_bytes(ZipFile(sys.argv[1]).read("classes.jar"))',aar,classes]);
const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const d8Log=fs.openSync(path.join(build,'d8-build.log'),'w');
try{
 cp.execFileSync(java,['-cp',path.join(sdk,'build-tools/36.1.0/lib/d8.jar'),'com.android.tools.r8.D8','--release','--min-api','23','--lib',platform,'--classpath',nativeClasses,'--classpath',apiJar,'--output',dex,classes],{stdio:['ignore',d8Log,d8Log],maxBuffer:8*1024*1024});
}catch(error){throw Error('D8 failed. See local build log: android/native/build/production-addon-v2/d8-build.log');}
finally{fs.closeSync(d8Log);}
const jar=fs.readFileSync(dex);validateJar(jar);
const policyRaw=fs.readFileSync(path.join(addons,'shared/network-policy.source.json')),policy=JSON.parse(policyRaw);
if(policy.schemaVersion!==1||policy.revision!==2||!Array.isArray(policy.rules)||policy.rules.length<100)throw Error('Shared network policy is not the reviewed revision 2 source');
const write=(relative,bytes)=>{const file=path.join(out,relative);fs.mkdirSync(path.dirname(file),{recursive:true});fs.writeFileSync(file,bytes);};
const raw=value=>Buffer.from(JSON.stringify(value,null,2)+'\n');
const sign=(bytes)=>crypto.sign('sha256',bytes,key).toString('base64')+'\n';
const signed=(relative,bytes)=>{write(relative,bytes);write(relative.replace(/\.json$/,'.sig'),Buffer.from(sign(bytes)));};
const policyPath=`network-policy/${policy.revision}/network-policy.json`;
signed(policyPath,policyRaw);
const entries=[];
for(const id of sourceIds){
 const spec=JSON.parse(fs.readFileSync(path.join(sourceDir,id,'source.json'),'utf8'));
 if(spec.id!==id||spec.type!=='site'||typeof spec.site?.id!=='string'||!spec.site.id||!spec.entryClass||spec.minSdk!==23)throw Error('Invalid single-site source metadata for '+id);
 const manifest={...spec,schemaVersion:2,platform:'android',runtime:'kotlin-dex-v2',sdkMin:2,sdkMax:3,
  version:packageVersion,name:id.toUpperCase(),minAppVersionCode:appCode,minSdk:23,
  minNetworkPolicyRevision:spec.minNetworkPolicyRevision||policy.revision,dependencies:[]};
 delete manifest.origins;
 manifest.site={...spec.site};
 if(manifest.site.embeddedPlayback){delete manifest.site.embeddedPlayback.mediaOrigins;manifest.site.embeddedPlayback.commonNetwork=true;}
 const prefix=`packages/${id}/${packageVersion}/`;
 manifest.artifact={path:prefix+'plugin.jar',size:jar.length,sha256:hash(jar)};
 const body=raw(manifest);
 if(body.length>65536||manifest.minNetworkPolicyRevision>policy.revision)throw Error('Manifest contract/policy mismatch for '+id);
 signed(prefix+'manifest.json',body);write(prefix+'plugin.jar',jar);
 entries.push({id,type:'site',name:id.toUpperCase(),version:packageVersion,minAppVersionCode:appCode,manifest:prefix+'manifest.json',manifestSha256:hash(body)});
}
const index={schemaVersion:2,platform:'android',runtime:'kotlin-dex-v2',id:current.id,name:current.name,publicKey:publicB64,
 revision:current.revision+1,networkPolicy:{path:policyPath,sha256:hash(policyRaw),size:policyRaw.length,revision:policy.revision},packages:entries};
if(index.revision!==103)throw Error('Unexpected repository revision');
signed(INDEX,raw(index));
for(const entry of entries){
 const mRaw=fs.readFileSync(path.join(out,entry.manifest));
 if(hash(mRaw)!==entry.manifestSha256||!crypto.verify('sha256',mRaw,publicKey,Buffer.from(fs.readFileSync(path.join(out,entry.manifest.replace(/\.json$/,'.sig')),'utf8').trim(),'base64')))throw Error('Manifest signature/hash failed: '+entry.id);
 const artifact=fs.readFileSync(path.join(out,`packages/${entry.id}/${packageVersion}/plugin.jar`));
 if(hash(artifact)!==JSON.parse(mRaw).artifact.sha256)throw Error('Artifact hash failed: '+entry.id);
}
const indexRaw=fs.readFileSync(path.join(out,INDEX));
if(!crypto.verify('sha256',indexRaw,publicKey,Buffer.from(fs.readFileSync(path.join(out,INDEX.replace(/\.json$/,'.sig')),'utf8').trim(),'base64')))throw Error('Final repository signature failed');
console.log(JSON.stringify({appVersion,appCode,packageVersion,packages:entries.length,indexRevision:index.revision,policyRevision:policy.revision,jarBytes:jar.length,publisherFingerprint:hash(publicDer),output:out},null,2));
