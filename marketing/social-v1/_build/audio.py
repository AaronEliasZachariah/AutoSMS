# usage: audio.py meta.json out.wav  -- original synthesized sfx + tiny music bed (numpy, no samples)
import sys,json,wave
sys.path.insert(0,'/workspace/tools/pylib')
import numpy as np
SR=44100
rng=np.random.default_rng(7)
def T(d):return np.arange(int(SR*d))/SR
def env(n,a=.005,r=.1):
    e=np.ones(n);na=max(1,int(a*SR));nr=max(1,int(r*SR));e[:na]=np.linspace(0,1,na);e[-nr:]*=np.linspace(1,0,nr)[:len(e[-nr:])];return e
def lp(x,k):  # one-pole lowpass k in 0..1
    y=np.zeros_like(x);a=0.0
    for i in range(len(x)):a+=k*(x[i]-a);y[i]=a
    return y
def noise(d):return rng.uniform(-1,1,int(SR*d))
def sine(f,d):t=T(d);ph=2*np.pi*np.cumsum(np.broadcast_to(f,t.shape))/SR;return np.sin(ph)
def saw(f,d):t=T(d);ph=np.cumsum(np.broadcast_to(f,t.shape))/SR;return 2*(ph%1)-1
def sqr(f,d):return np.sign(sine(f,d))
def S_whoosh():
    d=.6;n=noise(d);t=T(d);x=np.zeros_like(n);fc=np.concatenate([np.linspace(.01,.35,int(SR*d/2)),np.linspace(.35,.02,len(n)-int(SR*d/2))])
    a=0
    for i in range(len(n)):a+=fc[i]*(n[i]-a);x[i]=a
    return x*np.sin(np.pi*t/d)**1.5*2.2
def S_pop():d=.14;f=np.linspace(900,200,int(SR*d));return sine(f,d)*env(int(SR*d),.002,.1)*.9
def S_boing():d=.55;t=T(d);f=180+70*np.sin(2*np.pi*14*t)*np.exp(-t*5)+ 260*np.exp(-t*6);return (sine(f,d)+.4*sine(2*f,d))*np.exp(-t*5)*.7
def S_scratch():
    d=.55;t=T(d);f=np.where(t<.25,300+2600*(t/.25)**1.5,2800-2000*((t-.25)/.3));
    x=saw(f*(1+.04*np.sin(2*np.pi*60*t)),d)*.5+noise(d)*.4
    x=x*np.where(t<.25,1,.8)*env(len(t),.003,.15);return x*.8
def S_ding():
    d=1.3;t=T(d);x=sum(a*np.sin(2*np.pi*f*t)*np.exp(-t*k) for f,a,k in[(1568,1,3.2),(2349,.5,4),(3136,.3,5),(784,.4,2.5)]);return x*.55
def S_thud():d=.4;t=T(d);return (sine(90*np.exp(-t*8)+40,d)*np.exp(-t*9)*1.2+lp(noise(d),.08)*np.exp(-t*20)*.8)
def S_tick():d=.04;return noise(d)*np.exp(-T(d)*140)*.7
def S_type():d=.05;t=T(d);return (sine(1800+rng.uniform(-200,200),d)*np.exp(-t*90)*.5+noise(d)*np.exp(-t*120)*.3)
def S_beep():d=.18;return sqr(1400,d)*env(int(SR*d),.003,.03)*.28
def S_alarm():
    d=.5;x=np.concatenate([sqr(1000,.125),sqr(1400,.125),sqr(1000,.125),sqr(1400,.125)]);return x*.25
def S_sad():
    out=[];
    for f,d in[(311,.38),(293,.38),(277,.38),(262,.9)]:
        t=T(d);ff=f*(1+.012*np.sin(2*np.pi*6*t))*(1-.12*(t/d) if f==262 else 1);x=lp(saw(ff,d),.12)*env(len(t),.02,.08);out.append(x*1.6)
    return np.concatenate(out)*.7
def S_sparkle():
    x=np.zeros(int(SR*.7))
    for i,f in enumerate([1319,1568,1976,2637,3136]):
        s=int(SR*.06*i);t=T(.4);y=np.sin(2*np.pi*f*t)*np.exp(-t*8)*.35;x[s:s+len(y)]+=y[:len(x)-s]
    return x
