"""Trial: a picture along the way the view moves. drift.py dir out.jpg [every] [flow|hard] [scale]"""
import sys,glob,time,numpy as np,cv2
from concurrent.futures import ThreadPoolExecutor
cv2.setNumThreads(3)
src,out=sys.argv[1:3]; every=int(sys.argv[3]) if len(sys.argv)>3 else 1
flowing=(sys.argv[4] if len(sys.argv)>4 else 'flow')=='flow'; width=int(sys.argv[5]) if len(sys.argv)>5 else 900
t0=time.time()
files=sorted(glob.glob(src+'/[0-9]*.jpg'))[::every]
def load(f):
    im=cv2.imread(f); h,w=im.shape[:2]; return cv2.resize(im,(width,round(h*width/w)),interpolation=cv2.INTER_AREA)
with ThreadPoolExecutor(4) as ex: ims=list(ex.map(load,files))
n=len(ims); H,W=ims[0].shape[:2]; c=np.array([W/2,H/2]); FW=320; k=W/FW
small=[cv2.cvtColor(cv2.resize(i,(FW,round(H/k)),interpolation=cv2.INTER_AREA),cv2.COLOR_BGR2GRAY) for i in ims]
FH=small[0].shape[0]; dis=cv2.DISOpticalFlow_create(cv2.DISOPTICAL_FLOW_PRESET_MEDIUM)
gy,gx=np.mgrid[0:FH,0:FW]; mid=(abs(gx-FW/2)<FW*.3)&(abs(gy-FH/2)<FH*.3)
flows=[];P=[np.zeros(2)];th=[0.];prev=None
for a,b in zip(small,small[1:]):
    # start from the step before: a phone does not change its pace within 1/30 s
    f=dis.calc(a,b,None if prev is None else np.full_like(prev,np.median(prev.reshape(-1,2),0))); prev=f
    pts=np.stack([gx[mid],gy[mid]],1).astype(np.float32)[::7]; to=pts+f[mid][::7]
    M,_=cv2.estimateAffinePartial2D(pts-np.float32([FW/2,FH/2]),to-np.float32([FW/2,FH/2]),ransacReprojThreshold=1.5)
    turn=0. if M is None else np.arctan2(M[1,0],M[0,0])
    d=np.median(f[mid],0)*k
    flows.append(cv2.GaussianBlur(f,(0,0),2)*k)
    # canvas = R(th) * image + P; the picture turns by `turn`, so the frame turns back
    t=th[-1]; R=np.array([[np.cos(t),-np.sin(t)],[np.sin(t),np.cos(t)]])
    P.append(P[-1]-R@d); th.append(t-turn)
P=np.array(P); th=np.array(th); steps=np.linalg.norm(np.diff(P,axis=0),axis=1)
t1=time.time()
# slits stand across the way as a calm hand would have gone it
def smooth(v,s):
    r=int(3*s)+1; g=np.exp(-.5*(np.arange(-r,r+1)/s)**2); g/=g.sum(); e=np.concatenate([2*v[0]-v[r:0:-1] if len(v)>r else np.repeat(v[:1],r,0),v,2*v[-1]-v[-2:-r-2:-1] if len(v)>r else np.repeat(v[-1:],r,0)])
    return np.stack([np.convolve(e[:,j],g,'valid') for j in range(v.shape[1])],1)
L=smooth(P,max(n*.06,1))
corners=np.array([[-W/2,-H/2],[W/2,-H/2],[W/2,H/2],[-W/2,H/2]])
rot=lambda t:np.array([[np.cos(t),-np.sin(t)],[np.sin(t),np.cos(t)]])
box=np.concatenate([(rot(t)@corners.T).T+p for t,p in zip(th,P)]); lo=np.floor(box.min(0)); hi=np.ceil(box.max(0)); CW,CH=(hi-lo).astype(int)
G=8; yy,xx=np.mgrid[0:CH//G+2,0:CW//G+2]; q=np.stack([xx*G+lo[0],yy*G+lo[1]],-1).astype(np.float32)
best=np.full(q.shape[:2],np.inf,np.float32); T=np.zeros(q.shape[:2],np.float32)
for i in range(n-1):
    v=L[i+1]-L[i]; l2=max(v@v,1e-6); s=np.clip(((q-L[i])@v)/l2,0,1).astype(np.float32); d=((q-L[i]-s[...,None]*v)**2).sum(-1)
    m=d<best; best[m]=d[m]; T[m]=(i+s)[m]
out_im=np.zeros((CH,CW,3),np.uint8); cover=np.zeros((CH,CW),bool)
def rows(y0):
    y1=min(y0+128,CH); X,Y=np.meshgrid(np.arange(CW,dtype=np.float32),np.arange(y0,y1,dtype=np.float32))
    t=cv2.remap(T,X/G,Y/G,cv2.INTER_LINEAR); i=np.clip(t.astype(int),0,n-2); f=t-i
    if not flowing: f=np.round(f)
    px=P[i,0]+(P[i+1,0]-P[i,0])*f; py=P[i,1]+(P[i+1,1]-P[i,1])*f; a=th[i]+(th[i+1]-th[i])*f
    dx=X+lo[0]-px; dy=Y+lo[1]-py; u=(np.cos(a)*dx+np.sin(a)*dy+c[0]).astype(np.float32); v=(-np.sin(a)*dx+np.cos(a)*dy+c[1]).astype(np.float32)
    ok=(u>=0)&(v>=0)&(u<=W-1)&(v<=H-1); cover[y0:y1]=ok; res=np.zeros((*X.shape,3),np.float32)
    for j in np.unique(i[ok]):
        m=ok&(i==j); uu,vv,ff=u[m],v[m],f[m]; r=-(-len(uu)//2048); pad=r*2048-len(uu)
        g=lambda z:np.pad(z,(0,pad)).reshape(r,2048).astype(np.float32)
        if flowing:
            F=cv2.remap(flows[j],g(uu/k),g(vv/k),cv2.INTER_LINEAR); F=F.reshape(-1,2)[:len(uu)]
        else: F=np.zeros((len(uu),2),np.float32)
        A=cv2.remap(ims[j],g(uu-ff*F[:,0]),g(vv-ff*F[:,1]),cv2.INTER_LINEAR,borderMode=cv2.BORDER_REPLICATE).reshape(-1,3)[:len(uu)].astype(np.float32)
        B=cv2.remap(ims[j+1],g(uu+(1-ff)*F[:,0]),g(vv+(1-ff)*F[:,1]),cv2.INTER_LINEAR,borderMode=cv2.BORDER_REPLICATE).reshape(-1,3)[:len(uu)]
        w=np.clip((ff-.5)*4+.5,0,1)[:,None]; res[m]=A*(1-w)+B*w
    out_im[y0:y1]=res
with ThreadPoolExecutor(3) as ex: list(ex.map(rows,range(0,CH,128)))
cv2.imwrite(out,out_im,[1,93]); np.save(out+'.npy',cover[::4,::4])
print(f'{out}: {n} photos, {CW}x{CH}, step median {np.median(steps):.0f} px max {steps.max():.0f}, turned {np.degrees(th[-1]):.0f}, motion {t1-t0:.1f}s, all {time.time()-t0:.1f}s')
