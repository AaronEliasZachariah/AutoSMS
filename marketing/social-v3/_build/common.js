/* AutoSMS ads v2 – shared helpers: easing, kinetic type, phone + faithful 1.8 UI, notifications, end card */
const clamp=(x,a=0,b=1)=>Math.min(b,Math.max(a,x));
const lerp=(a,b,p)=>a+(b-a)*p;
const eio=x=>x<.5?4*x*x*x:1-Math.pow(-2*x+2,3)/2;           // ease in-out cubic
const eo=x=>1-Math.pow(1-x,3);                                // ease out cubic
const eob=x=>{const c1=1.35,c3=c1+1;return 1+c3*Math.pow(x-1,3)+c1*Math.pow(x-1,2)}; // ease out back
const P=(t,a,b)=>eio(clamp((t-a)/(b-a)));
const PO=(t,a,b)=>eo(clamp((t-a)/(b-a)));
const PB=(t,a,b)=>eob(clamp((t-a)/(b-a)));
const L=(t,a,b)=>clamp((t-a)/(b-a));
const $=(s,r=document)=>r.querySelector(s);
const el=(html,parent)=>{const d=document.createElement('div');d.innerHTML=html.trim();const e=d.firstElementChild;if(parent)parent.appendChild(e);return e};
const tf=(e,x=0,y=0,s=1,r=0)=>{e.style.transform=`translate(${x}px,${y}px) scale(${s}) rotate(${r}deg)`};
const op=(e,o)=>{e.style.opacity=o;e.style.visibility=o<=0.001?'hidden':'visible'};

const IC={
 back:'<svg width="24" height="24" viewBox="0 0 24 24"><path fill="#1B1B1F" d="M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z"/></svg>',
 plus:'<svg width="24" height="24" viewBox="0 0 24 24"><path fill="#161357" d="M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z"/></svg>',
 sort:'<svg width="16" height="16" viewBox="0 0 24 24"><path fill="#5B5BD6" d="M3 18h6v-2H3v2zM3 6v2h18V6H3zm0 7h12v-2H3v2z"/></svg>',
 repeat:'<svg width="16" height="16" viewBox="0 0 24 24"><path fill="#5B5BD6" d="M7 7h10v3l4-4-4-4v3H5v6h2V7zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2v4z"/></svg>',
 close:'<svg width="18" height="18" viewBox="0 0 24 24"><path fill="#46464F" d="M19 6.41 17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z"/></svg>',
 check:'<svg viewBox="0 0 24 24"><path fill="currentColor" d="M9 16.2 4.8 12l-1.4 1.4L9 19 21 7l-1.4-1.4z"/></svg>',
 checkb:'<svg viewBox="0 0 24 24"><path fill="none" stroke="currentColor" stroke-width="3.4" stroke-linecap="round" stroke-linejoin="round" d="M5 12.8l4.6 4.6L19 7.6"/></svg>',
 send:'<svg width="14" height="14" viewBox="0 0 24 24"><path fill="#fff" d="M2.01 21 23 12 2.01 3 2 10l15 2-15 2z"/></svg>',
 person:'<svg width="20" height="20" viewBox="0 0 24 24"><path fill="#5B5BD6" d="M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8zm0 2c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z"/></svg>',
 caret:'<svg width="24" height="24" viewBox="0 0 24 24"><path fill="#46464F" d="M7 10l5 5 5-5z"/></svg>',
 chev:'<svg width="16" height="16" viewBox="0 0 24 24"><path fill="#5f5f69" d="M7 10l5 5 5-5z"/></svg>',
 arrow:'<svg viewBox="0 0 24 24" width="1em" height="1em"><path fill="currentColor" d="M12 4l-1.41 1.41L16.17 11H4v2h12.17l-5.58 5.59L12 20l8-8z"/></svg>'
};
const SB=`<svg viewBox="0 0 24 14"><path d="M1 10h3v3H1zM6 7h3v6H6zM11 4h3v9h-3zM16 1h3v12h-3z"/></svg><svg viewBox="0 0 20 14"><path d="M10 13 .5 3.5C3 1.2 6.3 0 10 0s7 1.2 9.5 3.5z" opacity=".95"/></svg><svg viewBox="0 0 26 14"><rect x="1" y="1.5" width="21" height="11" rx="3" fill="none" stroke="#1B1B1F" stroke-width="1.4" style="stroke:currentColor"/><rect x="3" y="3.5" width="14" height="7" rx="1.5"/><rect x="23" y="5" width="2" height="4" rx="1"/></svg>`;

