/* social-v1 kit: scenes, camera, captions, characters, fx. relies on common.js */
const W=1080,H=1920,FPS=30;
const INK='#1d1233';
const Q=new URLSearchParams(location.search);
const HOOK=Q.get('h')||'a';
const rr=(seed)=>{let a=seed|0;return()=>{a|=0;a=a+0x6D2B79F5|0;let t=Math.imul(a^a>>>15,1|a);t=t+Math.imul(t^t>>>7,61|t)^t;return((t^t>>>14)>>>0)/4294967296}};
const st=fitStage(W,H);
const cam=el('<div id="cam"></div>',st);
const capLayer=el('<div style="position:absolute;inset:0;pointer-events:none"></div>',st);
const fxLayer=el('<div style="position:absolute;inset:0;pointer-events:none"></div>',st);
const SFX=[],MUSIC=[],FREEZE=[],CAMFX=[],CAPS=[],BURSTS=[],FLASHES=[],SCENES=[];
const sfx=(t,n,v=1,hv='')=>{if(!hv||hv.includes(HOOK))SFX.push([t,n,v])};
const isH=l=>l.includes(HOOK);
const music=(t0,t1,style,v=1)=>MUSIC.push({t0,t1,style,v});
const show=(e,on)=>{e.style.display=on?'block':'none'};
const pop=(e,t,t0,t1,{from=.3,x=0,y=0,r=0,s=1}={})=>{ // overshoot pop-in, hide after t1
  const on=t>=t0&&t<t1;e.style.display=on?'block':'none';if(!on)return false;
  const p=PB(t,t0,t0+.28);const k=from+(1-from)*p;e.style.opacity=clamp(p*3);
  e.style.transform=`translate(${x}px,${y}px) scale(${k*s}) rotate(${r}deg)`;return true};
/* ---------- scenes ---------- */
function scene(t0,t1,{bg='#222',upd=null,pin=0}={}){
  const root=el(`<div class="scene" style="background:${bg}"></div>`,cam);
  const s={root,t0,t1,upd,pin};SCENES.push(s);return s;
}
/* ---------- camera ---------- */
const punch=(t0,amp=.09,dur=.3)=>CAMFX.push({k:'p',t0,amp,dur});
const shake=(t0,dur=.5,amp=22)=>CAMFX.push({k:'s',t0,dur,amp});
const drift=(t0,t1,z0,z1,x0=0,y0=0,x1=0,y1=0)=>CAMFX.push({k:'d',t0,t1,z0,z1,x0,y0,x1,y1});
const flash=(t0,dur=.25,col='#fff')=>FLASHES.push({t0,dur,col});
/* ---------- captions ---------- */
// markup: *yellow* ^red^ ~green~ `cyan` ; | = line break
function cap(t0,t1,text,{y=1150,size=92,rot=0,sw,left=60,w=860,stag=.055,fromS=.2,v=''}={}){
  const e=el(`<div class="kc" style="top:${y}px;left:${left}px;width:${w}px;font-size:${size}px;${sw?`--sw:${sw}px;`:`--sw:${Math.round(size*.19)}px;`}"></div>`,capLayer);
  let act='';
  text=text.replace(/\|/g,' | ').replace(/  +/g,' ');
  text.split(' ').forEach(wd=>{
    if(wd==='|'){e.appendChild(document.createElement('br'));return}
    let tx=wd;const MK={'*':'y','^':'r','~':'g','`':'c'};
    if(!act&&MK[tx[0]]){act=tx[0];tx=tx.slice(1)}
    let c=act?MK[act]:'';
    const m=act&&tx.match(new RegExp('^(.*)\\'+act+'([^A-Za-z0-9]*)$'));
    if(m){tx=m[1]+m[2];act=''}
    const s=document.createElement('span');s.className='cw '+c;s.textContent=tx;e.appendChild(s);e.appendChild(document.createTextNode(' '));
  });
  const o={e,t0,t1,v,rot,stag,fromS,ws:[...e.querySelectorAll('.cw')]};CAPS.push(o);return o;
}
function updCaps(t){
  CAPS.forEach(c=>{const on=t>=c.t0&&t<c.t1&&(!c.v||c.v.includes(HOOK));c.e.style.display=on?'block':'none';if(!on)return;
    c.ws.forEach((w,i)=>{const p=PB(t,c.t0+i*c.stag,c.t0+i*c.stag+.22);const k=c.fromS+(1-c.fromS)*p;
      w.style.opacity=clamp(p*4);w.style.transform=`scale(${k}) translateY(${(1-clamp(p))*30}px)`});
    const out=clamp((t-(c.t1-.08))/.08);c.e.style.opacity=1-out;
    c.e.style.transform=`rotate(${c.rot}deg)`;
  });
}
/* ---------- emoji bursts ---------- */
function burst(t0,x,y,list,{n=10,spd=900,size=90,life=1.1,grav=1500,seed=1,up=true}={}){
  const R=rr(seed);const ps=[];
  for(let i=0;i<n;i++){const a=(up?-Math.PI/2:0)+(R()-.5)*(up?2.4:6.28);const v=spd*(.45+R()*.7);
    const e=el(`<div class="emo" style="position:absolute;left:0;top:0;font-size:${size*(.7+R()*.6)}px;line-height:1;display:none">${list[i%list.length]}</div>`,fxLayer);
    ps.push({e,vx:Math.cos(a)*v,vy:Math.sin(a)*v,rot:(R()-.5)*600,sp:(R()-.5)*500});}
  BURSTS.push({t0,x,y,ps,life,grav});
}
function updBursts(t){BURSTS.forEach(b=>{const d=t-b.t0;b.ps.forEach(p=>{
  if(d<0||d>b.life){p.e.style.display='none';return}
  p.e.style.display='block';const x=b.x+p.vx*d,y=b.y+p.vy*d+.5*b.grav*d*d;
  p.e.style.transform=`translate(${x-40}px,${y-40}px) rotate(${p.rot+p.sp*d}deg) scale(${Math.min(1,d*8)*(1-Math.max(0,(d-b.life*.7)/(b.life*.3)))})`})})}
