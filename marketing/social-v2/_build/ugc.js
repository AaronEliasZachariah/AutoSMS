/* social-v2 UGC kit. needs common.js, TL (tl/<name>-<v>.js), NAME */
const W=1080,H=1920;
const Qs=new URLSearchParams(location.search);const VAR=Qs.get('v')||'a';
const st=fitStage(W,H);
const camL=el('<div style="position:absolute;inset:0;overflow:hidden"></div>',st);
const capL=el('<div style="position:absolute;inset:0;pointer-events:none"></div>',st);
const SFX=[],MUSIC=[],SCN=[],CAPS=[],CAPY=[[0,1130]],HIDECAP=[],TICKS=[],STK=[];
const sfx=(t,n,v=1)=>SFX.push([t,n,v]);
const LN=TL.lines;const B=i=>LN[i];const VOEND=LN[LN.length-1].t1;
const ENDT=VOEND+.5,DUR=ENDT+1.9;
const edge=i=>i<=0?0:(LN[i-1].t1+LN[i].t0)/2;
const show=(e,on)=>{e.style.display=on?'block':'none'};
const W3=(t,a,b)=>clamp((t-a)/(b-a));
/* ---- scene ---- */
function scene(i0,i1,{bg='#111',upd=null,pin=.05,cut=true}={}){
  const t0=edge(i0),t1=(i1>=LN.length-1)?ENDT:edge(i1+1);
  const root=el(`<div class="scene" style="background:${bg}"></div>`,camL);
  const s={root,t0,t1,upd,pin};SCN.push(s);if(t0>0&&cut)sfx(t0,'swish',.5);return s;
}
/* ---- photo with ken burns + handheld ---- */
function photo(parent,img,{k0=1.04,k1=1.16,ox=50,oy=35,blur=0,dim=0,x0=0,x1=0,y0=0,y1=0,seed=1,wob=1}={}){
  const box=el(`<div style="position:absolute;inset:0;overflow:hidden;background:#000"></div>`,parent);
  const im=el(`<img src="img/${img}.jpg" style="position:absolute;left:0;top:0;width:1080px;height:1935px;transform-origin:${ox}% ${oy}%;${blur?`filter:blur(${blur}px) brightness(${1-dim});`:(dim?`filter:brightness(${1-dim});`:'')}">`,box);
  el(`<div style="position:absolute;inset:0;background:radial-gradient(ellipse at 50% 45%,transparent 55%,rgba(0,0,0,.38) 100%)"></div>`,box);
  el(`<div style="position:absolute;left:0;right:0;bottom:0;height:900px;background:linear-gradient(0deg,rgba(0,0,0,.45),transparent)"></div>`,box);
  return {box,upd:(tl,d)=>{const p=clamp(tl/Math.max(.1,d));const k=lerp(k0,k1,eio(p));
    const wx=(Math.sin(tl*1.7+seed)*5+Math.sin(tl*4.3+seed*2)*2)*wob,wy=(Math.cos(tl*1.3+seed)*5+Math.sin(tl*3.7)*2)*wob,wr=Math.sin(tl*1.1+seed)*.35*wob;
    im.style.transform=`translate(${lerp(x0,x1,p)+wx}px,${lerp(y0,y1,p)+wy}px) scale(${k}) rotate(${wr}deg)`}};
}
/* ---- captions (TikTok style, word highlight) ---- */
function buildCaptions(){
  const chunks=[];
  LN.forEach((L,li)=>{let cur=[];const flush=()=>{if(cur.length){chunks.push(cur);cur=[]}};
    L.words.forEach(w=>{cur.push(w);const chars=cur.map(x=>x.w).join(' ').length;
      if(/[.,?!:;]$/.test(w.w)&&cur.length>=2||cur.length>=4||chars>=24)flush()});flush()});
  chunks.forEach((c,i)=>{
    const e=el(`<div class="ucap"></div>`,capL);
    const ws=c.map(w=>{const s=document.createElement('span');s.textContent=w.w.replace(/\*/g,'')+' ';e.appendChild(s);return s});
    CAPS.push({e,ws,words:c,t0:c[0].t0-.03,t1:(chunks[i+1]?Math.min(chunks[i+1][0].t0-.035,c[c.length-1].t1+.35):c[c.length-1].t1+.3)});
  });
}
const capY=(t,y)=>CAPY.push([t,y]);
const noCap=(a,b)=>HIDECAP.push([a,b]);
function updCaps(t){
  let y=CAPY[0][1];CAPY.forEach(([a,v])=>{if(t>=a)y=v});
  const hid=HIDECAP.some(([a,b])=>t>=a&&t<b);
  CAPS.forEach(c=>{const on=!hid&&t>=c.t0&&t<c.t1;show(c.e,on);if(!on)return;
    c.e.style.top=y+'px';const pp=PB(t,c.t0,c.t0+.16);c.e.style.transform=`scale(${.9+.1*pp})`;c.e.style.opacity=clamp(pp*3);
    c.ws.forEach((s,i)=>{const w=c.words[i];const act=t>=w.t0&&t<w.t1+.02;s.style.color=act?'#FFE14A':'#fff'})});
}
/* ---- hook box ---- */
function hookBox(html,t0,t1,{y=250,rot=-1.5}={}){
  const e=el(`<div class="hookbox" style="top:${y}px">${html}</div>`,capL);TICKS.push(t=>{const on=t>=t0&&t<t1;show(e,on);if(!on)return;
    const p=PB(t,t0,t0+.25);e.style.transform=`rotate(${rot}deg) scale(${.7+.3*p})`;e.style.opacity=clamp(p*3)*(1-W3(t,t1-.15,t1))});
  sfx(t0,'pop',.8);return e;
}
/* ---- stickers ---- */
function tag(html,t0,t1,css,{rot=-3,sfxn='pop',parent=capL}={}){
  const e=el(`<div class="tag" style="${css}">${html}</div>`,parent);
  TICKS.push(t=>{const on=t>=t0&&t<t1;show(e,on);if(!on)return;const p=PB(t,t0,t0+.25);e.style.transform=`rotate(${rot}deg) scale(${.5+.5*p})`;e.style.opacity=clamp(p*3)*(1-W3(t,t1-.12,t1))});
  if(sfxn)sfx(t0,sfxn,.6);return e;
}
const ARROW=(col='#FF2D55')=>`<svg viewBox="0 0 200 110" width="100%" height="100%" style="overflow:visible"><g fill="none" stroke="#fff" stroke-width="22" stroke-linecap="round" stroke-linejoin="round"><path d="M8 88 C 40 10, 110 6, 172 52"/><path d="M128 28 L176 54 L132 84"/></g><g fill="none" stroke="${col}" stroke-width="12" stroke-linecap="round" stroke-linejoin="round"><path d="M8 88 C 40 10, 110 6, 172 52"/><path d="M128 28 L176 54 L132 84"/></g></svg>`;
/* ---- notes list ---- */
function notesCard(parent,{x=80,y=330,w=860,title,items,times,sub=true}){
  const root=el(`<div class="notes" style="left:${x}px;top:${y}px;width:${w}px"></div>`,parent);
  el(`<div class="bar"><span>‹ Notes</span><span>⋯</span></div>`,root);
  el(`<h2>${title}</h2>`,root);
  const rows=items.map((it,i)=>el(`<div class="it" style="opacity:0"><div class="ck"><svg viewBox="0 0 24 24"><path fill="none" stroke="currentColor" stroke-width="3.6" stroke-linecap="round" stroke-linejoin="round" d="M5 12.8l4.6 4.6L19 7.6"/></svg></div><div><div>${it[0]}</div>${it[1]?`<small>${it[1]}</small>`:''}</div></div>`,root));
  el(`<div style="height:30px"></div>`,root);
  return {root,upd:t=>{rows.forEach((r,i)=>{const p=PB(t,times[i],times[i]+.35);r.style.opacity=clamp(p*3);r.style.transform=`translateX(${(1-p)*60}px)`;
    const c=r.firstElementChild;const k=PB(t,times[i]+.35,times[i]+.6);c.style.background=k>0.05?`rgba(255,200,0,${clamp(k)})`:'transparent';c.style.color=k>0.05?'#fff':'transparent';c.style.transform=`scale(${.85+.15*k})`;c.style.borderColor=k>0.05?'#E0B000':'#E0B000'})}};
}
/* ---- phone flow (real 1.8 UI) ---- */
const FOCUS_S=2.15;
function PhoneFlow(parent,o){
  const ph=makePhone(parent);const add=buildAdd(ph.app);
  const main=buildMain(ph.app,[o.card,...(o.others||[])]);
  main.page.style.transform='translateX(390px)';main.page.style.boxShadow='-8px 0 24px rgba(0,0,0,.2)';
  const touch=new Touch(ph.ovl);
  const dd=el(`<div class="dd" style="opacity:0">${['Hourly','Daily','Weekly','Monthly','Yearly','Custom'].map(x=>`<div${x===o.repeat?' class="sel"':''}>${x}</div>`).join('')}</div>`,ph.ovl);
  const rep=!!o.repeat, chips=o.chips, n=chips.length, msg=o.msg;
  const sc1=add.pos('c3')-16, sc2=add.pos('c4')-290;
  const yOf=(k,sc,off=0)=>90+add.pos(k)-sc+off;
  const typeDur=clamp(msg.length*.032,.8,1.5);
  const cT=chips.map((_,i)=>.45+.38*i), msgS=cT[n-1]+.75, msgE=msgS+typeDur;
  const dateT=msgE+.75, timeT=dateT+.45, rswT=timeT+1.15, ffT=rswT+.5, pickT=ffT+.55;
  const saveT=rep?pickT+.45:timeT+1.15, mainT=saveT+.3, cardT=mainT+.55;
  const ev={chips:cT[0],msg:msgS,date:dateT,time:timeT,repeat:rswT,pick:pickT,save:saveT,main:mainT,card:cardT,end:cardT+1.0};
  const scr=tl=>{ if(tl<msgE+.15)return 0; if(tl<msgE+.55)return lerp(0,sc1,P(tl,msgE+.15,msgE+.55));
    const a=timeT+.5; if(tl<a)return sc1; if(tl<a+.4)return lerp(sc1,sc2,P(tl,a,a+.4)); return sc2};
  const taps=[...cT.map(t=>[t,'addc',195]),[dateT,'dbtn',195],[timeT,'tbtn',195],...(rep?[[rswT,'rsw',332],[ffT,'ffield',195],[pickT,'dd',195]]:[]),[saveT,'save',338]];
  const tapY=(k,tl)=>{ if(k==='dd')return parseFloat(dd.style.top)+8+48*Math.max(0,['Hourly','Daily','Weekly','Monthly','Yearly','Custom'].indexOf(o.repeat))+24; const sc=(k==='addc')?0:((k==='dbtn'||k==='tbtn')?sc1:sc2);return yOf(k,sc,add[k].offsetHeight/2)};
  // arrow
  let arrow=null;
  if(o.arrow){const a=o.arrow;const e=el(`<div style="position:absolute;width:150px;height:84px;z-index:70;opacity:0">${ARROW()}</div>`,ph.ovl);
    const lab=el(`<div style="position:absolute;z-index:70;opacity:0;background:#FFE14A;color:#111;font:900 17px/1 Inter,Emo;border-radius:10px;padding:7px 11px;white-space:nowrap;transform:rotate(-4deg);box-shadow:0 3px 8px rgba(0,0,0,.3)">${a.label}</div>`,ph.ovl);
    arrow={e,lab,a}}
  const upd=tl=>{
    const sct=scr(tl);
    const chipP=cT.map(t=>PB(tl,t+.15,t+.5));
    const typeN=Math.floor(clamp((tl-msgS)/typeDur)*msg.length);
    add.upd({scroll:sct,chips:chips.map((c,i)=>({n:c,p:chipP[i]})),
      msgText:[...msg].slice(0,typeN).join(''),msgFocus:tl>=msgS-.1&&tl<msgE+.3,caretOn:Math.floor(tl*2.5)%2===0||(typeN>0&&typeN<msg.length),
      dateText:tl>=dateT+.2?o.date:'Today',dateHi:tl>dateT&&tl<dateT+.7?clamp(1-Math.abs(tl-(dateT+.25))*2.2):0,
      timeText:tl>=timeT+.2?o.time:'9:00 AM',timeHi:tl>timeT&&tl<timeT+.7?clamp(1-Math.abs(tl-(timeT+.25))*2.2):0,
      repeat:(rep&&tl>=rswT)?1:0,fq:rep?P(tl,rswT,rswT+.3):0,freq:(rep&&tl>=pickT+.1)?o.repeat:'Daily',saveHi:tl>saveT-.05&&tl<saveT+.4?1:0});
    let tp=0,tx=0,ty=0;
    taps.forEach(([t0,k,x])=>{const p=(tl-t0)/.33;if(p>0&&p<1){tp=p;tx=x;ty=tapY(k,tl)}});touch.at(tx,ty,tp);
    const ddp=rep?P(tl,ffT,ffT+.2)*(1-P(tl,pickT+.05,pickT+.2)):0;
    dd.style.left='32px';dd.style.width='326px';dd.style.top=(yOf('ffield',sc2,0)-2-304)+'px';dd.style.opacity=ddp;dd.style.transform=`scaleY(${.85+.15*ddp})`;dd.style.transformOrigin='bottom';
    const pm=P(tl,mainT,mainT+.5);main.page.style.transform=`translateX(${(1-pm)*390}px)`;add.page.style.transform=`translateX(${-pm*100}px)`;add.page.style.opacity=1-pm*.5;
    main.upd({p:[P(tl,cardT,cardT+.4),...(o.others||[]).map(_=>1)],snack:tl>mainT+.45?(tl<mainT+1.5?P(tl,mainT+.45,mainT+.65):1-P(tl,mainT+1.5,mainT+1.7)):0});
    if(arrow){const a=arrow.a;const key=a.key;const sc=key==='save'?sc2:sc2;const on=tl>=ev[a.at]-.7&&tl<ev[a.at]+(a.hold||.9);
      const p=PB(tl,ev[a.at]-.7,ev[a.at]-.4)*(1-W3(tl,ev[a.at]+(a.hold||.9)-.2,ev[a.at]+(a.hold||.9)));
      const yy=yOf(key,sct,add[key].offsetHeight/2);const wig=Math.sin(tl*10)*5;
      arrow.e.style.opacity=on?clamp(p*3):0;arrow.e.style.left=(a.x-150+wig)+'px';arrow.e.style.top=(yy-70)+'px';
      arrow.lab.style.opacity=on?clamp(p*3):0;arrow.lab.style.left=(a.x-215)+'px';arrow.lab.style.top=(yy-100)+'px';}
  };
  // focus (phone-screen coords) for zoom keyframes: [tl, x, y, zoom]
  const focusPts=[[0,195,200,2.1],[cT[n-1]+.2,195,170,2.2],[msgE,195,260,2.1],[dateT-.2,195,360,2.3],[timeT+.4,195,330,2.2],
    ...(rep?[[rswT-.3,300,430,2.75],[pickT+.3,250,430,2.4]]:[]),[saveT-.3,300,500,2.7],[mainT+.2,195,300,2.1],[cardT+.2,195,300,2.1]];
  const focus=tl=>{let i=focusPts.length-1;for(let k=0;k<focusPts.length-1;k++)if(tl<focusPts[k+1][0]){i=k;break}
    const a=focusPts[i],b=focusPts[Math.min(i+1,focusPts.length-1)];const p=a===b?0:P(tl,a[0],b[0]);
    // smooth: ease between keyframes
    return {x:lerp(a[1],b[1],p),y:lerp(a[2],b[2],p),s:lerp(a[3],b[3],p)}};
  return {ph,ev,upd,focus,taps,typeDur,msgLen:msg.length,dur:ev.end,place(tl,wob=1,tilt=-2){const f=focus(tl);const s=f.s;
    const x=clamp(540-(10+f.x)*s,Math.max(-230,-410*s+700),380),y=Math.min(430,880-(10+f.y)*s);
    ph.place(x+Math.sin(tl*1.6)*7*wob,y+Math.cos(tl*1.2)*6*wob,s,tilt*clamp(1-tl*.4,0,1)+Math.sin(tl*1.1)*.4*wob)}};
}
/* time mapping: anchors [[videoT, flowT],...]; flow continues at rate 1 after the last */
function mapper(anchors){
  const A=anchors.slice().sort((a,b)=>a[0]-b[0]);
  const fwd=t=>{if(t<=A[0][0])return A[0][1]+(t-A[0][0]);for(let i=0;i<A.length-1;i++)if(t<A[i+1][0]){const r=(t-A[i][0])/(A[i+1][0]-A[i][0]);return lerp(A[i][1],A[i+1][1],r)}
    const l=A[A.length-1];return l[1]+(t-l[0])};
  const inv=f=>{for(let i=0;i<A.length-1;i++)if(f<A[i+1][1]){const r=(f-A[i][1])/(A[i+1][1]-A[i][1]);return lerp(A[i][0],A[i+1][0],r)}const l=A[A.length-1];return l[0]+(f-l[1])};
  return {fwd,inv};
}
/* ---- sent notification card ---- */
function sentCard(parent,{title,text,when,y=520}){
  const n=notif(parent,{title,text,when,width:380});
  const pill=el(`<div class="abs" style="top:0;left:0">${sentPill(58,'Sent automatically')}</div>`,parent);
  return {n,pill,upd:(t)=>{const pn=PB(t,.15,.7);n.style.transform=`translate(${(W-380*2.4)/2}px,${lerp(-300,y,pn)}px) scale(2.4)`;n.style.opacity=clamp(pn*3);
    const pq=PB(t,.65,1.1);pill.style.transform=`translate(${(W-380*2.4)/2+380*2.4-640}px,${y+n.offsetHeight*2.4-24}px) scale(${.6+.4*pq})`;pill.style.opacity=clamp(pq*2.5)}};
}
/* ---- end card ---- */
function endScene(){
  const S=scene(LN.length-1,LN.length-1,{cut:false});S.t0=ENDT;S.t1=DUR+1;S.root.style.display='none';
  S.root.style.background='linear-gradient(155deg,#7A6CF2 0%,#5B5BD6 48%,#3A38B0 100%)';
  el(`<div style="position:absolute;left:80px;top:300px;width:920px;height:920px;border-radius:50%;background:radial-gradient(circle,rgba(255,255,255,.28),transparent 62%)"></div>`,S.root);
  const ic=el(`<img src="img/icon.png" style="position:absolute;left:390px;top:430px;width:300px;height:300px;border-radius:22.5%;box-shadow:0 24px 50px rgba(10,5,80,.45),0 0 0 1px rgba(255,255,255,.25)">`,S.root);
  const nm=el(`<div style="position:absolute;left:0;width:1080px;top:770px;text-align:center;font:800 150px/1 Jakarta;letter-spacing:-.035em;color:#fff">AutoSMS</div>`,S.root);
  const tg=el(`<div style="position:absolute;left:60px;width:900px;top:950px;text-align:center;font:700 66px/1.1 Jakarta;letter-spacing:-.025em;color:#fff">texts that send themselves</div>`,S.root);
  const fr=el(`<div style="position:absolute;left:0;width:1080px;top:1130px;text-align:center"><span class="tick" style="font:700 42px Jakarta;padding:.5em 1.1em;display:inline-flex">Free on Google Play · No ads</span></div>`,S.root);
  S.upd=(tl)=>{const p=PB(tl,.05,.6);ic.style.transform=`scale(${.6+.4*p})`;ic.style.opacity=clamp(p*2);
    const q=PO(tl,.25,.7);nm.style.opacity=q;nm.style.transform=`translateY(${(1-q)*30}px)`;tg.style.opacity=PO(tl,.4,.85);const r=PO(tl,.6,1.0);fr.style.opacity=r;fr.style.transform=`translateY(${(1-r)*24}px)`};
  noCap(ENDT-.05,DUR+1);sfx(ENDT,'whoosh',.5);sfx(ENDT+.5,'sparkle',.5);return S;
}
/* ---- render ---- */
function render(t){
  SCN.forEach(s=>{const on=t>=s.t0&&t<s.t1;s.root.style.display=on?'block':'none';if(!on)return;const tl=t-s.t0;
    const d=tl/.28;s.root.style.transform=s.pin&&d<1?`scale(${1+s.pin*Math.pow(1-d,2)})`:'none';if(s.upd)s.upd(tl,t)});
  updCaps(t);TICKS.forEach(f=>f(t));
}
const NOTE_BG='#2b2540';
function begin(){buildCaptions();endScene();window.DUR=DUR;window.SFX=SFX;window.MUSIC=MUSIC;MUSIC.push({t0:0,t1:DUR,v:1});window.__ready=whenReady()}

