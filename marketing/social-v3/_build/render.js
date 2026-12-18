// usage: node render.js page.html frameDir start end [query]   (end=-1 => all) ; writes meta json next to frameDir
const launch=require('./launch.js'),fs=require('fs'),path=require('path');
(async()=>{
  const [,,page,dir,s0,s1,q]=process.argv;fs.mkdirSync(dir,{recursive:true});
  const b=await launch();const p=await b.newPage();await p.setViewport({width:1080,height:1920,deviceScaleFactor:1});
  p.on('pageerror',e=>console.log('[err]',e.message));p.on('console',m=>{if(['error','warning'].includes(m.type()))console.log('[console]',m.text())});
  await p.goto('file://'+path.resolve(page)+(q||''));await p.evaluate(()=>window.__ready);
  const meta=await p.evaluate(()=>({dur:DUR,sfx:SFX,music:MUSIC}));
  fs.writeFileSync(dir+'.json',JSON.stringify(meta));
  const n=Math.round(30*meta.dur);const a=+s0,e=(+s1<0)?n:Math.min(+s1,n);
  for(let i=a;i<e;i++){
    await p.evaluate(t=>render(t),i/30);
    await p.screenshot({path:path.join(dir,`f${String(i).padStart(4,'0')}.jpg`),type:'jpeg',quality:92});
  }
  await b.close();console.log('rendered',dir,a,e,'of',n);
})();
