// One pass from the camera's JPEG to the finished one. The older route unpacks 144-row bitmaps,
// grades them and packs them again, and each step streams 64 MB through memory. This one keeps
// 64 x 16 pixels in the first-level cache from entropy decoding to entropy coding.
//
// Input: 4608 x 3456, 4:2:2, a restart marker after every four 16 x 8 units, checked by offsets().
// Output: one 144-row strip in the format of encode.h, joined by joinStrip().
#define SPAN 64

typedef struct {
    uint16_t quick[1024];  // code length << 8 | symbol, or 0 for codes longer than 10 bits
    int16_t value[1024];   // coefficient << 8 | zero run << 4 | bits, when all of it fits in 10 bits
    int last[18], shift[17];
    const Byte *symbols;
} Huff;
typedef struct {
    Huff dc[2], ac[2];
    // Dequantizer in zigzag order, and where each coefficient goes. Columns come first, so that
    // the inverse transform needs only one transposition.
    int16_t quant[3][64];
    Byte dcOf[3], acOf[3];
} Source;

static int huffTable(Huff *h,const Byte *counts,const Byte *symbols,int room) {
    int code=0,k=0;
    h->symbols=symbols;
    for (int i=0;i<1024;i++) h->quick[i]=0;
    for (int len=1;len<=16;len++) {
        int n=counts[len-1];
        if (k+n>room || k+n>256 || code+n>(1<<len)) return 0;
        h->shift[len]=k-code;
        for (int i=0;i<n;i++,k++,code++)
            if (len<=10) for (int j=code<<(10-len);j<(code+1)<<(10-len);j++) h->quick[j]=(uint16_t)(len<<8|symbols[k]);
        h->last[len]=code; // First code that does not fit this length.
        code<<=1;
    }
    for (int i=0;i<1024;i++) {
        int q=h->quick[i],len=q>>8,run=(q>>4)&15,size=q&15;
        h->value[i]=0;
        if (!q || !size || len+size>10) continue;
        int v=(i>>(10-len-size))&((1<<size)-1);
        if (v<(1<<(size-1))) v-=(1<<size)-1;
        if (v>=-128 && v<=127) h->value[i]=(int16_t)(v*256+(run<<4)+len+size);
    }
    return 1;
}

static int source(Source *s,const Byte *b,int len) {
    unsigned seen=0;
    int16_t quant[4][64];
    Byte which[3]={0};
    for (int p=2;p<=len-4;) {
        int tag=word(b+p),n=word(b+p+2);
        p+=2;
        if (n<2 || n>len-p) return 0;
        const Byte *a=b+p+2,*end=b+p+n;
        if (tag==0xffdb) while (a<end) {
            if (end-a<65 || *a>3) return 0;
            int id=*a++;
            for (int i=0;i<64;i++) quant[id][i]=*a++;
            seen|=1u<<id;
        } else if (tag==0xffc4) while (a<end) {
            if (end-a<17 || (*a&~17)) return 0;
            int id=*a&1,ac=*a>>4,total=0;
            const Byte *counts=a+1;
            for (int i=0;i<16;i++) total+=counts[i];
            a+=17;
            if (!huffTable(ac ? s->ac+id : s->dc+id,counts,a,(int)(end-a))) return 0;
            a+=total;
            seen|=16u<<(id+2*ac);
        } else if (tag==0xffc0) {
            if (n!=17) return 0;
            for (int i=0;i<3;i++) if ((which[i]=b[p+10+3*i])>3) return 0;
            seen|=256;
        } else if (tag==0xffda) {
            if (n!=12 || (seen&0x1f0)!=0x1f0) return 0;
            for (int i=0;i<3;i++) {
                int t=b[p+4+2*i];
                if ((t&~17) || !(seen>>which[i]&1)) return 0;
                s->dcOf[i]=t>>4; s->acOf[i]=t&15;
                for (int k=0;k<64;k++) s->quant[i][k]=quant[which[i]][k];
            }
            return p+n==len;
        }
        p+=n;
    }
    return 0;
}

typedef struct { const Byte *p; uint32_t bits; int have,fake; } Bits;
// Byte by byte near stuffed bytes and markers. Stops at a marker and supplies zeros from there on.
static __attribute__((noinline)) void fillSlowly(Bits *r) {
    while (r->have<=24) {
        unsigned v=*r->p;
        if (v==255) {
            if (r->p[1]) { r->have+=8; r->fake+=8; continue; }
            r->p++;
        }
        r->p++;
        r->bits|=v<<(24-r->have);
        r->have+=8;
    }
}
// At least 25 valid bits. A marker always follows, so reading four bytes ahead stays in the file.
static inline void fill(Bits *r) {
    if (r->have>24) return;
    uint32_t w;
    __builtin_memcpy(&w,r->p,4);
    w=__builtin_bswap32(w);
    if (__builtin_expect((~w-0x01010101u)&w&0x80808080u,0)) { fillSlowly(r); return; }
    int n=(32-r->have)>>3;
    r->bits|=w>>r->have; // See coefficients() about the surplus bits.
    r->p+=n;
    r->have+=8*n;
}
static inline int longCode(Bits *r,const Huff *h) {
    int len=11,code;
    for (;len<=16;len++) if ((code=(int)(r->bits>>(32-len)))<h->last[len]) break;
    if (len>16) return -1;
    r->bits<<=len; r->have-=len;
    fill(r);
    return h->symbols[code+h->shift[len]];
}
static inline int extend(Bits *r,int n) {
    int v=(int)(r->bits>>(32-n));
    r->bits<<=n; r->have-=n;
    return v<(1<<(n-1)) ? v-(1<<n)+1 : v;
}

