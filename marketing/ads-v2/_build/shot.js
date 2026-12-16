// usage: node shot.js page.html out.png W H [t1,t2,...]  -> renders window.__render(t) and screenshots
const launch=require('./launch.js');
(async()=>{
  const [,,page,out,W,H,ts]=process.argv;
  const b=await launch();
  const p=await b.newPage();await p.setViewport({width:+W,height:+H,deviceScaleFactor:1});
  p.on('console',m=>console.log('[page]',m.text()));p.on('pageerror',e=>console.log('[err]',e.message));
  await p.goto('file://'+require('path').resolve(page));
  await p.evaluate(()=>window.__ready);
  const list=(ts||'0').split(',');
  for(const t of list){await p.evaluate(t=>window.__render(t),+t);
    const f=list.length>1?out.replace('.png',`_${t}.png`):out;await p.screenshot({path:f});console.log('wrote',f)}
  await b.close();
})();
