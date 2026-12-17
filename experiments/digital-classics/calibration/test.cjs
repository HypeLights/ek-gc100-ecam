const fs=require('fs'),{chromium}=require('playwright'),assert=require('assert'),sharp=require('sharp');
(async()=>{
 const browser=await chromium.launch({executablePath:'C:/Program Files/Google/Chrome/Application/chrome.exe',headless:true});
 try{
 const page=await browser.newPage({viewport:{width:1440,height:960}}),errors=[];
 page.on('pageerror',e=>{errors.push(e.message);console.log(e.message.slice(0,200))});
 const ready=async()=>{await page.waitForFunction(()=>!document.querySelector('#save').hidden,null,{timeout:16000});console.log(await page.locator('#dimensions').textContent())};
 const save=async(name)=>{
 const dl=page.waitForEvent('download');await page.click('#save');await (await dl).saveAs(name);
 let b=fs.readFileSync(name),j=fs.readFileSync('calibration/db.jpg');
 function segments(b){let a=[];for(let i=2;b[i]===255&&b[i+1]!==218;){let n=b.readUInt16BE(i+2);if([219,192,196].includes(b[i+1]))a.push(b.slice(i,i+2+n));i+=2+n}return a}
 assert.deepEqual(segments(b),segments(j));assert(segments(b).length===3);
 const im=sharp(b,{failOn:'warning'});await im.clone().raw().toBuffer();await im.resize(680).toFile(name+'.sm.jpg');
 console.log('Frame, quantizers, Huffman tables identical. Fully decoded.',b.length)
 };
 await page.goto(require('url').pathToFileURL(require('path').resolve('A80 Study.html')).href);
 await ready();await save('A80-38mm.jpg');await page.screenshot({path:'calibration/study.jpg',quality:92,fullPage:true});
 await page.selectOption('#base','old');await page.click('#zoom');await page.mouse.move(350,320);await page.screenshot({path:'calibration/detail.jpg',quality:92});
 await page.click('#zoom');await page.click('#crop');await ready();await save('A80-full.jpg');
 await page.setInputFiles('#upload','build/havana.jpg');await ready();await page.click('#reset');await ready();assert.deepEqual(errors,[]);
 console.log('PASS')
 }finally{await browser.close()}
})().catch(e=>{console.error(e.message.slice(0,300));process.exitCode=1})