/* ---------- kinetic type ---------- */
// text markup: words split by space; "|" forces a line break; *word* gets highlight class (.hl colour) ; _word_ gets .hl-bg
function kin(target,text,{cls='',hl='hl'}={}){
  target.innerHTML='';
  const parts=text.split(' ');
  parts.forEach(p=>{
    if(p==='|'){target.appendChild(document.createElement('br'));return}
    let c=cls,s=p;
    const m=document.createElement('span');m.className='m';
    m.style.cssText='display:inline-block;overflow:hidden;vertical-align:top;padding:.06em .04em .16em;margin:-.06em -.04em -.16em';
    const w=document.createElement('span');w.className='w';
    if(/^\*.*\*[.,!?]*$/.test(s)){s=s.replace(/\*/g,'');w.classList.add(hl)}
    else if(/^_.*_[.,!?]*$/.test(s)){s=s.replace(/_/g,'');w.className='w hl-bg'}
    w.textContent=s;m.appendChild(w);target.appendChild(m);target.appendChild(document.createTextNode(' '));
  });
}
function kinT(target,t,t0,{stag=0.07,dur=0.55,dy=118}={}){
  const ws=target.querySelectorAll('.w');
  ws.forEach((w,i)=>{const p=PO(t,t0+i*stag,t0+i*stag+dur);w.style.transform=`translateY(${(1-p)*dy}%)`;w.style.opacity=p>0?1:0});
}
function kinOut(target,t,t0,dur=.35){const p=P(t,t0,t0+dur);target.style.opacity=1-p;target.style.transform=`translateY(${-p*30}px)`}

/* ---------- phone ---------- */
function makePhone(parent,{statusLight=false}={}){
  const ph=el(`<div class="phone"><div class="body"></div>
    <div class="btn" style="right:-3px;top:190px;height:64px"></div><div class="btn" style="right:-3px;top:280px;height:100px"></div>
    <div class="screen"><div class="statusbar${statusLight?' light':''}"><span class="sbt">9:41</span><span style="display:flex;align-items:center">${SB}</span></div>
      <div class="cam" style="left:195px;margin-left:-6.5px;top:10px"></div>
      <div class="app"></div><div class="navpill"></div><div class="ovl" style="position:absolute;inset:0;z-index:55;pointer-events:none"></div></div></div>`,parent);
  // fix cam positioned relative to screen not phone
  const cam=$('.cam',ph);cam.style.top='12px';cam.style.left='195px';
  return {el:ph,screen:$('.screen',ph),app:$('.app',ph),ovl:$('.ovl',ph),sb:$('.statusbar',ph),
    place(x,y,s,rot=0){ph.style.transform=`translate(${x}px,${y}px) scale(${s}) rotate(${rot}deg)`}};
}
function offY(e,stop){let y=0;while(e&&e!==stop){y+=e.offsetTop;e=e.offsetParent}return y}
function offX(e,stop){let x=0;while(e&&e!==stop){x+=e.offsetLeft;e=e.offsetParent}return x}

class Touch{
  constructor(ovl){this.e=el('<div class="touch"></div>',ovl)}
  // p: 0..1 over tap lifetime
  at(x,y,p){const e=this.e;if(p<=0||p>=1){e.style.opacity=0;return}e.style.left=x+'px';e.style.top=y+'px';
    const a=p<.25?p/.25:1-(p-.25)/.75;e.style.opacity=clamp(a)*.95;e.style.transform=`scale(${.55+p*1.1})`}
}

