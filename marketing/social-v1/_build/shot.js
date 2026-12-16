// usage: node shot.js page.html out.png t1,t2,... [query]  -> contact strip of times
const launch=require('./launch.js'),path=require('path');
(async()=>{const [,,page,out,ts,q]=process.argv;const b=await launch();const p=await b.newPage();await p.setViewport({width:1080,height:1920});
p.on('pageerror',e=>console.log('[err]',e.message));p.on('console',m=>{if(['error','warning'].includes(m.type()))console.log('[console]',m.text())});
await p.goto('file://'+path.resolve(page)+(q||''));await p.evaluate(()=>window.__ready);
for(const t of ts.split(',')){await p.evaluate(t=>render(t),+t);await p.screenshot({path:`${out}_${(+t).toFixed(2)}.jpg`,type:'jpeg',quality:80});}
await b.close()})();
