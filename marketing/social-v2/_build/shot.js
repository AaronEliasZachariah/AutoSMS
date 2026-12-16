// usage: node shot.js page.html out_prefix "?v=a" t1 t2 ...
const launch=require('./launch.js'),path=require('path');
(async()=>{const [,,page,pre,q,...ts]=process.argv;const b=await launch();const p=await b.newPage();await p.setViewport({width:1080,height:1920});
p.on('pageerror',e=>console.log('[err]',e.message));
await p.goto('file://'+path.resolve(page)+q);await p.evaluate(()=>window.__ready);
for(const t of ts){await p.evaluate(t=>render(t),+t);await p.screenshot({path:`${pre}_${t}.png`});}
console.log(await p.evaluate(()=>JSON.stringify(SCN.map(s=>[s.t0.toFixed(2),s.t1.toFixed(2)]))));await b.close()})();