def S_bonk():d=.25;t=T(d);return sine(520*np.exp(-t*6)+180,d)*np.exp(-t*14)*.9
def S_gasp():d=.35;n=noise(d);t=T(d);b=lp(n,.25)-lp(n,.03);return b*np.sin(np.pi*(t/d)**.7)*5
def S_slideup():d=.5;f=np.linspace(300,1600,int(SR*d));return sine(f,d)*env(int(SR*d),.01,.05)*.5
def S_slidedown():d=.7;f=np.linspace(1500,160,int(SR*d))**1;return sine(f,d)*env(int(SR*d),.01,.1)*.55
def S_cheer():
    d=1.6;n=noise(d);t=T(d);b=lp(n,.3)-lp(n,.02);e=np.sin(np.pi*np.clip(t/d,0,1))**.8
    cl=np.zeros_like(t)
    for k in range(40):
        s=int(rng.uniform(0,d-.1)*SR);m=noise(.05)*np.exp(-T(.05)*80);cl[s:s+len(m)]+=m[:len(cl)-s]*.3
    return (b*5*e+cl)*.7
def S_snore():d=1.2;t=T(d);x=lp(noise(d),.05)*(np.sin(2*np.pi*.9*t)>0)*4;return x*np.sin(np.pi*(t*.9%1))*.8
def S_zoom():d=.35;t=T(d);return sine(200+1400*(t/d)**2,d)*env(len(t),.01,.1)*.35
def S_cash():d=.5;t=T(d);return (sine(2200,d)*np.exp(-t*9)+sine(3300,d)*np.exp(-t*7)*.6)*.5
def S_whistle():
    d=.7;t=T(d);f=2800+120*np.sin(2*np.pi*38*t);return (sine(f,d)*.5+lp(noise(d),.3)*.12)*env(len(t),.01,.06)*.7
def S_clock():d=.06;t=T(d);return sine(1100,d)*np.exp(-t*60)*.5
def S_buzz():d=.4;return saw(110,d)*env(int(SR*d),.01,.1)*.4
SYN={k[2:]:v for k,v in globals().items() if k.startswith('S_')}
def music_seg(style,d):
    n=int(SR*d);out=np.zeros(n);bpm={'bounce':122,'tense':140,'chill':96,'hype':132}.get(style,120);b=60/bpm
    chords={'bounce':[[0,4,7],[5,9,12],[7,11,14],[0,4,7]],'tense':[[0,3,7],[0,3,7],[-2,2,5],[-4,0,3]],'chill':[[0,4,7],[9,12,16],[5,9,12],[7,11,14]],'hype':[[0,4,7],[7,11,14],[9,12,16],[5,9,12]]}[style]
    root=48 if style!='tense' else 45
    mf=lambda m:440*2**((m-69)/12)
    i=0
    while i*b/2<d:
        t0=i*b/2;s=int(t0*SR);beat=i%8;bar=(i//8)%4;ch=chords[bar]
        def add(sig,gain=1):
            nonlocal out
            e=min(len(sig),n-s)
            if e>0:out[s:s+e]+=sig[:e]*gain
        if style in('bounce','hype','tense') and beat%2==0:add(S_thud()[:int(SR*.2)]*.6,.8)           # kick
        if beat%2==1:add(lp(noise(.08),.5)*np.exp(-T(.08)*50)*.5,.6)                                  # hat
        if beat in(2,6) and style!='tense':add(lp(noise(.18),.2)*np.exp(-T(.18)*22),.7)               # snare
        note=root+ch[[0,0,1,0,2,0,1,2][beat]]-12 if style!='chill' else root+ch[beat%3]-12
        dd=.22;tt=T(dd);add(lp(saw(mf(note),dd),.08)*np.exp(-tt*9)*1.4,.9)                          # pluck bass
        if beat%2==0:
            nt=root+12+ch[(i//2)%3];add(sine(mf(nt),.25)*np.exp(-T(.25)*7)*.5,.7)                  # arp bell
        i+=1
    return out
def build(meta,path):
    d=meta['dur'];n=int(SR*(d+.5));mix=np.zeros(n)
    mus=np.zeros(n)
    for m in meta['music']:
        seg=music_seg(m['style'],m['t1']-m['t0']);seg=seg*env(len(seg),.02,.15)*m.get('v',1)
        s=int(m['t0']*SR);e=min(len(seg),n-s);mus[s:s+e]+=seg[:e]
    mix+=mus*.33
    for t,name,v in meta['sfx']:
        if name not in SYN:print('missing sfx',name);continue
        x=SYN[name]();s=int(t*SR);e=min(len(x),n-s)
        if e>0:mix[s:s+e]+=x[:e]*v*.8
    mix=np.tanh(mix*1.1)*.9
    pcm=(mix[:int(SR*d)]*32767).astype(np.int16)
    w=wave.open(path,'wb');w.setnchannels(1);w.setsampwidth(2);w.setframerate(SR);w.writeframes(pcm.tobytes());w.close()
if __name__=='__main__':build(json.load(open(sys.argv[1])),sys.argv[2])