/* ---------- Add / Edit screen (release 1.8 layout) ---------- */
function buildAdd(app){
  const page=el(`<div class="page">
   <div class="toolbar back"><div class="navic">${IC.back}</div><span class="ttl">Add AutoSMS Schedule</span></div>
   <div class="scroll"><div style="height:16px"></div>
    <div class="fcard" data-r="c1"><h4>Recipients</h4>
      <div class="chips" data-r="chips"></div>
      <div class="help" style="margin-top:2px">Each person gets their own separate SMS (not a group chat).</div>
      <div class="tgl"><div class="obtn on">${IC.check.replace('<svg','<svg width="18" height="18" style="color:#161357"')} Contact</div><div class="obtn">Phone Number</div></div>
      <div class="obtn" data-r="addc">${IC.person} Add contact</div>
      <div class="sub" data-r="selc" style="margin-top:8px;overflow:hidden">No contact selected</div>
    </div>
    <div class="fcard" data-r="c2"><h4 style="margin-bottom:12px">Message</h4>
      <div class="field" data-r="msg" style="min-height:96px"><span class="fl" data-r="fl">Enter your message</span><span data-r="msgt"></span><span class="caret" data-r="caret" style="display:none"></span></div>
    </div>
    <div class="fcard" data-r="c3"><h4 style="margin-bottom:8px">Date &amp; Time</h4>
      <div class="lbl">Date</div><div class="obtn" data-r="dbtn" style="margin-bottom:8px">Select Date</div><div class="sub" data-r="dtxt" style="margin-bottom:16px">Today</div>
      <div class="lbl">Time</div><div class="obtn" data-r="tbtn" style="margin-bottom:8px">Select Time</div><div class="sub" data-r="ttxt" style="margin-bottom:12px">9:00 AM</div>
      <div style="padding:12px 0 4px"><div class="row2"><div style="margin-right:8px"><div class="sm">Send late if missed</div><div style="font-size:11px;color:#46464F;line-height:15px;margin-top:2px">If your phone was off or the send was delayed (e.g. by battery optimization) at the scheduled time.</div></div><div class="sw"></div></div>
      <div class="field" style="margin-top:14px;min-height:56px"><span class="fl">Send within</span>2 hours<span style="position:absolute;right:12px;top:15px">${IC.caret}</span></div></div>
      <div style="padding:14px 0 0"><div class="row2"><div style="margin-right:8px"><div class="sm">Notify me when sent</div><div style="font-size:11px;color:#46464F;line-height:15px;margin-top:2px">Shows a notification each time this message is sent automatically.</div></div><div class="sw" data-r="notifsw"></div></div></div>
    </div>
    <div class="fcard" data-r="c4"><div class="row2" style="height:40px"><b>Repeat Message</b><div class="sw off" data-r="rsw"></div></div>
      <div data-r="fq" style="overflow:hidden;height:0"><div class="lbl" style="margin-top:16px">Frequency</div>
        <div class="field" data-r="ffield"><span data-r="ftxt">Daily</span><span style="position:absolute;right:12px;top:15px">${IC.caret}</span></div></div>
    </div>
    <div class="btnrow"><div class="tbtn">Cancel</div><div class="fbtn" data-r="save">Save</div></div>
    <div style="height:24px"></div>
   </div></div>`,app);
  const r={};page.querySelectorAll('[data-r]').forEach(e=>r[e.dataset.r]=e);
  r.page=page;r.scroll=$('.scroll',page);
  r.fq.style.height='auto';r.fqH=r.fq.offsetHeight;r.fq.style.height='0px'; // measured frequency block height (dp)
  // pre-measure
  r.pos=k=>offY(r[k],r.scroll);                 // y of element inside scroll content (dp)
  r.upd=(s)=>{
    if(s.scroll!==undefined)r.scroll.style.transform=`translateY(${-s.scroll}px)`;
    // chips
    if(s.chips!==undefined){
      r.chips.innerHTML=s.chips.map(c=>`<div class="chip" style="opacity:${clamp(c.p)};transform:scale(${.7+.3*clamp(c.p)});margin-top:${c.p>0?4:0}px;margin-bottom:${c.p>0?8:0}px">${c.n}${IC.close}</div>`).join('');
      r.selc.style.height=s.chips.some(c=>c.p>0.5)?'0px':'20px';r.selc.style.marginTop=s.chips.some(c=>c.p>0.5)?'0px':'8px';
    }
    if(s.msgText!==undefined){
      r.msgt.textContent=s.msgText;
      const focus=!!s.msgFocus;r.msg.classList.toggle('focus',focus);
      r.caret.style.display=(focus&&s.caretOn)?'inline-block':'none';
      r.fl.style.cssText=(focus||s.msgText)?'':'top:16px;left:12px;font-size:16px;background:none';
    }
    if(s.dateText!==undefined){r.dtxt.textContent=s.dateText}
    if(s.dateHi!==undefined){r.dbtn.style.background=`rgba(91,91,214,${.16*s.dateHi})`;r.dbtn.style.borderColor=s.dateHi>0.01?'#5B5BD6':'#777680'}
    if(s.repeat!==undefined){
      r.rsw.className='sw'+(s.repeat>0.5?'':' off');
      r.fq.style.height=(s.fq??0)*r.fqH+'px';
    }
    if(s.timeText!==undefined)r.ttxt.textContent=s.timeText;
    if(s.timeHi!==undefined){r.tbtn.style.background=`rgba(91,91,214,${.16*s.timeHi})`;r.tbtn.style.borderColor=s.timeHi>0.01?'#5B5BD6':'#777680'}
    if(s.freq!==undefined)r.ftxt.textContent=s.freq;
    if(s.saveHi!==undefined)r.save.style.boxShadow=s.saveHi>0?`0 0 0 ${6*s.saveHi}px rgba(91,91,214,.25)`:'none';
  };
  return r;
}

