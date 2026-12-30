// Real DEX, isolated QA publisher; no site code or production package is changed.
const fs=require('node:fs'),path=require('node:path'),crypto=require('node:crypto');
const {spawnSync}=require('node:child_process');
const root=path.resolve(__dirname,'..');
const parent=path.join(root,'tools/Derleme ve Deneme Çıktıları/Test ve Doğrulama/otomatik-onarim-201');
const output=path.resolve(root,process.argv[2]||path.relative(root,path.join(parent,'repair-dex-fixture')));
if(path.dirname(output)!==parent||!/^repair-dex-[a-z0-9-]+$/.test(path.basename(output))||fs.existsSync(output))throw Error('Choose a fresh repair-dex topic under the current local QA report');
const keyDir=path.join(process.env.LOCALAPPDATA,'FilmMerkezi/qa-keys');fs.mkdirSync(keyDir,{recursive:true});
const keyPath=path.join(keyDir,'automatic-repair-fixture.pem');
if(!fs.existsSync(keyPath))fs.writeFileSync(keyPath,crypto.generateKeyPairSync('rsa',{modulusLength:2048}).privateKey.export({type:'pkcs8',format:'pem'}));
const key=crypto.createPrivateKey(fs.readFileSync(keyPath));
const publicKey=crypto.createPublicKey(key).export({type:'spki',format:'der'}).toString('base64');
for(const relative of ['Android-Eklentiler/v3/filmmerkezi-android-repository.json','GitHub Yayın/Film-Merkezi-AndroidTV-GoogleTV-Eklentiler/filmmerkezi-android-repository.json']){
 const file=path.join(root,relative);if(fs.existsSync(file)&&JSON.parse(fs.readFileSync(file,'utf8')).publicKey===publicKey)throw Error('Production publisher rejected');
}
const sdk=process.env.ANDROID_HOME||process.env.ANDROID_SDK_ROOT,java=process.env.JAVA_HOME;
const platform=path.join(sdk,'platforms/android-37.0/android.jar'),api=path.join(root,'android/pluginApi/build/libs/pluginApi.jar');
const hash=b=>crypto.createHash('sha256').update(b).digest('hex');
function run(cmd,args){const result=spawnSync(cmd,args,{encoding:'utf8'});if(result.status!==0)throw Error((result.stdout||'')+(result.stderr||''));}
fs.mkdirSync(output,{recursive:true});
function sign(relative,value){const bytes=Buffer.from(JSON.stringify(value,null,2)+'\n');const file=path.join(output,relative);fs.mkdirSync(path.dirname(file),{recursive:true});fs.writeFileSync(file,bytes);fs.writeFileSync(file.replace(/\.json$/,'.sig'),crypto.sign('sha256',bytes,key).toString('base64')+'\n');return {path:relative,sha256:hash(bytes),size:bytes.length};}
const policy={...sign('network-policy/1/network-policy.json',{schemaVersion:1,revision:1,rules:[{id:'fixture',host:'example.com',match:'exact',uses:['site','api','media','player','script','image','subtitle']}]}),revision:1};
function compile(id,version,broken=false){
 const work=path.join(output,'build',id+'-'+version);fs.mkdirSync(work,{recursive:true});
 const source=path.join(work,'RepairFixture.java');
 fs.writeFileSync(source,`package app.filmmerkezi.addon.qa;
import app.filmmerkezi.tv.pluginapi.*;
import org.json.*;
public final class RepairFixture implements Plugin {
 public String call(String operation,String payload,PluginHost host) throws Exception {
  JSONObject request=new JSONObject(payload),site=request.getJSONObject("site");
  if(operation.equals("describe")){${broken?'throw new IllegalStateException("Controlled startup failure");':'return new JSONObject().put("sdk",3).put("version","'+version+'").toString();'}}
  if(operation.equals("search")||operation.equals("browse")){
   JSONObject card=new JSONObject().put("schemaVersion",2).put("title","Repair fixture ${id} ${version}")
    .put("ref",new JSONObject().put("siteId",site.getString("id")).put("pageUrl","https://example.com/fixture").put("kind","movie"));
   return new JSONObject().put("version","${version}").put("cards",new JSONArray().put(card)).put("next",JSONObject.NULL).toString();
  }
   if(operation.equals("trim"))return "{}";
  throw new IllegalArgumentException("Unsupported fixture operation");
 }
}`);
 const classes=path.join(work,'classes'),dex=path.join(work,'dex');fs.mkdirSync(classes);fs.mkdirSync(dex);
 run(path.join(java,'bin/javac.exe'),['-encoding','UTF-8','-source','8','-target','8','-classpath',api+path.delimiter+platform,'-d',classes,source]);
 const classJar=path.join(work,'classes.jar');run(path.join(java,'bin/jar.exe'),['cf',classJar,'-C',classes,'.']);
 run(path.join(java,'bin/java.exe'),['-cp',path.join(sdk,'build-tools/36.1.0/lib/d8.jar'),'com.android.tools.r8.D8','--release','--min-api','23','--lib',platform,'--classpath',api,'--output',dex,classJar]);
 const packageId=id==='repair-fixture'?'p998':'p999';
 const prefix=`packages/${packageId}/${version}/`,jar=path.join(output,prefix,'plugin.jar');fs.mkdirSync(path.dirname(jar),{recursive:true});run(path.join(java,'bin/jar.exe'),['cf',jar,'-C',dex,'classes.dex']);const bytes=fs.readFileSync(jar);
 const manifest={schemaVersion:3,platform:'android',runtime:'kotlin-dex-v3',sdkMin:3,sdkMax:4,id:packageId,type:'site',name:'Repair QA',version,minAppVersionCode:59,minSdk:23,minNetworkPolicyRevision:1,
 entryClass:'app.filmmerkezi.addon.qa.RepairFixture',dependencies:[],site:{id,name:'Repair QA',base:'https://example.com'},
 artifact:{path:prefix+'plugin.jar',sha256:hash(bytes),size:bytes.length}};
 const signed=sign(prefix+'manifest.json',manifest);
 return {id:packageId,type:'site',name:manifest.name,version,minAppVersionCode:59,manifest:signed.path,manifestSha256:signed.sha256};
}
const old=compile('repair-fixture','3.0.0'),good=compile('repair-fixture','3.0.1'),bad=compile('repair-fixture','3.0.2',true),healthy=compile('healthy-fixture','3.0.0');
for(const [label,revision,main] of [['old',1,old],['good',2,good],['bad',3,bad]])sign(`indexes/${label}.json`,{schemaVersion:3,platform:'android',runtime:'kotlin-dex-v3',id:'qa-auto-repair',name:'Automatic repair QA',publicKey,revision,networkPolicy:policy,packages:[main,healthy]});
console.log(JSON.stringify({output,publisher:hash(Buffer.from(publicKey,'base64')),cases:['old','good','bad']}));
