// Only operates on baseline JPEGs just emitted by Bitmap.compress. The original
// camera JPEG is never entropy-decoded here. No heap allocation or system calls.
#include "jni.h"
#define API(name) JNIEXPORT jint JNICALL Java_com_ecam_gc100_ParallelJpeg_##name
typedef unsigned char Byte;
static int word(const Byte *b) { return b[0]*256+b[1]; }

// Skip through a complete strip to recover the final predictors and exact
// number of bits before the encoder's byte padding. No coefficient storage.
typedef struct {
    int first[17], end[17], base[17];
    const Byte *symbols;
    unsigned short fast[1024];
    int code[12], size[12];
} Table;
typedef struct {
    const Byte *p, *end;
    unsigned bits;
    int avail, used, failed;
} Reader;

static unsigned peek(Reader *r, int n) {
    while (r->avail<n) {
        if (r->p==r->end) {
            // Lookahead may extend beyond the final byte, never consume it.
            return (r->bits << (n-r->avail)) & ((1u<<n)-1);
        }
        unsigned v=*r->p++;
        if (v==255 && (r->p==r->end || *r->p++!=0)) r->failed=1;
        r->bits=(r->bits<<8)|v;
        r->avail+=8;
    }
    return (r->bits>>(r->avail-n)) & ((1u<<n)-1);
}
static void skip(Reader *r,int n) {
    if (r->avail<n) { r->failed=1; return; }
    r->avail-=n;
    r->used+=n;
}
static int symbol(Reader *r,const Table *t) {
    unsigned short pair=t->fast[peek(r,10)];
    if (pair) {
        skip(r,pair>>8);
        return pair&255;
    }
    int bits=peek(r,16);
    for (int i=11;i<=16;i++) {
        int code=bits>>(16-i);
        if (code>=t->first[i] && code<t->end[i]) {
            skip(r,i);
            return t->symbols[code+t->base[i]];
        }
    }
    r->failed=1;
    return 0;
}

static int tables(Table *t,const Byte *p,const Byte *end) {
    while (p<end) {
        if (end-p<17) return 0;
        int id=*p++;
        if (id&~17) return 0;
        Table *h=t+(id&1)+((id>>4)*2);
        if (h->symbols) return 0;
        h->symbols=p+16;
        int code=0,count=0;
        for (int i=1;i<=16;i++,code*=2) {
            int n=*p++;
            if (count+n>end-h->symbols || count+n>256 || code+n>(1<<i)) return 0;
            h->base[i]=count-code;
            h->first[i]=code;
            h->end[i]=code+n;
            while (n--) {
                int v=h->symbols[count++];
                if (id<2) {
                    if (v>11) return 0;
                    h->code[v]=code;
                    h->size[v]=i;
                }
                if (i<=10)
                    for (int k=code<<(10-i); k<((code+1)<<(10-i)); k++)
                        h->fast[k]=(i<<8)|v;
                code++;
            }
        }
        p+=count;
    }
    return 1;
}

// Exact 4608x144, 4:2:0, interleaved Y/Cb/Cr. Reject any other codec layout.
static int header(const Byte *b,int len,Table *t,int *height) {
    if (len<4 || word(b)!=0xffd8 || word(b+len-2)!=0xffd9) return 0;
    for (int p=2;p<=len-6;) {
        int tag=word(b+p), n=word(b+p+2);
        p+=2;
        if (n<2 || n>len-2-p) return 0;
        if (tag==0xffc0) {
            if (*height || n!=17 || b[p+2]!=8 || word(b+p+3)!=144 || word(b+p+5)!=4608 ||
                b[p+7]!=3 || word(b+p+8)!=0x122 || word(b+p+11)!=0x211 ||
                word(b+p+14)!=0x311) return 0;
            *height=p+3;
        } else if (tag==0xffc4) {
            if (!tables(t,b+p+2,b+p+n)) return 0;
        } else if (tag==0xffda) {
            if (!*height || n!=12 || b[p+2]!=3 || word(b+p+3)!=0x100 ||
                word(b+p+5)!=0x211 || word(b+p+7)!=0x311 ||
                b[p+9]!=0 || b[p+10]!=63 || b[p+11]!=0) return 0;
            for (int i=0;i<4;i++) if (!t[i].symbols) return 0;
            return p+n;
        } else if (tag!=0xffdb && tag!=0xffe0 && tag!=0xfffe) return 0;
        p+=n;
    }
    return 0;
}

