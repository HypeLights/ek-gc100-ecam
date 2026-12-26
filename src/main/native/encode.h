// Exact GC100 baseline encoder for Android's 4:2:0 quality-94 tables.
// Only called with locked, opaque, contiguous 4608 x 144 RGBA8888 strips.
// Header and calibration bytes come from the device's own Bitmap.compress.
#include <arm_neon.h>
typedef int16x8_t Vec;
// Loops over a few vectors. Unless unrolled, the compiler keeps the vectors in memory, which
// costs this CPU ten times more than the arithmetic.
#define EVERY(i,n) _Pragma("clang loop unroll(full)") for (int i=0;i<(n);i++)
static const Byte zig[64]={
    0,1,8,16,9,2,3,10,17,24,32,25,18,11,4,5,
    12,19,26,33,40,48,41,34,27,20,13,6,7,14,21,28,
    35,42,49,56,57,50,43,36,29,22,15,23,30,37,44,51,
    58,59,52,45,38,31,39,46,53,60,61,54,47,55,62,63
};
// round(16384 * a[u] * a[v]), a[0]=1, a[k]=sqrt(2)*cos(k*pi/16).
static const uint16_t scale[64]={
    16384,22725,21407,19266,16384,12873,8867,4520,
    22725,31521,29692,26722,22725,17855,12299,6270,
    21407,29692,27969,25172,21407,16819,11585,5906,
    19266,26722,25172,22654,19266,15137,10426,5315,
    16384,22725,21407,19266,16384,12873,8867,4520,
    12873,17855,16819,15137,12873,10114,6967,3552,
    8867,12299,11585,10426,8867,6967,4799,2446,
    4520,6270,5906,5315,4520,3552,2446,1247
};

typedef struct { uint16_t div[64],recip[64]; } Quant;
typedef struct { unsigned entry[256]; } Codes;
// order turns four neighboring nonzero flags into their places in the zigzag, first one highest.
typedef struct { Quant q[2]; Codes h[4]; uint32_t order[16][16][2]; } Config;
static void setupOrder(Config *cfg) {
    int place[64];
    for (int k=0;k<64;k++) place[zig[k]]=k;
    for (int n=0;n<16;n++) for (int v=0;v<16;v++) {
        uint32_t half[2]={0,0};
        for (int b=0;b<4;b++) if (v>>b&1) half[place[4*n+b]>>5]|=0x80000000u>>(place[4*n+b]&31);
        cfg->order[n][v][0]=half[0]; cfg->order[n][v][1]=half[1];
    }
}
static int setup(Config *cfg,const Byte *b,int len) {
    unsigned mask=0;
    setupOrder(cfg);
    for (int p=2;p<=len-4;) {
        int tag=word(b+p), n=word(b+p+2);
        p+=2;
        if (n<2 || n>len-p) return 0;
        const Byte *a=b+p+2, *end=b+p+n;
        if (tag==0xffdb) {
            while (a<end) {
                if (end-a<65 || *a>1) return 0;
                mask|=1u<<*a;
                Quant *q=cfg->q+*a++;
                for (int k=0;k<64;k++) {
                    int i=zig[k];
                    int d=(*a++*scale[i]+1024)>>11;
                    if (d<1 || d>1024) return 0;
                    q->div[i]=d;
                    q->recip[i]=32767u/d;
                }
            }
        } else if (tag==0xffc4) {
            while (a<end) {
                if (end-a<17 || (*a&~17)) return 0;
                int id=(*a&1)+(*a>>4)*2;
                mask|=4u<<id;
                Codes *h=cfg->h+id;
                const Byte *counts=++a;
                a+=16;
                for (int i=1,code=0;i<=16;i++,code*=2) {
                    int count=counts[i-1];
                    if (count>end-a || code+count>(1<<i)) return 0;
                    while (count--) {
                        unsigned v=*a++;
                        h->entry[v]=((unsigned)code++<<5)|i;
                    }
                }
            }
        } else if (tag==0xffc0) {
            if (n!=17 || b[p+10]!=0 || b[p+13]!=1 || b[p+16]!=1) return 0;
        } else if (tag==0xffda) {
            for (int t=2;t<4;t++) for (int i=0;i<160;i++) if (i%16 && i%16<11 && !cfg->h[t].entry[i]) return 0;
            for (int t=2;t<4;t++) if (!cfg->h[t].entry[0] || !cfg->h[t].entry[240]) return 0;
            return p+n==len && mask==63;
        }
        p+=n;
    }
    return 0;
}