// Returns the zigzag index of the last coefficient, or -1. The block must be zero before.
static inline __attribute__((always_inline)) int coefficients(Bits *r,const Source *s,int c,int *pred,int16_t *block,int dcOnly) {
    static const Byte place[64]={ // zig, transposed
        0,8,1,2,9,16,24,17,10,3,4,11,18,25,32,40,33,26,19,12,5,6,13,20,27,34,41,48,56,49,42,35,
        28,21,14,7,15,22,29,36,43,50,57,58,51,44,37,30,23,31,38,45,52,59,60,53,46,39,47,54,61,62,55,63};
    const Huff *h=s->dc+s->dcOf[c];
    const int16_t *q=s->quant[c];
    fill(r);
    int e=h->quick[r->bits>>22],v=e&255;
    if (e) { r->bits<<=e>>8; r->have-=e>>8; }
    else if ((v=longCode(r,h))<0) return -1;
    if (v>11) return -1;
    if (v) { fill(r); *pred+=extend(r,v); }
    if (*pred<-2048 || *pred>2047) return -1;
    block[0]=(int16_t)(*pred*q[0]);
    h=s->ac+s->acOf[c];
    int last=0;
    // The reader's state stays in registers here. Only the rare paths go through memory.
    const Byte *p=r->p;
    uint32_t bits=r->bits;
    int have=r->have;
#define SAVE (r->p=p, r->bits=bits, r->have=have)
#define LOAD (p=r->p, bits=r->bits, have=r->have)
    for (int k=1;k<64;k++) {
        if (have<=24) {
            uint32_t w;
            __builtin_memcpy(&w,p,4);
            w=__builtin_bswap32(w);
            if (__builtin_expect((~w-0x01010101u)&w&0x80808080u,0)) { SAVE; fillSlowly(r); LOAD; }
            else {
                // Bits beyond the count are the right ones already, and are only added again later.
                int n=(32-have)>>3;
                bits|=w>>have;
                p+=n; have+=8*n;
            }
        }
        unsigned i=bits>>22;
        int w=h->value[i];
        if (__builtin_expect(w!=0,1)) {
            k+=(w>>4)&15;
            if (k>63) return -1;
            bits<<=w&15; have-=w&15;
            v=w>>8;
        } else {
            e=h->quick[i]; v=e&255;
            if (e) { bits<<=e>>8; have-=e>>8; }
            else { SAVE; if ((v=longCode(r,h))<0) return -1; LOAD; }
            int n=v&15;
            if (!n) {
                if (v!=240) break;
                k+=15;
                continue;
            }
            k+=v>>4;
            if (k>63 || n>10) return -1;
            SAVE;
            if (have<n) fill(r);
            v=extend(r,n);
            LOAD;
        }
        if (!dcOnly) block[place[k]]=(int16_t)(v*q[k]);
        last=k;
    }
    SAVE;
#undef SAVE
#undef LOAD
    return last;
}