static int analyzeStrip(const Byte *b,int len,int *info) {
    Table t[4]={0};
    int pos=0, start=header(b,len,t,&pos);
    if (!start) return 0;
    Reader r={b+start,b+len-2,0,0,0,0};
    int dc[3]={0};
    for (int m=0;m<288*9;m++) {
        for (int block=0;block<6;block++) {
            int c=block<4?0:block-3;
            const Table *h=t+(c!=0);
            int before=r.used;
            int n=symbol(&r,h);
            int diff=peek(&r,n);
            skip(&r,n);
            if (n && diff<(1<<(n-1))) diff-=(1<<n)-1;
            dc[c]+=diff;
            if (dc[c]<-1024 || dc[c]>1023 || r.failed) return 0;
            if (!m && (!block || c)) {
                info[6+c*3]=before;
                info[7+c*3]=r.used;
                info[8+c*3]=dc[c];
            }
            for (int k=1;k<64;) {
                int v=symbol(&r,h+2);
                if (!v) break;
                n=v&15;
                if ((!n && v!=240) || n>10) return 0;
                k+=1+(v>>4);
                if (k>64) return 0;
                if (r.avail<n) peek(&r,n);
                skip(&r,n);
            }
            if (r.failed) return 0;
        }
    }
    if (r.p!=r.end || r.avail>7 || peek(&r,r.avail)!=(1u<<r.avail)-1) return 0;
    info[0]=start; info[1]=pos; info[2]=r.used;
    for (int i=0;i<3;i++) info[3+i]=dc[i];
    return 1;
}

typedef struct {
    Byte *out;
    int len, cap;
    unsigned bits;
    int avail;
} Writer;
static int emit(Writer *w,unsigned bits,int n) {
    w->bits=(w->bits<<n)|bits;
    w->avail+=n;
    while (w->avail>=8) {
        if (w->len>w->cap-2) return 0;
        Byte v=w->bits>>(w->avail-=8);
        w->out[w->len++]=v;
        if (v==255) w->out[w->len++]=0;
    }
    return 1;
}
static int copyBits(Reader *r,Writer *w,int until) {
    if (until<r->used) return 0;
    while (until>r->used) {
        int n=until-r->used;
        if (n>16) n=16;
        unsigned v=peek(r,n);
        skip(r,n);
        if (r->failed || !emit(w,v,n)) return 0;
    }
    return 1;
}

// Only the first DC of each component changes at a strip boundary. Copy all
// other bits verbatim, carrying incomplete bytes and reapplying FF stuffing.
static int joinStrip(const Byte *b,int len,int *info,int *carry,Byte *out,int cap,int last) {
    Table t[4]={0};
    int pos=0,start=header(b,len,t,&pos);
    if (!start || start!=info[0] || carry[4]<0 || carry[4]>7) return 0;
    Reader r={b+start,b+len-2,0,0,0,0};
    Writer w={out,0,cap,(unsigned)carry[3],carry[4]};
    for (int i=0;i<3;i++) {
        if (!copyBits(&r,&w,info[6+3*i])) return 0;
        int n=info[7+3*i]-r.used;
        if (n<1 || n>27) return 0;
        // A DC prefix and value can exceed 16 bits.
        while (n--) { peek(&r,1); skip(&r,1); }
        int delta=info[8+3*i]-carry[i];
        unsigned mag=delta<0?-delta:delta;
        int size=mag?32-__builtin_clz(mag):0;
        Table *h=t+(i!=0);
        if (size>11 || !h->size[size] || !emit(&w,h->code[size],h->size[size])) return 0;
        unsigned value=delta<0?((1u<<size)-1)-mag:mag;
        if (!emit(&w,value,size)) return 0;
        carry[i]=info[3+i];
    }
    // After the three predictor adjustments, copy whole input bytes with a
    // fixed shift until the last partial byte. Skip stuffing and restore it
    // on output, where the 0xff positions can now differ.
    if (info[2]-r.used>r.avail) {
        if (!copyBits(&r,&w,r.used+r.avail)) return 0;
        unsigned shift=w.avail;
        while (info[2]-r.used>=8) {
            if (r.p==r.end || w.len>w.cap-2) return 0;
            unsigned v=*r.p++;
            if (v==255 && (r.p==r.end || *r.p++)) return 0;
            r.used+=8;
            w.bits=(w.bits<<8)|v;
            Byte byte=w.bits>>shift;
            w.out[w.len++]=byte;
            if (byte==255) w.out[w.len++]=0;
        }
    }
    if (!copyBits(&r,&w,info[2]) || r.failed) return 0;
    if (last && w.avail) {
        int pad=8-w.avail;
        if (!emit(&w,(1u<<pad)-1,pad)) return 0;
    }
    carry[3]=w.bits;
    carry[4]=w.avail;
    return w.len;
}

