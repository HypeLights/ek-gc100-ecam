// High-ISO Quick JPEGs have chroma mottling much larger than an individual pixel.
// The map spans the full frame so the result crosses 144-row worker boundaries.
// Each map cell is an 8x8 camera-JPEG average. Work only on Cb/Cr, before the look.
#define MAP_W 576
#define MAP_H 432
static inline int mag(int x) { return x<0 ? -x : x; }
static inline int nearer(int a,int b) { return a<b ? a : b; }
static void colorSource(jint *src) {
    for (int i=0;i<MAP_W*MAP_H;i++) {
        int p=src[i],r=(p>>16)&255,g=(p>>8)&255,b=p&255;
        int l=(77*r+150*g+29*b+128)>>8;
        int u=128+((127*b-84*g-43*r+128)>>8);
        int v=128+((127*r-106*g-21*b+128)>>8);
        src[i]=l|(u<<8)|(v<<16);
    }
}

// Exact 7x7 bilateral weights. Evaluate eight neighboring centers in parallel.
// Costs >=84 have zero weight, so saturating the absolute differences is safe.
// Sum of weights <= 52 * 23 * 23. Color sums need 32 bits.
static void colorRow(const jint *src,jint *map,int y) {
    for (int x=0;x<MAP_W;) {
        if (x>=3 && x+7+3<MAP_W) {
            uint8x8x4_t center=vld4_u8((const Byte*)(src+y*MAP_W+x));
            uint16x8_t sw=vdupq_n_u16(0);
            uint32x4_t ul=vdupq_n_u32(0),uh=ul,vl=ul,vh=ul;
            for (int j=-3;j<=3;j++) {
                if ((unsigned)(y+j)>=MAP_H) continue;
                const jint *p=src+(y+j)*MAP_W+x;
                for (int i=-3;i<=3;i++) {
                    uint8x8x4_t q=vld4_u8((const Byte*)(p+i));
                    uint8x8_t cost=vabd_u8(center.val[0],q.val[0]);
                    cost=vqadd_u8(cost,vabd_u8(center.val[1],q.val[1]));
                    cost=vqadd_u8(cost,vabd_u8(center.val[2],q.val[2]));
                    uint8x8_t range=vmin_u8(vdup_n_u8(52),vqsub_u8(vdup_n_u8(84),cost));
                    uint16x8_t w=vmull_u8(range,vdup_n_u8((5-mag(i))*(5-mag(j))));
                    uint16x8_t u=vmovl_u8(q.val[1]),v=vmovl_u8(q.val[2]);
                    sw+=w;
                    ul+=vmull_u16(vget_low_u16(w),vget_low_u16(u));
                    uh+=vmull_u16(vget_high_u16(w),vget_high_u16(u));
                    vl+=vmull_u16(vget_low_u16(w),vget_low_u16(v));
                    vh+=vmull_u16(vget_high_u16(w),vget_high_u16(v));
                }
            }
            // Keep the original float rounding, including half-way cases.
            EVERY(k,8) {
                float inv=1.f/sw[k];
                int a=(int)((k<4?ul:uh)[k&3]*inv+.5f),b=(int)((k<4?vl:vh)[k&3]*inv+.5f);
                map[x+k]=a|(b<<8);
            }
            x+=8;
            continue;
        }
        int p=src[y*MAP_W+x],l=p&255,u=(p>>8)&255,v=p>>16;
        int su=0,sv=0,sw=0;
        for (int j=-3;j<=3;j++) {
            int row=y+j;
            if ((unsigned)row>=MAP_H) continue;
            for (int i=-3;i<=3;i++) {
                if ((unsigned)(x+i)>=MAP_W) continue;
                int q=src[row*MAP_W+x+i],a=(q>>8)&255,b=q>>16;
                int cost=mag((q&255)-l)+mag(a-u)+mag(b-v);
                if (cost>=84) continue;
                int w=nearer(52,84-cost)*(5-mag(i))*(5-mag(j));
                sw+=w; su+=w*a; sv+=w*b;
            }
        }
        float inv=1.f/sw;
        int a=(int)(su*inv+.5f),b=(int)(sv*inv+.5f);
        map[x++]=a|(b<<8);
    }
}