// Eight parallel 1D scaled cosine transforms. Match IFAST's truncation
// after every Q8 product, including negative values.
static inline void cosine(Vec *x) {
    Vec a=x[0]+x[7], b=x[1]+x[6], c=x[2]+x[5], d=x[3]+x[4];
    Vec e=x[0]-x[7], f=x[1]-x[6], g=x[2]-x[5], h=x[3]-x[4];
    Vec even=vqdmulhq_n_s16((b-c)+(a-d),181*128);
    x[0]=(a+d)+(b+c); x[4]=(a+d)-(b+c);
    x[2]=(a-d)+even; x[6]=(a-d)-even;
    Vec u=h+g, v=g+f, w=f+e;
    Vec z=vqdmulhq_n_s16(u-w,98*128);
    Vec l=vqdmulhq_n_s16(u,139*128)+z;
    Vec r=w+vqdmulhq_n_s16(w,78*128)+z;
    Vec m=vqdmulhq_n_s16(v,181*128);
    x[1]=e+m+r; x[7]=e+m-r;
    x[5]=e-m+l; x[3]=e-m-l;
}
static inline void transpose(Vec *x) {
    int16x8x2_t a=vtrnq_s16(x[0],x[1]), b=vtrnq_s16(x[2],x[3]);
    int16x8x2_t c=vtrnq_s16(x[4],x[5]), d=vtrnq_s16(x[6],x[7]);
    EVERY(j,2) {
        int32x4x2_t lo=vtrnq_s32(vreinterpretq_s32_s16(a.val[j]),vreinterpretq_s32_s16(b.val[j]));
        int32x4x2_t hi=vtrnq_s32(vreinterpretq_s32_s16(c.val[j]),vreinterpretq_s32_s16(d.val[j]));
        EVERY(k,2) {
            Vec u=vreinterpretq_s16_s32(lo.val[k]), v=vreinterpretq_s16_s32(hi.val[k]);
            x[j+2*k]=vcombine_s16(vget_low_s16(u),vget_low_s16(v));
            x[j+2*k+4]=vcombine_s16(vget_high_s16(u),vget_high_s16(v));
        }
    }
}
// Also returns one flag byte per row, bit i for a nonzero value in column i.
static void transform(Vec *x,const Quant *q,int16_t *out,Byte *flags) {
    const uint8x8_t bit={1,2,4,8,16,32,64,128};
    uint8x8_t f[8];
    Vec y[8];
    EVERY(i,8) y[i]=x[i];
    transpose(y); cosine(y);
    transpose(y); cosine(y);
    // Two rows at a time. The CPU runs vector code in order, and one row alone would wait for
    // every multiplication.
    EVERY(j,4) {
        const int i=2*j,k=2*j+1;
        uint16x8_t d=vld1q_u16(q->div+i*8), d2=vld1q_u16(q->div+k*8);
        Vec r=vreinterpretq_s16_u16(vld1q_u16(q->recip+i*8)), r2=vreinterpretq_s16_u16(vld1q_u16(q->recip+k*8));
        uint16x8_t n=vreinterpretq_u16_s16(vabsq_s16(y[i])), n2=vreinterpretq_u16_s16(vabsq_s16(y[k]));
        Vec sign=vshrq_n_s16(y[i],15), sign2=vshrq_n_s16(y[k],15);
        n+=vshrq_n_u16(d,1); n2+=vshrq_n_u16(d2,1);
        // n stays below 16384, so this is the quotient or one less.
        uint16x8_t a=vreinterpretq_u16_s16(vqdmulhq_s16(vreinterpretq_s16_u16(n),r));
        uint16x8_t a2=vreinterpretq_u16_s16(vqdmulhq_s16(vreinterpretq_s16_u16(n2),r2));
        n-=a*d; n2-=a2*d2;
        n=vcgeq_u16(n,d); n2=vcgeq_u16(n2,d2);
        a-=n; a2-=n2;
        Vec v=(vreinterpretq_s16_u16(a)^sign)-sign, v2=(vreinterpretq_s16_u16(a2)^sign2)-sign2;
        f[i]=vand_u8(vmovn_u16(vcgeq_u16(a,vdupq_n_u16(1))),bit);
        f[k]=vand_u8(vmovn_u16(vcgeq_u16(a2,vdupq_n_u16(1))),bit);
        vst1q_s16(out+8*i,v); vst1q_s16(out+8*k,v2);
    }
    uint8x8_t a=vpadd_u8(vpadd_u8(f[0],f[1]),vpadd_u8(f[2],f[3]));
    uint8x8_t b=vpadd_u8(vpadd_u8(f[4],f[5]),vpadd_u8(f[6],f[7]));
    vst1_u8(flags,vpadd_u8(a,b));
}

