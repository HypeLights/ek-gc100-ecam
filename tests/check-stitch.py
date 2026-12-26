"""Takes photos of a simulated room with a hand-held camera and joins them with the app's own code.
The room is known exactly, so every error shows up as a number: where the photos point, bent lines,
breaks at the joins, and lost sharpness. Needs Python 3 with numpy and Pillow, a JDK and ECAM_ZIG.
Give case names to run only those.
"""
import ctypes as C,hashlib,io,os,re,subprocess,sys,time
import numpy as np
from PIL import Image,ImageDraw,ImageFont
from concurrent.futures import ProcessPoolExecutor,ThreadPoolExecutor,as_completed
W,H=4608,3456; F,BEND=3054.,-.031; OUT='build/stitch'; f4=np.float32
JDK=os.environ.get('JAVA_HOME') or r'C:\Program Files\Android\Android Studio\jbr'

def build():
    os.makedirs(OUT+'/classes',exist_ok=True)
    subprocess.run([os.environ['ECAM_ZIG'],'cc','-target','x86_64-windows-gnu','-O2','-shared','-Wno-everything','-Itests/native/neon',
        'tests/native/stitch-host.c','-o',OUT+'/stitch-host.dll'],check=True)
    java='src/main/java/com/ecam/gc100/'
    subprocess.run([JDK+'/bin/javac','-source','1.8','-target','1.8','-Xlint:-options','-encoding','UTF-8','-d',OUT+'/classes',
        java+'Stitch.java',java+'Panorama.java','tests/StitchHost.java'],check=True)
    open(OUT+'/template.bin','wb').write(b''.join(header((16,16),2)))

def header(size,sub):
    """Pillow's JPEG header, up to where the picture data begins."""
    f=io.BytesIO(); Image.new('RGB',size).save(f,'JPEG',quality=94,subsampling=sub); h=f.getvalue(); i=2
    while h[i+1]!=0xda: i+=2+h[i+2]*256+h[i+3]
    return h[:i],h[i:i+2+h[i+2]*256+h[i+3]]

def write(rgb,name):
    """The camera's own layout, which Pillow cannot write."""
    L=C.CDLL(os.path.abspath(OUT+'/stitch-host.dll')); a,b=header((W,H),1); t=header((16,16),2); t=t[0]+t[1]; rgb=np.ascontiguousarray(rgb); out=np.empty(24<<20,np.uint8)
    n=L.photoJpeg(rgb.ctypes.data_as(C.c_void_p),t,len(t),out.ctypes.data_as(C.c_void_p),len(out)); assert n>0
    open(name,'wb').write(a+bytes((255,0xdd,0,4,0,4))+b+out[:n].tobytes())

