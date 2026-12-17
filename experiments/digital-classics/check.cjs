const {chromium}=require('playwright'),assert=require('assert'),path=require('path'),fs=require('fs');
(async()=>{
 const browser=await chromium.launch({executablePath:'C:/Program Files/Google/Chrome/Application/chrome.exe',headless:true});
 try{
 const page=await browser.newPage({viewport:{width:1440,height:960}}),errors=[];
 page.on('pageerror',err=>{errors.push(err.message);console.log(err.message.slice(0,200))});
 page.on('console',m=>{if(m.type()==='error')console.log(m.text().slice(0,120))});
 const ready=async()=>{
   await page.waitForFunction(()=>document.querySelector('#progress').textContent.includes('09 / 09'),null,{timeout:120000});
   await page.evaluate(()=>Promise.all(Array.from(document.querySelectorAll('.tile img'),im=>im.decode())));
   console.log(await page.evaluate(()=>Array.from(document.querySelectorAll('.tile img'),im=>im.naturalWidth).join(',')));
 };
 const shot=async n=>page.screenshot({path:'build/'+n+'.jpg',quality:92,fullPage:true});
 const click=s=>page.click(s,{timeout:3500});
 console.time('load');
 await page.goto(require('url').pathToFileURL(path.resolve('Digital Classics.html')).href);
 await ready();console.timeEnd('load');await shot('studio');
 await click('#detail');await shot('detail');await click('#detail');
 await click('#compare');await page.selectOption('#base','shot');assert.equal(await page.getAttribute('#origin','src'),'frames/1.jpg');await page.selectOption('#base','same');assert.equal(await page.getAttribute('#origin','src'),'looks/room-same-C-2004.jpg');await page.selectOption('#base','5');assert.equal(await page.getAttribute('#origin','src'),'looks/room-mix-F-2006.jpg');await click('#zin');await click('#ahead');await shot('compare');await click('#close');
 await click('#blind');await click('#likes button:first-child');await click('.votes button:first-child');await page.fill('#notes','More warmth');
 await click('#next');await click('#likes button:last-child');await page.evaluate(()=>Object.defineProperty(navigator,'clipboard',{value:{writeText:async t=>window.testFeedback=t}}));await click('#copy');assert(await page.evaluate(()=>window.testFeedback===feedback()));
 console.log('Report',await page.evaluate(()=>feedback()),await page.locator('#status').textContent());
 if(await page.isVisible('#summary'))await page.keyboard.press('Escape');
 await click('#blind');await click('[data-mode=raw]');await ready();await shot('capture');
 await click('[data-mode=same]');await ready();await shot('sim');
 await page.selectOption('#scene','city');await ready();await shot('daylight');
 console.time('16mp');await page.setInputFiles('#file','frames/0.jpg');await page.waitForFunction(()=>document.querySelector('#scene').value==='custom');await ready();
 assert(await page.evaluate(()=>[...document.querySelectorAll('.tile img')].every(im=>im.naturalWidth<=4608)));
 console.timeEnd('16mp');await page.selectOption('#scene','room');await ready();await page.setViewportSize({width:1366,height:768});await shot('laptop');
 await page.setViewportSize({width:390,height:844});await shot('small');
 assert.deepEqual(errors,[]);console.log('PASS');
 }finally{await browser.close()}
})().catch(err=>{console.error(err.message.slice(0,300));process.exitCode=1})
