"""Exercise the production chroma kernel using a camera JPEG and the host library from check-develop.py."""
import ctypes as C, sys
import numpy as np
from PIL import Image
lib=C.CDLL('./build/develop-host.dll')
ptr=lambda a:a.ctypes.data_as(C.c_void_p)
guide=np.empty((432,576),np.int32)
def build(rgb):
    p=rgb.astype(np.int32)
    data=(p[:,:,0]<<16)|(p[:,:,1]<<8)|p[:,:,2]
    lib.buildGuide(ptr(data),ptr(guide))
def apply(block,x,y,amount):
    result=block.copy()
    lib.cleanTest(ptr(result),ptr(guide),x,y,amount)
    assert np.array_equal(result[:1024],block[:1024])
    return result
# Independent reference for the Studio 14 bilateral weights and float rounding.
rng=np.random.default_rng(481)
rgb=rng.integers(25,175,(432,576,3),dtype=np.int32)
rgb[:210]=rgb[:210]//4+83
build(rgb)
r,g,b=rgb.transpose(2,0,1)
source=np.stack(((77*r+150*g+29*b+128)>>8,128+((127*b-84*g-43*r+128)>>8),
                 128+((127*r-106*g-21*b+128)>>8)))
padded=np.pad(source,((0,0),(3,3),(3,3)),constant_values=512)
weights=np.zeros_like(guide)
sums=np.zeros_like(source[1:])
for j in range(7):
    for i in range(7):
        neighbor=padded[:,j:j+432,i:i+576]
        cost=np.abs(neighbor-source).sum(0,dtype=np.int32)
        w=np.clip(84-cost,0,52)*(5-abs(i-3))*(5-abs(j-3))
        weights+=w
        sums+=neighbor[1:]*w
uv=(sums.astype(np.float32)*(np.float32(1)/weights.astype(np.float32))+.5).astype(np.int32)
assert np.array_equal(guide,uv[0]|(uv[1]<<8))
# Original vertical-first interpolation and paired RGBA correction at seams.
for x,y in ((0,0),(64,128),(1536,144),(1472,864),(4544,3440)):
    yy=np.arange(y,y+16)[:,None]-4
    xx=np.arange(x,x+64,2)[None,:]-4
    fy=2*(yy%8)+1
    fx=xx%8+1
    def line(k):
        cols=np.clip(xx//8+k,0,575)
        return (16-fy)*uv[:,np.clip(yy//8,0,431),cols]+fy*uv[:,np.clip(yy//8+1,0,431),cols]
    target=((8-fx)*line(0)+fx*line(1)+64)>>7
    pixels=rng.integers(0,256,(16,64,4),dtype=np.uint8)
    r,g,b=pixels[:,:,:3].reshape(16,32,2,3).sum(2,dtype=np.int32).transpose(2,0,1)
    pairs=128+(np.stack((127*b-84*g-43*r,127*r-106*g-21*b))+256>>9)
    for strength in (0,80,108,124,128):
        delta=target-pairs
        mix=np.clip(4*(66-np.abs(delta).max(0)),0,strength)
        du,dv=(delta*mix+64)>>7
        change=(np.stack((359*dv,-88*du-183*dv,454*du),axis=2)+128)>>8
        want=pixels.copy()
        want[:,:,:3]=np.clip(want[:,:,:3]+change.repeat(2,axis=1),0,255)
        got=pixels.copy()
        lib.rgbaTest(ptr(got),ptr(guide),x,y,strength)
        assert np.array_equal(got,want)
print("PASS full guide, interpolation at seams and RGBA cleanup at all strengths")
# Neutral, saturated and very dark colors stay flat even at the four corners.
for rgb in [(128,128,128),(5,5,5),(170,75,44),(32,181,214)]:
    build(np.full((432,576,3),rgb,np.uint8))
    y,u,v=Image.new("RGB",(1,1),rgb).convert("YCbCr").getpixel((0,0))
    block=np.repeat(np.uint8([y,u,v]),[1024,512,512])
    for x in (0,4544):
        for top in (0,144,3440):
            assert np.array_equal(apply(block,x,top,0),block)
            assert abs(apply(block,x,top,128).astype(int)-block).max()<=2
# Keep a saturated narrow feature against a gray background.
build(np.full((432,576,3),128,np.uint8))
block=np.full(2048,128,np.uint8)
block[1024:1040]=220
assert np.array_equal(apply(block,0,0,128),block)
print("PASS luma, off switch, color patches, edge protection, corners")
coeff=np.full((8,8),12,np.int16)
coeff[3:5,4:6]=[[48,-53],[120,-200]]
clean=coeff.copy()
lib.detailTest(ptr(clean),124)
for i in range(8):
    for j in range(8):
        if i+j<=2 or abs(coeff[i,j])>=44: assert clean[i,j]==coeff[i,j]
        else: assert 0<clean[i,j]<coeff[i,j]
print("PASS DC, low frequencies and large edge coefficients retained")
for filename in sys.argv[1:]:
    im=Image.open(filename)
    assert im.size==(4608,3456)
    build(np.asarray(im.reduce(8)))
    planes=np.asarray(im.convert('YCbCr'))
    # Same rows of the same source before and after, no second exposure.
    raw=planes[896:1152,128:640]
    a=raw[:,:,1:].astype(np.int16).reshape(256,256,2,2).mean(axis=2).astype(np.uint8)
    b=np.empty_like(a)
    for y in range(0,256,16):
        for x in range(0,256,32):
            tile=np.concatenate([raw[y:y+16,x*2:x*2+64,0].ravel(),a[y:y+16,x:x+32].transpose(2,0,1).ravel()])
            out=apply(tile,x*2+128,y+896,124)
            b[y:y+16,x:x+32]=out[1024:].reshape(2,16,32).transpose(1,2,0)
    print(filename,'Cb/Cr standard deviation (8 bit)',a.std((0,1)).round(2),'to',b.std((0,1)).round(2))
    print('Mean shift', (b.mean((0,1))-a.mean((0,1))).round(2))