// The usual twelve-multiplication inverse transform in 16 bits, two of them fractional.
// x[u] holds one horizontal frequency. few: only the first four exist.
static inline void inverse(Vec *x,int few) {
#define TIMES(v,c) vqrdmulhq_n_s16(v,c)
    Vec z=x[2],e,t0,t1,t2,t3,s;
    if (few) {
        e=x[0]; t2=TIMES(z,17734); t3=z+TIMES(z,10045);     // 0.541196, 1.306563
        t0=e+t3; t3=e-t3; t1=e+t2; t2=e-t2;
    } else {
        Vec w=x[6],q=TIMES(z+w,17734);
        Vec m=q-w-w+TIMES(w,4989),n=q+TIMES(z,25080);       // -1.847759, 0.765367
        Vec a=x[0]+x[4],b=x[0]-x[4];
        t0=a+n; t3=a-n; t1=b+m; t2=b-m;
    }
    Vec o0,o1,o2,o3; // Odd parts for outputs 0, 1, 2 and 3.
    if (few) {
        Vec b=x[1],d=x[3];
        o0=b+TIMES(b,12679)+d+TIMES(d,5763);                // 1.387040, 1.175876
        o1=b+TIMES(b,5763)-TIMES(d,9041);                   // 1.175876, 0.275899
        o2=TIMES(b,25746)-d-TIMES(d,12679);                 // 0.785695, 1.387040
        o3=TIMES(b,9041)-TIMES(d,25746);                    // 0.275899, 0.785695
    } else {
        Vec v1=x[1],v3=x[3],v5=x[5],v7=x[7];
        Vec z1=v7+v1,z2=v5+v3,z3=v7+v3,z4=v5+v1;
        s=z3+z4; s+=TIMES(s,5763);                          // 1.175876
        z1=TIMES(z1,-29490);                                // -0.899976
        z2=-z2-z2-TIMES(z2,18446);                          // -2.562915
        z3=s-z3-z3+TIMES(z3,1259);                          // -1.961571
        z4=s+TIMES(z4,-12785);                              // -0.390181
        o3=TIMES(v7,9786)+z1+z3;                            // 0.298631
        o2=v5+v5+TIMES(v5,1741)+z2+z4;                      // 2.053120
        o1=v3+v3+v3+TIMES(v3,2383)+z2+z3;                   // 3.072711
        o0=v1+TIMES(v1,16427)+z1+z4;                        // 1.501321
    }
#undef TIMES
    x[0]=t0+o0; x[7]=t0-o0; x[1]=t1+o1; x[6]=t1-o1;
    x[2]=t2+o2; x[5]=t2-o2; x[3]=t3+o3; x[4]=t3-o3;
}
static inline void pixels(int16_t *block,int last,Byte *out,int stride) {
    if (last==0) {
        int v=((block[0]+4)>>3)+128;
        uint8x8_t flat=vdup_n_u8((Byte)(v<0 ? 0 : v>255 ? 255 : v));
        EVERY(i,8) vst1_u8(out+i*stride,flat);
        return;
    }
    Vec x[8];
    EVERY(i,8) x[i]=vshlq_n_s16(vld1q_s16(block+8*i),2);
    // Below the fourth diagonal only the first four frequencies exist in either direction.
    if (last<10) { inverse(x,1); transpose(x); inverse(x,1); }
    else { inverse(x,0); transpose(x); inverse(x,0); }
    EVERY(i,8) vst1_u8(out+i*stride,vqmovun_s16(vrshrq_n_s16(x[i],5)+128));
}

typedef struct { Byte y[16][SPAN],u[16][SPAN/2],v[16][SPAN/2]; } Planes;
// Attenuate low-amplitude high frequencies on noisy Quick frames before
// inverse DCT. Keep the block mean, illumination gradients and strong edges.
static inline void fineNoise(int16_t *block,int strength) {
    const Vec zero=vdupq_n_s16(0),cap=vdupq_n_s16(strength>>1);
    for (int i=0;i<8;i++) {
        Vec ac=vld1q_s16(block+8*i);
        Vec weight=vminq_s16(cap,vmaxq_s16(zero,(vdupq_n_s16(44)-vabsq_s16(ac))*2));
        if (i<3) {
            weight[0]=0;
            if (i<2) weight[1]=0;
            if (!i) weight[2]=0;
        }
        vst1q_s16(block+8*i,ac-vrshrq_n_s16(ac*weight,7));
    }
}
// Four units, one restart interval, into rows top to top+7.
static int interval(Bits *r,const Source *s,int marker,Planes *out,int top,int strength) {
    int pred[3]={0};
    int16_t block[64] __attribute__((aligned(16)));
    const Vec none=vdupq_n_s16(0);
    r->bits=0; r->have=r->fake=0;
    for (int m=0;m<4;m++) for (int k=0;k<4;k++) {
        for (int i=0;i<64;i+=8) vst1q_s16(block+i,none);
        int c=k<2 ? 0 : k-1;
        int last=coefficients(r,s,c,pred+c,block,0);
        if (last<0) return 0;
        if (!c && strength && last>=6) fineNoise(block,strength);
        if (c) pixels(block,last,(c==1 ? out->u : out->v)[top]+8*m,SPAN/2);
        else pixels(block,last,out->y[top]+16*m+8*k,SPAN);
    }
    // Exactly the padding may be left over, and the next marker must follow.
    fill(r);
    if (r->have-r->fake>7 || r->have<r->fake || r->p[0]!=255 || r->p[1]!=marker) return 0;
    r->p+=2;
    return 1;
}

