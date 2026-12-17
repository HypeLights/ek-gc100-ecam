function processFrame(p,w,h,M){
 const taps=M.lens.taps,N=p.length,temp=new Float32Array(N);
 // A symmetric approximation to the center edge response, applied in both axes.
 for(let y=0;y<h;y++)for(let x=0;x<w;x++){
  const k=4*(y*w+x);
  for(let c=k;c<k+3;c++){
   let a=p[c]*taps[0];
   for(let d=1;d<=3;d++)a+=taps[d]*(p[c-4*Math.min(x,d)]+p[c+4*Math.min(w-x-1,d)]);
   temp[c]=a
  }
 }
 const mat=M.mat;
 function channel(m,v,x,z,l){return v+m[0]+l*(m[1]+l*(m[2]+l*m[10]))+x*(m[3]+m[5]*l+m[7]*z+m[8]*x)+z*(m[4]+m[6]*l+m[9]*z)}
 for(let y=0;y<h;y++)for(let x=0;x<w;x++){
  const k=4*(y*w+x);
  for(let c=k;c<k+3;c++){
   let a=temp[c]*taps[0];
   for(let d=1;d<=3;d++)a+=taps[d]*(temp[c-4*w*Math.min(y,d)]+temp[c+4*w*Math.min(h-y-1,d)]);
   p[c]=a
  }
  let r=p[k],g=p[k+1],b=p[k+2],u=(r-g)/100,v=(b-g)/100,l=(r+2*g+b)/510-1;
  p[k]=channel(mat[0],r,u,v,l);p[k+1]=channel(mat[1],g,u,v,l);p[k+2]=channel(mat[2],b,u,v,l)
 }
 // Estimate the existing high-frequency energy from flatter blocks. Do not
 // add a full second layer of noise to a JPEG already above the reference.
 const targets=M.patches.filter(t=>t.key[1]==='4').reverse().map(t=>[.299*t.dst[0]+.587*t.dst[1]+.114*t.dst[2],t.noise[0]]);
 function yAt(i){return .299*p[i]+.587*p[i+1]+.114*p[i+2]}
 const levels=targets.map(()=>[]);
 for(let y=0;y<=h-16;y+=16)for(let x=0;x<=w-16;x+=16){
   let sum=0,power=0;
   for(let j=0;j<16;j++)for(let i=1;i<15;i++){
     let k=((y+j)*w+x+i)*4,l=yAt(k);sum+=l;power+=(yAt(k-4)-2*l+yAt(k+4))**2
   }
   let avg=sum/224,bin=0;
   while(bin<5&&avg>(targets[bin][0]+targets[bin+1][0])*.5)bin++;
   levels[bin].push(power/(224*6))
 }
 let deficit=targets.map((v,i)=>{const a=levels[i].sort((a,b)=>a-b);return a.length<12?0:Math.sqrt(Math.max(0,v[1]**2-a[Math.floor(a.length*.2)]))});
 let seed=21345;function random(){seed=(Math.imul(seed,1664525)+1013904223)|0;return seed/2147483648}
 for(let k=0;k<N;k+=4){
   let l=yAt(k),i=0;
   while(i<5&&l>targets[i+1][0])i++;
   const alpha=i===5?0:Math.max(0,(l-targets[i][0])/(targets[i+1][0]-targets[i][0]));
   const sigma=deficit[i]*(1-alpha)+(deficit[i+1]||0)*alpha;
   const noise=sigma*(random()+random()+random());
   p[k]+=noise;p[k+1]+=noise;p[k+2]+=noise;
 }
 return deficit
}
self.onmessage=async({data:{blob,crop}})=>{
 try{
 const im=await createImageBitmap(blob),ratio=im.width/im.height,portrait=ratio<1;
 let sx=0,sy=0,sw=im.width,sh=im.height;
 if(crop){sw*=23/38;sh*=23/38;sx=(im.width-sw)/2;sy=(im.height-sh)/2}
 const factor=Math.min(1,2272/Math.max(sw,sh),1704/Math.min(sw,sh)),w=Math.floor(sw*factor+.00001),h=Math.floor(sh*factor+.00001);
 if(Math.min(w,h)<8)throw Error('Choose a larger photo.');
 const cv=new OffscreenCanvas(w,h),ctx=cv.getContext('2d',{alpha:false,willReadFrequently:true});
 ctx.imageSmoothingQuality='high';ctx.drawImage(im,sx,sy,sw,sh,0,0,w,h);im.close();
 const p=ctx.getImageData(0,0,w,h).data;
 let deficit=processFrame(p,w,h,model),bytes=encode422(p,w,h,model.codec);
 self.postMessage({w,h,deficit,file:new Blob([bytes],{type:'image/jpeg'})})
 }catch(err){self.postMessage({error:err.message})}
}
