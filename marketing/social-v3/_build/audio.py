# usage: audio.py meta.json out.wav -- original synthesized calm ambient pad + soft UI sounds (numpy only, no samples)
import sys,json,wave
sys.path.insert(0,'/workspace/tools/pylib')
import numpy as np
SR=44100;rng=np.random.default_rng(3)
meta=json.load(open(sys.argv[1]));d=meta['dur'];n=int(SR*d)
t=np.arange(n)/SR
def tone(f,ph=0):return np.sin(2*np.pi*f*t+ph)
# slow pad: Cmaj9-ish chord, detuned pairs, gentle swell
pad=np.zeros(n)
for i,f in enumerate([130.81,196.0,246.94,329.63,392.0]):
    for dt in(-.35,.35):
        lfo=.6+.4*np.sin(2*np.pi*(.05+.013*i)*t+i)
        pad+=np.sin(2*np.pi*(f+dt)*t+i)*lfo*(.5/(1+i*.25))
pad/=np.max(np.abs(pad))
fade=np.minimum(1,t/2.0)*np.minimum(1,(d-t)/1.6)
mix=pad*fade*.10
def place(x,at,v):
    s=int(at*SR);e=min(n,s+len(x))
    if e>s:mix[s:e]+=x[:e-s]*v
def T(dd):return np.arange(int(SR*dd))/SR
def sw():
    dd=.45;tt=T(dd);x=rng.uniform(-1,1,len(tt));a=0;y=np.zeros_like(x)
    k=np.sin(np.pi*tt/dd)**2*.2+.02
    for i in range(len(x)):a+=k[i]*(x[i]-a);y[i]=a
    return y*np.sin(np.pi*tt/dd)**2*1.6
def tap():
    tt=T(.09);return np.sin(2*np.pi*(520*np.exp(-tt*25)+180)*tt)*np.exp(-tt*55)*.8
def typ():
    tt=T(.03);return rng.uniform(-1,1,len(tt))*np.exp(-tt*160)*.18
def chime():
    tt=T(1.6);x=np.zeros(len(tt))
    for f,a,k,o in[(1318.5,1,3.2,0),(1760,.7,3.5,.16)]:
        m=tt>=o;x[m]+=a*np.sin(2*np.pi*f*(tt[m]-o))*np.exp(-(tt[m]-o)*k)
    return x*.35
SY={'swish':sw,'tap':tap,'type':typ,'chime':chime}
cache={}
for at,name,v in meta['sfx']:
    if name not in cache:cache[name]=SY[name]()
    place(cache[name],at,v*.5)
mix=np.tanh(mix*1.2)*.9
pcm=(mix*32767).astype(np.int16)
w=wave.open(sys.argv[2],'wb');w.setnchannels(1);w.setsampwidth(2);w.setframerate(SR);w.writeframes(pcm.tobytes());w.close()
