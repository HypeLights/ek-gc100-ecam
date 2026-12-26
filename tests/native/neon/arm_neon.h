// The NEON operations E-Cam uses, in portable vector code, so its native code runs on a PC in
// tests. Slow, and only as complete as the app needs. Never part of the APK.
#ifndef ECAM_HOST_NEON
#define ECAM_HOST_NEON
#include <stdint.h>
#include <string.h>
#define VEC(type,name,bytes) typedef type name __attribute__((vector_size(bytes)));
VEC(uint8_t,uint8x8_t,8) VEC(int8_t,int8x8_t,8) VEC(int16_t,int16x4_t,8) VEC(uint16_t,uint16x4_t,8)
VEC(uint32_t,uint32x2_t,8) VEC(int16_t,int16x8_t,16) VEC(uint16_t,uint16x8_t,16)
VEC(int32_t,int32x4_t,16) VEC(uint32_t,uint32x4_t,16)
typedef struct { uint8x8_t val[4]; } uint8x8x4_t;
typedef struct { uint8x8_t val[2]; } uint8x8x2_t;
typedef struct { int16x8_t val[2]; } int16x8x2_t;
typedef struct { int32x4_t val[2]; } int32x4x2_t;
#define F static inline __attribute__((always_inline))
#define EACH(n) for (int i=0;i<(n);i++)
static inline int clampTo(int64_t v,int lo,int hi) { return v<lo ? lo : v>hi ? hi : (int)v; }
#define LOAD(name,vec,el) F vec name(const el *p) { vec v; memcpy(&v,p,sizeof v); return v; }
#define STORE(name,vec,el) F void name(el *p,vec v) { memcpy(p,&v,sizeof v); }
LOAD(vld1_u8,uint8x8_t,uint8_t) LOAD(vld1_s8,int8x8_t,int8_t) LOAD(vld1q_s16,int16x8_t,int16_t)
LOAD(vld1q_u16,uint16x8_t,uint16_t) LOAD(vld1q_u32,uint32x4_t,uint32_t)
STORE(vst1_u8,uint8x8_t,uint8_t) STORE(vst1q_s16,int16x8_t,int16_t) STORE(vst1q_u16,uint16x8_t,uint16_t)
typedef struct { uint32x2_t val[4]; } uint32x2x4_t;
F uint32x2x4_t vld4_lane_u32(const uint32_t *p,uint32x2x4_t v,int k) { EACH(4) v.val[i][k]=p[i]; return v; }
F uint32x2_t vld1_lane_u32(const uint32_t *p,uint32x2_t v,int k) { v[k]=*p; return v; }
F uint8x8x4_t vld4_u8(const uint8_t *p) { uint8x8x4_t r; EACH(32) r.val[i&3][i>>2]=p[i]; return r; }
F void vst4_u8(uint8_t *p,uint8x8x4_t v) { EACH(32) p[i]=v.val[i&3][i>>2]; }
#define CAST(name,to,from) F to name(from v) { return (to)v; }
CAST(vreinterpretq_s16_u16,int16x8_t,uint16x8_t) CAST(vreinterpretq_u16_s16,uint16x8_t,int16x8_t)
CAST(vreinterpretq_s32_s16,int32x4_t,int16x8_t) CAST(vreinterpretq_s16_s32,int16x8_t,int32x4_t)
CAST(vreinterpret_s8_u8,int8x8_t,uint8x8_t) CAST(vreinterpret_u8_u32,uint8x8_t,uint32x2_t)
#define DUP(name,vec,el,n) F vec name(el x) { vec v; EACH(n) v[i]=x; return v; }
DUP(vdup_n_u8,uint8x8_t,uint8_t,8) DUP(vdup_n_u32,uint32x2_t,uint32_t,2) DUP(vdupq_n_s16,int16x8_t,int16_t,8)
DUP(vdupq_n_u16,uint16x8_t,uint16_t,8) DUP(vdupq_n_u32,uint32x4_t,uint32_t,4)
#define MAP1(name,to,from,n,expr) F to name(from a) { to r; EACH(n) r[i]=expr; return r; }
#define MAP2(name,to,A,B,n,expr) F to name(A a,B b) { to r; EACH(n) r[i]=expr; return r; }
#define MAPK(name,to,from,n,expr) F to name(from a,int k) { to r; EACH(n) r[i]=expr; return r; }
MAP1(vmovl_u8,uint16x8_t,uint8x8_t,8,a[i]) MAP1(vmovl_s8,int16x8_t,int8x8_t,8,a[i])
MAP1(vmovn_u16,uint8x8_t,uint16x8_t,8,(uint8_t)a[i]) MAP1(vabsq_s16,int16x8_t,int16x8_t,8,(int16_t)(a[i]<0?-a[i]:a[i]))
MAP1(vqmovun_s16,uint8x8_t,int16x8_t,8,(uint8_t)clampTo(a[i],0,255))
MAP1(vpaddl_u8,uint16x4_t,uint8x8_t,4,(uint16_t)a[2*i]+a[2*i+1])
MAP1(vpaddlq_u16,uint32x4_t,uint16x8_t,4,(uint32_t)a[2*i]+a[2*i+1])
MAPK(vshr_n_u8,uint8x8_t,uint8x8_t,8,a[i]>>k) MAPK(vshrq_n_u16,uint16x8_t,uint16x8_t,8,a[i]>>k)
MAPK(vshrq_n_s16,int16x8_t,int16x8_t,8,a[i]>>k) MAPK(vshlq_n_s16,int16x8_t,int16x8_t,8,(int16_t)(a[i]*(1<<k)))
MAPK(vrshrq_n_s16,int16x8_t,int16x8_t,8,(int16_t)((a[i]+(1<<(k-1)))>>k))
MAPK(vshlq_n_s32,int32x4_t,int32x4_t,4,(int32_t)((uint32_t)a[i]<<k)) MAPK(vshll_n_s16,int32x4_t,int16x4_t,4,(int32_t)((uint32_t)(int32_t)a[i]<<k))
MAPK(vshrn_n_u16,uint8x8_t,uint16x8_t,8,(uint8_t)(a[i]>>k))
MAPK(vshrn_n_u32,uint16x4_t,uint32x4_t,4,(uint16_t)(a[i]>>k)) MAPK(vshrn_n_s32,int16x4_t,int32x4_t,4,(int16_t)(a[i]>>k))
MAPK(vrshrn_n_s32,int16x4_t,int32x4_t,4,(int16_t)(((int64_t)a[i]+(1<<(k-1)))>>k))
MAPK(vrshrn_n_u16,uint8x8_t,uint16x8_t,8,(uint8_t)((a[i]+(1<<(k-1)))>>k))
MAP2(vpadd_u8,uint8x8_t,uint8x8_t,uint8x8_t,8,(uint8_t)(i<4?a[2*i]+a[2*i+1]:b[2*i-8]+b[2*i-7]))
MAP2(vmull_u8,uint16x8_t,uint8x8_t,uint8x8_t,8,(uint16_t)(a[i]*b[i])) MAP2(vmull_u16,uint32x4_t,uint16x4_t,uint16x4_t,4,(uint32_t)a[i]*b[i])
MAP2(vmull_s16,int32x4_t,int16x4_t,int16x4_t,4,a[i]*b[i]) MAP2(vmull_n_s16,int32x4_t,int16x4_t,int16_t,4,a[i]*b)
MAP2(vmulq_n_s16,int16x8_t,int16x8_t,int16_t,8,(int16_t)(a[i]*b))
MAP2(vqdmulhq_n_s16,int16x8_t,int16x8_t,int16_t,8,(int16_t)clampTo((2LL*a[i]*b)>>16,-32768,32767))
MAP2(vqdmulhq_s16,int16x8_t,int16x8_t,int16x8_t,8,(int16_t)clampTo((2LL*a[i]*b[i])>>16,-32768,32767))
MAP2(vqrdmulhq_n_s16,int16x8_t,int16x8_t,int16_t,8,(int16_t)clampTo((2LL*a[i]*b+32768)>>16,-32768,32767))
MAP2(vaddl_s16,int32x4_t,int16x4_t,int16x4_t,4,a[i]+b[i]) MAP2(vsubl_s16,int32x4_t,int16x4_t,int16x4_t,4,a[i]-b[i])
MAP2(vsubl_u8,uint16x8_t,uint8x8_t,uint8x8_t,8,(uint16_t)(a[i]-b[i]))
MAP2(vaddl_u8,uint16x8_t,uint8x8_t,uint8x8_t,8,(uint16_t)(a[i]+b[i])) MAP2(vaddw_u8,uint16x8_t,uint16x8_t,uint8x8_t,8,(uint16_t)(a[i]+b[i]))
MAP2(vadd_u8,uint8x8_t,uint8x8_t,uint8x8_t,8,(uint8_t)(a[i]+b[i])) MAP2(vsub_u8,uint8x8_t,uint8x8_t,uint8x8_t,8,(uint8_t)(a[i]-b[i]))
MAP2(vadd_u32,uint32x2_t,uint32x2_t,uint32x2_t,2,a[i]+b[i])
MAP2(vand_u8,uint8x8_t,uint8x8_t,uint8x8_t,8,a[i]&b[i]) MAP2(vbic_u8,uint8x8_t,uint8x8_t,uint8x8_t,8,(uint8_t)(a[i]&~b[i]))
MAP2(vabd_u8,uint8x8_t,uint8x8_t,uint8x8_t,8,a[i]>b[i]?a[i]-b[i]:b[i]-a[i])
MAP2(vqadd_u8,uint8x8_t,uint8x8_t,uint8x8_t,8,clampTo(a[i]+b[i],0,255))
MAP2(vqsub_u8,uint8x8_t,uint8x8_t,uint8x8_t,8,clampTo(a[i]-b[i],0,255))
MAP2(vmax_u8,uint8x8_t,uint8x8_t,uint8x8_t,8,a[i]>b[i]?a[i]:b[i]) MAP2(vmin_u8,uint8x8_t,uint8x8_t,uint8x8_t,8,a[i]<b[i]?a[i]:b[i])
MAP2(vmaxq_s16,int16x8_t,int16x8_t,int16x8_t,8,a[i]>b[i]?a[i]:b[i]) MAP2(vminq_s16,int16x8_t,int16x8_t,int16x8_t,8,a[i]<b[i]?a[i]:b[i])
MAP2(vcge_u8,uint8x8_t,uint8x8_t,uint8x8_t,8,a[i]>=b[i]?255:0) MAP2(vcgeq_u16,uint16x8_t,uint16x8_t,uint16x8_t,8,a[i]>=b[i]?65535:0)
MAP2(vcltq_s16,uint16x8_t,int16x8_t,int16x8_t,8,a[i]<b[i]?65535:0)
MAP2(vcombine_s16,int16x8_t,int16x4_t,int16x4_t,8,i<4?a[i]:b[i-4]) MAP2(vcombine_u16,uint16x8_t,uint16x4_t,uint16x4_t,8,i<4?a[i]:b[i-4])
F uint16x8_t vmlal_u8(uint16x8_t s,uint8x8_t a,uint8x8_t b) { EACH(8) s[i]+=(uint16_t)(a[i]*b[i]); return s; }
F int32x4_t vmlal_n_s16(int32x4_t s,int16x4_t a,int16_t b) { EACH(4) s[i]+=a[i]*b; return s; }
F uint16x8_t vbslq_u16(uint16x8_t m,uint16x8_t a,uint16x8_t b) { return (a&m)|(b&~m); }
F int16x8_t vbslq_s16(uint16x8_t m,int16x8_t a,int16x8_t b) { return (int16x8_t)(((uint16x8_t)a&m)|((uint16x8_t)b&~m)); }
#define PART(name,to,from,n,k) F to name(from a) { to r; EACH(n) r[i]=a[i+k]; return r; }
PART(vget_low_s16,int16x4_t,int16x8_t,4,0) PART(vget_high_s16,int16x4_t,int16x8_t,4,4) PART(vget_low_u16,uint16x4_t,uint16x8_t,4,0)
PART(vget_high_u16,uint16x4_t,uint16x8_t,4,4) PART(vget_low_u32,uint32x2_t,uint32x4_t,2,0) PART(vget_high_u32,uint32x2_t,uint32x4_t,2,2)
#define vget_lane_u32(v,k) ((v)[k])
#define PAIR(name,two,vec,n,lo,hi) F two name(vec a,vec b) { two r; vec j[2]={a,b}; EACH(n) { int q; q=(lo); r.val[0][i]=j[q/n][q%n]; q=(hi); r.val[1][i]=j[q/n][q%n]; } return r; }
PAIR(vtrnq_s16,int16x8x2_t,int16x8_t,8,(i&1)?8+i-1:i,(i&1)?8+i:i+1) PAIR(vtrnq_s32,int32x4x2_t,int32x4_t,4,(i&1)?4+i-1:i,(i&1)?4+i:i+1)
PAIR(vuzpq_s16,int16x8x2_t,int16x8_t,8,2*i,2*i+1) PAIR(vuzp_u8,uint8x8x2_t,uint8x8_t,8,2*i,2*i+1)
PAIR(vzip_u8,uint8x8x2_t,uint8x8_t,8,(i&1)?8+i/2:i/2,(i&1)?12+i/2:4+i/2) PAIR(vzipq_s16,int16x8x2_t,int16x8_t,8,(i&1)?8+i/2:i/2,(i&1)?12+i/2:4+i/2)
#undef F
#undef EACH
#endif
