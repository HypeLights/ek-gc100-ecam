// The camera path uses each separate JPEG. Only the single-source path approximates exposure.
function develop(pixels,w,h,id,hybrid) {
 const p=profiles[id], d=pixels.data, stride=w*4, buf=new Uint8ClampedArray(d.length);
 const limitX=w-1.001,limitY=h-1.001;
 function sample(x,y,c){
   x=Math.min(limitX,Math.max(0,x)); y=Math.min(limitY,Math.max(0,y));
   const u=x|0,v=y|0,a=x-u,b=y-v,k=v*stride+u*4+c;
   return (1-b)*(d[k]+a*(d[k+4]-d[k]))+b*(d[k+stride]+a*(d[k+stride+4]-d[k+stride]));
 }
 let k=0;
 for(let y=0;y<h;y++)for(let x=0;x<w;x++,k+=4){
   let u=x-w/2,v=y-h/2,rx=u*2/w,ry=v*2/h,r=(rx*rx+ry*ry)*.5;
   let a=x-u*p.barrel*r,b=y-v*p.barrel*r,f=r*p.fringe;
   buf[k]=sample(a+f*rx,b+f*ry,0);
   buf[k+1]=sample(a,b,1);
   buf[k+2]=sample(a-f*rx,b-f*ry,2);
 }
 let seed=43783+id;
 function grain(){seed=Math.imul(seed,1664525)+1013904223|0;return seed/2147483648}
 const power=hybrid?.34:1,exp=hybrid?1:2**tune[id],sat=1+power*(p.sat-1),curve=power*(p.curve-1);
 const [cr,cg,cb]=p.cast.map(c=>1+(c-1)*power);
 const detail=p.sharp*(hybrid?.74:1);
 const noiseR=new Float32Array(w),noiseB=new Float32Array(w);
 const step=id>=7?4:2;
 k=0;
 for(let y=0;y<h;y++){
   if(y%step===0)for(let x=0;x<w;x+=step){noiseR[x]=grain()+grain();noiseB[x]=grain()+grain()}
   for(let x=0;x<w;x++,k+=4){
     const l=x?k-4:k,r=x<w-1?k+4:k,t=y?k-stride:k,b=y<h-1?k+stride:k;
     const red=buf[k],green=buf[k+1],blue=buf[k+2];
     const dr=red-.25*(buf[l]+buf[r]+buf[t]+buf[b]);
     const dg=green-.25*(buf[l+1]+buf[r+1]+buf[t+1]+buf[b+1]);
     const db=blue-.25*(buf[l+2]+buf[r+2]+buf[t+2]+buf[b+2]);
     const edge=Math.max(-28,Math.min(28,(.26*dr+.6*dg+.14*db)*detail));
     const Y=.28*red+.57*green+.15*blue,z=Y/255,fall=1-.70*z;
     const u=x*2/w-1,v=y*2/h-1;
     const light=exp*(1-p.vig*(u*u+v*v)*.5);
     const mid=Y+curve*(Y-108)*(.48+2*z*(1-z)) + p.black*(1-z);
     const n=fall*p.noise*(grain()+grain()+grain()),j=x-x%step;
     const nr=noiseR[j]*fall*p.chroma,nb=noiseB[j]*fall*p.chroma;
     const a=Math.max(0,red-green),g=Math.max(0,green-(red+blue)*.5),s=Math.max(0,blue-red);
     const base=mid*light+edge+n;
     d[k]=(base+((red-Y)*sat+a*p.red-.4*s*p.sky-dr*p.soft)*light)*cr+nr;
     d[k+1]=(base+((green-Y)*sat+g*p.green-.24*a*p.red-dg*p.soft)*light)*cg-(nr+nb)*.27;
     d[k+2]=(base+((blue-Y)*sat+s*p.sky-g*p.green*.58-db*p.soft)*light)*cb+nb;
   }
 }
}
let cachedBitmap;
self.onmessage=async({data:{blob,id,hybrid}})=>{
 let img;
 try{
   img=hybrid?await createImageBitmap(blob):(cachedBitmap??=await createImageBitmap(blob));
   const p=profiles[id],scale=Math.min(1,id===7?640/Math.max(img.width,img.height):Math.sqrt(p.mp*1e6/(img.width*img.height)));
   const w=Math.max(2,Math.round(img.width*scale)),h=Math.max(2,Math.round(img.height*scale));
   if(w>16384||h>16384)throw Error('Try a less panoramic image.');
   const canvas=new OffscreenCanvas(w,h),ctx=canvas.getContext('2d',{alpha:false,willReadFrequently:true});
   ctx.imageSmoothingQuality='high';ctx.fillStyle='white';ctx.fillRect(0,0,w,h);ctx.drawImage(img,0,0,w,h);
   let pixels=ctx.getImageData(0,0,w,h);
   develop(pixels,w,h,id,hybrid);ctx.putImageData(pixels,0,0);
   self.postMessage({id,w,h,file:await canvas.convertToBlob({type:'image/jpeg',quality:p.q})});
 }catch(err){self.postMessage({id,error:err.message})}finally{if(hybrid)img?.close()}
};