function wt(i,txt){const w=LN[i].words.find(w=>w.w.toLowerCase().includes(txt.toLowerCase()));return w?w.t0:LN[i].t0}
function phoneScene(i0,i1,o,sync,{bg='tutor',dimv=.5,tilt=-2,cy=205,tail=1.0}={}){
  const S=scene(i0,i1,{bg:'#222'});S.t1+=tail;
  const ph=photo(S.root,bg,{blur:26,dim:dimv,k0:1.2,k1:1.3});
  const F=PhoneFlow(S.root,o);
  let anchors=[[S.t0,0]];sync.forEach(([i,w,e,off=0])=>{const a=[wt(i,w),F.ev[e]+off];if(a[0]>anchors[anchors.length-1][0]+.05&&a[1]>anchors[anchors.length-1][1]+.05)anchors.push(a)});
  const M=mapper(anchors);
  S.upd=(tl,t)=>{ph.upd(tl,S.t1-S.t0);const ft=M.fwd(t);F.upd(ft);F.place(ft,1,tilt)};
  F.taps.forEach(x=>sfx(M.inv(x[0]),'tap',.7));
  for(let k=0;k<F.msgLen;k+=2)sfx(M.inv(F.ev.msg+F.typeDur*k/F.msgLen),'type',.3);
  sfx(M.inv(F.ev.main+.5),'pop',.6);
  capY(S.t0,cy);
  return {S,F,M};
}
function talkScene(i0,i1,img,po){po=po||{};
  const S=scene(i0,i1,{bg:'#000'});const p=photo(S.root,img,po);S.upd=(tl)=>p.upd(tl,S.t1-S.t0);capY(S.t0,po.cy||1130);return S;
}
function sentScene(i,img,card,y=520,delay=1.0){
  const S=scene(i,i,{bg:'#000'});S.t0+=delay;const p=photo(S.root,img,{blur:22,dim:.5,k0:1.2,k1:1.28});const c=sentCard(S.root,{...card,y});
  S.upd=(tl)=>{p.upd(tl,S.t1-S.t0);c.upd(tl)};sfx(S.t0+.2,'ding',.9);capY(S.t0,1280);return S;
}
function listScene(i0,i1,items,{bg='tutor',notif=null,tilt=-2}={}){
  const S=scene(i0,i1,{bg:'#222'});const ph=photo(S.root,bg,{blur:26,dim:.5,k0:1.2,k1:1.3});
  const P_=makePhone(S.root);const main=buildMain(P_.app,items);main.upd({p:items.map(_=>1)});
  let n=null;if(notif){n=notif_(P_.ovl,notif)}
  S.upd=(tl)=>{ph.upd(tl,S.t1-S.t0);P_.place(540-205*2.15+Math.sin(tl*1.6)*6,430+Math.cos(tl*1.2)*5,2.15,tilt+Math.sin(tl*1.1)*.4);
    main.upd({scroll:Math.max(0,(tl-.6)*40)});if(n){const p=PB(tl,.5,1.0);n.style.left='5px';n.style.top=(lerp(-120,48,p))+'px';n.style.opacity=clamp(p*3);n.style.width='380px'}};
  capY(S.t0,205);if(notif)sfx(S.t0+.5,'ding',.9);return S;
}
const notif_=(p,o)=>notif(p,o);
/* ---- chat (SMS thread) ---- */
function chatScene(i0,i1,msgs,{bg='landlord',title='Priya (Unit 3)',tilt=-2,tail=0,cy=205,sent=null}={}){
  const S=scene(i0,i1,{bg:'#222'});S.t1+=tail;const ph=photo(S.root,bg,{blur:26,dim:.5,k0:1.2,k1:1.3});
  const P_=makePhone(S.root);
  const pg=el(`<div class="page chatbg"><div class="toolbar back" style="background:#FFFBFF;box-shadow:0 1px 4px rgba(0,0,0,.12)"><div class="navic">${IC.back}</div><div style="width:36px;height:36px;border-radius:50%;background:#C9C6F2;margin-right:10px"></div><span class="ttl" style="margin-left:0;font-weight:500">${title}</span></div><div data-c style="position:absolute;left:12px;right:12px;top:100px;bottom:70px;display:flex;flex-direction:column;justify-content:flex-start"></div><div style="position:absolute;left:12px;right:12px;bottom:26px;height:44px;border-radius:22px;background:#fff;border:1px solid #ddd;color:#999;font:14px/44px RobotoApp;padding-left:18px">Text message</div></div>`,P_.app);
  const col=pg.querySelector('[data-c]');
  const rows=msgs.map(m=>{const w=el(`<div style="overflow:hidden;display:flex;justify-content:${m.who==='me'?'flex-end':'flex-start'}"><div class="bubm ${m.who}" style="position:relative;margin:4px 0">${m.text}</div></div>`,col);
    const h=w.firstElementChild.offsetHeight+8;w.dataset.h=h;return {w,m,h}});
  S.upd=(tl,t)=>{ph.upd(tl,S.t1-S.t0);
    P_.place(540-205*2.2+Math.sin(tl*1.6)*6,430+Math.cos(tl*1.2)*5,2.2,tilt+Math.sin(tl*1.1)*.4);
    rows.forEach(r=>{const p=r.m.t<0?1:PB(t,r.m.t,r.m.t+.3);r.w.style.height=(r.h*clamp(p))+'px';r.w.style.opacity=clamp(p*3);r.w.firstElementChild.style.transform=`scale(${.9+.1*clamp(p)})`})};
  rows.forEach(r=>{if(r.m.t>=0)sfx(r.m.t,r.m.who==='me'?'pop':'tick',.7)});
  capY(S.t0,cy);return S;
}
/* ---- "texting 15 parents by hand" chaos ---- */
function chaosBlock(parent,{x=0,y=0,w=1080,h=1920,scale=1,t0=0,names,text,stat=false,clock='SUNDAY 9:40 PM'}){
  const box=el(`<div style="position:absolute;left:${x}px;top:${y}px;width:${w}px;height:${h}px;overflow:hidden;background:#EDEBF5"></div>`,parent);
  const inner=el(`<div style="position:absolute;left:0;top:0;width:1080px;height:${h/scale}px;transform:scale(${scale});transform-origin:0 0"></div>`,box);
  el(`<div style="position:absolute;left:0;right:0;top:0;height:230px;background:#1d1233;color:#fff;font:900 70px/230px Inter,Emo;text-align:center;letter-spacing:-.02em">🕙 ${clock}</div>`,inner);
  const list=el(`<div style="position:absolute;left:40px;right:130px;top:250px;bottom:0;display:flex;flex-direction:column;justify-content:flex-end;overflow:hidden;padding-bottom:30px"></div>`,inner);
  const rows=names.map(n=>el(`<div style="overflow:hidden;font-family:Inter,Emo;margin-bottom:10px"><div style="font:700 28px Inter;color:#6a6880;margin-left:10px">${n}</div><div style="display:inline-block;background:#5B5BD6;color:#fff;font:600 40px/1.2 Inter,Emo;padding:16px 28px;border-radius:34px 34px 34px 10px;margin-top:4px">${text}</div></div>`,list));
  const hs=rows.map(r=>r.offsetHeight+10);
  const cnt=el(`<div style="position:absolute;left:230px;top:262px;background:#FF3B57;color:#fff;font:900 46px Inter,Emo;padding:12px 26px;border-radius:40px;z-index:3;box-shadow:0 6px 16px rgba(0,0,0,.3)"></div>`,inner);
  const N=names.length;
  return {box,upd:(t)=>{let k=0;rows.forEach((r,i)=>{const p=stat?1:clamp((t-t0-i*.3)/.2);k+=p>=1?1:0;r.style.height=(hs[i]*p)+'px';r.style.opacity=p});cnt.textContent=`text ${k} of ${N} 😩`}};
}
function chaosScene(i0,i1,names,text,o={}){
  const S=scene(i0,i1,{bg:'#000'});const c=chaosBlock(S.root,{names,text,t0:.25,...o});S.upd=(tl)=>c.upd(tl);capY(S.t0,1250);
  for(let i=0;i<names.length;i++)sfx(S.t0+.25+i*.3,'type',.5);return S;
}
function splitScene(i,names,text,card){
  const S=scene(i,i,{bg:'#000'});
  const c=chaosBlock(S.root,{names,text,h:940,scale:.49,stat:true,w:1080});
  el(`<div class="tag" style="display:block;left:40px;top:260px;background:#FF3B57;color:#fff;font-size:50px;transform:rotate(-3deg)">BEFORE 😩</div>`,S.root);
  const bot=el(`<div style="position:absolute;left:0;top:940px;width:1080px;height:980px;background:linear-gradient(160deg,#7A6CF2,#3A38B0)"></div>`,S.root);
  el(`<div class="tag" style="display:block;left:40px;top:970px;background:#17A34A;color:#fff;font-size:50px;transform:rotate(-3deg)">AFTER ✅ set once</div>`,S.root);
  const sc=sentCard(S.root,{...card,y:1040});c.upd(0);S.upd=(tl)=>{sc.upd(Math.max(0,tl-.2))};sfx(S.t0+.5,"ding",.9);capY(S.t0,1390);return S;
}
