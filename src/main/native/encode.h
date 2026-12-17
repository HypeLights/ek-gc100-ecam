// Exact GC100 baseline encoder for Android's 4:2:0 quality-94 tables.
// Only called with locked, opaque, contiguous 4608 x 144 RGBA8888 strips.
// Header and calibration bytes come from the device's own Bitmap.compress.
#include <arm_neon.h>
typedef int16x8_t Vec;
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
typedef struct { Quant q[2]; Codes h[4]; } Config;
static int setup(Config *cfg,const Byte *b,int len) {
    unsigned mask=0;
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
                    q->recip[i]=65535u/d;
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
        } else if (tag==0xffda) return p+n==len && mask==63;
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
    for (int j=0;j<2;j++) {
        int32x4x2_t lo=vtrnq_s32(vreinterpretq_s32_s16(a.val[j]),vreinterpretq_s32_s16(b.val[j]));
        int32x4x2_t hi=vtrnq_s32(vreinterpretq_s32_s16(c.val[j]),vreinterpretq_s32_s16(d.val[j]));
        for (int k=0;k<2;k++) {
            Vec u=vreinterpretq_s16_s32(lo.val[k]), v=vreinterpretq_s16_s32(hi.val[k]);
            x[j+2*k]=vcombine_s16(vget_low_s16(u),vget_low_s16(v));
            x[j+2*k+4]=vcombine_s16(vget_high_s16(u),vget_high_s16(v));
        }
    }
}
static void transform(Vec *x,const Quant *q,int16_t *out) {
    transpose(x); cosine(x);
    transpose(x); cosine(x);
    for (int i=0;i<8;i++) {
        uint16x8_t d=vld1q_u16(q->div+i*8), r=vld1q_u16(q->recip+i*8);
        uint16x8_t n=vreinterpretq_u16_s16(vabsq_s16(x[i]))+vshrq_n_u16(d,1);
        uint32x4_t lo=vmull_u16(vget_low_u16(n),vget_low_u16(r));
        uint32x4_t hi=vmull_u16(vget_high_u16(n),vget_high_u16(r));
        uint16x8_t a=vcombine_u16(vshrn_n_u32(lo,16),vshrn_n_u32(hi,16));
        // Reciprocal rounds down. Correct a quotient one below exact.
        a-=vcgeq_u16(n-a*d,d);
        Vec v=vreinterpretq_s16_u16(a);
        vst1q_s16(out+8*i,vbslq_s16(vcltq_s16(x[i],vdupq_n_s16(0)),-v,v));
    }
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
    Byte *p=s->bytes+s->n;
    if (__builtin_expect(((~word-0x01010101u)&word&0x80808080u)==0,1)) {
        p[0]=word>>24; p[1]=word>>16; p[2]=word>>8; p[3]=word;
        s->n+=4;
    } else {
        for (int i=24;i>=0;i-=8) {
            Byte v=(Byte)(word>>i);
            *p++=v;
            if (v==255) *p++=0;
        }
        s->n=(int)(p-s->bytes);
    }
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

static int encodePixels(const Byte *pixels,const Byte *head,int length,Byte *out,int cap,int *info) {
    Config cfg={0};
    if (length<4 || length>cap-16 || !setup(&cfg,head,length)) return 0;
    for (int i=0;i<length;i++) out[i]=head[i];
    Stream s={out,length,cap,0,0,0};
    int dc[3]={0};
    for (int y=0;y<144;y+=16) for (int x=0;x<4608;x+=16) {
        Vec block[6][8];
        planes(pixels+4*(y*4608+x),block);
        for (int k=0;k<6;k++) {
            int16_t coeff[64];
            int c=k<4?0:k-3;
            transform(block[k],cfg.q+(c!=0),coeff);
            int before=s.used;
            if (!token(&s,cfg.h+(c!=0),0,coeff[0]-dc[c])) return 0;
            dc[c]=coeff[0];
            if (!x && !y && (!k || c)) {
                info[6+c*3]=before;
                info[7+c*3]=s.used;
                info[8+c*3]=dc[c];
            }
            const Codes *ac=cfg.h+2+(c!=0);
            unsigned run=0;
            for (int i=1;i<64;i++) {
                int v=coeff[zig[i]];
                if (!v) { run++; continue; }
                while (run>=16) {
                    if (!emitSymbol(&s,ac->entry[240])) return 0;
                    run-=16;
                }
                if (!token(&s,ac,run,v)) return 0;
                run=0;
            }
            if (run && !emitSymbol(&s,ac->entry[0])) return 0;
        }
    }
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
