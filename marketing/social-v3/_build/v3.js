// social-v3 engine: calm B2B product film. render(t) is a pure function of time.
const ID=new URLSearchParams(location.search).get('id')||'01';
const V=VIDEOS[ID];
const stage=document.getElementById('stage');stage.style.width='1080px';stage.style.height='1920px';
const CX=497;                       // centre of safe area (x 77..918)
const tight=x=>x.replace(/&/g,'&amp;').replace(/([.,])$/g,'<span class="pn">$1</span>');
const fade=(t,a,b,c,d)=>P(t,a,b)*(1-P(t,c,d));   // in a..b, out c..d
stage.appendChild(el('<div class="bgv3"></div>'));
const SFX=[];const sfx=(t,n,v=1)=>SFX.push([+t.toFixed(3),n,v]);

/* ---------- timeline ---------- */
const HOOK=[0,2.7], COST=[2.7,6.4];
let t=COST[1];
const LIST=V.list?[t,t+6.6]:null; if(LIST)t=LIST[1];
const D0=t;                          // phone enters
const PIN=.9;

/* ---------- text scenes ---------- */
const hookEl=el(`<div class="tx hook"></div>`,stage);hookEl.innerHTML=tight(V.hook);hookEl.style.top='620px';
const costEl=el(`<div class="tx cost"></div>`,stage);costEl.innerHTML=tight(V.cost);costEl.style.top='640px';
const rule=el('<div class="rule"></div>',stage);rule.style.top='560px';

/* ---------- list scene (video 8) ---------- */
let rows=[];
if(LIST){
  V.list.forEach((r,i)=>{const e=el(`<div class="row8"><div class="num">${i+1}</div><div><div class="t">${r[0]}</div><div class="s">${r[1]}</div></div></div>`,stage);e.style.top=(470+i*260)+'px';rows.push(e)});
}

/* ---------- phone ---------- */
const PS=1.27;
const ph=makePhone(stage);
const app=ph.app, ovl=ph.ovl;
const main=buildMain(app,[V.card,OTHER]);
const add=buildAdd(app);
add.page.style.transform='translateX(390px)';
// main: new card hidden until saved
main.page.style.cssText+=';z-index:0;isolation:isolate';add.page.style.cssText+=';z-index:1;isolation:isolate';
const touch=new Touch(ovl);
const FREQ=['Hourly','Daily','Weekly','Monthly','Yearly','Custom'];
const dd=el(`<div class="dd" style="opacity:0">${FREQ.map(x=>`<div${x===V.repeat?' class="sel"':''}>${x}</div>`).join('')}</div>`,ovl);
const rep=!!V.repeat, chips=V.chips, n=chips.length, msg=V.msg;
const sc1=add.pos('c3')-16, sc2=Math.max(add.pos('c4')-290, add.pos('save')+90+40+56-844);
const yOf=(k,sc,off=0)=>90+add.pos(k)-sc+off;
const typeDur=clamp(msg.length*.03,1.1,2.0);
// flow events (seconds relative to flow start)
const fabT=.7, openT=1.1, A=1.5;
const cT=chips.map((_,i)=>A+.45+.5*i), msgS=cT[n-1]+.9, msgE=msgS+typeDur;
const dateT=msgE+.9, timeT=dateT+1.0;
const rswT=timeT+1.2, ffT=rswT+.7, pickT=ffT+.8;
const saveT=rep?pickT+1.0:timeT+1.7, mainT=saveT+.4, cardT=mainT+.6;
const notifT=cardT+1.6, notifEnd=notifT+2.8, FLOW=notifEnd+.4;
const caps=[[.15,A+.1,'Add a new schedule'],
  [A+.2,msgS-.1,n>1?'Add everyone who should receive it':'Choose who receives it'],
  [msgS-.05,dateT-.1,'Write the message'],
  [dateT-.05,rep?rswT-.15:saveT-.3,'Set the date and time'],
  ...(rep?[[rswT-.1,saveT-.3,'Repeat '+V.repeat.toLowerCase()]]:[]),
  [saveT-.25,notifT-.2,'Save. It sends automatically.'],
  [notifT-.1,notifEnd+.1,'Sent, with a notification.']];
const scr=tl=>{ if(tl<msgE+.1)return 0; if(tl<msgE+.7)return lerp(0,sc1,P(tl,msgE+.1,msgE+.7));
  const a=timeT+.65; if(tl<a)return sc1; if(tl<a+.55)return lerp(sc1,sc2,P(tl,a,a+.55)); return sc2};