#ifndef HOST_TEST
API(analyze)(JNIEnv *e,jclass cls,jbyteArray data,jint len,jintArray meta) {
    if (len<4 || len>(*e)->GetArrayLength(e,data) || (*e)->GetArrayLength(e,meta)!=15) return 0;
    int info[15];
    jbyte *b=(*e)->GetByteArrayElements(e,data,0);
    if (!b) return 0;
    int ok=analyzeStrip((Byte*)b,len,info);
    (*e)->ReleaseByteArrayElements(e,data,b,JNI_ABORT);
    if (ok) (*e)->SetIntArrayRegion(e,meta,0,15,info);
    return ok;
}
API(join)(JNIEnv *e,jclass cls,jbyteArray data,jint len,jintArray meta,jintArray state,
          jbyteArray output,jboolean last) {
    if (len<4 || len>(*e)->GetArrayLength(e,data) || (*e)->GetArrayLength(e,meta)!=15 ||
        (*e)->GetArrayLength(e,state)!=5) return 0;
    int info[15], carry[5], cap=(*e)->GetArrayLength(e,output);
    (*e)->GetIntArrayRegion(e,meta,0,15,info);
    (*e)->GetIntArrayRegion(e,state,0,5,carry);
    jbyte *b=(*e)->GetByteArrayElements(e,data,0);
    if (!b) return 0;
    jbyte *out=(*e)->GetByteArrayElements(e,output,0);
    int n=0;
    if (out) {
        n=joinStrip((Byte*)b,len,info,carry,(Byte*)out,cap,last);
        (*e)->ReleaseByteArrayElements(e,output,out,0);
    }
    (*e)->ReleaseByteArrayElements(e,data,b,JNI_ABORT);
    if (n) (*e)->SetIntArrayRegion(e,state,0,5,carry);
    return n;
}
#endif
// GC100 4:2:2 baseline, restart every four MCUs. Each 144-line tile
// contains 18 * 72 intervals, a multiple of the eight-marker cycle.
// a[0] is the height field, a[1..25] bound the 24 tiles, and a[26..458] bound the 432 unit rows.
#define LAYOUT (26+433)
static int layout(const Byte *b,int len,int *a) {
    int dri=0,intervals=0;
    if (len<4 || word(b)!=0xffd8) return 0;
    for (int i=0;i<LAYOUT;i++) a[i]=0;
    for (int p=2;p<=len-6;) {
        int tag=word(b+p), n=word(b+p+2);
        p+=2;
        if (n<2 || n>len-p) return 0;
        if (tag==0xffc0) {
            if (a[0] || n!=17 || b[p+2]!=8 || word(b+p+3)!=3456 || word(b+p+5)!=4608 ||
                b[p+7]!=3 || b[p+9]!=0x21 || b[p+12]!=0x11 || b[p+15]!=0x11) return 0;
            a[0]=p+3;
        } else if (tag==0xffdd) {
            if (n!=4 || word(b+p+2)!=4) return 0;
            dri=1;
        } else if (tag==0xffda) {
            if (!dri || !a[0] || n!=12 || b[p+2]!=3) return 0;
            a[1]=a[26]=p+n;
            for (p+=n;p<len-1;p++) {
                if (b[p]!=255) continue;
                int v=b[++p];
                if (!v) continue;
                if (v==217) {
                    a[25]=a[LAYOUT-1]=p-1;
                    return intervals==31103;
                }
                if (v!=208+(intervals&7) || ++intervals>=31104) return 0;
                if (intervals%1296==0) a[1+intervals/1296]=p+1;
                if (intervals%72==0) a[26+intervals/72]=p+1;
            }
            return 0;
        } else if ((tag&0xfff0)!=0xffe0 && tag!=0xffdb && tag!=0xffc4 && tag!=0xfffe) return 0;
        p+=n;
    }
    return 0;
}
#ifndef HOST_TEST
API(offsets)(JNIEnv *e,jclass cls,jbyteArray data,jintArray result) {
    int len=(*e)->GetArrayLength(e,data), a[LAYOUT];
    if (len>24000000 || (*e)->GetArrayLength(e,result)!=LAYOUT) return 0;
    jbyte *src=(*e)->GetByteArrayElements(e,data,0);
    if (!src) return 0;
    int ok=layout((const Byte*)src,len,a);
    (*e)->ReleaseByteArrayElements(e,data,src,JNI_ABORT);
    if (ok) (*e)->SetIntArrayRegion(e,result,0,LAYOUT,a);
    return ok;
}
#endif

