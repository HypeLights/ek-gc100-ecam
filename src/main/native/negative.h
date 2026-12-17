// Fast path for the most expensive common recipe. Preserve the signed
// Q8 rounding of grade.rs including the split exactly at luma 120.
#include <arm_neon.h>
static void negativeRow(Byte *rgba,int *params,unsigned seed) {
    typedef int16x8_t V;
    int *lut=params+6, *weights=params+262;
    int amp=params[3];
    for (int i=0;i<params[0];i+=8,rgba+=32) {
        uint8x8x4_t p=vld4_u8(rgba);
        V r=vreinterpretq_s16_u16(vmovl_u8(p.val[0]));
        V g=vreinterpretq_s16_u16(vmovl_u8(p.val[1]));
        V b=vreinterpretq_s16_u16(vmovl_u8(p.val[2]));
        V l=vreinterpretq_s16_u16(vshrq_n_u16(vreinterpretq_u16_s16(r*77+g*150+b*29),8));
        V chroma=vmaxq_s16(r,vmaxq_s16(g,b))-vminq_s16(r,vminq_s16(g,b));
        V c=vshrq_n_s16(chroma*24,8);
        V zero=vdupq_n_s16(0), light=vmaxq_s16(l-120,zero), dark=vmaxq_s16(120-l,zero);
        V red=r+vshrq_n_s16(r*16+g*8-b*12,8)-vshrq_n_s16(c,1);
        V green=g+vshrq_n_s16(r*4-g*10+b*6,8)-c;
        V blue=b+vshrq_n_s16(g*12-b*22,8)-c;
        red+=vshrq_n_s16(light*26,8)-vshrq_n_s16(dark*22,8);
        green+=vshrq_n_s16(light*4+dark*28,8);
        blue+=vshrq_n_s16(dark*34,8)-vshrq_n_s16(light*26,8);
        Byte rr[8],gg[8],bb[8];
        vst1_u8(rr,vqmovun_s16(red));
        vst1_u8(gg,vqmovun_s16(green));
        vst1_u8(bb,vqmovun_s16(blue));
        for (int j=0;j<8;j++) {
            int x=lut[rr[j]],y=lut[gg[j]],z=lut[bb[j]];
            if (amp) {
                seed=seed*1664525u+1013904223u;
                int noise=(int)((seed>>16)&255)-128;
                int d=(noise*amp*weights[(77*x+150*y+29*z)>>8])>>15;
                x=clip8(x+d); y=clip8(y+d); z=clip8(z+d);
            }
            ((uint32_t*)rgba)[j]=0xff000000u|(z<<16)|(y<<8)|x;
        }
    }
}