#include "chroma.h"
typedef struct { Byte r[16][SPAN],g[16][SPAN],b[16][SPAN]; } Rgb;
static inline void colors(const Planes *in,Rgb *out) {
    for (int y=0;y<16;y++) for (int x=0;x<SPAN;x+=16) {
        Vec e=vreinterpretq_s16_u16(vmovl_u8(vld1_u8(in->u[y]+x/2)))-128;
        Vec d=vreinterpretq_s16_u16(vmovl_u8(vld1_u8(in->v[y]+x/2)))-128;
        Vec red=d+vqrdmulhq_n_s16(d,13173);                 // 1.402
        Vec blue=e+e+vqrdmulhq_n_s16(e,-7471);              // 1.772
        Vec green=vqdmulhq_n_s16(vshlq_n_s16(d,6),9367)+vqdmulhq_n_s16(vshlq_n_s16(e,6),-11277);
        green=vrshrq_n_s16(green,6)-d;                      // -0.714136 and -0.344136
        int16x8x2_t R=vzipq_s16(red,red),G=vzipq_s16(green,green),B=vzipq_s16(blue,blue);
        EVERY(i,2) {
            Vec l=vreinterpretq_s16_u16(vmovl_u8(vld1_u8(in->y[y]+x+8*i)));
            vst1_u8(out->r[y]+x+8*i,vqmovun_s16(l+R.val[i]));
            vst1_u8(out->g[y]+x+8*i,vqmovun_s16(l+G.val[i]));
            vst1_u8(out->b[y]+x+8*i,vqmovun_s16(l+B.val[i]));
        }
    }
}

typedef struct {
    int params[774];
    Byte curve[256];
    int16_t grain[256];     // Grain amplitude for each brightness.
    const jint *cube;
    const jbyte *noise;
    int look,amp,strength;
    const jint *guide;
    uint32x4_t state[16][4],mul,add; // Sixteen grain generators for each row, sixteen pixels apart.
    uint32_t row[16],jumpMul,jumpAdd; // The plain generator, for recipes without a fast path.
} Look;

static inline void push(Look *l,Byte *r,Byte *g,Byte *b) {
    const int *lut=l->params+518,keep=l->params[4];
    for (int x=0;x<SPAN;x++) {
        int i=lut[r[x]],j=lut[g[x]],k=lut[b[x]];
        int luma=((77*i+150*j+29*k)>>8)*(256-keep);
        r[x]=(Byte)((i*keep+luma)>>8); g[x]=(Byte)((j*keep+luma)>>8); b[x]=(Byte)((k*keep+luma)>>8);
    }
}
static inline Vec wide(const Byte *p) { return vreinterpretq_s16_u16(vmovl_u8(vld1_u8(p))); }
static inline Vec lumaOf(Vec r,Vec g,Vec b) {
    return vreinterpretq_s16_u16(vshrq_n_u16(vreinterpretq_u16_s16(r*77+g*150+b*29),8));
}

// Four at a time, because this CPU loads one value per cycle.
static inline void bend(const Byte *curve,Byte *row) {
    for (int x=0;x<SPAN;x+=4) {
        uint32_t w;
        __builtin_memcpy(&w,row+x,4);
        w=curve[w&255]|curve[w>>8&255]<<8|curve[w>>16&255]<<16|(uint32_t)curve[w>>24]<<24;
        __builtin_memcpy(row+x,&w,4);
    }
}

// Look 5 of grade.rs. Products such as d*316>>8 are split into d+(d*60>>8) to stay in 16 bits.
static inline void velvia(Look *l,Byte *R,Byte *G,Byte *B) {
    const uint8x8_t cr=vdup_n_u8(77),cg=vdup_n_u8(150),cb=vdup_n_u8(29);
    for (int x=0;x<SPAN;x+=8) {
        uint8x8_t p=vld1_u8(R+x),q=vld1_u8(G+x),s=vld1_u8(B+x);
        uint16x8_t sum=vmull_u8(p,cr);
        uint8x8_t range=vsub_u8(vmax_u8(p,vmax_u8(q,s)),vmin_u8(p,vmin_u8(q,s)));
        sum=vmlal_u8(sum,q,cg);
        Vec dense=vreinterpretq_s16_u16(vshrq_n_u16(vmull_u8(range,vdup_n_u8(34)),8));
        sum=vmlal_u8(sum,s,cb);
        uint8x8_t luma=vshrn_n_u16(sum,8);
        Vec r=vreinterpretq_s16_u16(vsubl_u8(p,luma)),g=vreinterpretq_s16_u16(vsubl_u8(q,luma)),b=vreinterpretq_s16_u16(vsubl_u8(s,luma));
        r=vshrq_n_s16(r*60,8)-dense; g=vshrq_n_s16(g*54,8)-vshrq_n_s16(dense,1); b=vshrq_n_s16(b*68,8)-dense;
        vst1_u8(R+x,vqmovun_s16(vreinterpretq_s16_u16(vaddw_u8(vreinterpretq_u16_s16(r),p))));
        vst1_u8(G+x,vqmovun_s16(vreinterpretq_s16_u16(vaddw_u8(vreinterpretq_u16_s16(g),q))));
        vst1_u8(B+x,vqmovun_s16(vreinterpretq_s16_u16(vaddw_u8(vreinterpretq_u16_s16(b),s))));
    }
    bend(l->curve,R); bend(l->curve,G); bend(l->curve,B);
}