#ifndef HOST_TEST
#include "bitmap_api.c"
// Samsung's 960x720 postview is packed full-range Y0 Cb Y1 Cr.
// Accept only the measured frame and private RGBA bitmap layouts.
// This path is display-only and never supplies samples to the JPEG encoder.
static inline Byte postClamp(int x) { return x<0 ? 0 : (x>255 ? 255 : (Byte)x); }
static inline void postPixel(Byte *p,int y,int r,int g,int b) {
    p[0]=postClamp(y+r); p[1]=postClamp(y+g); p[2]=postClamp(y+b); p[3]=255;
}
API(postview)(JNIEnv *e,jclass cls,jbyteArray data,jobject bitmap) {
    BitmapInfo info;
    if (!data || !bitmap || (*e)->GetArrayLength(e,data)!=960*720*2 ||
        AndroidBitmap_getInfo(e,bitmap,&info)!=0 || info.format!=1 ||
        !((info.width==960 && info.height==720) || (info.width==480 && info.height==360)) ||
        info.stride!=info.width*4) return 0;
    jbyte *src=(*e)->GetByteArrayElements(e,data,0);
    if (!src) return 0;
    void *base=0;
    int ok=0;
    if (AndroidBitmap_lockPixels(e,bitmap,&base)==0) {
        if (base) {
            const int half=info.width==480;
            for (int y=0;y<720;y+=1+half) {
                const Byte *row=(const Byte*)src+y*1920;
                Byte *dst=(Byte*)base+(y>>half)*info.stride;
                for (int i=0;i<1920;i+=4) {
                    const Byte *q=row+i;
                    int l=q[0],u=q[1],v=q[3];
                    if (half) {
                        l=(l+q[2]+q[1920]+q[1922]+2)>>2;
                        u=(u+q[1921]+1)>>1; v=(v+q[1923]+1)>>1;
                    }
                    u-=128; v-=128;
                    int r=(359*v+128)>>8, g=-((88*u+183*v+128)>>8), b=(454*u+128)>>8;
                    postPixel(dst,l,r,g,b);
                    dst+=4;
                    if (!half) { postPixel(dst,q[2],r,g,b); dst+=4; }
                }
            }
            ok=1;
        }
        if (AndroidBitmap_unlockPixels(e,bitmap)!=0) ok=0;
    }
    (*e)->ReleaseByteArrayElements(e,data,src,JNI_ABORT);
    return ok;
}

#define ECAM_NATIVE
#include "../rs/grade.rs"
#include "negative.h"
#include "film.h"
#include "encode.h"
#include "develop.h"

API(packCube)(JNIEnv *e,jclass cls,jintArray input,jintArray output) {
    if ((*e)->GetArrayLength(e,input)!=4913 || (*e)->GetArrayLength(e,output)!=PACKED_WORDS) return 0;
    jint *cube=(*e)->GetIntArrayElements(e,input,0);
    if (!cube) return 0;
    jint *dst=(*e)->GetIntArrayElements(e,output,0);
    if (dst) {
        packFilm(cube,dst);
        (*e)->ReleaseIntArrayElements(e,output,dst,0);
    }
    (*e)->ReleaseIntArrayElements(e,input,cube,JNI_ABORT);
    return dst!=0;
}

