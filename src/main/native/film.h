// Tetrahedral interpolation of an RGB cube. Split green out so that
// two channels can be interpolated together without carry across lanes.
static inline unsigned filmPixel(const jint *table,int r,int g,int b) {
    const jint *v=table+(r>>4)+17*(g>>4)+289*(b>>4);
    int x=r&15,y=g&15,z=b&15,a=1,d=17,f=289;
    if (x<y) {int t=x;x=y;y=t;a=17;d=1;}
    if (y<z) {int t=y;y=z;z=t;f=d;d=289;}
    if (x<y) {int t=x;x=y;y=t;t=a;a=d;d=t;}
    unsigned p=v[0],q=v[a],s=v[307-f],t=v[307];
    unsigned rb=(p&0xff00ff)*(16-x)+(q&0xff00ff)*(x-y)+(s&0xff00ff)*(y-z)+(t&0xff00ff)*z;
    unsigned gr=(p&0xff00)*(16-x)+(q&0xff00)*(x-y)+(s&0xff00)*(y-z)+(t&0xff00)*z;
    return (((rb+0x80008)>>4)&0xff00ff)|(((gr+0x800)>>4)&0xff00);
}

// Eight adjacent pixels share a contiguous grain load. No resets at JPEG boundaries.
static void filmRow(Byte *rgba,int *params,const jint *cube,const jbyte *noise,int y) {
    const int keep=params[4],amp=params[3]==28?30:params[3]==14?15:0;
    const int *push=params+518;
    noise+=(y&255)*256;
    for (int x=0;x<params[0];x+=8,rgba+=32) {
        for (int k=0;k<32;k+=4) {
            int r=rgba[k],g=rgba[k+1],b=rgba[k+2];
            if (params[5]) {
                r=push[r];g=push[g];b=push[b];
                int l=((77*r+150*g+29*b)>>8)*(256-keep);
                r=(r*keep+l)>>8;g=(g*keep+l)>>8;b=(b*keep+l)>>8;
            }
            unsigned c=filmPixel(cube,r,g,b);
            rgba[k]=c>>16; rgba[k+1]=c>>8; rgba[k+2]=c;
        }
        if (!amp) continue;
        uint8x8x4_t v=vld4_u8(rgba);
        uint16x8_t l=(vmovl_u8(v.val[0])*77+vmovl_u8(v.val[1])*150+vmovl_u8(v.val[2])*29)>>8;
        int16x8_t w=vreinterpretq_s16_u16((l*(255-l)+32)>>6);
        int16x8_t grain=vmulq_n_s16(vmovl_s8(vld1_s8(noise+(x&255))),(short)amp);
        int16x8_t delta=vcombine_s16(
            vrshrn_n_s32(vmull_s16(vget_low_s16(w),vget_low_s16(grain)),16),
            vrshrn_n_s32(vmull_s16(vget_high_s16(w),vget_high_s16(grain)),16));
        for (int k=0;k<3;k++)
            v.val[k]=vqmovun_s16(vreinterpretq_s16_u16(vmovl_u8(v.val[k]))+delta);
        vst4_u8(rgba,v);
    }
}