static inline void uneven(Look *l,Byte *R,Byte *G,Byte *B,int y) {
    int16_t amount[SPAN] __attribute__((aligned(16)));
    Byte luma[SPAN] __attribute__((aligned(16)));
    for (int x=0;x<SPAN;x+=16) {
        uint16x8_t v[2];
        const uint8x8_t cr=vdup_n_u8(77),cg=vdup_n_u8(150),cb=vdup_n_u8(29);
        EVERY(n,2) v[n]=vmull_u8(vld1_u8(R+x+8*n),cr);
        EVERY(n,2) v[n]=vmlal_u8(v[n],vld1_u8(G+x+8*n),cg);
        EVERY(n,2) v[n]=vmlal_u8(v[n],vld1_u8(B+x+8*n),cb);
        EVERY(n,2) vst1_u8(luma+x+8*n,vshrn_n_u16(v[n],8));
    }
    const int16_t *grain=l->grain;
    for (int x=0;x<SPAN;x+=4) {
        uint32_t w;
        __builtin_memcpy(&w,luma+x,4);
        amount[x]=grain[w&255]; amount[x+1]=grain[w>>8&255]; amount[x+2]=grain[w>>16&255]; amount[x+3]=grain[w>>24];
    }
    uint32x4_t s[4];
    EVERY(n,4) s[n]=l->state[y][n];
    for (int x=0;x<SPAN;x+=16) {
        Vec delta[2];
        int16x4_t part[4];
        EVERY(n,4) s[n]=s[n]*l->mul+l->add;
        EVERY(n,2) {
            int8x8_t noise=vreinterpret_s8_u8(vmovn_u16(vcombine_u16(vshrn_n_u32(s[2*n],16),vshrn_n_u32(s[2*n+1],16)))^vdup_n_u8(128));
            delta[n]=vmovl_s8(noise);
        }
        EVERY(n,2) {
            Vec a=vld1q_s16(amount+x+8*n);
            part[2*n]=vshrn_n_s32(vmull_s16(vget_low_s16(delta[n]),vget_low_s16(a)),15);
            part[2*n+1]=vshrn_n_s32(vmull_s16(vget_high_s16(delta[n]),vget_high_s16(a)),15);
        }
        EVERY(n,2) delta[n]=vcombine_s16(part[2*n],part[2*n+1]);
        EVERY(n,2) vst1_u8(R+x+8*n,vqmovun_s16(wide(R+x+8*n)+delta[n]));
        EVERY(n,2) vst1_u8(G+x+8*n,vqmovun_s16(wide(G+x+8*n)+delta[n]));
        EVERY(n,2) vst1_u8(B+x+8*n,vqmovun_s16(wide(B+x+8*n)+delta[n]));
    }
    EVERY(n,4) l->state[y][n]=s[n];
}

// Group all four vertices of a tetrahedron into one load. The high
// nibbles select one of 16^3 cells. Three comparisons of the low nibbles
// select the ordering, including the same ties as filmPixel.
#define PACKED_WORDS (4096*8*4)
static void packFilm(const jint *cube,jint *packed) {
    for (int cell=0;cell<4096;cell++) {
        int base=(cell&15)+17*((cell>>4)&15)+289*(cell>>8);
        for (int order=0;order<8;order++) {
            int xy=order&1,yz=order&2,xz=order&4;
            int first=xy && xz ? 1 : yz && !xy ? 17 : 289;
            int last=yz && xz ? 289 : xy && !yz ? 17 : 1;
            *packed++=cube[base]; *packed++=cube[base+first];
            *packed++=cube[base+307-last]; *packed++=cube[base+307];
        }
    }
}

