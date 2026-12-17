const fs=require('fs');
const read=f=>fs.readFileSync('app/'+f,'utf8').replace(/^\uFEFF/,'');
const profiles=read('profiles.js');
const measured=require('./frames/verified.json');
const results=require('./looks/index.json');
measured.forEach((m,i)=>{
 const b=fs.readFileSync('frames/'+i+'.jpg');
 if(require('crypto').createHash('sha256').update(b).digest('hex')!==m.hash)throw Error('Frame changed');
});
const page=read('page.html').replace('/*STYLE*/',()=>read('style.css')).replace('/*ENGINE*/',()=>profiles+'\n'+read('engine.js')).replace('/*APP*/',()=>profiles+'\n'+read('ui.js')+'\n'+read('view.js')).replace('/*DATA*/',()=> 'const measured='+JSON.stringify(measured)+',results='+JSON.stringify(results)+';');
fs.writeFileSync('Digital Classics.html',page);console.log(page.length);