/* ---------- Main screen (list) ---------- */
function cardHTML(it){
  return `<div class="card" style="${it.dim?'opacity:.55':''}"><div class="r1"><div style="flex:1"><div class="nm">${it.name}</div><div class="ph">${it.num}</div></div><div class="tm">${it.time}</div><div class="sw${it.off?' off':''}"></div></div>
  <div class="msg">${it.msg}</div>${it.freq?`<div class="freq">${IC.repeat}${it.freq}</div>`:""}<div class="acts"><span>Edit</span><span class="del">Delete</span></div></div>`;
}
function buildMain(app,items){
  const page=el(`<div class="page"><div class="toolbar"><span class="ttl" style="margin-left:16px">AutoSMS</span></div>
   <div class="scroll"><div class="sortrow"><div class="sortbtn">${IC.sort}Sort By</div></div><div class="sec">Scheduled messages</div>
   <div data-r="list"></div></div>
   <div class="fab" data-r="fab">${IC.plus}</div>
   <div class="snack" data-r="snack" style="opacity:0">Schedule saved</div></div>`,app);
  const r={page};page.querySelectorAll('[data-r]').forEach(e=>r[e.dataset.r]=e);
  r.scroll=$('.scroll',page);
  r.items=items.map(it=>{const w=el(`<div style="overflow:hidden">${cardHTML(it)}</div>`,r.list);return w});
  r.hs=r.items.map(w=>w.firstElementChild.offsetHeight+16);   // card + margins
  // p per item 0..1: collapse/expand + fade
  r.upd=(s)=>{
    (s.p||[]).forEach((p,i)=>{if(p===undefined)return;const w=r.items[i];w.style.height=(r.hs[i]*clamp(p))+'px';w.style.opacity=clamp(p*1.4);w.firstElementChild.style.transform=`translateY(${(1-clamp(p))*-30}px)`});
    if(s.snack!==undefined){r.snack.style.opacity=clamp(s.snack);r.snack.style.transform=`translateY(${(1-clamp(s.snack))*16}px)`}
    if(s.scroll!==undefined)r.scroll.style.transform=`translateY(${-s.scroll}px)`;
  };
  return r;
}

/* ---------- Notification ---------- */
function notif(parent,{title,text,when='now',width=380}){
  return el(`<div class="notif" style="width:${width}px"><div class="hd"><span class="ico">${IC.send}</span><span style="font-weight:500">AutoSMS</span><span>•</span><span>${when}</span><span style="margin-left:auto">${IC.chev}</span></div>
   <div class="t">${title}</div><div class="b">${text}</div></div>`,parent);
}
const sentPill=(size,label='Sent')=>`<span class="pill-ok" style="font-size:${size}px"><span style="display:inline-flex;width:1.15em;height:1.15em;background:#fff;color:var(--ok);border-radius:50%;padding:.18em">${IC.checkb}</span>${label}</span>`;