static inline void film(Look *l,Byte *R,Byte *G,Byte *B,int column,int y) {
    uint16_t at[SPAN] __attribute__((aligned(16)));
    Byte weight[4][SPAN] __attribute__((aligned(16)));
    const uint8x8_t low=vdup_n_u8(15);
    for (int i=0;i<SPAN;i+=8) {
        uint8x8_t r=vld1_u8(R+i),g=vld1_u8(G+i),b=vld1_u8(B+i);
        uint16x8_t base=vmovl_u8(vshr_n_u8(r,4))+vmovl_u8(vshr_n_u8(g,4))*16+vmovl_u8(vshr_n_u8(b,4))*256;
        uint8x8_t x=vand_u8(r,low),y8=vand_u8(g,low),z=vand_u8(b,low);
        uint8x8_t xy=vcge_u8(x,y8),yz=vcge_u8(y8,z),xz=vcge_u8(x,z);
        uint8x8_t order=(xy&vdup_n_u8(1))|(yz&vdup_n_u8(2))|(xz&vdup_n_u8(4));
        uint8x8_t hi=vmax_u8(x,vmax_u8(y8,z)),lo=vmin_u8(x,vmin_u8(y8,z));
        uint8x8_t mid=vsub_u8(vsub_u8(vadd_u8(vadd_u8(x,y8),z),hi),lo);
        vst1q_u16(at+i,base*8+vmovl_u8(order));
        vst1_u8(weight[0]+i,vsub_u8(vdup_n_u8(16),hi)); vst1_u8(weight[1]+i,vsub_u8(hi,mid));
        vst1_u8(weight[2]+i,vsub_u8(mid,lo)); vst1_u8(weight[3]+i,lo);
    }
    const uint32_t *cube=(const uint32_t*)l->cube;
    const jbyte *noise=l->noise+(y&255)*256+(column&255);
    const int16_t amp=(int16_t)((l->params[3]*15+7)/14);
    for (int i=0;i<SPAN;i+=8) {
        uint8x8_t out[4],w[4][4];
        EVERY(k,4) {
            uint8x8_t v=vld1_u8(weight[k]+i);
            uint8x8x2_t p=vzip_u8(v,v),a=vzip_u8(p.val[0],p.val[0]),b=vzip_u8(p.val[1],p.val[1]);
            w[k][0]=a.val[0]; w[k][1]=a.val[1]; w[k][2]=b.val[0]; w[k][3]=b.val[1];
        }
        EVERY(j,4) {
            const int m=i+2*j;
            uint32x2x4_t c={0};
            c=vld4_lane_u32(cube+4*at[m],c,0);
            c=vld4_lane_u32(cube+4*at[m+1],c,1);
            uint16x8_t sum=vmull_u8(vreinterpret_u8_u32(c.val[0]),w[0][j]);
            sum=vmlal_u8(sum,vreinterpret_u8_u32(c.val[1]),w[1][j]);
            sum=vmlal_u8(sum,vreinterpret_u8_u32(c.val[2]),w[2][j]);
            sum=vmlal_u8(sum,vreinterpret_u8_u32(c.val[3]),w[3][j]);
            out[j]=vrshrn_n_u16(sum,4);
        }
        // Table entries are blue, green, red, zero in memory.
        uint8x8x2_t a=vuzp_u8(out[0],out[1]),b=vuzp_u8(out[2],out[3]);
        uint8x8x2_t br=vuzp_u8(a.val[0],b.val[0]),g0=vuzp_u8(a.val[1],b.val[1]);
        uint8x8_t rgb[3]={br.val[1],g0.val[0],br.val[0]};
        if (amp) {
            uint16x8_t luma=(vmovl_u8(rgb[0])*77+vmovl_u8(rgb[1])*150+vmovl_u8(rgb[2])*29)>>8;
            Vec bend=vreinterpretq_s16_u16((luma*(255-luma)+32)>>6);
            Vec grain=vmulq_n_s16(vmovl_s8(vld1_s8(noise+i)),amp);
            Vec delta=vcombine_s16(vrshrn_n_s32(vmull_s16(vget_low_s16(bend),vget_low_s16(grain)),16),
                    vrshrn_n_s32(vmull_s16(vget_high_s16(bend),vget_high_s16(grain)),16));
            EVERY(k,3) rgb[k]=vqmovun_s16(vreinterpretq_s16_u16(vmovl_u8(rgb[k]))+delta);
        }
        vst1_u8(R+i,rgb[0]); vst1_u8(G+i,rgb[1]); vst1_u8(B+i,rgb[2]);
    }
}

// Every other recipe goes through the original row code.
static void original(Look *l,Rgb *p,int y) {
    Byte rgba[SPAN*4] __attribute__((aligned(16)));
    for (int x=0;x<SPAN;x+=8) {
        uint8x8x4_t v={{vld1_u8(p->r[y]+x),vld1_u8(p->g[y]+x),vld1_u8(p->b[y]+x),vdup_n_u8(255)}};
        vst4_u8(rgba+4*x,v);
    }
    int seed=(int)l->row[y];
    if (l->look==2 && !l->params[5]) negativeRow(rgba,l->params,l->row[y]);
    else gradeRow((int*)rgba,l->params,&seed,0);
    l->row[y]=l->row[y]*l->jumpMul+l->jumpAdd;
    for (int x=0;x<SPAN;x+=8) {
        uint8x8x4_t v=vld4_u8(rgba+4*x);
        vst1_u8(p->r[y]+x,v.val[0]); vst1_u8(p->g[y]+x,v.val[1]); vst1_u8(p->b[y]+x,v.val[2]);
    }
}