# --- The room. One texture pixel is about one photo pixel at the wall. ---
def texture(w,h,base,seed,plain=False):
    rng=np.random.default_rng(seed); im=Image.new('RGB',(w,h),tuple(base)); d=ImageDraw.Draw(im)
    if not plain:
        font=ImageFont.truetype('src/main/assets/fonts/AtkinsonHyperlegible-Bold.ttf',46)
        for _ in range(w*h//130000):
            x,y=int(rng.integers(0,w)),int(rng.integers(0,h)); a,b=(int(v) for v in rng.integers(40,420,2)); c=tuple(int(v) for v in np.clip(base+rng.integers(-90,90,3),5,250))
            d.rectangle((x,y,x+a,y+b),fill=c,outline=tuple(int(v*.6) for v in c),width=5)
            if a>180: d.text((x+12,y+8),'E-Cam %d'%rng.integers(100,999),fill=tuple(int(255-v) for v in c),font=font)
        for x in range(0,w,400): d.line((x,0,x,h),fill=(30,30,34),width=7)
        for y in range(0,h,400): d.line((0,y,w,y),fill=(236,232,220),width=7)
    a=np.asarray(im,f4)
    n=np.asarray(Image.fromarray(rng.integers(0,255,(h//4,w//4),np.uint8)).resize((w,h),Image.BICUBIC),f4)-128
    return np.clip(a+n[...,None]*(.05 if plain else .16),2,253).astype(np.uint8)

def room(kind):
    """Rectangles: corner, two sides in meters, texture. x right, y down, z forward. The camera is near 0,0,0."""
    far=9. if kind in ('far','outdoors') else 2.6; px=1000 if far<5 else 330; wall=[]
    corners=[(-far,-far),(-far,far),(far,far),(far,-far)]
    for i in range(4):
        (x0,z0),(x1,z1)=corners[i],corners[(i+1)%4]; high=(-1.5,1.3) if far<5 else (-9.,2.)
        wall.append(((x0,high[0],z0),(x1-x0,0,z1-z0),(0,high[1]-high[0],0),texture(int(2*far*px),int((high[1]-high[0])*px),(150+20*i,160,185-22*i),i+1,kind=='plain')))
    for y,s,c in ((1.3 if far<5 else 2.,9,(120,95,70)),(-1.5 if far<5 else -9.,10,(205,205,200))):
        wall.append(((-far,y,-far),(2*far,0,0),(0,0,2*far),texture(int(2*far*px*.6),int(2*far*px*.6),c,s,kind=='plain')))
    if kind=='desk': # A desk edge and two monitors less than a meter away, as at the user's own desk.
        wall.append(((-1.1,.42,.35),(2.4,0,0),(0,0,.75),texture(2600,800,(150,120,85),21)))
        wall.append(((-.85,-.28,.85),(.62,0,.1),(0,.4,0),texture(1500,960,(40,60,120),22)))
        wall.append(((.1,-.25,.95),(.62,0,-.08),(0,.4,0),texture(1500,960,(30,110,170),23)))
    return wall

def cast(wall,eye,ray):
    """Colors along rays (n,3) from eye."""
    n=len(ray); near=np.full(n,1e9,f4); out=np.zeros((n,3),f4)
    for corner,a,b,tex in wall:
        a,b=np.array(a,float),np.array(b,float); q=np.array(corner,float)-eye; N=np.cross(a,b)
        with np.errstate(divide='ignore',invalid='ignore'): t=(q@N/(ray@N.astype(f4))).astype(f4)
        k=np.nonzero((t>.01)&(t<near))[0]
        if not len(k): continue
        p=ray[k]*t[k,None]-q.astype(f4); u=p@(a/(a@a)).astype(f4); v=p@(b/(b@b)).astype(f4)
        ok=(u>=0)&(u<1)&(v>=0)&(v<1); k=k[ok]
        h,w=tex.shape[:2]; x=np.clip(u[ok]*w-.5,0,w-1.01); y=np.clip(v[ok]*h-.5,0,h-1.01); i,j=x.astype(np.int32),y.astype(np.int32)
        fx,fy=(x-i)[:,None],(y-j)[:,None]
        out[k]=(tex[j,i]*(1-fx)+tex[j,i+1]*fx)*(1-fy)+(tex[j+1,i]*(1-fx)+tex[j+1,i+1]*fx)*fy; near[k]=t[k]
    return out

def turn(yaw,pitch,roll):
    a,b,c=np.radians((yaw,pitch,roll)); s,k=np.sin,np.cos
    return np.array([[k(a),0,s(a)],[0,1,0],[-s(a),0,k(a)]])@np.array([[1,0,0],[0,k(b),-s(b)],[0,s(b),k(b)]])@np.array([[k(c),-s(c),0],[s(c),k(c),0],[0,0,1]])

SCENES={}
def shoot(job):
    case,i,R,eye,name=job; kind=case['room']
    if kind not in SCENES: SCENES.clear(); SCENES[kind]=room(kind)
    rng=np.random.default_rng(100+i); out=np.empty((H,W,3),np.uint8); xs=((np.arange(W)-W/2+.5)/F).astype(f4)
    for y0 in range(0,H,216):
        ys=((np.arange(y0,y0+216)-H/2+.5)/F).astype(f4); X,Y=np.meshgrid(xs,ys); x,y=X,Y
        for _ in range(5): k=1+BEND*(x*x+y*y); x,y=X/k,Y/k
        ray=np.stack((x,y,np.ones_like(x)),-1).reshape(-1,3)@R.T.astype(f4)
        c=cast(SCENES[kind],eye,ray).reshape(216,W,3)
        c=c*((1-case.get('dark',.1)*(X*X+Y*Y)*(F*2/W)**2)*case.get('light',1.)*(1+case.get('flicker',.03)*np.sin(2.1*i)))[...,None].astype(f4)
        out[y0:y0+216]=np.clip(c+rng.normal(0,case.get('noise',2.5),c.shape).astype(f4)+.5,0,255)
    write(out,name)

def views(case):
    """How a person turns: an arm's length from the axis, never quite level, and the gyroscope errs."""
    n=case['photos']; rng=np.random.default_rng(case.get('seed',5)); shake=case.get('shake',1.); arm=case.get('arm',.0); up=case.get('upright',0)
    step=case.get('step',26.5 if up else 33.); true=[]; told=[]; drift=0
    for i in range(n):
        yaw=(i-(n-1)/2)*step+rng.normal(0,1.5)*shake; pitch=case.get('pitch',0)+rng.normal(0,1.2)*shake; roll=(-90 if up else 0)+rng.normal(0,1.)*shake
        a=np.radians(yaw); eye=np.array([arm*np.sin(a),0,arm*(np.cos(a)-1)])+rng.normal(0,.012,3)*shake*(arm>0)
        true.append((turn(yaw,pitch,roll),eye)); drift+=rng.normal(0,case.get('drift',2.)) if i else 0
        told.append((yaw+drift,pitch+rng.normal(0,.6),roll+rng.normal(0,.6)))
    return true,told

def truth(case,R0,box,scale,where):
    """The same cylinder, drawn from the room itself at a few places."""
    u0,v0=box; out=[]
    if case['room'] not in SCENES: SCENES.clear(); SCENES[case['room']]=room(case['room'])
    wall=SCENES[case['room']]
    for x,y,n in where:
        U,V=np.meshgrid(np.arange(x,x+n),np.arange(y,y+n)); a=((U+u0)/scale).astype(f4); h=((V+v0)/scale).astype(f4)
        ray=np.stack((np.sin(a),h,np.cos(a)),-1).reshape(-1,3)@R0.T.astype(f4)
        out.append((cast(wall,np.zeros(3),ray)@f4([.299,.587,.114])).reshape(n,n))
    return out

def shift(patch,big):
    """Where a patch lies in a larger one, to a fraction of a pixel, and how well it matches."""
    n,m=patch.shape[0],big.shape[0]; T=patch-patch.mean(); s=(m+n,m+n); f=np.fft.rfft2
    c=np.fft.irfft2(f(big-big.mean(),s)*np.conj(f(T,s)),s)[:m-n+1,:m-n+1]
    k=np.pad(big.astype(float),((1,0),(1,0))).cumsum(0).cumsum(1); q=np.pad(big.astype(float)**2,((1,0),(1,0))).cumsum(0).cumsum(1)
    win=lambda A:A[n:,n:]-A[:-n,n:]-A[n:,:-n]+A[:-n,:-n]
    c=c/np.sqrt(np.maximum(win(q)-win(k)**2/n/n,1)*(T**2).sum()+1e-9); j,i=np.unravel_index(c.argmax(),c.shape)
    if not (0<j<m-n and 0<i<m-n): return None
    p=lambda a,b,d:.5*(a-d)/(a-2*b+d); return i+p(c[j,i-1],c[j,i],c[j,i+1])-(m-n)/2,j+p(c[j-1,i],c[j,i],c[j+1,i])-(m-n)/2,c[j,i]

def run(name,pool):
    case=CASES[name]; d='%s/%s'%(OUT,name.replace(' ','-')); os.makedirs(d,exist_ok=True); true,told=views(case)
    files=['%s/%d.jpg'%(d,i) for i in range(len(true))]
    # Drawing the photos takes most of the time. Keep them until the room or the case changes.
    source=open(__file__,encoding='utf-8').read(); key=hashlib.md5((source[source.index('# --- The room'):source.index('def truth(')]+repr(sorted(case.items()))).encode()).hexdigest()
    seen=d+'/key.txt'
    if not (os.path.exists(seen) and open(seen).read()==key and all(map(os.path.exists,files))):
        list(pool.map(shoot,[(case,i,R,e,f) for i,((R,e),f) in enumerate(zip(true,files))])); open(seen,'w').write(key)
    args=[JDK+'/bin/java','--enable-native-access=ALL-UNNAMED','-Xmx1500m','-cp',OUT+'/classes','com.ecam.gc100.StitchHost',OUT+'/stitch-host.dll',
        OUT+'/template.bin',d+'/joined.jpg',str(F*case.get('wrong',1)),str(BEND),str(case.get('most',40000000)),str(case.get('iso',100))]
    for f,t in zip(files,told): args+=[f]+[str(v) for v in t]
    t=time.time(); r=subprocess.run(args,capture_output=True,text=True); log=r.stdout; open(d+'/log.txt','w').write(log+r.stderr)
    if r.returncode: return name,False,(r.stderr.strip().splitlines() or ['failed'])[0]
    got=[np.array(l.split()[1:],float).reshape(3,3) for l in log.splitlines() if l.startswith('turn')]
    lens=re.search(r'lens (\S+) (\S+) miss (\S+) of (\d+) size (\d+) (\d+) at (\S+) (\S+) (\S+)',log); w,h=int(lens[5]),int(lens[6]); u0,v0,scale=(float(lens[i]) for i in (7,8,9))
    # The whole picture may be turned a little, as gravity was not measured exactly. Judge what is between photos.
    M=sum(R@G.T for (R,_),G in zip(true,got)); U,_,V=np.linalg.svd(M); R0=U@np.diag([1,1,np.linalg.det(U@V)])@V
    off=[np.degrees(np.arccos(np.clip((np.trace(R0.T@R@G.T)-1)/2,-1,1))) for (R,_),G in zip(true,got)]
    level=np.degrees(np.arccos(np.clip(R0[1,1],-1,1)))
    seams=[(float(a),float(b)) for a,b in re.findall(r'differs by (\S+), at most (\S+)',log)]
    im=np.asarray(Image.open(d+'/joined.jpg').convert('L'),f4); assert im.shape==(h,w)
    text='%5d x %4d  points off by %.3f deg, tilt %.2f, seams differ %.1f (worst %.0f)'%(w,h,max(off),level,np.mean([s[0] for s in seams]),max(s[1] for s in seams))
    ok='holes 0 ' in log and w>=case['wide'] and h>=case['high'] and level<1.5
    if not case.get('arm'):
        # Without parallax there is one right picture. Compare patches all over it, on the seams too.
        n,m=96,136; spots=[(x,y) for x in range(150,w-300,331) for y in range(120,h-260,421)]
        big=pool.submit(truth,case,R0,(u0,v0),scale,[(x-20,y-20,m) for x,y in spots]).result(); a=[]
        for (x,y),b in zip(spots,big):
            p=im[y:y+n,x:x+n]
            if b.std()<7: continue
            s=shift(p,b)
            if s and s[2]>.7: a.append((x,y)+s)
        if len(a)<4: return name,ok and max(off)<case.get('trust',.06),text+', nothing to compare'
        a=np.array(a); far=np.hypot(a[:,2]-np.median(a[:,2]),a[:,3]-np.median(a[:,3]))
        text+=', places off %.2f px (95%%: %.2f, most %.2f), match %.3f of %d'%(np.median(far),np.percentile(far,95),far.max(),a[:,4].mean(),len(a))
        ok&=np.percentile(far,95)<case.get('bend',3) and a[:,4].mean()>case.get('match',.93) and len(a)>.5*len(spots)
        ok&=max(off)<.06
    else: ok&=np.mean([s[0] for s in seams])<case['seam']
    ms=re.search(r'written ms=(\d+)',log)
    return name,ok,text+', %s ms, focal %.0f bend %.3f'%(ms[1],float(lens[1]),float(lens[2]))

CASES={
 'level':    dict(room='far',photos=5,wide=9000,high=2700),
 'upright':  dict(room='far',photos=5,upright=1,wide=6500,high=3400),
 'indoors':  dict(room='near',photos=4,arm=.12,wide=8000,high=2500,seam=9),
 'desk':     dict(room='desk',photos=4,arm=.25,wide=8000,high=2400,seam=14),
 'dark':     dict(room='far',photos=4,light=.35,noise=11,iso=5000,wide=8000,high=2700,match=.6,bend=4),
 'plain':    dict(room='plain',photos=3,wide=6000,high=2500,match=.5,bend=40),
 'clumsy':   dict(room='far',photos=4,shake=3.5,drift=5,wide=7500,high=1900,wrong=1.015),
 'long':     dict(room='far',photos=8,wide=12000,high=2200,most=40000000),
 'two':      dict(room='far',photos=2,wide=4800,high=2500),
}
if __name__=='__main__':
    build(); names=sys.argv[1:] or list(CASES); bad=0
    # Cases do not depend on each other. Twelve painters keep the computer usable.
    with ProcessPoolExecutor(12) as pool,ThreadPoolExecutor(3) as line:
        t=time.time()
        for f in as_completed([line.submit(run,n,pool) for n in names]):
            name,ok,text=f.result(); bad+=not ok; print('%s %-8s %s'%('PASS' if ok else 'FAIL',name,text),flush=True)
        print('%d of %d passed in %.0f s'%(len(names)-bad,len(names),time.time()-t))
    sys.exit(bad>0)
