# usage: audio2.py meta.json vo.wav out.wav  -- vo + synthesized sfx + quiet synthesized bed (ducked under the voice)
import sys,json,wave
sys.path.insert(0,'/workspace/tools/pylib');sys.path.insert(0,'/workspace/projects/33b607a4-829b-4c9f-a86c-660ead599210/work/social-v1/_build')
import numpy as np
import audio as A
SR=A.SR
def S_swish():
    d=.22;n=A.noise(d);t=A.T(d);x=A.lp(n,.22)-A.lp(n,.03);return x*np.sin(np.pi*t/d)**1.5*3.2
def S_tap():
    d=.05;t=A.T(d);return (A.sine(700*np.exp(-t*30)+200,d)*np.exp(-t*70))*.9
A.SYN['swish']=S_swish;A.SYN['tap']=S_tap
def load(p):
    r=wave.open(p);x=np.frombuffer(r.readframes(r.getnframes()),dtype=np.int16).astype(np.float32)/32768;sr=r.getframerate()
    n=int(len(x)*SR/sr);return np.interp(np.linspace(0,len(x)-1,n),np.arange(len(x)),x)
meta=json.load(open(sys.argv[1]));vo=load(sys.argv[2]);d=meta['dur'];n=int(SR*(d+.3))
mix=np.zeros(n)
# bed
bed=A.music_seg('chill',d);bed=bed*A.env(len(bed),.5,1.5)
env=np.abs(np.pad(vo,(0,max(0,n-len(vo)))))[:n];k=int(SR*.15);env=np.convolve(env,np.ones(k)/k,mode='same');duck=1-np.clip(env*14,0,.72)
bd=np.zeros(n);bd[:min(n,len(bed))]=bed[:n]
mix+=bd*duck*.20
for t,name,v in meta['sfx']:
    if name not in A.SYN:print('missing',name);continue
    x=A.SYN[name]();s=int(t*SR);e=min(len(x),n-s)
    if e>0:mix[s:s+e]+=x[:e]*v*.5
mix[:len(vo)]+=vo[:n]*1.0
mix=np.tanh(mix*1.05)*.92
pcm=(mix[:int(SR*d)]*32767).astype(np.int16)
w=wave.open(sys.argv[3],'wb');w.setnchannels(1);w.setsampwidth(2);w.setframerate(SR);w.writeframes(pcm.tobytes());w.close()