static void lookSetup(Look *l,const int *params,const jint *cube,const jbyte *noise) {
    for (int i=0;i<774;i++) l->params[i]=params[i];
    l->params[0]=SPAN; l->params[1]=1;
    l->look=params[2]&255;
    l->guide=0; l->strength=0;
    l->amp=params[3];
    l->cube=cube; l->noise=noise;
    for (int i=0;i<256;i++) {
        l->curve[i]=(Byte)params[6+i];
        l->grain[i]=(int16_t)(params[3]*params[262+i]);
    }
    uint32_t m=1,a=0;
    for (int i=0;i<SPAN;i++) {
        m*=1664525u; a=a*1664525u+1013904223u;
        if (i==15) { l->mul=vdupq_n_u32(m); l->add=vdupq_n_u32(a); }
    }
    l->jumpMul=m; l->jumpAdd=a;
}
// The generators for sixteen rows. Lane i starts so that its first step gives pixel i.
static void lookRows(Look *l,const jint *seeds) {
    uint32_t inverse=1; // Of 1664525 modulo 2^32, to undo steps.
    for (int i=0;i<5;i++) inverse*=2-1664525u*inverse;
    for (int y=0;y<16;y++) {
        uint32_t s=(uint32_t)seeds[y],first[16];
        l->row[y]=s;
        for (int i=0;i<15;i++) s=(s-1013904223u)*inverse; // Sixteen steps before pixel 0.
        for (int i=0;i<16;i++,s=s*1664525u+1013904223u) first[i]=s;
        for (int n=0;n<4;n++) l->state[y][n]=vld1q_u32(first+4*n);
    }
}
static void lookSpan(Look *l,Rgb *p,int column,int top) {
    for (int y=0;y<16;y++) {
        Byte *r=p->r[y],*g=p->g[y],*b=p->b[y];
        if (l->cube) {
            if (l->params[5]) push(l,r,g,b);
            film(l,r,g,b,column,top+y);
        } else if (l->look==5) {
            if (l->params[5]) push(l,r,g,b);
            velvia(l,r,g,b);
            if (l->amp>0) uneven(l,r,g,b,y);
        } else original(l,p,y);
    }
}

// Bloom still uses the platform decoder and SCREEN blend. Grade its RGBA
// strips with the same vector cube and grain as the one-pass developer.
static void filmBitmap(Byte *pixels,int top,int height,int *params,const jint *cube,const jbyte *noise) {
    Look l;
    lookSetup(&l,params,cube,noise);
    for (int y=0;y<height;y++) for (int x=0;x<4608;x+=SPAN,pixels+=4*SPAN) {
        Byte r[SPAN],g[SPAN],b[SPAN];
        for (int i=0;i<SPAN;i+=8) {
            uint8x8x4_t c=vld4_u8(pixels+4*i);
            vst1_u8(r+i,c.val[0]); vst1_u8(g+i,c.val[1]); vst1_u8(b+i,c.val[2]);
        }
        if (params[5]) push(&l,r,g,b);
        film(&l,r,g,b,x,top+y);
        for (int i=0;i<SPAN;i+=8) {
            uint8x8x4_t c={{vld1_u8(r+i),vld1_u8(g+i),vld1_u8(b+i),vdup_n_u8(255)}};
            vst4_u8(pixels+4*i,c);
        }
    }
}

// The same arithmetic as convert() in encode.h, from separate color planes.
static inline Vec toLuma(const Rgb *p,int y,int x,Vec *u,Vec *v) {
    Vec r=wide(p->r[y]+x),g=wide(p->g[y]+x),b=wide(p->b[y]+x);
    *u=vshrq_n_s16((b-g)*128+(g-r)*43,8);
    *v=vshrq_n_s16((r-g)*128+(g-b)*21,8);
    return lumaOf(r,g,b)-128;
}
static inline void unit(const Rgb *p,int x,Vec block[6][8]) {
    const Vec bias={1,2,1,2,1,2,1,2};
    for (int i=0;i<16;i+=2) {
        Vec u0,v0,u1,v1,u2,v2,u3,v3;
        Vec *left=block[(i>>3)*2],*right=block[(i>>3)*2+1];
        left[i&7]=toLuma(p,i,x,&u0,&v0);
        right[i&7]=toLuma(p,i,x+8,&u1,&v1);
        left[(i&7)+1]=toLuma(p,i+1,x,&u2,&v2);
        right[(i&7)+1]=toLuma(p,i+1,x+8,&u3,&v3);
        int16x8x2_t u=vuzpq_s16(u0+u2,u1+u3),v=vuzpq_s16(v0+v2,v1+v3);
        block[4][i>>1]=vshrq_n_s16(u.val[0]+u.val[1]+bias,2);
        block[5][i>>1]=vshrq_n_s16(v.val[0]+v.val[1]+bias,2);
    }
}

// One pixel of the small copy for every 8 x 8 of the photo, in Android's color order.
static inline uint32_t mean(const Byte *p) {
    uint16x8_t s=vaddl_u8(vld1_u8(p),vld1_u8(p+SPAN));
    _Pragma("clang loop unroll(full)") for (int i=2;i<8;i++) s=vaddw_u8(s,vld1_u8(p+i*SPAN));
    uint32x4_t a=vpaddlq_u16(s);
    uint32x2_t b=vadd_u32(vget_low_u32(a),vget_high_u32(a));
    return (vget_lane_u32(b,0)+vget_lane_u32(b,1)+32)>>6;
}