// Pairs of chroma samples straddle the centers of adjacent 8-pixel cells.
// Interpolate the map in both axes. Avoid hard switches at cell boundaries.
// A 16-line span touches just four guide rows. Expand each once. Keep the
// horizontal weights unrounded so changing the interpolation order is exact.
static inline Vec horizontal(const jint *a,int x,int shift) {
    int i=x>>3, left=i==0 ? 0 : i-1, right=nearer(i+2,MAP_W-1);
    short l=(a[left]>>shift)&255,m=(a[i]>>shift)&255,n=(a[i+1]>>shift)&255,r=(a[right]>>shift)&255;
    Vec v0={l,l,m,m,m,m,n,n},v1={m,m,n,n,n,n,r,r};
    const Vec w={5,7,1,3,5,7,1,3};
    return v0*8+(v1-v0)*w;
}
static inline Vec vertical(Vec a,Vec b,int fy) {
    return vrshrq_n_s16(a*16+(b-a)*(short)fy,7);
}
static void cleanChroma(Planes *p,const jint *map,int col,int top,int strength) {
    const Vec zero=vdupq_n_s16(0),limit=vdupq_n_s16(strength);
    for (int x=0;x<SPAN/2;x+=8) {
        Vec hu[4],hv[4];
        for (int i=0;i<4;i++) {
            int row=(top>>3)+i-1;
            const jint *a=map+(row<0 ? 0 : nearer(row,MAP_H-1))*MAP_W;
            hu[i]=horizontal(a,col+x*2,0);
            hv[i]=horizontal(a,col+x*2,8);
        }
        for (int y=0;y<16;y++) {
            int j=(y+4)>>3,fy=((y+4)&7)*2+1;
            Vec u=vreinterpretq_s16_u16(vmovl_u8(vld1_u8(p->u[y]+x)));
            Vec v=vreinterpretq_s16_u16(vmovl_u8(vld1_u8(p->v[y]+x)));
            Vec du=vertical(hu[j],hu[j+1],fy)-u;
            Vec dv=vertical(hv[j],hv[j+1],fy)-v;
            // A large disagreement signals a narrow color boundary. Keep its hue.
            Vec d=vmaxq_s16(vabsq_s16(du),vabsq_s16(dv));
            Vec mix=vmaxq_s16(zero,vminq_s16(limit,(vdupq_n_s16(66)-d)*4));
            vst1_u8(p->u[y]+x,vqmovun_s16(u+vrshrq_n_s16(du*mix,7)));
            vst1_u8(p->v[y]+x,vqmovun_s16(v+vrshrq_n_s16(dv*mix,7)));
        }
    }
}

// The bitmap developer measures chroma from pixel pairs before grading.
// Widen before multiplying, then round once and add the neutral offset.
static inline Vec pairChannel(uint8x8_t a,uint8x8_t b) {
    return vreinterpretq_s16_u16(vcombine_u16(vpaddl_u8(a),vpaddl_u8(b)));
}
static inline uint8x8_t pairUV(Vec base,Vec a,Vec b,int ca,int cb) {
    int32x4_t lo=vmull_n_s16(vget_low_s16(base),127);
    int32x4_t hi=vmull_n_s16(vget_high_s16(base),127);
    lo=vmlal_n_s16(lo,vget_low_s16(a),-ca);
    hi=vmlal_n_s16(hi,vget_high_s16(a),-ca);
    lo=vmlal_n_s16(lo,vget_low_s16(b),-cb);
    hi=vmlal_n_s16(hi,vget_high_s16(b),-cb);
    return vqmovun_s16(vcombine_s16(vrshrn_n_s32(lo,9),vrshrn_n_s32(hi,9))+128);
}
static void cleanRGBA(Byte *data,int stride,const jint *map,int x,int top,int strength) {
    Planes p;
    for (int j=0;j<16;j++) for (int i=0;i<SPAN/2;i+=8) {
        Byte *q=data+j*stride+8*i;
        uint8x8x4_t a=vld4_u8(q),b=vld4_u8(q+32);
        Vec r=pairChannel(a.val[0],b.val[0]),g=pairChannel(a.val[1],b.val[1]),blue=pairChannel(a.val[2],b.val[2]);
        uint8x8_t u=pairUV(blue,g,r,84,43),v=pairUV(r,g,blue,106,21);
        vst1_u8(p.u[j]+i,u); vst1_u8(p.y[j]+i,u);
        vst1_u8(p.v[j]+i,v); vst1_u8(p.y[j]+i+SPAN/2,v);
    }
    cleanChroma(&p,map,x,top,strength);
    for (int j=0;j<16;j++) for (int i=0;i<SPAN/2;i+=8) {
        Vec u=vreinterpretq_s16_u16(vsubl_u8(vld1_u8(p.u[j]+i),vld1_u8(p.y[j]+i)));
        Vec v=vreinterpretq_s16_u16(vsubl_u8(vld1_u8(p.v[j]+i),vld1_u8(p.y[j]+i+SPAN/2)));
        // mix is zero at a distance of 66, so the signed products fit in 16 bits.
        Vec dr=vrshrq_n_s16(v*359,8),dg=vrshrq_n_s16(-88*u-183*v,8),db=vrshrq_n_s16(u*454,8);
        int16x8x2_t R=vzipq_s16(dr,dr),G=vzipq_s16(dg,dg),B=vzipq_s16(db,db);
        EVERY(k,2) {
            Byte *q=data+j*stride+8*i+32*k;
            uint8x8x4_t c=vld4_u8(q);
            c.val[0]=vqmovun_s16(vreinterpretq_s16_u16(vmovl_u8(c.val[0]))+R.val[k]);
            c.val[1]=vqmovun_s16(vreinterpretq_s16_u16(vmovl_u8(c.val[1]))+G.val[k]);
            c.val[2]=vqmovun_s16(vreinterpretq_s16_u16(vmovl_u8(c.val[2]))+B.val[k]);
            vst4_u8(q,c);
        }
    }
}