// Only lock a private worker tile. Never retain a bitmap address across JNI.
API(grade)(JNIEnv *e,jclass cls,jobject bitmap,jintArray config,jintArray seeds,jint y,jintArray lut,jbyteArray tile) {
    BitmapInfo info;
    int params[774], states[720];
    if ((*e)->GetArrayLength(e,seeds)!=3456 || (*e)->GetArrayLength(e,config)!=774 ||
        AndroidBitmap_getInfo(e,bitmap,&info)!=0 || info.format!=1 ||
        info.stride!=info.width*4) return 0;
    int preview=(info.width==288 && info.height==216) ||
                (info.width==960 && info.height==720);
    if (preview ? y!=0 : (y<0 || y>3312 || info.width!=4608 || info.height!=144)) return 0;
    (*e)->GetIntArrayRegion(e,config,0,774,params);
    if (params[0]!=4608) return 0;
    if (preview) {
        (*e)->GetIntArrayRegion(e,seeds,0,1,states);
        unsigned mul=1,add=0;
        for (unsigned i=0;i<info.width;i++) { mul*=1664525u; add=add*1664525u+1013904223u; }
        for (unsigned i=1;i<info.height;i++) states[i]=states[i-1]*mul+add;
    } else (*e)->GetIntArrayRegion(e,seeds,y,144,states);
    params[0]=info.width;
    params[1]=info.height;
    jint *cube=0;
    jbyte *noise=0;
    int ok=0;
    // Color negatives and slide film also use the shared preview cube.
    if (lut || (params[2]&255)>=8) {
        if (!lut || !tile || (*e)->GetArrayLength(e,lut)!=(preview ? 4913 : PACKED_WORDS) ||
            (*e)->GetArrayLength(e,tile)!=65536 || params[4]<0 || params[4]>256) return 0;
        if (params[5]) for(int j=518;j<774;j++) if ((unsigned)params[j]>255) return 0;
        cube=(*e)->GetIntArrayElements(e,lut,0);
        if (!cube) return 0;
        noise=(*e)->GetByteArrayElements(e,tile,0);
        if (!noise) goto cleanup;
    }
    void *data=0;
    if (AndroidBitmap_lockPixels(e,bitmap,&data)!=0) goto cleanup;
    if (data && cube && !preview) filmBitmap(data,y,params[1],params,cube,noise);
    else if (data) for (int i=0;i<params[1];i++) {
        if (cube) filmRow((Byte*)data+i*info.stride,params,cube,noise,y+i);
        else if (params[2]==2 && !params[5]) negativeRow((Byte*)data+i*info.stride,params,states[i]);
        else gradeRow(data,params,states+i,i);
    }
    ok=AndroidBitmap_unlockPixels(e,bitmap)==0 && data!=0;
cleanup:
    if (noise) (*e)->ReleaseByteArrayElements(e,tile,noise,JNI_ABORT);
    if (cube) (*e)->ReleaseIntArrayElements(e,lut,cube,JNI_ABORT);
    return ok;
}
#endif
#ifndef HOST_TEST
// Same validated row boundaries as the full developer. Workers have
// disjoint destinations, so never copy the whole Java output back from JNI.
API(sampleGuide)(JNIEnv *e,jclass cls,jbyteArray jpeg,jintArray ranges,jintArray output,jint start,jint end) {
    if (start<0 || end>MAP_H || start>=end || (*e)->GetArrayLength(e,ranges)!=LAYOUT ||
            (*e)->GetArrayLength(e,output)!=MAP_W*MAP_H) return 0;
    jint rows[MAP_H+1],line[MAP_W];
    (*e)->GetIntArrayRegion(e,ranges,26,MAP_H+1,rows);
    if (rows[0]<4 || rows[MAP_H]>(*e)->GetArrayLength(e,jpeg)-2) return 0;
    for (int i=start;i<end;i++) if (rows[i]<rows[0] || rows[i+1]<=rows[i] || rows[i+1]>rows[MAP_H]) return 0;
    jbyte *bytes=(*e)->GetByteArrayElements(e,jpeg,0);
    if (!bytes) return 0;
    Source src;
    int ok=source(&src,(const Byte*)bytes,rows[0]);
    for (int y=start;ok && y<end;y++) {
        ok=guideRow((const Byte*)bytes,rows,y,&src,line);
        if (ok) (*e)->SetIntArrayRegion(e,output,y*MAP_W,MAP_W,line);
        if ((*e)->ExceptionCheck(e)) ok=0;
    }
    (*e)->ReleaseByteArrayElements(e,jpeg,bytes,JNI_ABORT);
    return ok;
}

