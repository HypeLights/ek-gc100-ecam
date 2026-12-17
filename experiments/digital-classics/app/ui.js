const $=s=>document.querySelector(s),all=s=>[...document.querySelectorAll(s)],tiles=[],abc='0ABCDEFGH';
const templates={mix:"Nine GC100 exposures with simulated period optics, color and JPEG texture.",raw:"Nine separate GC100 JPEGs, straight from the camera. Settings shown are the requested recipe.",same:"One original for every look. All differences come from software."};
const modeNames={mix:'Camera + finish',raw:'Camera only',same:'Same photo'};
const storeKey='digital-classics-v1';
let db={};try{db=JSON.parse(localStorage.getItem(storeKey)||'{}')}catch{}
let scene='room',mode='mix',id=1,blind=false,detail=false,zoom=false,x=.19,y=.32;
let external,customKey='',worker,session=0,local=true;
const cache=new Map(Object.entries(results)),assets=new Map();
const key=()=> (scene==='custom'?customKey:scene)+'/'+mode;
function pick(){return db[key()]??=( {ratings:{},notes:{}} )}
function save(){try{localStorage.setItem(storeKey,JSON.stringify(db))}catch{local=false}$('#status').textContent=local?'':'Session only. Copy your picks before closing.'}
function setPressed(el,v){el.setAttribute('aria-pressed',String(!!v))}
function name(i){return i===0?'Original':blind?'Look '+abc[i]:profiles[i].name}
function source(i){return external}
function original(i){
 if(scene==='room')return {url:'frames/'+i+'.jpg',w:4608,h:3456};
 if(scene==='city')return {url:'build/havana.jpg',w:4489,h:2525};
 if(!assets.has(external))assets.set(external,{url:URL.createObjectURL(external),w:external.w,h:external.h});
 return assets.get(external);
}
function get(i){return !i||mode==='raw'?original(i):cache.get(key()+i)}
function size(a){return (a.w*a.h/1e6).toFixed(1)+' MP'}
function transform(img,v){img.style.transformOrigin=x*100+'% '+y*100+'%';img.style.transform=v?'scale(3)':'none';img.style.objectPosition=v?x*100+'% '+y*100+'%':''}
function renderTile(i){
 const tile=tiles[i],a=get(i),img=tile.querySelector('img');
 tile.classList.toggle('selected',i===id);tile.setAttribute('aria-current',i===id?'true':'false');
 if(a){if(img.getAttribute('src')!==a.url)img.src=a.url;img.hidden=false;img.style.visibility='visible'}
 else {img.style.visibility='hidden';img.removeAttribute('src')}
 transform(img,detail);
 tile.querySelector('.num').textContent=i?abc[i]:'REF';
 tile.querySelector('.label').textContent=name(i);
 tile.querySelector('em').textContent=!a?'Developing…':blind&&i?'':size(a);
 const b=pick();tile.querySelector('.vote').textContent=[b.ratings[i],b.color===i?'Color':'',b.texture===i?'Texture':''].filter(Boolean).join(' · ');
}
function render(){
 tiles.forEach((_,i)=>renderTile(i));
 const p=profiles[id],a=get(id),b=pick(),mask=blind&&id;
 $('#counter').textContent=id?'Look '+abc[id]+' / H':'Reference';
 $('#name').textContent=name(id);$('#model').textContent=mask?'Names hidden':id?p.model:scene==='room'?'Samsung Galaxy Camera':'Source photograph';
 $('#desc').textContent=mask?'Which colors feel right? Look closely at edges and shadows.':!id?'Unmodified source image.':mode==='raw'?'Capture recipe only. No added optics or JPEG effects.':p.about;
 let spec=a?a.w+' × '+a.h+'  ·  '+size(a):'Developing…';
 if(scene==='room'){
   const n=mode==='same'?0:id,m=measured[n],v=controls[n];
   spec+='\n1/'+Math.round(1/m.seconds)+' s  ·  f/'+m.f+'  ·  ISO '+m.iso;
   if(!mask)spec+='\n'+(m.ev>0?'+':'')+m.ev+' EV  ·  WDR '+(v[1]?'on':'off')+'  ·  WB '+v[5]+'/'+v[6]+'\nSharp '+v[2]+'  Tone '+v[3]+'  Color '+v[4];
 }
 $('#spec').textContent=mask?'Choose before revealing the names.':spec;
 $('#compare').disabled=!a||!id;$('#download').hidden=!a;
 if(a){$('#download').href=a.url;$('#download').download='ECam-'+scene+'-'+mode+'-'+name(id)+(!id&&scene==='custom'&&external.type!=='image/jpeg'?external.type==='image/png'?'.png':'.webp':'.jpg')}
 all('.votes button').forEach(el=>setPressed(el,b.ratings[id]===el.textContent));
 all('#likes button').forEach((el,j)=>setPressed(el,b[j?'texture':'color']===id));
 $('#rated').textContent=Object.keys(b.ratings).length+' / 9 rated';
 $('#notes').value=b.notes[id]||'';
 const ready=tiles.filter((_,i)=>get(i)).length;
 $('#progress').textContent=ready===9?'09 / 09 ready':ready+' / 9 ready';
 if($('#viewer').open)view();
}
function choose(n){id=n;render()}
function shift(delta){let n=id;do{n=(n+delta+9)%9}while($('#viewer').open&&(!n||!get(n)));choose(n)}
profiles.forEach((p,i)=>{
 const el=document.createElement('button');el.className='tile';el.innerHTML='<span class="frame"><img alt=""><span class="num"></span><span class="vote"></span></span><span class="caption"><span class="label"></span><em></em></span>';
 el.onclick=()=>choose(i);el.ondblclick=()=>{if(i&&get(i))openViewer()};
 $('#grid').appendChild(el);tiles.push(el);
});
function start(){
 session++;const token=session;
 worker?.terminate();$('#status').textContent='';
 $('#hint').textContent=templates[mode];$('#credit').hidden=scene!=='city';
 all('#modes button').forEach(el=>{el.disabled=scene!=='room'&&el.dataset.mode!=='same';setPressed(el,mode===el.dataset.mode)});
 render();
 const todo=[1,2,3,4,5,6,7,8].filter(n=>!get(n));if(!todo.length)return;
 const url=URL.createObjectURL(new Blob([$('#kernel').textContent],{type:'text/javascript'}));
 worker=new Worker(url);URL.revokeObjectURL(url);
 function next(){
   if(!todo.length){worker.terminate();return}
   const n=todo.splice(Math.max(0,todo.indexOf(id)),1)[0];
   worker.postMessage({id:n,blob:source(mode==='mix'?n:0),hybrid:mode==='mix'});
 }
 worker.onerror=e=>{$('#progress').textContent='Processing failed. Open in a current Chrome or Edge.';console.error(e.message)};
 worker.onmessage=({data:r})=>{
   if(token!==session)return;
   if(r.error){console.error(r.error);$('#progress').textContent=r.error;worker.terminate();return}
   cache.set(key()+r.id,{url:URL.createObjectURL(r.file),w:r.w,h:r.h});render();next();
 };next()
}
all('#modes button').forEach(el=>el.onclick=()=>{mode=el.dataset.mode;start()});
function changeScene(){
 scene=$('#scene').value;mode=scene==='room'?'mix':'same';x=scene==='room'?.19:.45;y=scene==='room'?.32:.60;
 start();
}
$('#scene').onchange=changeScene;
$('#open').onclick=()=>$('#file').click();
$('#file').onchange=()=>{loadFile($('#file').files[0]);$('#file').value=''};
document.ondragover=e=>e.preventDefault();document.ondrop=e=>{e.preventDefault();if(!$('#viewer').open)loadFile(e.dataTransfer.files[0])};
async function loadFile(f){
 if(!f)return;
 try{
   if(!['image/jpeg','image/webp','image/png'].includes(f.type))throw Error('Choose a JPEG, PNG or WebP.');
   const im=await createImageBitmap(f);f.w=im.width;f.h=im.height;im.close();
   if(f.w*f.h>65000000||Math.min(f.w,f.h)<2||Math.max(f.w,f.h)>16384)throw Error('Choose a smaller photo up to 65 MP and 16,384 px per side.');
   if(external){
     if(assets.has(external))URL.revokeObjectURL(assets.get(external).url);assets.delete(external);
     for(const [k,v] of cache)if(k.startsWith('local-')){URL.revokeObjectURL(v.url);cache.delete(k)}
   }
   external=f;customKey='local-'+f.size+'-'+f.lastModified;
   let opt=$('option[value="custom"]');if(!opt){opt=new Option('Your photo','custom');$('#scene').add(opt)}
   $('#scene').value='custom';changeScene()
 }catch(e){$('#status').textContent=e.message}
}
$('#prev').onclick=$('#back').onclick=()=>shift(-1);$('#next').onclick=$('#ahead').onclick=()=>shift(1);
$('#blind').onclick=()=>{blind=!blind;setPressed($('#blind'),blind);$('#blind').textContent=blind?'Reveal names':'Blind test';render()};
$('#detail').onclick=()=>{detail=!detail;setPressed($('#detail'),detail);render()};
all('.votes button').forEach(el=>el.onclick=()=>{let b=pick().ratings;if(b[id]===el.textContent)delete b[id];else b[id]=el.textContent;save();render()});
all('#likes button').forEach((el,j)=>el.onclick=()=>{let b=pick(),k=j?'texture':'color';if(b[k]===id)delete b[k];else b[k]=id;save();render()});
$('#notes').oninput=e=>{const b=pick().notes;if(e.target.value.trim())b[id]=e.target.value;else delete b[id];save()};
function feedback(){
 let lines=['E-Cam · Digital Classics'];
 for(const [k,b] of Object.entries(db)){
   if(!(Object.keys(b.ratings).length||Object.keys(b.notes).length||b.color!=null||b.texture!=null))continue;
   let [s,m]=k.split('/');
   lines.push('\n'+(s==='room'?'GC100 room':s==='city'?'Havana':'My photo')+' / '+modeNames[m]);
   for(const t of ['color','texture'])if(b[t]!=null)lines.push('Best '+t+' — '+profiles[b[t]].name);
   profiles.forEach((p,i)=>{if(b.ratings[i]||b.notes[i])lines.push(p.name+' · '+[b.ratings[i],b.notes[i]].filter(Boolean).join(' · '))})
 }return lines.join('\n')
}
$('#copy').onclick=async()=>{
 const txt=feedback();if(!txt.includes('\n')){$('#status').textContent='Pick a favorite or add a note first.';return}
 try{await navigator.clipboard.writeText(txt);$('#status').textContent='Copied. Paste your feedback into the chat.'}
 catch{$('#report').value=txt;$('#summary').showModal();$('#report').select()}
};

