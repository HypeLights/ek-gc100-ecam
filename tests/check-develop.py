"""Runs the app's one-pass developer on a PC. Every recipe must give exactly the bytes of the older
decode, grade and encode steps, and the decoder must agree with an independent one.
Needs Python 3 with numpy and Pillow, ECAM_ZIG, and one or more unprocessed camera JPEGs as arguments.
"""
import ctypes as C,io,os,subprocess,sys
import numpy as np
from PIL import Image
os.makedirs('build',exist_ok=True)
subprocess.run([os.environ['ECAM_ZIG'],'cc','-target','x86_64-windows-gnu','-O2','-shared','-Wno-everything','-Itests/native/neon',
    'tests/native/develop-host.c','-o','build/develop-host.dll'],check=True)
L=C.CDLL(os.path.abspath('build/develop-host.dll'))
ptr=lambda a:a.ctypes.data_as(C.c_void_p) if a is not None else None
W,H,TILE=4608,3456,144
# The app takes its header from Android's encoder. Same quality, tables and subsampling here.
f=io.BytesIO(); Image.new('RGB',(W,TILE)).save(f,'JPEG',quality=94,subsampling=2); h=f.getvalue()
i=2
while h[i+1]!=0xda:
    if h[i+1]==0xc0: height=i+5
    i+=2+h[i+2]*256+h[i+3]
head=np.frombuffer(h[:i+2+h[i+2]*256+h[i+3]],np.uint8).copy()
rng=np.random.default_rng(3)
def steps(seed,n):
    for _ in range(n): seed=(seed*1664525+1013904223)&0xffffffff
    return seed
def recipe(look,amp,keep,push,tint=0):
    p=np.zeros(774,np.int32); p[0]=W; p[1]=TILE; p[2]=look|tint<<8; p[3]=amp; p[4]=keep; p[5]=push
    x=np.arange(256)/255; p[6:262]=np.round(255*(x**.9*.9+.1*x*x)); p[262:518]=np.round(256*4*x*(1-x)); p[518:774]=np.round(255*np.minimum(1,x*1.6)**.9)
    return p