/* ---------- End card ---------- */
// mode: 'p' portrait 1080x1920, 's' square, 'l' landscape. size = {w,h}
function endCard(parent,mode,{w,h}){
  const root=el(`<div class="fill bg-brand" style="overflow:hidden"></div>`,parent);
  const glow=el(`<div class="blob" style="width:${w*.9}px;height:${w*.9}px;left:${w*.05}px;top:${h*.05}px;background:radial-gradient(circle,rgba(255,255,255,.28),transparent 62%)"></div>`,root);
  const ring1=el(`<div class="blob" style="width:${h*.9}px;height:${h*.9}px;right:${-h*.3}px;bottom:${-h*.35}px;border:${h*.05}px solid rgba(255,255,255,.07)"></div>`,root);
  let S;
  if(mode==='l') S={ic:240,name:132,tag:62,tick:34,cta:44,ctaPad:'28px 54px'};
  else if(mode==='s') S={ic:210,name:112,tag:50,tick:30,cta:40,ctaPad:'26px 50px'};
  else S={ic:290,name:158,tag:84,tick:42,cta:58,ctaPad:'36px 72px'};
  const icon=el(`<img class="ecicon abs" src="img/icon.png" style="width:${S.ic}px;height:${S.ic}px">`,root);
  const nm=el(`<div class="abs h" style="color:#fff;font-size:${S.name}px;white-space:nowrap">AutoSMS</div>`,root);
  const tag=el(`<div class="abs h" style="color:#fff;font-size:${S.tag}px;font-weight:700;letter-spacing:-.025em;line-height:1.1"></div>`,root);
  kin(tag,mode==='l'?'Schedule texts | that send themselves':'Schedule texts | that send themselves');
  const ticks=el(`<div class="abs tick-row" style="font-size:${S.tick}px"><span class="tick" style="padding:.45em .9em .45em .7em">${IC.check}Free</span><span class="tick" style="padding:.45em .9em .45em .7em">${IC.check}No ads</span><span class="tick" style="padding:.45em .9em .45em .7em">${IC.check}No account</span></div>`,root);
  const cta=el(`<div class="abs cta" style="font-size:${S.cta}px;padding:${S.ctaPad}">Get it on Google Play ${IC.arrow}</div>`,root);
  // layout
  if(mode==='l'){
    const BW=860,lx=(w-BW)/2,y0=h*.5-345;
    icon.style.cssText+=`;left:${lx}px;top:${y0}px`;
    nm.style.cssText+=`;left:${lx+S.ic+60}px;top:${y0-8}px;font-size:150px`;
    tag.style.cssText+=`;left:${lx+S.ic+64}px;top:${y0+150}px;width:800px;text-align:left;font-size:66px`;
    ticks.style.cssText+=`;left:${lx}px;top:${y0+S.ic+80}px;justify-content:flex-start;font-size:38px`;
    cta.style.cssText+=`;display:inline-flex;left:${lx}px;top:${y0+S.ic+80+120}px;font-size:54px;padding:34px 66px`;
  }else{
    const cx=w/2, y0=h*(mode==='s'?.15:.215);
    icon.style.cssText+=`;left:${cx-S.ic/2}px;top:${y0}px`;
    nm.style.cssText+=`;left:0;width:${w}px;text-align:center;top:${y0+S.ic+(mode==='s'?24:44)}px`;
    tag.style.cssText+=`;left:0;width:${w}px;text-align:center;top:${y0+S.ic+S.name+(mode==='s'?40:84)}px`;
    ticks.style.cssText+=`;left:0;width:${w}px;top:${y0+S.ic+S.name+S.tag*2.3+(mode==='s'?60:130)}px`;
    cta.style.cssText+=`;top:${y0+S.ic+S.name+S.tag*2.3+(mode==='s'?170:290)}px;left:50%`;
  }
  const items=[icon,nm,tag,ticks,cta];
  const upd=(t)=>{
    const g=P(t,0,.8);root.style.opacity=1;
    glow.style.transform=`scale(${1+.08*Math.sin(t*1.6)}) translate(${Math.sin(t)*16}px,0)`;
    const pI=PB(t,.05,.7);icon.style.opacity=clamp(pI*2);
    icon.style.transform=`scale(${.55+.45*pI}) translateY(${(1-pI)*40}px)`;
    const pn=PO(t,.25,.8);nm.style.opacity=pn;nm.style.transform=`translateY(${(1-pn)*40}px)`;
    kinT(tag,t,.35,{stag:.07,dur:.5,dy:112});
    const pk=PO(t,.7,1.15);ticks.style.opacity=pk;ticks.style.transform=`translateY(${(1-pk)*30}px)`;
    const pc=PB(t,.9,1.4);cta.style.opacity=clamp(pc*2);
    const pulse=1+.025*Math.sin(Math.max(0,t-1.5)*5)*clamp(t-1.5);
    cta.style.transform=`${mode==='l'?'':'translateX(-50%)'} scale(${(.8+.2*pc)*pulse})`;
  };
  return {root,upd};
}

/* ---------- renderer glue ---------- */
async function whenReady(){
  await document.fonts.ready;
  await Promise.all([...document.images].map(i=>i.decode?i.decode().catch(()=>{}):0));
  await Promise.all([document.fonts.load('800 40px Jakarta'),document.fonts.load('400 16px RobotoApp'),document.fonts.load('40px Emo','🎂')]);
}
function fitStage(w,h){const s=document.getElementById('stage');s.style.width=w+'px';s.style.height=h+'px';return s}
const DATA={
  mum:{name:'Mum',num:'0400 000 001',time:'9:00 AM',msg:'Happy birthday Mum 🎂 Love you!',freq:'Yearly'},
  land:{name:'Landlord',num:'0400 000 002',time:'6:00 PM',msg:'Rent sent for this week',freq:'Weekly'},
  team:{name:'Alex, Priya +1',num:'0400 000 010, 0400 000 011, 0400 000 012',time:'7:00 PM',msg:'Reminder: shift starts 7am tomorrow',freq:'Weekly'},
};
