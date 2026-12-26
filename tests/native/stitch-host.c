// Builds the panorama's native half for a PC, for tests/check-stitch.py. Real Java calls it.
#define HOST_TEST
#include "../../src/main/native/strips.c"
#undef JNIEXPORT
#define JNIEXPORT __declspec(dllexport)
#define ECAM_NATIVE
#include "../../src/main/rs/grade.rs"
#include "../../src/main/native/negative.h"
#include "../../src/main/native/film.h"
#include "../../src/main/native/encode.h"
#include "../../src/main/native/develop.h"
#define PANORAMA_JNI
#include "../../src/main/native/stitch.h"

// Writes test photos in the camera's layout: 4:2:2 with a restart marker after every four units.
JNIEXPORT int photoJpeg(const Byte *rgb,const Byte *head,int length,Byte *out,int cap) {
    Config cfg={0};
    if (!setup(&cfg,head,length)) return 0;
    Stream s={out,0,cap,0,0,0};
    int info[15];
    for (int y=0,n=0;y<PHOTO_H;y+=8) for (int x=0;x<PHOTO_W;x+=64,n++) {
        int dc[3]={0};
        for (int m=0;m<4;m++) {
            Vec b[4][8];
            for (int j=0;j<8;j++) {
                float l[16],u[16],v[16];
                for (int i=0;i<16;i++) {
                    const Byte *p=rgb+3*((y+j)*PHOTO_W+x+16*m+i);
                    l[i]=.299f*p[0]+.587f*p[1]+.114f*p[2]; u[i]=.564f*(p[2]-l[i]); v[i]=.713f*(p[0]-l[i]);
                }
                for (int i=0;i<8;i++) {
                    float a=(u[2*i]+u[2*i+1])/2,c=(v[2*i]+v[2*i+1])/2;
                    b[0][j][i]=(short)(l[i]+.5f)-128; b[1][j][i]=(short)(l[i+8]+.5f)-128;
                    b[2][j][i]=(short)(a<0 ? a-.5f : a+.5f); b[3][j][i]=(short)(c<0 ? c-.5f : c+.5f);
                }
            }
            for (int k=0;k<4;k++) if (!code(&s,&cfg,b[k],k<2 ? 0 : k+2,dc,0,info)) return 0;
        }
        int pad=(32-s.pending)&7;
        if (pad && !put(&s,(1u<<pad)-1,pad)) return 0;
        while (s.pending>=8) { s.pending-=8; Byte v=(Byte)(s.bits>>s.pending); out[s.n++]=v; if (v==255) out[s.n++]=0; }
        out[s.n++]=255; out[s.n++]=n==31103 ? 0xd9 : 0xd0+(n&7);
        if (s.n>cap-65536) return 0;
    }
    return s.n;
}
