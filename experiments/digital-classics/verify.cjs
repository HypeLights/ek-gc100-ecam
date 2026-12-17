const fs=require("fs"),sharp=require("sharp"),assert=require("assert");
function tags(e){
 if(!e)return {};
 let t=e.subarray(6),le=t.toString('ascii',0,2)=='II',u16=i=>le?t.readUInt16LE(i):t.readUInt16BE(i),u32=i=>le?t.readUInt32LE(i):t.readUInt32BE(i),o={};
 function scan(a){for(let j=0;j<u16(a);j++){
 let i=a+2+j*12,k=u16(i),p=u32(i+8);
 if(k===34665)scan(p);
 if(k===34855)o.iso=u16(i+8);
 if(k===33434)o.seconds=u32(p)/u32(p+4);
 if(k===33437)o.f=u32(p)/u32(p+4);
 if(k===37380)o.ev=(u32(p)|0)/u32(p+4);
 }}scan(u32(4)); return o;
}
(async()=>{let data=[],sizes=[6681668,5338067,6773852,5571992,6785791,6078923,6856365,5774392,5457592];
for(let i=0;i<9;i++){
 let b=fs.readFileSync('frames/'+i+'.jpg');assert.equal(b.length,sizes[i]);let im=sharp(b,{failOn:'warning'}),m=await im.metadata();
 assert(m.width*m.height>15500000 && m.format==='jpeg');await im.clone().raw().toBuffer();
 let info={width:m.width,height:m.height,orientation:m.orientation,...tags(m.exif),hash:require('crypto').createHash('sha256').update(b).digest('hex')}; console.log(i,JSON.stringify(info).slice(0,110));data.push(info);
 await im.autoOrient().resize(520).toFile('build/base'+i+'.jpg')
} assert.equal(new Set(data.map(s=>s.hash)).size,9);fs.writeFileSync('frames/verified.json',JSON.stringify(data,null,2))})();