const taps=[[fabT,'fab',346],...cT.map(x=>[x,'addc',195]),[dateT,'dbtn',195],[timeT,'tbtn',195],...(rep?[[rswT,'rsw',332],[ffT,'ffield',195],[pickT,'dd',195]]:[]),[saveT,'save',338]];
const tapY=(k)=>{ if(k==='fab')return 772; if(k==='dd')return parseFloat(dd.style.top)+8+48*Math.max(0,FREQ.indexOf(V.repeat))+24;
  const sc=(k==='addc')?0:((k==='dbtn'||k==='tbtn')?sc1:sc2);return yOf(k,sc,add[k].offsetHeight/2)};
const focusPts=[[0,230,420,1.0],[fabT-.2,260,700,1.08],[openT+.4,230,250,1.05],[cT[n-1]+.2,230,230,1.08],[msgE,230,300,1.1],[dateT-.3,230,330,1.1],[timeT+.2,230,330,1.1],
  ...(rep?[[rswT-.3,230,430,1.1],[pickT+.2,230,440,1.08]]:[]),[saveT-.4,230,520,1.1],[mainT+.4,230,330,1.04],[cardT+.4,230,300,1.0],[notifT-.3,230,150,1.08],[FLOW,230,200,1.04]];
const focus=tl=>{let i=focusPts.length-1;for(let k=0;k<focusPts.length-1;k++)if(tl<focusPts[k+1][0]){i=k;break}
  const a=focusPts[i],b=focusPts[Math.min(i+1,focusPts.length-1)];const p=a===b?0:P(tl,a[0],b[0]);
  return {x:lerp(a[1],b[1],p),y:lerp(a[2],b[2],p),s:Math.min(1.06,lerp(a[3],b[3],p))}};
// notification (not zoomed)
const nt=notif(ph.screen,{title:'Sent to '+V.card.name,text:V.msg,when:'now',width:366});
nt.style.cssText+=';left:12px;top:42px;z-index:58;opacity:0';
const clockEl=$('.sbt',ph.el);
ph.el.style.display='none';
function flow(tl){
  const f=focus(tl);const z=`translate(${f.x*(1-f.s)}px,${Math.max(f.y*(1-f.s),-4)}px) scale(${f.s})`;
  app.style.transformOrigin='0 0';ovl.style.transformOrigin='0 0';app.style.transform=z;ovl.style.transform=z;
  const sct=scr(tl);
  const chipP=cT.map(x=>PB(tl,x+.15,x+.55));
  const typeN=Math.floor(clamp((tl-msgS)/typeDur)*msg.length);
  add.upd({scroll:sct,chips:chips.map((c,i)=>({n:c,p:chipP[i]})),
    msgText:[...msg].slice(0,typeN).join(''),msgFocus:tl>=msgS-.1&&tl<msgE+.3,caretOn:Math.floor(tl*2.5)%2===0||(typeN>0&&typeN<msg.length),
    dateText:tl>=dateT+.2?V.date:'Today',dateHi:tl>dateT&&tl<dateT+.8?clamp(1-Math.abs(tl-(dateT+.25))*2):0,
    timeText:tl>=timeT+.2?V.time:'9:00 AM',timeHi:tl>timeT&&tl<timeT+.8?clamp(1-Math.abs(tl-(timeT+.25))*2):0,
    repeat:(rep&&tl>=rswT)?1:0,fq:rep?P(tl,rswT,rswT+.3):0,freq:(rep&&tl>=pickT+.1)?V.repeat:'Daily',saveHi:tl>saveT-.05&&tl<saveT+.5?1:0});
  let tp=0,tx=0,ty=0;
  taps.forEach(([t0,k,x])=>{const p=(tl-t0)/.4;if(p>0&&p<1){tp=p;tx=x;ty=tapY(k)}});touch.at(tx,ty,tp);
  const ddp=rep?P(tl,ffT,ffT+.25)*(1-P(tl,pickT+.1,pickT+.3)):0;
  dd.style.left='32px';dd.style.width='326px';dd.style.top=(yOf('ffield',sc2,0)-2-304)+'px';dd.style.opacity=ddp>0.04?1:0;dd.style.transform=`scaleY(${.85+.15*ddp})`;dd.style.transformOrigin='bottom';
  const po=P(tl,openT,openT+.45);add.page.style.transform=`translateX(${(1-po)*390}px)`;
  add.page.style.boxShadow=po>0&&po<1?'-8px 0 24px rgba(0,0,0,.18)':'none';
  const pm=P(tl,mainT,mainT+.5);add.page.style.transform=`translateX(${(1-po)*390+pm*390}px)`;
  main.upd({scroll:-92*(P(tl,notifT-.15,notifT+.3)*(1-P(tl,notifEnd-.1,notifEnd+.3))),p:[P(tl,cardT,cardT+.45),1],snack:tl>mainT+.45?(tl<mainT+1.6?P(tl,mainT+.45,mainT+.65):1-P(tl,mainT+1.6,mainT+1.8)):0});
  // notification
  const np=P(tl,notifT,notifT+.5)*(1-P(tl,notifEnd-.4,notifEnd));
  nt.style.opacity=np>0.02?1:0;const hid=P(tl,notifT-.15,notifT+.1)*(1-P(tl,notifEnd-.1,notifEnd+.2));
  main.page.querySelector('.toolbar').style.opacity=1-hid;main.page.querySelector('.sortrow').style.opacity=1-hid;nt.style.transform=`translateY(${(1-np)*-90}px) scale(${.96+.04*np})`;
  clockEl.textContent=(tl>=notifT-.2)?V.clock:'9:41';
}
V._main=main;
// main starts with only the "other" card until save
const mainInit=()=>{};
/* ---------- benefit + end ---------- */
const DEMO_END=D0+PIN+FLOW;       // phone starts leaving
const POUT=.8;
const B0=DEMO_END+.4, B1=B0+5.3, E0=B1, END=E0+2.4;
const b1=el(`<div class="tx ben1"></div>`,stage);b1.innerHTML=tight(V.ben[0]);b1.style.top='600px';
const b2=el(`<div class="tx ben2"></div>`,stage);b2.innerHTML=tight(V.ben[1]);b2.style.top='1000px';
const capEl=el(`<div class="cap3"></div>`,stage);
const endc=el(`<div class="endc"><img src="icon.png"><div class="n">AutoSMS</div><div class="g">Free on Google Play</div></div>`,stage);
const DUR=END;
const MUSIC={};
// sfx
taps.forEach(([t0])=>sfx(D0+PIN+t0,'tap',.7));
for(let k=0;k<msg.length;k+=3)sfx(D0+PIN+msgS+typeDur*k/msg.length,'type',.25);
sfx(D0+PIN+notifT,'chime',.8);sfx(D0,'swish',.5);sfx(DEMO_END,'swish',.4);sfx(HOOK[0]+.15,'swish',.3);

