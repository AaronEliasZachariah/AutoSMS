// usage: node shot.js id prefix t1 t2 ...
const launch=require('./launch.js'),path=require('path');
(async()=>{const [,,id,pre,...ts]=process.argv;const b=await launch();const p=await b.newPage();await p.setViewport({width:1080,height:1920});
p.on('pageerror',e=>console.log('[err]',e.message));p.on('console',m=>{if(['error','warning'].includes(m.type()))console.log('[console]',m.text())});
await p.goto('file://'+path.resolve('v3.html')+'?id='+id);await p.evaluate(()=>window.__ready);
console.log('DUR',await p.evaluate(()=>DUR));
for(const t of ts){await p.evaluate(t=>render(t),+t);await p.screenshot({path:`${pre}_${t}.png`});}
await b.close()})();