API(colorSourcePixels)(JNIEnv *e,jclass cls,jintArray input) {
    if ((*e)->GetArrayLength(e,input)!=MAP_W*MAP_H) return 0;
    jint *src=(*e)->GetIntArrayElements(e,input,0);
    if (!src) return 0;
    colorSource(src);
    (*e)->ReleaseIntArrayElements(e,input,src,0);
    return 1;
}
// Each worker reads the full, immutable source (including its neighbors) and
// publishes only its own rows, even on VMs that copy JNI array elements.
API(colorGuide)(JNIEnv *e,jclass cls,jintArray input,jintArray output,jint start,jint end) {
    if (start<0 || end>MAP_H || start>=end ||
        (*e)->GetArrayLength(e,input)!=MAP_W*MAP_H || (*e)->GetArrayLength(e,output)!=MAP_W*MAP_H) return 0;
    jint *src=(*e)->GetIntArrayElements(e,input,0);
    if (!src) return 0;
    jint row[MAP_W];
    for (int y=start;y<end;y++) {
        colorRow(src,row,y);
        (*e)->SetIntArrayRegion(e,output,y*MAP_W,MAP_W,row);
        if ((*e)->ExceptionCheck(e)) break;
    }
    (*e)->ReleaseIntArrayElements(e,input,src,JNI_ABORT);
    return !(*e)->ExceptionCheck(e);
}
// The halo recipes and fallback decoder use RGBA tiles. Convert only their
// chroma, then add the correction to the original pixels to preserve detail.
API(cleanTile)(JNIEnv *e,jclass cls,jobject bitmap,jint top,jintArray guide,jint strength) {
    BitmapInfo info;
    if (strength<0 || strength>128 || top<0 || top>3312 || (*e)->GetArrayLength(e,guide)!=MAP_W*MAP_H ||
        AndroidBitmap_getInfo(e,bitmap,&info)!=0 || info.format!=1 || info.width!=4608 || info.height!=144 ||
        info.stride!=4*4608) return 0;
    jint *map=(*e)->GetIntArrayElements(e,guide,0);
    if (!map) return 0;
    void *data=0;
    int ok=0;
    if (AndroidBitmap_lockPixels(e,bitmap,&data)==0) {
        if (data) for (int y=0;y<144;y+=16) for (int x=0;x<4608;x+=SPAN)
            cleanRGBA((Byte*)data+y*info.stride+4*x,info.stride,map,x,top+y,strength);
        ok=AndroidBitmap_unlockPixels(e,bitmap)==0 && data!=0;
    }
    (*e)->ReleaseIntArrayElements(e,guide,map,JNI_ABORT);
    return ok;
}
// Strip number, then everything encode() needs from the older route. Halation needs neighboring
// pixels and is not handled here. Returns the JPEG length, or 0 to use the older route.
API(develop)(JNIEnv *e,jclass cls,jbyteArray jpeg,jintArray ranges,jint strip,jintArray config,jintArray seeds,
        jintArray lut,jbyteArray tile,jbyteArray template,jbyteArray output,jintArray meta,jintArray thumb,jintArray check,
        jintArray guide,jint strength) {
    int rows[LAYOUT],params[774],info[15],starts[144],length=(*e)->GetArrayLength(e,template);
    Byte head[2048];
    if (strip<0 || strip>23 || length>2048 || (*e)->GetArrayLength(e,ranges)!=LAYOUT || (*e)->GetArrayLength(e,config)!=774 ||
        (*e)->GetArrayLength(e,seeds)!=3456 || (*e)->GetArrayLength(e,meta)!=15 || (*e)->GetArrayLength(e,thumb)!=576*18 ||
        (check && (*e)->GetArrayLength(e,check)!=2*4608)) return 0;
    (*e)->GetIntArrayRegion(e,ranges,0,LAYOUT,rows);
    (*e)->GetIntArrayRegion(e,config,0,774,params);
    (*e)->GetIntArrayRegion(e,seeds,strip*144,144,starts);
    (*e)->GetIntArrayRegion(e,meta,0,15,info);
    (*e)->GetByteArrayRegion(e,template,0,length,(jbyte*)head);
    if (rows[LAYOUT-1]>(*e)->GetArrayLength(e,jpeg)-2) return 0;
    if (params[5]) for (int j=518;j<774;j++) if ((unsigned)params[j]>255) return 0;
    if (!lut && (params[2]&255)>=8) return 0;
    if (lut && (!tile || (*e)->GetArrayLength(e,lut)!=PACKED_WORDS || (*e)->GetArrayLength(e,tile)!=65536)) return 0;
    if (guide && ((*e)->GetArrayLength(e,guide)!=MAP_W*MAP_H || strength<0 || strength>128)) return 0;
    if (params[3]<0 || params[3]>127 || params[4]<0 || params[4]>256) return 0;
    jbyte *src=(*e)->GetByteArrayElements(e,jpeg,0),*out=0,*noise=0;
    jint *cube=0,*small=0,*probe=0,*map=0;
    int n=0;
    if (src && (out=(*e)->GetByteArrayElements(e,output,0)) && (small=(*e)->GetIntArrayElements(e,thumb,0)) &&
        (!lut || ((cube=(*e)->GetIntArrayElements(e,lut,0)) && (noise=(*e)->GetByteArrayElements(e,tile,0)))) &&
        (!guide || (map=(*e)->GetIntArrayElements(e,guide,0))) &&
        (!check || (probe=(*e)->GetIntArrayElements(e,check,0)))) {
        Look look;
        lookSetup(&look,params,cube,noise);
        look.guide=map;
        look.strength=strength;
        n=developStrip((const Byte*)src,rows+26,strip,&look,starts,head,length,(Byte*)out,(*e)->GetArrayLength(e,output),info,small,probe);
    }
    if (map) (*e)->ReleaseIntArrayElements(e,guide,map,JNI_ABORT);
    if (probe) (*e)->ReleaseIntArrayElements(e,check,probe,0);
    if (noise) (*e)->ReleaseByteArrayElements(e,tile,noise,JNI_ABORT);
    if (cube) (*e)->ReleaseIntArrayElements(e,lut,cube,JNI_ABORT);
    if (small) (*e)->ReleaseIntArrayElements(e,thumb,small,0);
    if (out) (*e)->ReleaseByteArrayElements(e,output,out,0);
    if (src) (*e)->ReleaseByteArrayElements(e,jpeg,src,JNI_ABORT);
    if (n) (*e)->SetIntArrayRegion(e,meta,0,15,info);
    return n;
}
API(level)(JNIEnv *e,jclass cls,jbyteArray jpeg,jintArray ranges) {
    int rows[LAYOUT],n=-1;
    if ((*e)->GetArrayLength(e,ranges)!=LAYOUT) return -1;
    (*e)->GetIntArrayRegion(e,ranges,0,LAYOUT,rows);
    if (rows[LAYOUT-1]>(*e)->GetArrayLength(e,jpeg)-2) return -1;
    jbyte *src=(*e)->GetByteArrayElements(e,jpeg,0);
    if (!src) return -1;
    n=levelOf((const Byte*)src,rows+26);
    (*e)->ReleaseByteArrayElements(e,jpeg,src,JNI_ABORT);
    return n;
}
#endif