// Skia's 8-bit RGB conversion followed by alternating horizontal rounding
// biases in the 2x2 chroma downsampler. Values are already centered on zero.
static inline Vec convert(const Byte *p,Vec *u,Vec *v) {
    uint8x8x4_t rgb=vld4_u8(p);
    Vec r=vreinterpretq_s16_u16(vmovl_u8(rgb.val[0]));
    Vec g=vreinterpretq_s16_u16(vmovl_u8(rgb.val[1]));
    Vec b=vreinterpretq_s16_u16(vmovl_u8(rgb.val[2]));
    *u=vshrq_n_s16((b-g)*128+(g-r)*43,8);
    *v=vshrq_n_s16((r-g)*128+(g-b)*21,8);
    uint16x8_t y=vreinterpretq_u16_s16(r*77+g*150+b*29);
    return vreinterpretq_s16_u16(vshrq_n_u16(y,8))-128;
}
static void planes(const Byte *p,Vec block[6][8]) {
    const Vec bias={1,2,1,2,1,2,1,2};
    for (int i=0;i<16;i+=2,p+=4608*8) {
        Vec u0,v0,u1,v1,u2,v2,u3,v3;
        Vec *left=block[(i>>3)*2], *right=block[(i>>3)*2+1];
        left[i&7]=convert(p,&u0,&v0);
        right[i&7]=convert(p+32,&u1,&v1);
        left[(i&7)+1]=convert(p+4608*4,&u2,&v2);
        right[(i&7)+1]=convert(p+4608*4+32,&u3,&v3);
        int16x8x2_t u=vuzpq_s16(u0+u2,u1+u3),v=vuzpq_s16(v0+v2,v1+v3);
        block[4][i>>1]=vshrq_n_s16(u.val[0]+u.val[1]+bias,2);
        block[5][i>>1]=vshrq_n_s16(v.val[0]+v.val[1]+bias,2);
    }
}