/* ---------- freeze / record scratch ---------- */
function freeze(t0,dur,text,{sub=''}={}){
  const e=el(`<div style="position:absolute;inset:0;display:none;background:radial-gradient(circle,rgba(0,0,0,0) 40%,rgba(0,0,0,.6) 100%)"></div>`,fxLayer);
  const bar=el(`<div class="kc" style="top:760px;font-size:150px;--sw:30px"></div>`,e);bar.textContent=text;
  FREEZE.push({t0,t1:t0+dur,e,bar});sfx(t0,'scratch');
}
/* ---------- render ---------- */
function frameTime(t){for(const f of FREEZE)if(t>=f.t0&&t<f.t1)return f.t0;return t}
function render(t){
  const tt=frameTime(t);
  SCENES.forEach(s=>{const on=tt>=s.t0&&tt<s.t1;s.root.style.display=on?'block':'none';if(on&&s.upd)s.upd(tt-s.t0,tt)});
  // camera
  let sc=1,cx=0,cy=0;
  CAMFX.forEach(f=>{
    if(f.k==='p'){const d=t-f.t0;if(d>=0&&d<f.dur){sc+=f.amp*Math.pow(1-d/f.dur,2)}}
    else if(f.k==='s'){const d=t-f.t0;if(d>=0&&d<f.dur){const a=f.amp*Math.pow(1-d/f.dur,1.5);cx+=Math.sin(d*97)*a;cy+=Math.cos(d*83)*a*.8}}
    else if(f.k==='d'&&t>=f.t0){const p=eio(clamp((t-f.t0)/(f.t1-f.t0)));sc*=lerp(f.z0,f.z1,p);cx+=lerp(f.x0,f.x1,p);cy+=lerp(f.y0,f.y1,p)}
  });
  SCENES.forEach(s=>{if(s.pin&&t>=s.t0&&t<s.t0+.3){const d=(t-s.t0)/.3;sc*=1+s.pin*Math.pow(1-d,2)}});
  const fz=FREEZE.find(f=>t>=f.t0&&t<f.t1);
  cam.style.transform=`translate(${cx}px,${cy}px) scale(${sc})`;
  cam.style.filter=fz?'grayscale(1) contrast(1.15)':'none';
  FREEZE.forEach(f=>{f.e.style.display=(f===fz)?'block':'none';if(f===fz){const p=PB(t,f.t0,f.t0+.12);f.bar.style.transform=`scale(${.4+.6*p}) rotate(-4deg)`;f.bar.style.opacity=clamp(p*4)}});
  updCaps(t);updBursts(t);
  let fl=0,fc='#fff';FLASHES.forEach(f=>{const d=(t-f.t0)/f.dur;if(d>=0&&d<1&&1-d>fl){fl=1-d;fc=f.col}});
  const fe=$('.flash',fxLayer)||el('<div class="flash"></div>',fxLayer);fe.style.background=fc;fe.style.opacity=fl*.9;
  fxLayer.appendChild(fe);
}
/* ---------- bg patterns ---------- */
const bgDots=(c1,c2='rgba(255,255,255,.14)',s=64)=>`radial-gradient(${c2} ${s*.12}px,transparent ${s*.14}px) 0 0/${s}px ${s}px,${c1}`;
const bgStripe=(c1,c2,s=90)=>`repeating-linear-gradient(135deg,${c1} 0 ${s}px,${c2} ${s}px ${s*2}px)`;
const bgGrad=(a,b)=>`linear-gradient(170deg,${a},${b})`;
function rays(parent,col='rgba(255,255,255,.22)',n=24){ // returns updater for rotating sunburst
  const e=el(`<div style="position:absolute;left:-700px;top:-400px;width:2480px;height:2480px;border-radius:50%;background:repeating-conic-gradient(${col} 0 ${180/n}deg,transparent ${180/n}deg ${360/n}deg);-webkit-mask-image:radial-gradient(circle,#000 0,transparent 70%)"></div>`,parent);
  return t=>{e.style.transform=`rotate(${t*12}deg)`};
}
function speedLines(parent,col='rgba(255,255,255,.55)'){
  const e=el(`<div style="position:absolute;inset:-200px;-webkit-mask-image:radial-gradient(circle at 50% 50%,transparent 28%,#000 75%)"></div>`,parent);
  return t=>{const k=Math.floor(t*24);e.style.background=`repeating-conic-gradient(from ${k*7.3}deg at 50% 50%,${col} 0 1.2deg,transparent 1.2deg ${5+(k%3)*1.5}deg)`};
}
function floor(parent,y,col='rgba(0,0,0,.18)'){return el(`<div style="position:absolute;left:0;right:0;top:${y}px;bottom:0;background:${col}"></div>`,parent)}
/* ---------- bubbles ---------- */
function bub(parent,html,{x,y,w,size=52,cls='',tail=null,tx=60}={}){
  const e=el(`<div class="bub ${cls}" style="left:${x}px;top:${y}px;${w?`width:${w}px;`:''}font-size:${size}px;transform-origin:${tail==='l'?'10% 100%':tail==='r'?'90% 100%':'50% 100%'}">${html}${tail?`<div class="tail" style="${tail==='b'||tail==='l'||tail==='r'?`bottom:-21px;${tail==='r'?'right':'left'}:${tx}px`:''}"></div>`:''}</div>`,parent);
  return e;
}
/* ---------- characters ---------- */
const ACC={
 shades:`<g><rect x="-66" y="-208" width="58" height="40" rx="12" fill="#0d0d14"/><rect x="8" y="-208" width="58" height="40" rx="12" fill="#0d0d14"/><rect x="-10" y="-196" width="20" height="7" fill="#0d0d14"/><path d="M-56 -200l14 0M18 -200l14 0" stroke="#fff" stroke-width="5" stroke-linecap="round" opacity=".5"/></g>`,
 bun:`<g><circle cx="0" cy="-282" r="30" fill="#6b3b24" stroke="${INK}" stroke-width="6"/><path d="M-60 -226 Q0 -300 60 -226 Q30 -250 0 -250 Q-30 -250 -60 -226Z" fill="#6b3b24" stroke="${INK}" stroke-width="6" stroke-linejoin="round"/></g>`,
 spikes:`<g fill="#222" stroke="${INK}" stroke-width="6" stroke-linejoin="round"><path d="M-62 -236 L-52 -296 L-26 -252 L-6 -310 L16 -256 L44 -302 L52 -240 Q0 -270 -62 -236Z"/></g>`,
 cap:(c='#ff4d6d')=>`<g><path d="M-70 -232 Q0 -320 70 -232Z" fill="${c}" stroke="${INK}" stroke-width="6" stroke-linejoin="round"/><path d="M40 -236 Q100 -240 112 -224 Q80 -218 44 -224Z" fill="${c}" stroke="${INK}" stroke-width="6" stroke-linejoin="round"/></g>`,
 beard:`<path d="M-62 -150 Q-70 -80 0 -78 Q70 -80 62 -150 Q40 -112 0 -112 Q-40 -112 -62 -150Z" fill="#8a8a96" stroke="${INK}" stroke-width="6" stroke-linejoin="round"/>`,
 stache:`<path d="M-44 -142 Q-20 -158 0 -140 Q20 -158 44 -142 Q22 -122 0 -134 Q-22 -122 -44 -142Z" fill="#3a2a22" stroke="${INK}" stroke-width="5" stroke-linejoin="round"/>`,
 bow:`<g transform="translate(50 -262)"><path d="M0 0 L-34 -20 L-34 20Z M0 0 L34 -20 L34 20Z" fill="#ff7ac8" stroke="${INK}" stroke-width="5" stroke-linejoin="round"/><circle r="9" fill="#ff7ac8" stroke="${INK}" stroke-width="5"/></g>`,
 ribs:`<g stroke="${INK}" stroke-width="7" stroke-linecap="round" fill="none"><path d="M-40 -110 Q0 -92 40 -110"/><path d="M-46 -82 Q0 -64 46 -82"/><path d="M-44 -56 Q0 -40 44 -56"/><path d="M0 -118 V-46"/></g>`,
 tie:`<path d="M0 -112 L-14 -100 L-9 -52 L0 -40 L9 -52 L14 -100Z" fill="#e63950" stroke="${INK}" stroke-width="5" stroke-linejoin="round"/>`,
 towel:`<g><path d="M-74 -236 Q0 -330 74 -236 Q70 -214 40 -222 Q0 -232 -40 -222 Q-70 -214 -74 -236Z" fill="#fff" stroke="${INK}" stroke-width="6" stroke-linejoin="round"/><path d="M-50 -250 Q0 -290 50 -250" stroke="#8fd3ff" stroke-width="8" fill="none" stroke-linecap="round"/></g>`,
 mask:`<g><rect x="-70" y="-210" width="140" height="48" rx="22" fill="#6a5acd" stroke="${INK}" stroke-width="6"/><path d="M-50 -190 q14 12 28 0M22 -190 q14 12 28 0" stroke="#fff" stroke-width="5" fill="none" stroke-linecap="round"/></g>`,
 partyhat:`<g><path d="M-34 -250 L0 -350 L34 -250Z" fill="#ffd23f" stroke="${INK}" stroke-width="6" stroke-linejoin="round"/><circle cx="0" cy="-352" r="12" fill="#ff5470" stroke="${INK}" stroke-width="5"/></g>`,
 whistle:`<g><path d="M0 -112 L-5 -80" stroke="#ddd" stroke-width="5"/><rect x="-18" y="-84" width="36" height="22" rx="10" fill="#d9dde6" stroke="${INK}" stroke-width="5"/></g>`,
 glasses:`<g fill="none" stroke="${INK}" stroke-width="6"><circle cx="-30" cy="-185" r="34"/><circle cx="30" cy="-185" r="34"/><path d="M-4 -188 h8"/></g>`,
 curl:`<g fill="#f2a43a" stroke="${INK}" stroke-width="6"><circle cx="-44" cy="-248" r="22"/><circle cx="-12" cy="-266" r="24"/><circle cx="24" cy="-264" r="24"/><circle cx="52" cy="-240" r="22"/></g>`,
 brain:`<g fill="none" stroke="#c4476a" stroke-width="7" stroke-linecap="round"><path d="M-50 -210 q14 -24 28 0 t28 0"/><path d="M-6 -250 q14 -20 26 0"/><path d="M-60 -170 q10 -22 24 -4"/><path d="M30 -176 q14 -22 30 0"/><path d="M-36 -120 q20 18 40 0 t30 -4"/></g>`
};
class Ch{
  constructor(parent,o={}){
    this.o=Object.assign({color:'#5B8CFF',w:1,h:1,acc:[],eyes:'n',seed:0,front:[]},o);
    const acc=this.o.acc.map(a=>typeof a==='function'?a():(ACC[a]||'')).join('');
    this.root=el(`<div style="position:absolute;left:0;top:0;width:0;height:0"><svg width="560" height="520" viewBox="-280 -440 560 520" style="position:absolute;left:-280px;top:-440px;overflow:visible">
     <ellipse class="sh" cx="0" cy="4" rx="84" ry="15" fill="rgba(0,0,0,.22)"/>
     <g class="legs"><path class="lL" stroke="${INK}" stroke-width="22" stroke-linecap="round" fill="none"/><path class="lR" stroke="${INK}" stroke-width="22" stroke-linecap="round" fill="none"/>
       <ellipse class="fL" rx="26" ry="14" fill="#fff" stroke="${INK}" stroke-width="6"/><ellipse class="fR" rx="26" ry="14" fill="#fff" stroke="${INK}" stroke-width="6"/></g>
     <g class="bd"><g class="beh"></g>
       <path class="body" d="M-76,-34 C-92,-120 -80,-262 0,-262 C80,-262 92,-120 76,-34 C46,-22 -46,-22 -76,-34Z" fill="${this.o.color}" stroke="${INK}" stroke-width="7" stroke-linejoin="round"/>
       <ellipse cx="-38" cy="-212" rx="16" ry="30" fill="#fff" opacity=".28" transform="rotate(14 -38 -212)"/>
       <g class="ab">${this.o.acc.includes('ribs')?ACC.ribs:''}${this.o.acc.includes('tie')?ACC.tie:''}${this.o.acc.includes('whistle')?ACC.whistle:''}</g>
       <g class="face"><g class="eyes"></g><g class="brows"></g><g class="mouth"></g><g class="cheeks"></g></g>
       <g class="acc">${this.o.acc.filter(a=>!['ribs','tie','whistle'].includes(a)).map(a=>typeof a==='function'?a():ACC[a]||'').join('')}</g>
       <g class="arm aL"></g><g class="arm aR"></g><g class="hold"></g><g class="sweat"></g>
     </g></svg></div>`,parent);
    const q=s=>this.root.querySelector(s);
    this.q=q;this.k={};
    this.legs=[q('.lL'),q('.lR'),q('.fL'),q('.fR')];
    this.bd=q('.bd');this.sh=q('.sh');
    this.skel=this.o.eyes==='dark';
    this.cache={};
  }
  set(s={}){
    const o=this.o,q=this.q,c=this.cache;
    const d=Object.assign({x:0,y:0,s:1,rot:0,flip:1,sx:1,sy:1,lift:0,look:[0,0],brow:0,browY:0,mouth:'smile',open:.5,blink:0,armL:20,armR:20,walk:null,hold:null,sweat:0,cheeks:0,t:0,eyeS:1,vis:1,shadow:1},s);
    this.root.style.display=d.vis?'block':'none';if(!d.vis)return this;
    this.root.style.transform=`translate(${d.x}px,${d.y}px) rotate(${d.rot}deg) scale(${d.s*d.flip},${d.s})`;
    // auto blink
    let bl=d.blink;const bt=((d.t*1000+o.seed*977)%3100);if(bt<130)bl=Math.max(bl,Math.sin(bt/130*Math.PI));
    // body
    const sx=d.sx*o.w,sy=d.sy*o.h;
    this.bd.setAttribute('transform',`translate(0 ${-d.lift}) scale(${sx} ${sy})`);
    this.sh.setAttribute('rx',84*(1-Math.min(.5,d.lift/500)));this.sh.setAttribute('opacity',d.shadow);
    // legs
    const w=d.walk;const ph=w===null?0:w;const sw=w===null?0:Math.sin(ph)*26,sw2=w===null?0:-sw;
    const l1=w===null?0:Math.max(0,Math.cos(ph))*22,l2=w===null?0:Math.max(0,-Math.cos(ph))*22;
    const gy=-d.lift*0.0;const by=-30-d.lift*0+(-0);
    const bot=-34-d.lift;
    const lp=(side,off,lf)=>`M${side*34} ${bot+4} L${side*34+off} ${-6-lf}`;
    this.legs[0].setAttribute('d',lp(-1,sw,l1));this.legs[1].setAttribute('d',lp(1,sw2,l2));
    this.legs[2].setAttribute('transform',`translate(${-34+sw} ${-6-l1})`);this.legs[3].setAttribute('transform',`translate(${34+sw2} ${-6-l2})`);
    // eyes
    const key=JSON.stringify([d.look,bl.toFixed(2),d.eyeS,d.mouth,d.open.toFixed(2),d.brow,d.browY,d.cheeks]);
    const dark=this.skel;
    let eh='';
    for(const sd of[-1,1]){const ex=sd*31,ey=-185,rx=25*d.eyeS,ry=31*d.eyeS*(1-bl*.92);
      if(dark)eh+=`<ellipse cx="${ex}" cy="${ey}" rx="${rx}" ry="${Math.max(2,ry)}" fill="#111" stroke="${INK}" stroke-width="5"/><circle cx="${ex+d.look[0]*8}" cy="${ey+d.look[1]*8}" r="${Math.min(8,ry*.5)}" fill="#fff"/>`;
      else eh+=`<ellipse cx="${ex}" cy="${ey}" rx="${rx}" ry="${Math.max(2,ry)}" fill="#fff" stroke="${INK}" stroke-width="6"/><circle cx="${ex+d.look[0]*11*d.eyeS}" cy="${ey+d.look[1]*13*d.eyeS}" r="${Math.min(12*d.eyeS,ry*.55)}" fill="${INK}"/><circle cx="${ex+d.look[0]*11*d.eyeS+4}" cy="${ey+d.look[1]*13*d.eyeS-4}" r="3.5" fill="#fff" opacity="${bl>.5?0:1}"/>`}
    q('.eyes').innerHTML=eh;
    // brows
    const a=d.brow*20,by2=-228-d.browY;let bh='';
    if(!o.acc.includes('shades')&&!o.acc.includes('mask')){for(const sd of[-1,1]){
      const ox=sd*50,ix=sd*10;bh+=`<path d="M${ox} ${by2+a*.45} L${ix} ${by2-a}" stroke="${INK}" stroke-width="9" stroke-linecap="round"/>`}}
    q('.brows').innerHTML=bh;
    // mouth
    q('.mouth').innerHTML=this.mouth(d.mouth,d.open);
    q('.cheeks').innerHTML=d.cheeks?`<ellipse cx="-58" cy="-146" rx="14" ry="9" fill="#ff7a9a" opacity="${.55*d.cheeks}"/><ellipse cx="58" cy="-146" rx="14" ry="9" fill="#ff7a9a" opacity="${.55*d.cheeks}"/>`:'';
    // arms
    const arm=(sd,ang,tgt)=>{const S=[sd*72,-120],A=ang*Math.PI/180,L=66;const Hx=S[0]+sd*Math.sin(A)*L,Hy=S[1]+Math.cos(A)*L;
      tgt.innerHTML=`<path d="M${S[0]} ${S[1]} L${Hx} ${Hy}" stroke="${INK}" stroke-width="28" stroke-linecap="round"/><path d="M${S[0]} ${S[1]} L${Hx} ${Hy}" stroke="${o.color}" stroke-width="16" stroke-linecap="round"/><circle cx="${Hx}" cy="${Hy}" r="17" fill="#fff" stroke="${INK}" stroke-width="6"/>`;return[Hx,Hy]};
    const hl=arm(-1,d.armL,q('.aL')),hr=arm(1,d.armR,q('.aR'));
    // hold
    const h=d.hold,hg=q('.hold');
    if(!h)hg.innerHTML='';
    else{const hp=h.hand==='L'?hl:hr;const rot=h.rot||0;let inner='';
      if(h.k==='phone'){inner=`<g transform="translate(0 -34)"><rect x="-27" y="-48" width="54" height="96" rx="11" fill="#20202c" stroke="${INK}" stroke-width="5"/><rect x="-22" y="-42" width="44" height="84" rx="7" fill="${h.col||'#aee6ff'}"/>${h.txt?`<text x="0" y="8" text-anchor="middle" font-family="Inter" font-weight="900" font-size="${h.fs||22}" fill="${h.tc||'#c00'}">${h.txt}</text>`:''}</g>`}
      else inner=`<text x="0" y="0" text-anchor="middle" font-family="Emo" font-size="${h.size||70}">${h.e}</text>`;
      hg.innerHTML=`<g transform="translate(${hp[0]+(h.dx||0)} ${hp[1]+(h.dy||0)}) rotate(${rot})">${inner}</g>`}
    // sweat
    const sg=q('.sweat');if(d.sweat>0){const k=(d.t*2)%1;sg.innerHTML=[[-96,-230],[100,-210]].map(([x,y],i)=>{const kk=(k+i*.5)%1;return`<path transform="translate(${x} ${y+kk*40})" d="M0 -18 Q14 6 0 14 Q-14 6 0 -18Z" fill="#7fd8ff" stroke="${INK}" stroke-width="4" opacity="${(1-kk)*d.sweat}"/>`}).join('')}else sg.innerHTML='';
    return this;
  }
  mouth(m,open){
    const S=`stroke="${INK}" stroke-width="8" stroke-linecap="round" stroke-linejoin="round"`,y=-124;
    switch(m){
      case'smile':return`<path d="M-28 ${y} Q0 ${y+26} 28 ${y}" fill="none" ${S}/>`;
      case'grin':return`<path d="M-38 ${y-6} Q0 ${y+4} 38 ${y-6} Q34 ${y+44} 0 ${y+44} Q-34 ${y+44} -38 ${y-6}Z" fill="#fff" ${S}/><path d="M-30 ${y+2} Q0 ${y+10} 30 ${y+2}" stroke="${INK}" stroke-width="3" fill="none" opacity=".4"/>`;
      case'o':return`<ellipse cx="0" cy="${y+6}" rx="${14+open*8}" ry="${16+open*10}" fill="#4a1022" ${S}/>`;
      case'scream':return`<path d="M-42 ${y-12} Q0 ${y-4} 42 ${y-12} Q46 ${y+58} 0 ${y+62} Q-46 ${y+58} -42 ${y-12}Z" fill="#4a1022" ${S}/><ellipse cx="0" cy="${y+48}" rx="26" ry="13" fill="#ff6f91"/>`;
      case'talk':return`<ellipse cx="0" cy="${y+8}" rx="${20+open*6}" ry="${4+open*22}" fill="#4a1022" ${S}/>`;
      case'flat':return`<path d="M-24 ${y+4} L24 ${y+4}" fill="none" ${S}/>`;
      case'sad':return`<path d="M-28 ${y+16} Q0 ${y-10} 28 ${y+16}" fill="none" ${S}/>`;
      case'smug':return`<path d="M-26 ${y+6} Q4 ${y+16} 32 ${y-8}" fill="none" ${S}/><path d="M32 ${y-8} l8 -6" ${S}/>`;
      case'wobble':return`<path d="M-30 ${y+6} l10 -10 l10 12 l10 -12 l10 12 l10 -10" fill="none" ${S}/>`;
      case'tongue':return`<path d="M-30 ${y} Q0 ${y+10} 30 ${y}" fill="none" ${S}/><path d="M-6 ${y+6} Q0 ${y+44} 14 ${y+6}Z" fill="#ff6f91" ${S}/>`;
      case'yawn':return`<ellipse cx="0" cy="${y+10}" rx="24" ry="${14+open*26}" fill="#4a1022" ${S}/>`;
      default:return''}
  }
}
/* squash & stretch helper: amt>0 stretch tall, <0 squash */
const ss=a=>({sx:1-a*.55,sy:1+a});
/* jump arc: returns {lift, ...} for local time u in [0,1] */
const arc=(u,h)=>4*h*u*(1-u);
/* ---------- end tag ---------- */
function endTag(t0,dur=1.9){
  const sc=scene(t0,t0+dur,{bg:'linear-gradient(160deg,#7A6CF2,#5B5BD6 50%,#3A38B0)'});
  const r=sc.root;
  const ring=el(`<div style="position:absolute;left:-300px;top:200px;width:1000px;height:1000px;border-radius:50%;background:radial-gradient(circle,rgba(255,255,255,.28),transparent 62%)"></div>`,r);
  const ic=el(`<img class="ecicon" src="img/icon.png" style="position:absolute;left:${490-150}px;top:400px;width:300px;height:300px">`,r);
  const tt=el(`<div class="kc" style="top:760px;font-size:96px;--sw:0px;text-shadow:0 6px 0 rgba(20,10,90,.35);-webkit-text-stroke:0;letter-spacing:-.03em;text-transform:none;line-height:1.05">AutoSMS –<br><span style="font-size:70px;font-weight:800">texts that send themselves</span></div>`,r);
  const pill=el(`<div style="position:absolute;left:0;top:1140px;width:980px;text-align:center"><span class="cta" style="font-family:Inter;font-size:56px;padding:30px 64px">Free on Google Play</span></div>`,r);
  const chips=el(`<div class="tick-row" style="position:absolute;left:0;top:1010px;width:980px;font-size:36px;font-family:Inter"><span class="tick" style="padding:.4em .9em">Free</span><span class="tick" style="padding:.4em .9em">No ads</span><span class="tick" style="padding:.4em .9em">No account</span></div>`,r);
  sc.upd=(t)=>{
    const p=PB(t,0,.4);ic.style.transform=`scale(${.4+.6*p}) rotate(${(1-p)*-12}deg)`;ic.style.opacity=clamp(p*3);
    const b=Math.sin(Math.max(0,t-.5)*7)*.03*Math.max(0,1-(t-.5)/1.2);ic.style.transform+=` scale(${1+b})`;
    const p2=PO(t,.15,.55);tt.style.opacity=p2;tt.style.transform=`translateY(${(1-p2)*40}px)`;
    const p3=PO(t,.35,.7);chips.style.opacity=p3;chips.style.transform=`translateY(${(1-p3)*30}px)`;
    const p4=PB(t,.5,.9);pill.style.opacity=clamp(p4*3);pill.style.transform=`scale(${.7+.3*p4})`;
    ring.style.transform=`scale(${1+.1*Math.sin(t*2)})`;
  };
  sfx(t0,'pop');sfx(t0+.18,'sparkle');sfx(t0+.5,'pop');
  return sc;
}
/* ---------- lock screen with AutoSMS notification (for phone mockups) ---------- */
function lockScreen(app,time='9:00',date='Fri 12 Mar'){
  const e=el(`<div class="page" style="background:linear-gradient(170deg,#2a2a6e,#5B5BD6 60%,#c9b8ff)"><div style="position:absolute;left:0;right:0;top:120px;text-align:center;color:#fff;font-family:Inter;font-weight:300"><div style="font-size:20px;opacity:.85;font-weight:500">${date}</div><div class="lt" style="font-size:96px;letter-spacing:-2px;line-height:1;font-weight:300">${time}</div></div></div>`,app);
  return e;
}
const phoneMain=()=>({});
/* ---------- more helpers ---------- */
const lerpc=(a,b,p)=>a+(b-a)*p;
const bubShow=(e,t,t0,t1=99,{dx=0,dy=0}={})=>{const on=t>=t0&&t<t1;e.style.display=on?'block':'none';if(on){const p=PB(t,t0,t0+.25);e.style.transform=`translate(${dx}px,${dy}px) scale(${.4+.6*p})`;e.style.opacity=clamp(p*3)}return on};
const tabCard=(parent,txt,col='#fff')=>el(`<div class="card2" style="width:300px;padding:14px 20px;font-size:34px;border-radius:22px;border-width:5px;background:${col};white-space:nowrap"><div style="font-size:20px;opacity:.5;margin-bottom:2px">● ● ●</div>${txt}</div>`,parent);
const phoneBody=()=>`<g><rect x="-48" y="-118" width="96" height="62" rx="12" fill="#aee6ff" stroke="${INK}" stroke-width="5"/><text x="0" y="-76" text-anchor="middle" font-family="Inter" font-weight="900" font-size="30" fill="#5B5BD6">AutoSMS</text></g>`;
const dropNotif=(n,tl,t0,y=330,x=-80)=>{const p=PB(tl,t0,t0+.4);n.style.display=tl>=t0?'block':'none';n.style.transform=`translate(${(1080-380*2.3)/2+x}px,${lerpc(-300,y,p)}px) scale(2.3)`;n.style.opacity=clamp(p*3)};
const THEME=['#4fa3ff','#ff9fbd','#6fd36f','#ffd23f','#b58cff','#ff8a5c'];
