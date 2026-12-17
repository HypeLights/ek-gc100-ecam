function openViewer(){
 if(!id||!get(id))return;
 zoom=detail;$('#base').value='ref';const sel=$('#base');sel.length=1;
 if(mode==='mix'){sel.add(new Option('Camera only','shot'));sel.add(new Option('Same photo','same'))}
 for(let i=1;i<=8;i++)if(get(i))sel.add(new Option('vs '+name(i),String(i)));
 $('#viewer').showModal();view()
}
function view(){
 const pickLeft=$('#base').value;
 const a=get(id), b=pickLeft==='same'?cache.get('room/same'+id):Number(pickLeft)?get(Number(pickLeft)):original(pickLeft==='shot'?id:0);
 $('#target').src=a.url;$('#origin').src=b.url;
 $('#right').textContent=name(id);$('#viewTitle').textContent=name(id)+'  /  '+modeNames[mode];
 const scale=Math.min($('#stage').clientWidth/a.w,$('#stage').clientHeight/a.h);
 $('#pair').style.width=Math.floor(a.w*scale)+'px';$('#pair').style.height=Math.floor(a.h*scale)+'px';
 transform($('#target'),zoom);transform($('#origin'),zoom);setPressed($('#zin'),zoom);
 $('#pair').style.cursor=zoom?'zoom-out':'zoom-in';wipe()
}
function wipe(){
 const pct=Number($('#wipe').value);
 $('#cut').style.clipPath='inset(0 '+(100-pct)+'% 0 0)';$('#line').style.left=pct+'%';
}
$('#wipe').oninput=wipe;$('#base').onchange=view;
$('#pair').onclick=e=>{
 if(!zoom){const box=$('#pair').getBoundingClientRect();x=Math.min(1,Math.max(0,((e.clientX-box.left)/box.width*3-.5)/2));y=Math.min(1,Math.max(0,((e.clientY-box.top)/box.height*3-.5)/2))}
 zoom=!zoom;view()
};
$('#zin').onclick=()=>{zoom=!zoom;view()};
$('#viewer').onclose=()=>render();$('#close').onclick=()=>$('#viewer').close();
$('#compare').onclick=openViewer;
window.onresize=()=>{if($('#viewer').open)view()};
document.onkeydown=e=>{
 if(e.target.matches('textarea,select,input')||$('#summary').open)return;
 if(e.key==='ArrowRight'||e.key==='ArrowLeft'){e.preventDefault();shift(e.key==='ArrowRight'?1:-1)}
};
start();