typedef struct {
    Byte *bytes;
    int n, cap, used;
    unsigned bits;
    int pending;
} Stream;
static inline void store(Stream *s,unsigned word) {
    Byte *p=s->bytes+s->n;
    if (__builtin_expect(((~word-0x01010101u)&word&0x80808080u)==0,1)) {
        word=__builtin_bswap32(word);
        __builtin_memcpy(p,&word,4);
        s->n+=4;
        return;
    }
    for (int i=24;i>=0;i-=8) {
        Byte v=(Byte)(word>>i);
        *p++=v;
        if (v==255) *p++=0;
    }
    s->n=(int)(p-s->bytes);
}
// Accumulate whole Huffman symbols. Flush one word at a time, escaping
// 0xff only when a byte in the word requires it. Up to 31 bits remain.
static inline int put(Stream *s,unsigned value,int width) {
    if (width<1 || width>27) return 0;
    int total=s->pending+width;
    s->used+=width;
    if (total<32) {
        s->bits=(s->bits<<width)|value;
        s->pending=total;
        return 1;
    }
    if (s->n>s->cap-8) return 0;
    int remain=total-32;
    unsigned word=(s->bits<<(width-remain))|(value>>remain);
    s->bits=value;
    s->pending=remain;
    store(s,word);
    return 1;
}
static inline int emitSymbol(Stream *s,unsigned entry) {
    return put(s,entry>>5,entry&31);
}
static inline int token(Stream *s,const Codes *h,unsigned run,int v) {
    unsigned mag=v<0?-v:v;
    int size=mag?32-__builtin_clz(mag):0;
    if (size>11) return 0;
    unsigned entry=h->entry[run*16+size];
    if (!entry) return 0;
    unsigned val=v<0?((1u<<size)-1)-mag:mag;
    return put(s,((entry>>5)<<size)|val,(entry&31)+size);
}

// One 8 x 8 block. first marks the opening unit of a strip, whose predictors joinStrip() changes.
static inline int code(Stream *out,const Config *cfg,Vec *block,int k,int *dc,int first,int *info) {
    Stream s=*out;
    int16_t coeff[64] __attribute__((aligned(16)));
    Byte flags[8] __attribute__((aligned(8)));
    int c=k<4?0:k-3;
    transform(block,cfg->q+(c!=0),coeff,flags);
    int before=s.used;
    if (!token(&s,cfg->h+(c!=0),0,coeff[0]-dc[c])) return 0;
    dc[c]=coeff[0];
    if (first && (!k || c)) {
        info[6+c*3]=before;
        info[7+c*3]=s.used;
        info[8+c*3]=dc[c];
    }
    const Codes *ac=cfg->h+2+(c!=0);
    uint32_t half[2]={0,0};
    EVERY(i,8) {
        const uint32_t *lo=cfg->order[2*i][flags[i]&15],*hi=cfg->order[2*i+1][flags[i]>>4];
        half[0]|=lo[0]|hi[0]; half[1]|=lo[1]|hi[1];
    }
    half[0]&=0x7fffffffu; // The first value is coded above.
    int last=0,pending=s.pending,base=pending,words=0;
    unsigned bits=s.bits,wrong=0;
    const unsigned *entry=ac->entry;
    const Byte *order=zig;
    for (int part=0;part<2;part++) for (uint32_t left=half[part];left;) {
        int bit=__builtin_clz(left),i=32*part+bit,run=i-last-1;
        left&=~(0x80000000u>>bit);
        last=i;
        while (__builtin_expect(run>=16,0)) {
            s.used+=32*words+pending-base; words=0;
            s.bits=bits; s.pending=pending;
            if (!emitSymbol(&s,entry[240])) return 0;
            bits=s.bits; pending=base=s.pending;
            run-=16;
        }
        int v=coeff[order[i]],sign=v>>31;
        unsigned mag=(v^sign)-sign,size=32-__builtin_clz(mag),e=entry[run*16+(size&15)];
        wrong|=mag>>10; // setup() made sure that all smaller ones have a code.
        unsigned value=((e>>5)<<size)|((mag^sign)&((1u<<size)-1));
        int width=(e&31)+size,total=pending+width;
        if (total<32) { bits=(bits<<width)|value; pending=total; continue; }
        if (s.n>s.cap-8 || wrong) return 0;
        pending=total-32;
        store(&s,(bits<<(width-pending))|(value>>pending));
        bits=value;
        words++;
    }
    if (wrong) return 0;
    s.used+=32*words+pending-base;
    s.bits=bits; s.pending=pending;
    if (last<63 && !emitSymbol(&s,ac->entry[0])) return 0;
    *out=s;
    return 1;
}
static int finish(Stream *stream,int length,const int *dc,int *info) {
    Stream s=*stream;
    Byte *out=s.bytes;
    const int cap=s.cap;
    info[0]=length;
    info[2]=s.used;
    for (int i=0;i<3;i++) info[3+i]=dc[i];
    int pad=(32-s.pending)&7;
    if (pad && !put(&s,(1u<<pad)-1,pad)) return 0;
    if (s.n>cap-8) return 0;
    while (s.pending>=8) {
        s.pending-=8;
        Byte v=(Byte)(s.bits>>s.pending);
        out[s.n++]=v;
        if (v==255) out[s.n++]=0;
    }
    if (s.pending || s.n>cap-2) return 0;
    out[s.n++]=255; out[s.n++]=217;
    return s.n;
}