// rows holds where each of the 432 unit rows begins in the camera's JPEG.
static int developStrip(const Byte *jpeg,const jint *rows,int strip,Look *look,const jint *seeds,
        const Byte *head,int length,Byte *out,int cap,int *info,jint *small,jint *probe) {
    Source src;
    Config cfg={0};
    if (length<4 || length>cap-16 || !setup(&cfg,head,length) || !source(&src,jpeg,rows[0])) return 0;
    for (int i=0;i<length;i++) out[i]=head[i];
    Stream s={out,length,cap,0,0,0};
    int dc[3]={0};
    Planes planes;
    Rgb rgb;
    for (int y=0;y<144;y+=16) {
        const int top=strip*144+y;
        Bits a={jpeg+rows[top>>3],0,0,0},b={jpeg+rows[(top>>3)+1],0,0,0};
        lookRows(look,seeds+y);
        for (int x=0;x<4608;x+=SPAN) {
            const int n=x/SPAN,end=top+16==3456 && x==4608-SPAN;
            if (!interval(&a,&src,0xd0+(n&7),&planes,0,look->strength) ||
                !interval(&b,&src,end ? 0xd9 : 0xd0+(n&7),&planes,8,look->strength)) return 0;
            if (look->guide) cleanChroma(&planes,look->guide,x,top,look->strength);
            colors(&planes,&rgb);
            if (probe && !y) for (int i=0;i<SPAN;i++) probe[x+i]=(jint)(0xff000000u|rgb.r[0][i]<<16|rgb.g[0][i]<<8|rgb.b[0][i]);
            lookSpan(look,&rgb,x,top);
            if (probe && !y) for (int i=0;i<SPAN;i++) probe[4608+x+i]=(jint)(0xff000000u|rgb.r[0][i]<<16|rgb.g[0][i]<<8|rgb.b[0][i]);
            for (int j=0;j<2;j++) for (int i=0;i<SPAN/8;i++)
                small[(y/8+j)*576+(x+8*i)/8]=(jint)(0xff000000u|mean(rgb.r[8*j]+8*i)<<16|mean(rgb.g[8*j]+8*i)<<8|mean(rgb.b[8*j]+8*i));
            for (int m=0;m<SPAN;m+=16) {
                Vec block[6][8];
                unit(&rgb,m,block);
                for (int k=0;k<6;k++) if (!code(&s,&cfg,block[k],k,dc,!x && !y && !m,info)) return 0;
            }
        }
    }
    return finish(&s,length,dc,info);
}

// A scaled 1/8 JPEG decode uses the rounded DC coefficient of each 8x8
// block. Our camera always writes 4:2:2, so two samples share each Cb/Cr.
// Keep libjpeg's 16-bit color constants and rounding, including clipping.
static inline int dcClip(int v) { return v<0 ? 0 : v>255 ? 255 : v; }
static int guideRow(const Byte *jpeg,const jint *rows,int row,const Source *src,jint *dst) {
    Bits r={jpeg+rows[row],0,0,0};
    for (int n=0;n<72;n++) {
        int pred[3]={0};
        r.bits=0; r.have=r.fake=0;
        for (int m=0;m<4;m++) {
            int values[4];
            int16_t block[64];
            for (int k=0;k<4;k++) {
                int c=k<2 ? 0 : k-1;
                if (coefficients(&r,src,c,pred+c,block,1)<0) return 0;
                values[k]=dcClip(128+((block[0]+4)>>3));
            }
            int u=values[2]-128,v=values[3]-128;
            int dr=(91881*v+32768)>>16,dg=(-22554*u-46802*v+32768)>>16,db=(116130*u+32768)>>16;
            for (int i=0;i<2;i++) {
                int y=values[i];
                *dst++=(jint)(0xff000000u|(dcClip(y+dr)<<16)|(dcClip(y+dg)<<8)|dcClip(y+db));
            }
        }
        fill(&r);
        int marker=row==MAP_H-1 && n==71 ? 0xd9 : 0xd0+(n&7);
        if (r.have-r.fake>7 || r.have<r.fake || r.p[0]!=255 || r.p[1]!=marker) return 0;
        r.p+=2;
    }
    return 1;
}

// Mean brightness times 16, from the block averages of every twelfth unit row. -1 if unreadable.
static int levelOf(const Byte *jpeg,const jint *rows) {
    Source src;
    int64_t sum=0;
    int count=0;
    if (!source(&src,jpeg,rows[0])) return -1;
    for (int row=6;row<432;row+=12) {
        Bits r={jpeg+rows[row],0,0,0};
        for (int n=0;n<72;n++) {
            int pred[3]={0};
            int16_t block[64];
            r.bits=0; r.have=r.fake=0;
            for (int k=0;k<16;k++) {
                int i=k&3,c=i<2 ? 0 : i-1;
                if (coefficients(&r,&src,c,pred+c,block,1)<0) return -1;
                if (!c) { sum+=block[0]; count++; }
            }
            fill(&r);
            if (r.p[0]!=255) return -1;
            r.p+=2;
        }
    }
    return (int)(sum*2/count)+128*16;
}