// Six fixed messages to the camera's image processor (0x1f on i2c-0), in the format of
// Samsung's m9mo_write. The caller only picks one, so nothing else can ever be written.
#ifndef HOST_TEST
static long call3(long n,long a,long b,long c) {
    register long r7 __asm__("r7")=n, r0 __asm__("r0")=a, r1 __asm__("r1")=b, r2 __asm__("r2")=c;
    __asm__ volatile("svc 0":"+r"(r0):"r"(r7),"r"(r1),"r"(r2):"memory","cc");
    return r0;
}
API(isp)(JNIEnv *e,jclass cls,jint which) {
    if (which<1 || which>6) return -1;
    // 1 stabilizer on, 2 preview transfer, 3 and 4 mask and unmask the mode interrupt,
    // 5 setup mode, 6 viewfinder mode.
    static const unsigned char message[6][5]={{5,2,0x04,0x18,1},{5,2,0x0c,0x09,2},
        {5,2,0x00,0x10,0xd8},{5,2,0x00,0x10,0xd9},{5,2,0x00,0x0b,1},{5,2,0x00,0x0b,2}};
    struct { unsigned short addr,flags,len; const unsigned char *data; } msg={0x1f,0,5,message[which-1]};
    struct { void *list; unsigned count; } job={&msg,1};
    static const char bus[]="/dev/i2c-0";
    long fd=call3(5,(long)bus,2,0); // open, O_RDWR
    if (fd<0) return (jint)fd;
    long sent=call3(54,fd,0x0707,(long)&job); // ioctl, I2C_RDWR
    call3(6,fd,0,0);
    return (jint)sent;
}

// A read request for one register, without collecting the answer. It writes nothing. The burst
// start always leaves 0B:00 at 1, so the next answer collected from the processor is 1.
// Waits here for the hold below to begin and then for waitMicros more, because Java can pause
// its own threads for 25 ms to collect garbage.
static volatile int holding, waiting;
API(ispAsk)(JNIEnv *e,jclass cls,jint waitMicros) {
    struct { long sec,nsec; } pause={0,waitMicros*1000L};
    if (waitMicros<0 || waitMicros>200000) return -1;
    static const unsigned char ask[5]={5,1,0x0b,0x00,1};
    struct { unsigned short addr,flags,len; const unsigned char *data; } msg={0x1f,0,5,ask};
    struct { void *list; unsigned count; } job={&msg,1};
    static const char bus[]="/dev/i2c-0";
    long fd=call3(5,(long)bus,2,0);
    if (fd<0) return (jint)fd;
    struct { long sec,nsec; } tick={0,200000};
    waiting=1;
    for (int i=0;i<2000 && !holding;i++) call3(162,(long)&tick,0,0); // nanosleep
    int held=holding;
    waiting=0;
    if (!held) { call3(6,fd,0,0); return -2; }
    call3(162,(long)&pause,0,0);
    long sent=call3(54,fd,0x0707,(long)&job);
    call3(6,fd,0,0);
    return (jint)sent;
}

// Monotonic time in microseconds, without the top bits. Java adds them back.
static jint micros(void) {
    struct { long sec,nsec; } t;
    call3(263,1,(long)&t,0);
    return (jint)(((unsigned long long)t.sec*1000000u+(unsigned)t.nsec/1000)&0x7fffffff);
}
static void nap(long nanos) {
    struct { long sec,nsec; } t={0,nanos};
    call3(162,(long)&t,0,0);
}