/* ---------- render ---------- */
function setTx(e,o,y){e.style.opacity=o;e.style.transform=`translateY(${y}px)`}
function render(T){
  // hook
  const ho=fade(T,.15,.9,HOOK[1]-.4,HOOK[1]);setTx(hookEl,ho,(1-P(T,.15,1.0))*28-P(T,HOOK[1]-.4,HOOK[1])*18);
  rule.style.opacity=ho+fade(T,COST[0]+.1,COST[0]+.5,COST[1]-.4,COST[1]);rule.style.width=(180*P(T,.1,1.2))+'px';
  const co=fade(T,COST[0]+.1,COST[0]+.9,COST[1]-.4,COST[1]);setTx(costEl,co,(1-P(T,COST[0]+.1,COST[0]+1))*28);
  // list
  if(LIST){const lo=1-P(T,LIST[1]-.5,LIST[1]);
    rows.forEach((e,i)=>{const s=LIST[0]+.2+i*1.2;const p=P(T,s,s+.8);e.style.opacity=p*lo;e.style.transform=`translateY(${(1-p)*30}px)`})}
    // the cost scene is replaced by list; keep header caption
  // phone
  const tin=T-D0, tout=T-DEMO_END;
  const show=T>=D0-.01&&T<DEMO_END+POUT+.05;ph.el.style.display=show?'block':'none';
  if(show){
    const pin=PO(tin,0,PIN), pout=P(tout,0,POUT);
    const y=lerp(1980,410,pin)+pout*(1980-410)*1;
    ph.place(CX-205*PS,y,PS,0);ph.el.style.opacity=1;
    flow(clamp(T-(D0+PIN),0,FLOW+1));
  }
  // captions (one at a time)
  let ct='',co2=0;
  if(LIST&&T>=LIST[0]&&T<LIST[1]){ct=''}
  const tl=T-(D0+PIN);
  if(tl>=0&&T<DEMO_END+.1){for(const [a,b,txt] of caps){if(tl>=a&&tl<b){ct=txt;co2=fade(tl,a,a+.3,b-.2,b);break}}}
  if(capEl._t!==ct){capEl._t=ct;capEl.innerHTML=tight(ct)}capEl.style.opacity=ct?co2:0;capEl.style.transform=`translateY(${(1-co2)*10}px)`;
  // benefits
  const bo=1-P(T,E0-.5,E0);
  const p1=P(T,B0+.1,B0+.9);setTx(b1,p1*bo,(1-p1)*28);
  const p2=P(T,B0+2.0,B0+2.9);setTx(b2,p2*bo,(1-p2)*28);
  // end card
  const eo2=P(T,E0-.3,E0+.35);endc.style.opacity=eo2;
  const ic=PB(T,E0+.05,E0+.7);endc.firstElementChild.style.transform=`scale(${.85+.15*ic})`;
}
window.render=render;window.DUR=DUR;window.SFX=SFX;window.MUSIC=MUSIC;
window.__ready=(async()=>{await whenReady();render(0)})();
