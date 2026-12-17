// Baseline 8-bit JPEG. Read the actual zigzag quantizers and canonical Huffman
// definitions extracted from four independent source files. No EXIF impersonation.
function encode422(p,w,h,codec){
 const zz=[0,1,8,16,9,2,3,10,17,24,32,25,18,11,4,5,12,19,26,33,40,48,41,34,27,20,13,6,7,14,21,28,35,42,49,56,57,50,43,36,29,22,15,23,30,37,44,51,58,59,52,45,38,31,39,46,53,60,61,54,47,55,62,63];
 let bytes=new Uint8Array(w*h*5+2048),n=0;
 function add(a){if(n>=bytes.length){let more=new Uint8Array(n*2);more.set(bytes);bytes=more}bytes[n++]=a}
 function segment(k,a){add(255);add(k);add((a.length+2)>>8);add(a.length+2);for(let v of a)add(v)}
 add(255);add(216);
 segment(219,codec.q);
 segment(192,[8,h>>8,h&255,w>>8,w&255,...codec.frame.slice(5)]);
 segment(196,codec.ht);
 segment(218,[3,1,0,2,17,3,17,0,63,0]);
 const tables={},ht=codec.ht;
 for(let a=0;a<ht.length;){
  const tree=tables[ht[a++]]=new Int32Array(256),counts=ht.slice(a,a+16);a+=16;
  let code=0;
  for(let i=1;i<=16;i++,code*=2)for(let k=0;k<counts[i-1];k++)tree[ht[a++]]=(code++<<5)|i
 }
 let pending=0,nb=0;
 function bits(value,len){
  pending=(pending<<len)|value;nb+=len;
  while(nb>=8){nb-=8;let b=(pending>>>nb)&255;add(b);if(b===255)add(0)}
 }
 function sym(tree,key){let v=tree[key];if(!v)throw Error('Undefined JPEG code '+key);bits(v>>>5,v&31)}
 function val(tree,run,a){
   let len=32-Math.clz32(Math.abs(a));sym(tree,run*16+len);if(len)bits(a<0?a+(1<<len)-1:a,len)
 }
 const coeff=new Float64Array(64),tmp=new Float64Array(64),out=new Float64Array(64),dc=[0,0,0];
 for(let k=0;k<8;k++)for(let x=0;x<8;x++)coeff[k*8+x]=.5*(k?1:Math.SQRT1_2)*Math.cos((2*x+1)*k*Math.PI/16);
 function dot(v,u,d,c){return v[u]*coeff[c]+v[u+d]*coeff[c+1]+v[u+d*2]*coeff[c+2]+v[u+d*3]*coeff[c+3]+v[u+d*4]*coeff[c+4]+v[u+d*5]*coeff[c+5]+v[u+d*6]*coeff[c+6]+v[u+d*7]*coeff[c+7]}
 function block(data,chan){
  const color=chan?1:0,offset=color*65+1,ac=tables[16+color],q=codec.q;
  for(let r=0;r<64;r+=8)for(let j=0;j<8;j++)tmp[r+j]=dot(data,r,1,j*8);
  for(let r=0;r<64;r+=8)for(let j=0;j<8;j++)out[r+j]=dot(tmp,j,8,r);
  const a=Math.round(out[0]/q[offset]);val(tables[color],0,a-dc[chan]);dc[chan]=a;
  let run=0;for(let j=1;j<64;j++){
   const k=Math.round(out[zz[j]]/q[offset+j]);if(!k){run++;continue}
   while(run>=16){sym(ac,240);run-=16}
   val(ac,run,k);run=0
  }
  if(run)sym(ac,0)
 }
 const y0=new Float32Array(64),y1=new Float32Array(64),cb=new Float32Array(64),cr=new Float32Array(64);
 for(let y=0;y<h;y+=8)for(let x=0;x<w;x+=16){
  for(let row=0;row<8;row++){
   const base=Math.min(h-1,y+row)*w;
   for(let j=0;j<8;j++){
    const a=4*(base+Math.min(w-1,x+2*j)),b=4*(base+Math.min(w-1,x+2*j+1));
    let l=.299*p[a]+.587*p[a+1]+.114*p[a+2],m=.299*p[b]+.587*p[b+1]+.114*p[b+2];
    let arr=j<4?y0:y1,k=row*8+(j%4)*2;
    arr[k]=l-128;arr[k+1]=m-128;
    cb[row*8+j]=.282167*(p[a+2]+p[b+2]-l-m);
    cr[row*8+j]=.356633*(p[a]+p[b]-l-m);
   }
  }
  block(y0,0);block(y1,0);block(cb,1);block(cr,2)
 }
 if(nb)bits((1<<(8-nb))-1,8-nb);add(255);add(217);
 return bytes.slice(0,n)
}