// Waits for the camera interface to finish receiving a viewfinder frame. The kernel counts that
// interrupt, so neither Android's queues nor a busy CPU can delay the time returned.
static long framesDone(long fd,char *text,int room) {
    static const char name[]="s3c-fimc0";
    call3(19,fd,0,0); // lseek
    long n=0,k;
    while (n<room-1 && (k=call3(3,fd,(long)text+n,room-1-n))>0) {
        n+=k;
        for (long i=n>k+16 ? n-k-16 : 0;i+(long)sizeof(name)-1<=n;i++) {
            int j=0;
            while (name[j] && text[i+j]==name[j]) j++;
            if (name[j]) continue;
            while (i>0 && text[i-1]!='\n') i--;
            while (i<n && text[i]!=':') i++;
            long total=0,value=0;
            for (i++;i<n && (text[i]==' ' || (text[i]>='0' && text[i]<='9'));i++) {
                if (text[i]==' ') { total+=value; value=0; } else value=value*10+text[i]-'0';
            }
            return total;
        }
    }
    return -1;
}
API(frameDone)(JNIEnv *e,jclass cls,jint limitMillis) {
    static const char table[]="/proc/interrupts";
    char text[8192];
    long fd=call3(5,(long)table,0,0);
    if (fd<0) return -1;
    long before=framesDone(fd,text,sizeof(text));
    jint from=micros(),last=from,at=-1;
    while (before>=0 && ((last-from)&0x7fffffff)<limitMillis*1000) {
        nap(150000);
        long count=framesDone(fd,text,sizeof(text));
        jint now=micros();
        // One look takes over a millisecond, so the frame came between the last two on average.
        // After a longer interruption nobody can say when, so report nothing.
        if (count!=before) {
            int doubt=(now-last)&0x7fffffff;
            if (doubt<2500) at=(now-doubt/2)&0x7fffffff;
            break;
        }
        last=now;
    }
    call3(6,fd,0,0);
    return at;
}

// Keeps the bus busy with one read of the system mode register, so a command from the camera
// driver waits until this ends. Clocks out extra bytes and writes nothing to the processor.
static long occupy(long fd,int bytes) {
    static unsigned char ask[5]={5,1,0x00,0x0b,1}, sink[4096];
    struct { unsigned short addr,flags,len; unsigned char *data; } msg[2]={{0x1f,0,5,ask},{0x1f,1,0,sink}};
    struct { void *list; unsigned count; } job={msg,2};
    if (bytes<2 || bytes>(int)sizeof(sink)) return -1;
    msg[1].len=(unsigned short)bytes;
    holding=1;
    long sent=call3(54,fd,0x0707,(long)&job);
    holding=0;
    return sent;
}
API(ispState)(JNIEnv *e,jclass cls) { return holding | waiting<<1; }
API(ispHold)(JNIEnv *e,jclass cls,jint bytes) {
    static const char bus[]="/dev/i2c-0";
    long fd=call3(5,(long)bus,2,0);
    if (fd<0) return (jint)fd;
    long sent=occupy(fd,bytes);
    call3(6,fd,0,0);
    return (jint)sent;
}
// The same between two moments, given as micros() counts them. Waits here, because Java can pause
// its own threads. Returns how many microseconds late it ended, or a large negative number on failure.
API(ispHoldUntil)(JNIEnv *e,jclass cls,jint from,jint to) {
    static const char bus[]="/dev/i2c-0";
    long fd=call3(5,(long)bus,2,0);
    if (fd<0) return -100000000;
#define AHEAD(t) ((int)((unsigned)((t)-micros())<<1)>>1)
    int left;
    while ((left=AHEAD(from))>0 && left<500000) nap(left>1500 ? 1000000 : left>300 ? 150000 : 20000);
    // The bus is slower when the CPU is busy. So hold three quarters of the time, measure, and hold
    // again. This thread outranks the camera driver's, which cannot get in between.
    long sent=2;
    int rate=310; // Tenths of a microsecond per byte.
    while (sent==2 && (left=AHEAD(to))>150 && left<130000) {
        int bytes=(left>4000 ? left*3/4 : left)*10/rate;
        if (bytes<2) break;
        if (bytes>4000) bytes=4000;
        jint before=micros();
        sent=occupy(fd,bytes);
        if (bytes>60) rate=(int)((micros()-before)&0x7fffffff)*10/bytes;
        if (rate<200 || rate>600) rate=310;
    }
    int late=-AHEAD(to);
#undef AHEAD
    call3(6,fd,0,0);
    return sent==2 ? late : -100000000;
}
#endif

// Panorama. Panorama.java owns the arrays.
#ifndef HOST_TEST
#define PANORAMA_JNI
#include "stitch.h"
#endif