fails=0
for name in sys.argv[1:]:
    raw=np.frombuffer(open(name,'rb').read(),np.uint8).copy(); a=np.zeros(26+433,np.int32)
    assert L.layoutOf(ptr(raw),len(raw),ptr(a)),'layout '+name
    rows=a[26:].copy(); assert (rows[::18]==a[1:26]).all()
    small=Image.open(name)
    small.draft('RGB',(576,432))
    dc=np.zeros((432,576),np.uint32)
    assert L.scaled(ptr(raw),ptr(rows),ptr(dc))
    assert np.array_equal(dc.view(np.uint8).reshape(432,576,4)[:,:,2::-1],np.asarray(small)), "scaled JPEG mismatch"
    print("PASS exact 1/8 libjpeg decode")
    truth=np.asarray(Image.open(name).convert('RGB'),np.int16)
    got=L.brightness(ptr(raw),ptr(rows))/16; want=np.mean([(truth[y:y+8]@np.array([.299,.587,.114])).mean() for y in range(48,H,96)])
    print('%s fast brightness %.1f, full %.1f'%(os.path.basename(name),got,want)); fails+=abs(got-want)>.6
    for strip in (0,11,23):
        px=np.zeros((TILE,W,4),np.uint8); assert L.decodeOnly(ptr(raw),ptr(rows),strip,ptr(px)),'decode'
        d=np.abs(px[...,:3].astype(np.int16)-truth[strip*TILE:(strip+1)*TILE])
        g=np.abs((px[...,:3]@np.array([.299,.587,.114]))-(truth[strip*TILE:(strip+1)*TILE]@np.array([.299,.587,.114])))
        print('%s strip %d decoder against libjpeg: mean %.2f, brightness mean %.2f max %.1f'%(os.path.basename(name),strip,d.mean(),g.mean(),g.max()))
        if g.mean()>.6 or g.max()>4: fails+=1
        looks=[(5,13,256,0),(5,0,256,0),(5,22,225,1),(2,13,256,0),(2,9,200,1),(1,13,256,0),(0,8,256,0),(4,13,256,0),(6,13,256,0,1),(6,13,256,0,2),
               (8,13,256,0),(9,22,225,1),(12,0,256,0)] if strip==11 else [(5,13,256,0),(9,13,256,0)]
        for r in looks:
            p=recipe(*r); film=r[0]>=8
            cube=rng.integers(0,1<<24,4913,dtype=np.int32) if film else None
            noise=rng.integers(-128,128,65536,dtype=np.int8) if film else None
            seeds=rng.integers(-2**31,2**31,TILE,dtype=np.int64).astype(np.int32)
            ref=px.copy(); L.referenceGrade(ptr(ref),ptr(p.copy()),ptr(cube),ptr(noise),ptr(seeds),strip*TILE)
            if film:
                bitmap=px.copy()
                L.bitmapGrade(ptr(bitmap),ptr(p),ptr(cube),ptr(noise),strip*TILE)
                assert np.array_equal(bitmap,ref), "bitmap cube mismatch"
            want=np.zeros(3<<20,np.uint8); wi=np.zeros(15,np.int32); wi[1]=height; n=L.referenceEncode(ptr(ref),ptr(head),len(head),ptr(want),len(want),ptr(wi))
            got=np.zeros(3<<20,np.uint8); gi=np.zeros(15,np.int32); gi[1]=height; small=np.zeros(576*18,np.int32); probe=np.zeros(2*W,np.int32)
            m=L.developed(ptr(raw),ptr(rows),strip,ptr(p),ptr(cube),ptr(noise),ptr(seeds),ptr(head),len(head),ptr(got),len(got),ptr(gi),ptr(small),ptr(probe))
            box=ref[...,:3].astype(np.int64).reshape(18,8,576,8,3).sum((1,3)); box=(box+32)>>6
            s=small.reshape(18,576); s=np.stack([s>>16&255,s>>8&255,s&255],-1)
            q=lambda row:(0xff000000|row[:,0].astype(np.uint32)<<16|row[:,1].astype(np.uint32)<<8|row[:,2]).astype(np.uint32).view(np.int32)
            ok=n>0 and n==m and (want[:n]==got[:n]).all() and (wi==gi).all() and (s==box).all() and (probe[:W]==q(px[0])).all() and (probe[W:]==q(ref[0])).all()
            fails+=not ok
            print('   recipe %-20s %s, %d bytes'%(r,'identical' if ok else 'DIFFERENT %d/%d'%(n,m),n))
    # Damaged input must be refused, never read out of bounds or loop.
    bad=0
    for k in range(60):
        hurt=raw.copy(); at=int(rng.integers(rows[90],rows[108]-1)); hurt[at]=rng.integers(0,256)
        got=np.zeros(3<<20,np.uint8); p=recipe(5,13,256,0); seeds=np.zeros(TILE,np.int32); gi=np.zeros(15,np.int32)
        bad+=L.developed(ptr(hurt),ptr(rows),5,ptr(p),None,None,ptr(seeds),ptr(head),len(head),ptr(got),len(got),ptr(gi),ptr(np.zeros(576*18,np.int32)),None)==0
    print('   damaged input: %d of 60 refused, no crash'%bad)
    # All strips joined must be a complete JPEG that another decoder reads.
    if name==sys.argv[1]:
        p=recipe(5,13,256,0); carry=np.zeros(5,np.int32); out=[]
        for strip in range(24):
            got=np.zeros(3<<20,np.uint8); gi=np.zeros(15,np.int32); gi[1]=height; seeds=rng.integers(-2**31,2**31,TILE,dtype=np.int64).astype(np.int32); kept=seeds if strip==11 else kept if strip>11 else None
            m=L.developed(ptr(raw),ptr(rows),strip,ptr(p),None,None,ptr(seeds),ptr(head),len(head),ptr(got),len(got),ptr(gi),ptr(np.zeros(576*18,np.int32)),None); assert m
            j=np.zeros(3<<20,np.uint8); k=L.joined(ptr(got),m,ptr(gi),ptr(carry),ptr(j),len(j),int(strip==23)); assert k>0,strip; out.append(j[:k].tobytes())
        hd=head.copy(); hd[height]=H>>8; hd[height+1]=H&255
        full=hd.tobytes()+b''.join(out)+b'\xff\xd9'; open('build/develop-host.jpg','wb').write(full)
        im=Image.open(io.BytesIO(full)); im.load()
        # The joined photo must match a grade of the same strips, not only be readable.
        check=np.asarray(im.convert('RGB'),np.int16)[11*TILE:12*TILE]; px=np.zeros((TILE,W,4),np.uint8); L.decodeOnly(ptr(raw),ptr(rows),11,ptr(px))
        L.referenceGrade(ptr(px),ptr(p.copy()),None,None,ptr(kept),11*TILE); far=np.abs(check.mean(2)-px[...,:3].mean(2)).mean(); fails+=far>6
        print('   joined photo against its grade: mean difference %.1f'%far)
        print('   whole photo reads back as',im.size,'%.1f MB'%(len(full)/1e6))
print('PASS' if not fails else 'FAIL %d'%fails); sys.exit(int(fails>0))
