// Builds the app's native developer for a PC, with entry points for check-develop.py.
#define HOST_TEST
#include "../../src/main/native/strips.c"
#define ECAM_NATIVE
#include "../../src/main/rs/grade.rs"
#include "../../src/main/native/negative.h"
#include "../../src/main/native/film.h"
#include "../../src/main/native/encode.h"
#include "../../src/main/native/develop.h"
#define OUT __declspec(dllexport)
OUT void buildGuide(jint *src,jint *map) { colorSource(src);
    for(int y=0;y<MAP_H;y++) colorRow(src,map+y*MAP_W,y); }
OUT void detailTest(int16_t *block,int strength) { fineNoise(block,strength); }
OUT void cleanTest(Planes *p,const jint *map,int x,int y,int strength) {
    cleanChroma(p,map,x,y,strength);
}
OUT void rgbaTest(Byte *data,const jint *map,int x,int y,int strength) {
    cleanRGBA(data,SPAN*4,map,x,y,strength);
}
OUT int layoutOf(const Byte *b,int len,int *a) { return layout(b,len,a); }
OUT int decodeOnly(const Byte *jpeg,const int *rows,int strip,Byte *rgba) {
    Source src;
    if (!source(&src,jpeg,rows[0])) return 0;
    for (int y=0;y<144;y+=16) {
        int top=strip*144+y;
        Bits a={jpeg+rows[top>>3],0,0,0},b={jpeg+rows[(top>>3)+1],0,0,0};
        for (int x=0;x<4608;x+=SPAN) {
            Planes p; Rgb c; int n=x/SPAN;
            if (!interval(&a,&src,0xd0+(n&7),&p,0,0) || !interval(&b,&src,top+16==3456 && x==4608-SPAN ? 0xd9 : 0xd0+(n&7),&p,8,0)) return 0;
            colors(&p,&c);
            for (int j=0;j<16;j++) for (int i=0;i<SPAN;i++) {
                Byte *q=rgba+4*((y+j)*4608+x+i);
                q[0]=c.r[j][i]; q[1]=c.g[j][i]; q[2]=c.b[j][i]; q[3]=255;
            }
        }
    }
    return 1;
}
OUT void referenceGrade(Byte *rgba,int *params,const int *cube,const jbyte *noise,const int *seeds,int top) {
    params[0]=4608; params[1]=144;
    for (int i=0;i<144;i++) {
        if (cube) filmRow(rgba+i*4608*4,params,cube,noise,top+i);
        else if (params[2]==2 && !params[5]) negativeRow(rgba+i*4608*4,params,seeds[i]);
        else gradeRow((int*)rgba,params,seeds+i,i);
    }
}
static const jint *packedCube(const jint *cube) {
    static jint packed[PACKED_WORDS];
    if (!cube) return 0;
    packFilm(cube,packed);
    return packed;
}
OUT void bitmapGrade(Byte *rgba,int *params,const int *cube,const jbyte *noise,int top) {
    filmBitmap(rgba,top,144,params,packedCube(cube),noise);
}
OUT int referenceEncode(const Byte *rgba,const Byte *head,int n,Byte *out,int cap,int *info) { return encodePixels(rgba,head,n,out,cap,info); }
OUT int developed(const Byte *jpeg,const int *rows,int strip,const int *params,const int *cube,const jbyte *noise,const int *seeds,
        const Byte *head,int n,Byte *out,int cap,int *info,int *small,int *probe) {
    Look look;
    lookSetup(&look,params,packedCube(cube),noise);
    return developStrip(jpeg,rows,strip,&look,seeds,head,n,out,cap,info,small,probe);
}
OUT int joined(const Byte *b,int len,int *info,int *carry,Byte *out,int cap,int last) { return joinStrip(b,len,info,carry,out,cap,last); }
OUT int scaled(const Byte *jpeg,const int *rows,int *dst) {
    Source src;
    if (!source(&src,jpeg,rows[0])) return 0;
    for (int y=0;y<432;y++) if (!guideRow(jpeg,rows,y,&src,dst+y*576)) return 0;
    return 1;
}
OUT int brightness(const Byte *jpeg,const int *rows) { return levelOf(jpeg,rows); }
