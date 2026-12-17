const fs=require('fs'),read=n=>fs.readFileSync('calibration/'+n,'utf8');
let page=read('page.html').replace('/*KERNEL*/',()=> 'const model='+JSON.stringify(require('./model.json'))+';\n'+read('codec.js')+'\n'+read('apply.js'));
const base=fs.readFileSync('frames/0.jpg').toString('base64');
page=page.replace(/const i=new Image\(\);i\.src=inputURL;.*?image\]\)/s,()=> "const encoded='"+base+"';const arr=Uint8Array.fromBase64?Uint8Array.fromBase64(encoded):Uint8Array.from(atob(encoded),c=>c.charCodeAt(0));cur.postMessage({blob:new Blob([arr],{type:'image/jpeg'}),crop})");
fs.writeFileSync('A80 Study.html',page);
