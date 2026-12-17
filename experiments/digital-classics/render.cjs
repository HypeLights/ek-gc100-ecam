const fs=require('fs'),sharp=require('sharp');
const {profiles,develop}=Function('const self={};\n'+['profiles','engine'].map(f=>fs.readFileSync('app/'+f+'.js','utf8')).join('\n')+'\nreturn {profiles,develop}')();
const index={};
(async()=>{
 fs.mkdirSync('looks',{recursive:true});
 for(const scene of ['room/mix','room/same','city/same']){
 for(let id=1;id<=8;id++){
   const k=scene+id,url='looks/'+scene.replace('/','-')+'-'+profiles[id].name+'.jpg';
   const p=profiles[id],hybrid=scene==='room/mix';
   const input=scene==='city/same'?'build/havana.jpg':'frames/'+(hybrid?id:0)+'.jpg';
   const src=sharp(input),m=await src.metadata();
   const scale=Math.min(1,id===7?640/Math.max(m.width,m.height):Math.sqrt(p.mp*1e6/(m.width*m.height)));
   const w=Math.round(m.width*scale),h=Math.round(m.height*scale);
   const raw={width:w,height:h,channels:4};
   const data=await src.resize(w,h,{fit:'fill'}).ensureAlpha().raw().toBuffer();
   develop({data:new Uint8ClampedArray(data.buffer,data.byteOffset,data.length)},w,h,id,hybrid);
   await sharp(data,{raw}).removeAlpha().jpeg({quality:Math.round(p.q*100)}).toFile(url);
   index[k]={url,w,h};
 }console.log(scene,'ready');
 }
 fs.writeFileSync('looks/index.json',JSON.stringify(index))
})();
