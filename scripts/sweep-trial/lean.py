"""How far the turn followed in the pictures (way.csv) agrees with gravity (motion.csv). lean.py folder-with-sweeps"""
import sys,glob,csv,numpy as np
for d in sorted(glob.glob(sys.argv[1]+'/*')):
    try: way=np.loadtxt(d+'/way.csv',delimiter=',',skiprows=1)
    except Exception as e: print(d[-13:],'no way',e); continue
    if way.ndim<2 or len(way)<3: print(d[-13:],'short'); continue
    q=np.array([[float(v) for v in r[1:6]] for r in csv.reader(open(d+'/motion.csv')) if r[0]=='game'])
    x,y,z=q[:,1],q[:,2],q[:,3]; w=np.sqrt(np.clip(1-x*x-y*y-z*z,0,1)) if q.shape[1]<5 else q[:,4]
    # third row of R: where up is, in the axes of the phone
    ux,uy,uz=2*(x*z-w*y),2*(y*z+w*x),1-2*(x*x+y*y)
    lean=np.unwrap(np.arctan2(-ux,uy)); flat=np.hypot(ux,uy)
    t=way[:,0]; L=np.interp(t,q[:,0],lean); F=np.interp(t,q[:,0],flat); turn=way[:,3]
    a=np.degrees(turn-turn[0]); b=np.degrees(L-L[0])
    print(d[-13:],len(way),'pictures; lean at start %.0f'%np.degrees(L[0]),'flat min %.2f'%F.min(),'end image turn %.0f gravity %.0f'%(a[-1],b[-1]),'max diff %.0f'%abs(a-b).max())
    for i in np.linspace(0,len(t)-1,12).astype(int): print('   %5.1fs image %6.1f gravity %6.1f pitch %5.0f'%((t[i]-t[0])/1e9,a[i],b[i],np.degrees(np.arcsin(np.clip(np.interp(t[i],q[:,0],uz),-1,1)))))
