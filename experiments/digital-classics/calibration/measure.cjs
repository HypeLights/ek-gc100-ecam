const fs=require('fs'),sharp=require('sharp'),assert=require('assert');
process.chdir(__dirname);
function jpeg(j){
 const segments={};for(let i=2;i<j.length&&j[i]===255&&j[i+1]!==218;){
   const t=j[i+1],n=j.readUInt16BE(i+2);segments[t]=[...(segments[t]||[]),...j.slice(i+4,i+2+n)];i+=2+n
 }
 const q=segments[219],frame=segments[192],ht=segments[196];
 assert.deepEqual(frame,[8,6,168,8,224,3,1,33,0,2,17,1,3,17,1]);assert(q.length===130&&q[0]===0&&q[65]===1);
 return {q,frame,ht}
}
const mean=a=>a.reduce((s,n)=>s+n,0)/a.length;
const clamp=t=>Math.max(0,Math.min(255,t));
function rgb([l,a,b]){
 const tr=t=>t>6/29?t**3:(t-4/29)*108/841;
 let y=(l+16)/116,X=.96422*tr(y+a/500),Y=tr(y),Z=.82521*tr(y-b/200);
 return [3.133856*X-1.616867*Y-.490615*Z,-.978768*X+1.916142*Y+.033454*Z,.071945*X-.228991*Y+1.405243*Z].map(v=>clamp(255*(v<.0031308?v*12.92:1.055*v**(1/2.4)-.055)))
}
function solve(rows,lambda){
 let n=rows[0][0].length;
 let a=Array.from({length:n},(_,i)=>Array.from({length:n+1},(_,j)=>rows.reduce((s,[x,y])=>s+x[i]*(j===n?y:x[j]),i===j?lambda:0)));
 for(let i=0;i<n;i++){
 let v=a[i][i];a[i]=a[i].map(u=>u/v);
 for(let j=0;j<n;j++)if(j!==i){let d=a[j][i];a[j]=a[j].map((r,k)=>r-d*a[i][k])}
 }return a.map(r=>r[n])
}
function fit(patches){
 const basis=features; patches=patches.concat([0,255].map(t=>({src:[t,t,t],dst:[t,t,t]})));
 return [0,1,2].map(c=>solve(patches.map(p=>[basis(...p.src),p.dst[c]-p.src[c]]),.075))
}
function features(r,g,b){
 const x=(r-g)/100,z=(b-g)/100,l=(r+2*g+b)/510-1;
 return [1,l,l*l,x,z,x*l,z*l,x*z,x*x,z*z,l*l*l]
}
function predict(mat,p){
 let f=features(...p);return p.map((a,i)=>clamp(a+mat[i].reduce((s,w,j)=>s+w*f[j],0)))
}
function edge(img){
 const px=(x,y)=>img[(y+160)*2272+x+1040];
 const lines=[];
 for(let y=42;y<=480;y++){
 let x=0;while(x<130&&px(x,y)>120)x++;
 const light=mean(Array.from({length:16},(_,i)=>px(x-25+i,y))),dark=mean(Array.from({length:16},(_,i)=>px(x+10+i,y)));
 assert(light>160&&dark<40);
 const value=k=>(light-px(k,y))/(light-dark);
 const center=x-1+(.5-value(x-1))/(value(x)-value(x-1));
 lines.push({x,y,center,value});
 }
 // Align the slanted edge by a line fitted to the row crossings.
 const [a,b]=solve(lines.map(r=>[[1,r.y],r.center]),0);
 const samples=Array.from({length:65},()=>[]);
 for(const r of lines)for(let k=r.x-10;k<=r.x+10;k++){
 let i=Math.round((k-a-b*r.y)*8)+32;if(i>=0&&i<65)samples[i].push(r.value(k))
 }
 let esf=samples.map(mean);
 function pos(p){let i=esf.findIndex(v=>v>=p);return (i-1+(p-esf[i-1])/(esf[i]-esf[i-1]))/8-4}
 const taps=[0,1,2,3].map(d=>(esf[36+8*d]-esf[28+8*d]+esf[36-8*d]-esf[28-8*d])/2);
 const total=taps[0]+2*(taps[1]+taps[2]+taps[3]);
 return {width:pos(.9)-pos(.1),taps:taps.map(v=>v/total),rows:lines.length}
}
(async()=>{
 let codec;for(const file of ['db','ca1','res','house']){
  const j=fs.readFileSync(file+'.jpg'),hdr=jpeg(j);assert(j.slice(0,7500).includes('Canon PowerShot A80'));
  if(codec)assert.deepEqual(codec,hdr);else codec=hdr
 }
 let chart=await sharp('db.jpg').removeAlpha().raw().toBuffer(),patches=[];
 for(let row of fs.readFileSync('chart.txt','utf8').split(/\r?\n/)){
   if(!/^[A-F][1-4]\s/.test(row))continue;
   let [key,...lab]=row.split(/\s+/),col=+key[1]-1,i=key.charCodeAt(0)-65;
   let x=Math.round(390+col*137+2*i),y=884-i*139;
   let dst=[0,0,0],noise=[0,0,0];let pixels=0;
   for(let v=y-37;v<=y+37;v++)for(let u=x-37;u<=x+37;u++){
     let k=(v*2272+u)*3;pixels++;
     const dif=c=>(chart[k-3+c]+chart[k+3+c]-2*chart[k+c])/Math.sqrt(6);
     const r=dif(0),g=dif(1),b=dif(2),l=.299*r+.587*g+.114*b;
     noise[0]+=l*l;noise[1]+=((b-l)*.564)**2;noise[2]+=((r-l)*.713)**2;
     for(let c=0;c<3;c++)dst[c]+=chart[k+c];
   }
   patches.push({key,src:rgb(lab.map(Number)),dst:dst.map(v=>v/pixels),noise:noise.map(v=>Math.sqrt(v/pixels))})
 }
 assert(patches.length===24);
 const rmse=(a,b)=>mean(a.map((x,i)=>(x-b[i])**2));
 const score=fn=>Math.sqrt(mean(patches.map(p=>rmse(p.dst,fn(p)))));
 let mat=fit(patches);
 const stats={initial:score(p=>p.src),fitted:score(p=>predict(mat,p.src)),loo:score(p=>predict(fit(patches.filter(v=>v!==p)),p.src))};
 const lens=edge(await sharp('res.jpg').greyscale().raw().toBuffer());
 console.log(stats,lens);
 for(let p of patches.filter(p=>p.key[1]==='4'))console.log(p.key,p.src.map(Math.round),p.dst.map(Math.round),p.noise.map(v=>v.toFixed(2)));
 const model={codec,patches,stats,mat,lens};
 fs.writeFileSync('model.json',JSON.stringify(model,null,2))
})();