static int encodePixels(const Byte *pixels,const Byte *head,int length,Byte *out,int cap,int *info) {
    Config cfg={0};
    if (length<4 || length>cap-16 || !setup(&cfg,head,length)) return 0;
    for (int i=0;i<length;i++) out[i]=head[i];
    Stream s={out,length,cap,0,0,0};
    int dc[3]={0};
    for (int y=0;y<144;y+=16) for (int x=0;x<4608;x+=16) {
        Vec block[6][8];
        planes(pixels+4*(y*4608+x),block);
        for (int k=0;k<6;k++) if (!code(&s,&cfg,block[k],k,dc,!x && !y,info)) return 0;
    }
    return finish(&s,length,dc,info);
}

#ifndef HOST_TEST
API(fast)(JNIEnv *e,jclass cls,jobject bitmap,jbyteArray template,jbyteArray data,jintArray meta) {
    BitmapInfo info;
    int values[15];
    int len=(*e)->GetArrayLength(e,template), cap=(*e)->GetArrayLength(e,data);
    if (len>2048 || (*e)->GetArrayLength(e,meta)!=15 ||
        AndroidBitmap_getInfo(e,bitmap,&info)!=0 || info.format!=1 ||
        info.width!=4608 || info.height!=144 || info.stride!=4608*4) return 0;
    (*e)->GetIntArrayRegion(e,meta,0,15,values);
    Byte head[2048];
    (*e)->GetByteArrayRegion(e,template,0,len,(jbyte*)head);
    void *pixels=0;
    if (AndroidBitmap_lockPixels(e,bitmap,&pixels)!=0) return 0;
    jbyte *b=(*e)->GetByteArrayElements(e,data,0);
    int n=0;
    if (b) {
        if (pixels) n=encodePixels(pixels,head,len,(Byte*)b,cap,values);
        (*e)->ReleaseByteArrayElements(e,data,b,0);
    }
    if (AndroidBitmap_unlockPixels(e,bitmap)!=0) return 0;
    if (n) (*e)->SetIntArrayRegion(e,meta,0,15,values);
    return n;
}

// Deterministic calibration, independent of subject detail. Mix flat
// extremes, ramps and high frequency colour noise in a single strip.
API(pattern)(JNIEnv *e,jclass cls,jobject bitmap) {
    BitmapInfo info;
    if (AndroidBitmap_getInfo(e,bitmap,&info)!=0 || info.format!=1 ||
        info.width!=4608 || info.height!=144 || info.stride!=4608*4) return 0;
    void *data=0;
    if (AndroidBitmap_lockPixels(e,bitmap,&data)!=0) return 0;
    unsigned state=86;
    if (data) for (int y=0;y<144;y++) for (int x=0;x<4608;x++) {
        state=state*1664525u+1013904223u;
        uint32_t v=x<1024 ? (x>>2)*0x10101u :
                   x<2048 ? ((x^y)&1 ? 0xff00ffu:0x00ff00u) : state>>8;
        ((uint32_t*)data)[4608*y+x]=0xff000000u|v;
    }
    return AndroidBitmap_unlockPixels(e,bitmap)==0 && data!=0;
}
#endif
