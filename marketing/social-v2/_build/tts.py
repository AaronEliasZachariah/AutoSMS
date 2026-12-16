# usage: tts.py name variant  -> vo/<name>-<variant>.wav + tl/<name>-<variant>.js (window.TL = {lines:[{text,t0,t1,words:[{w,t0,t1}]}]})
import sys,json,wave,re,os
sys.path.insert(0,'/workspace/tools/tts/pylib');sys.path.insert(0,'/workspace/tools/pylib')
import numpy as np
from piper import PiperVoice,SynthesisConfig
from scripts import SCRIPTS
name,var=sys.argv[1],sys.argv[2]
S=SCRIPTS[name];lines=S['lines_'+var] if 'lines_'+var in S else S['lines']
SR=22050
_v={}
def voice(n):
    if n not in _v:_v[n]=PiperVoice.load(f'/workspace/tools/tts/voices/en_US-{n}-medium.onnx')
    return _v[n]
def synth(text,vn,ls):
    import io
    b=io.BytesIO();w=wave.open(b,'wb');voice(vn).synthesize_wav(text,w,syn_config=SynthesisConfig(length_scale=ls,noise_scale=.55,noise_w_scale=.7));w.close();b.seek(0)
    r=wave.open(b);x=np.frombuffer(r.readframes(r.getnframes()),dtype=np.int16).astype(np.float32)/32768
    # trim silence
    a=np.abs(x);idx=np.where(a>0.012)[0]
    if len(idx)==0:return x[:10]
    return x[max(0,idx[0]-int(.01*SR)):idx[-1]+int(.03*SR)]
ls=S.get('speed',0.86);vn=S['voice']
out=[np.zeros(int(.2*SR))];t=.2;TLs=[]
for li,text in enumerate(lines):
    ph=[p for p in re.findall(r'[^,.;:?!—]+[,.;:?!—]*',text) if p.strip()]
    L={'text':text,'words':[]};l0=t
    for pi,p in enumerate(ph):
        x=synth(p.strip().replace('—',','),vn,ls);d=len(x)/SR
        ws=p.split();wt=[len(re.sub(r'\W','',w))+1.6 for w in ws];tot=sum(wt);c=t
        for w,k in zip(ws,wt):
            L['words'].append({'w':w,'t0':round(c,3),'t1':round(c+d*k/tot,3)});c+=d*k/tot
        out.append(x);t+=d
        last=p.strip()[-1]
        gap=.07 if last==',' else (.22 if last in '.?!' else .12)
        if pi==len(ph)-1:gap=.2
        out.append(np.zeros(int(gap*SR)));t+=gap
    L['t0']=round(l0,3);L['t1']=round(t-.2,3);TLs.append(L)
x=np.concatenate(out);x=x/ (np.sqrt(np.mean(x[np.abs(x)>.01]**2))+1e-6)*0.12  # rms ~ -18dB
x=np.tanh(x*1.4)/1.4
pcm=(np.clip(x,-1,1)*32767).astype(np.int16)
os.makedirs('vo',exist_ok=True)
w=wave.open(f'vo/{name}-{var}.wav','wb');w.setnchannels(1);w.setsampwidth(2);w.setframerate(SR);w.writeframes(pcm.tobytes());w.close()
open(f'tl/{name}-{var}.js','w').write('window.TL='+json.dumps({'lines':TLs,'voEnd':round(t,3)})+';')
print(name,var,'vo',round(t,2),'s')
