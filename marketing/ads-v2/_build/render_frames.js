// usage: node render_frames.js page.html frameDir W H FPS DUR start end [query]
const launch=require('./launch.js'),fs=require('fs'),path=require('path');
(async()=>{
  const [,,page,dir,W,H,FPS,DUR,s0,s1,q]=process.argv;
  fs.mkdirSync(dir,{recursive:true});
  const b=await launch();const p=await b.newPage();await p.setViewport({width:+W,height:+H,deviceScaleFactor:1});
  p.on('pageerror',e=>console.log('[err]',e.message));p.on('console',m=>{if(m.type()==='error')console.log('[console]',m.text())});
  await p.goto('file://'+path.resolve(page)+(q||''));await p.evaluate(()=>window.__ready);
  const n=Math.round(+FPS*+DUR);const a=s0?+s0:0,e=s1?Math.min(+s1,n):n;
  for(let i=a;i<e;i++){
    await p.evaluate(t=>window.__render(t),i/+FPS);
    await p.screenshot({path:path.join(dir,`f${String(i).padStart(4,'0')}.jpg`),type:'jpeg',quality:94});
    if(i%60===0)console.log(dir,i,'/',n);
  }
  await b.close();
})();
