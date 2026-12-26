// Panorama from full-size photos: the pixel work. Stitch.java decides where every photo points and
// Panorama.java owns the arrays. Uses the decoder, film and encoder of develop.h.
//
// A photo is unpacked to 4608 x 3456 brightness, then U and V side by side for every 2 x 2 pixels.
// The canvas has the same layout. Brightness 0 there means nothing has been painted yet.
#define PHOTO_W 4608
#define PHOTO_H 3456
#define CELL 32                 // Canvas pixels between two mesh nodes.
#define CELL_BITS 5
#define SEAM_SOFT 10            // Half the width of the fade between two photos.

static inline int least(int a,int b) { return a<b ? a : b; }
static inline int most(int a,int b) { return a>b ? a : b; }
static inline Byte byteOf(int v) { return (Byte)(v<0 ? 0 : v>255 ? 255 : v); }

// Rows of 16 lines, 216 in a photo. Writes the full photo, or its brightness at half size, or both.
static int unpackRows(const Byte *jpeg,const jint *rows,int from,int to,const jint *guide,int strength,Byte *full,Byte *half) {
    Source src;
    Planes p;
    if (!source(&src,jpeg,rows[0])) return 0;
    for (int row=from;row<to;row++) {
        const int top=16*row;
        Bits a={jpeg+rows[2*row],0,0,0},b={jpeg+rows[2*row+1],0,0,0};
        for (int x=0;x<PHOTO_W;x+=SPAN) {
            const int n=x/SPAN,end=top+16==PHOTO_H && x==PHOTO_W-SPAN;
            if (!interval(&a,&src,0xd0+(n&7),&p,0,strength) ||
                !interval(&b,&src,end ? 0xd9 : 0xd0+(n&7),&p,8,strength)) return 0;
            if (full) {
                if (guide) cleanChroma(&p,guide,x,top,strength);
                for (int j=0;j<16;j++) {
                    Byte *q=full+(top+j)*PHOTO_W+x;
                    for (int i=0;i<SPAN;i+=8) vst1_u8(q+i,vld1_u8(p.y[j]+i));
                }
                Byte *c=full+PHOTO_W*PHOTO_H+(top>>1)*PHOTO_W+x;
                for (int j=0;j<16;j+=2,c+=PHOTO_W) for (int i=0;i<SPAN/2;i++) {
                    c[2*i]=(Byte)((p.u[j][i]+p.u[j+1][i]+1)>>1);
                    c[2*i+1]=(Byte)((p.v[j][i]+p.v[j+1][i]+1)>>1);
                }
            }
            if (half) for (int j=0;j<16;j+=2) {
                Byte *q=half+((top+j)>>1)*(PHOTO_W/2)+(x>>1);
                const Byte *u=p.y[j],*v=p.y[j+1];
                for (int i=0;i<SPAN;i+=2) q[i>>1]=(Byte)((u[i]+u[i+1]+v[i]+v[i+1]+2)>>2);
            }
        }
    }
    return 1;
}

static void halveGray(const Byte *src,int w,int h,Byte *dst) {
    for (int y=0;y+1<h;y+=2) {
        const Byte *a=src+y*w,*b=a+w;
        for (int x=0;x+1<w;x+=2) *dst++=(Byte)((a[x]+a[x+1]+b[x]+b[x+1]+2)>>2);
    }
}

// Finds a patch of n x n in a window of m x m. The score is the correlation times its own size,
// because there is no square root here. out: best x, y, score, then the scores left, right, above
// and below it for a finer position, then the best score more than two steps away.
static void findPatch(const Byte *patch,int n,const Byte *window,int m,float *out) {
    int total=0;
    short t[48*48];
    for (int i=0;i<n*n;i++) total+=patch[i];
    float mean=(float)total/(float)(n*n),power=0;
    int center=(int)(mean+.5f);
    for (int i=0;i<n*n;i++) { t[i]=(short)(patch[i]-center); power+=((float)patch[i]-mean)*((float)patch[i]-mean); }
    int side=m-n+1,offset=total-center*n*n;
    float score[41*41];
    int best=0,bx=0,by=0;
    for (int y=0;y<side;y++) for (int x=0;x<side;x++) {
        int sum=0,square=0,cross=0;
        for (int j=0;j<n;j++) {
            const Byte *w=window+(y+j)*m+x;
            const short *p=t+j*n;
            for (int i=0;i<n;i++) { int v=w[i]; sum+=v; square+=v*v; cross+=v*p[i]; }
        }
        float s=(float)sum,var=(float)square-s*s/(float)(n*n),c=(float)cross-(float)offset*s/(float)(n*n);
        int k=y*side+x;
        score[k]=var<1 || power<1 ? 0 : c*(c<0 ? -c : c)/(var*power);
        if (score[k]>score[best]) { best=k; bx=x; by=y; }
    }
    out[0]=(float)bx; out[1]=(float)by; out[2]=score[best];
    out[3]=bx>0 ? score[best-1] : -1; out[4]=bx<side-1 ? score[best+1] : -1;
    out[5]=by>0 ? score[best-side] : -1; out[6]=by<side-1 ? score[best+side] : -1;
    float other=0;
    for (int y=0;y<side;y++) for (int x=0;x<side;x++) {
        int dx=x-bx,dy=y-by;
        if (dx*dx+dy*dy>8 && score[y*side+x]>other) other=score[y*side+x];
    }
    out[7]=other;
}

// Correlation of two pictures of the same size when b lies (dx,dy) further on. 0 marks missing pixels.
static float overlapScore(const Byte *a,const Byte *b,int w,int h,int dx,int dy,int step,int minimum) {
    int n=0,sa=0,sb=0;
    double aa=0,bb=0,ab=0;
    for (int y=most(0,-dy);y<least(h,h-dy);y+=step) {
        const Byte *p=a+y*w,*q=b+(y+dy)*w+dx;
        int ra=0,rb=0,raa=0,rbb=0,rab=0;
        for (int x=most(0,-dx);x<least(w,w-dx);x+=step) {
            int u=p[x],v=q[x];
            if (!u || !v) continue;
            n++; ra+=u; rb+=v; raa+=u*u; rbb+=v*v; rab+=u*v;
        }
        sa+=ra; sb+=rb; aa+=raa; bb+=rbb; ab+=rab;
    }
    if (n<minimum) return -1;
    double f=1./n,va=aa-(double)sa*sa*f,vb=bb-(double)sb*sb*f,c=ab-(double)sa*sb*f;
    return va<n || vb<n ? 0 : (float)(c*(c<0 ? -c : c)/(va*vb));
}
static void slidePictures(const Byte *a,const Byte *b,int w,int h,int rx,int ry,int minimum,float *out) {
    float best=-1;
    int bx=0,by=0;
    for (int dy=-ry;dy<=ry;dy+=2) for (int dx=-rx;dx<=rx;dx+=2) {
        float s=overlapScore(a,b,w,h,dx,dy,2,minimum>>2);
        if (s>best) { best=s; bx=dx; by=dy; }
    }
    int cx=bx,cy=by;
    best=-1;
    for (int dy=cy-2;dy<=cy+2;dy++) for (int dx=cx-2;dx<=cx+2;dx++) {
        float s=overlapScore(a,b,w,h,dx,dy,1,minimum);
        if (s>best) { best=s; bx=dx; by=dy; }
    }
    out[0]=(float)bx; out[1]=(float)by; out[2]=best;
}

typedef struct { short w[32][4]; } Cubic;
static void cubicSetup(Cubic *c) {
    for (int i=0;i<32;i++) {
        float x=(float)i/32.f,v[4]={-.5f*x*x*x+x*x-.5f*x,1.5f*x*x*x-2.5f*x*x+1,-1.5f*x*x*x+2*x*x+.5f*x,.5f*x*x*x-.5f*x*x};
        int sum=0;
        for (int k=0;k<4;k++) { float s=v[k]*128; c->w[i][k]=(short)(s<0 ? s-.5f : s+.5f); sum+=c->w[i][k]; }
        c->w[i][x<.5f ? 1 : 2]+=(short)(128-sum);
    }
}
// Sharp interpolation, so joining does not soften the photo. x and y have 16 fraction bits.
static inline int cubicAt(const Cubic *c,const Byte *photo,int x,int y) {
    const short *a=c->w[x>>11&31],*b=c->w[y>>11&31];
    const Byte *p=photo+((y>>16)-1)*PHOTO_W+(x>>16)-1;
    int sum=0;
    for (int j=0;j<4;j++,p+=PHOTO_W) sum+=b[j]*(a[0]*p[0]+a[1]*p[1]+a[2]*p[2]+a[3]*p[3]);
    return (sum+8192)>>14;
}

// Bilinear values across one cell, for places (16 fraction bits), light and color corrections.
typedef struct { int at,right,down,twist; } Slope;
static inline Slope slope(int a,int b,int c,int d) {
    Slope s={a,(b-a)>>CELL_BITS,(c-a)>>CELL_BITS,(d-c-b+a)>>(2*CELL_BITS)};
    return s;
}

// The same without rounding, for small values. The result has ten more fraction bits.
static inline Slope fineSlope(int a,int b,int c,int d) {
    Slope s={a<<(2*CELL_BITS),(b-a)<<CELL_BITS,(c-a)<<CELL_BITS,d-c-b+a};
    return s;
}

#define NODE 9 // Source x and y in pixels, light times 4096, then Y, U, V corrections left and right of the seam, times 4096.
#define NOWHERE (-9000)
/**
 * Paints one photo over the canvas right of its seam. seam holds one canvas x for every row. The
 * corrections are small and smooth. They carry differences in light gently across the overlap.
 */
static void paintPhoto(const Byte *photo,Byte *canvas,int cw,int ch,const jint *mesh,int nx,int firstCell,int cellY0,int cellY1,const jint *seam) {
    Cubic cubic;
    cubicSetup(&cubic);
    const Byte *tint=photo+PHOTO_W*PHOTO_H;
    Byte *paint=canvas+cw*ch;
    for (int cy=cellY0;cy<cellY1;cy++) for (int cx=0;cx+1<nx;cx++) {
        const jint *a=mesh+(cy*nx+cx)*NODE,*b=a+NODE,*c=a+nx*NODE,*d=c+NODE;
        if (a[0]==NOWHERE || b[0]==NOWHERE || c[0]==NOWHERE || d[0]==NOWHERE) continue;
        const int left=(firstCell+cx)*CELL,top=cy*CELL,wide=least(CELL,cw-left),high=least(CELL,ch-top);
        Slope sx=slope(a[0],b[0],c[0],d[0]),sy=slope(a[1],b[1],c[1],d[1]),light=fineSlope(a[2],b[2],c[2],d[2]);
        Slope before[3],after[3];
        int fixes=0;
        for (int k=0;k<3;k++) {
            before[k]=fineSlope(a[3+k],b[3+k],c[3+k],d[3+k]);
            after[k]=fineSlope(a[6+k],b[6+k],c[6+k],d[6+k]);
            fixes|=a[3+k]|b[3+k]|c[3+k]|d[3+k];
        }
#define AT(s,x,y) ((s).at+(x)*(s).right+(y)*(s).down+(x)*(y)*(s).twist)
#define FIX(s,x,y) ((AT(s,x,y)+(1<<21))>>22)
        // Color first. Whether a place is empty shows in the brightness, which is painted after it.
        for (int y=0;y<high;y+=2) {
            const int edge=seam[top+y];
            Byte *q=paint+((top+y)>>1)*cw+left;
            const Byte *seen=canvas+(top+y)*cw+left;
            for (int x=0;x<wide;x+=2) {
                const int t=left+x-edge;
                const int empty=!seen[x];
                if (t<=-SEAM_SOFT && !empty) {
                    if (fixes) for (int k=0;k<2;k++) q[x+k]=byteOf(q[x+k]+FIX(before[k+1],x,y));
                    continue;
                }
                // The middle of this block of 2 x 2, then the place between the photo's color samples.
                int px=AT(sx,x,y)+(sx.right>>1)+(sx.down>>1),py=AT(sy,x,y)+(sy.right>>1)+(sy.down>>1);
                if (px<(1<<16) || py<(1<<16) || px>=(PHOTO_W-2)<<16 || py>=(PHOTO_H-2)<<16) continue;
                px=(px-32768)>>1; py=(py-32768)>>1;
                const Byte *p=tint+(py>>16)*PHOTO_W+2*(px>>16);
                const int fx=px>>8&255,fy=py>>8&255,g=AT(light,x,y)>>10;
                for (int k=0;k<2;k++) {
                    int u=p[k]*(256-fx)+p[k+2]*fx,v=p[k+PHOTO_W]*(256-fx)+p[k+PHOTO_W+2]*fx;
                    int n=((u*(256-fy)+v*fy+32768)>>16)-128;
                    n=128+((n*g+2048)>>12)+FIX(after[k+1],x,y);
                    if (t<SEAM_SOFT && !empty) {
                        int old=q[x+k]+FIX(before[k+1],x,y);
                        n=(old*(SEAM_SOFT-t)+n*(SEAM_SOFT+t))/(2*SEAM_SOFT);
                    }
                    q[x+k]=byteOf(n);
                }
            }
        }
        for (int y=0;y<high;y++) {
            const int edge=seam[top+y];
            Byte *q=canvas+(top+y)*cw+left;
            int px=sx.at+y*sx.down,py=sy.at+y*sy.down;
            const int dx=sx.right+y*sx.twist,dy=sy.right+y*sy.twist;
            for (int x=0;x<wide;x++,px+=dx,py+=dy) {
                const int t=left+x-edge,old=q[x];
                if (t<=-SEAM_SOFT && old) {
                    if (fixes) q[x]=(Byte)most(1,byteOf(old+FIX(before[0],x,y)));
                    continue;
                }
                if (px<(1<<16) || py<(1<<16) || px>=(PHOTO_W-2)<<16 || py>=(PHOTO_H-2)<<16) continue;
                int n=(cubicAt(&cubic,photo,px,py)*(AT(light,x,y)>>10)+2048)>>12;
                n+=FIX(after[0],x,y);
                if (t<SEAM_SOFT && old) n=((old+FIX(before[0],x,y))*(SEAM_SOFT-t)+n*(SEAM_SOFT+t))/(2*SEAM_SOFT);
                q[x]=(Byte)most(1,byteOf(n));
            }
        }
#undef FIX
#undef AT
    }
}

// Averages blocks of the canvas into a small ARGB picture, for the thumbnail and the film's glow.
static void smallCanvas(const Byte *canvas,int cw,int ch,int step,jint *out) {
    const Byte *tint=canvas+cw*ch;
    const float part=4.f/(float)(step*step);
    for (int y=0;y+step<=ch;y+=step) for (int x=0;x+step<=cw;x+=step) {
        int l=0,u=0,v=0;
        for (int j=0;j<step;j+=2) for (int i=0;i<step;i+=2) {
            const Byte *c=tint+((y+j)>>1)*cw+x+i;
            l+=canvas[(y+j)*cw+x+i]; u+=c[0]; v+=c[1];
        }
        l=(int)((float)l*part*1024.f); u=(int)((float)u*part+.5f)-128; v=(int)((float)v*part+.5f)-128;
        int r=(l+1436*v+512)>>10,g=(l-731*v-352*u+512)>>10,b=(l+1815*u+512)>>10;
        *out++=(jint)(0xff000000u|byteOf(r)<<16|byteOf(g)<<8|byteOf(b));
    }
}

typedef struct { const jint *map; int w,h,across,down; } Glow; // The film's halation, for the whole picture.
static void addGlow(const Glow *g,Rgb *p,int left,int top) {
    const float across=65536.f*(float)g->w/(float)g->across,down=65536.f*(float)g->h/(float)g->down;
    for (int y=0;y<16;y++) {
        int fy=(int)(((float)(top+y)+.5f)*down)-32768;
        fy=fy<0 ? 0 : least(fy,((g->h-1)<<16)-1);
        const jint *a=g->map+(fy>>16)*g->w,*b=g->h>1 ? a+g->w : a;
        int vy=fy>>8&255;
        for (int x=0;x<SPAN;x+=8) {
            int fx=(int)((float)(left+x+4)*across)-32768;
            fx=fx<0 ? 0 : least(fx,((g->w-1)<<16)-1);
            int i=fx>>16,vx=fx>>8&255;
            if (!((a[i]|a[i+1]|b[i]|b[i+1])&0xffffff)) continue;
            for (int k=0;k<3;k++) {
                Byte *q=(k==0 ? p->r : k==1 ? p->g : p->b)[y]+x;
                int s=16-8*k,u=(a[i]>>s&255)*(256-vx)+(a[i+1]>>s&255)*vx,v=(b[i]>>s&255)*(256-vx)+(b[i+1]>>s&255)*vx;
                int add=(u*(256-vy)+v*vy+32768)>>16;
                for (int j=0;j<8;j++) q[j]=(Byte)(q[j]+add-((q[j]*add*257+32768)>>16));
            }
        }
    }
}

// Rows of 16 lines as JPEG data. Each is a restart interval of its own, so any thread can write any row.
// ends holds the length after every row. Returns the total length, or 0.
static int encodeRows(const Byte *canvas,int cw,int ch,int from,int to,const Config *cfg,Look *look,const jint *seeds,const Glow *glow,
        Byte *out,int cap,jint *ends) {
    Stream s={out,0,cap,0,0,0};
    int info[15];
    Planes p;
    Rgb rgb;
    for (int row=from;row<to;row++) {
        const int top=16*row;
        int dc[3]={0};
        if (look) lookRows(look,seeds+top);
        for (int x=0;x<cw;x+=SPAN) {
            for (int y=0;y<16;y++) {
                const Byte *l=canvas+(top+y)*cw+x,*c=canvas+cw*ch+((top+y)>>1)*cw+x;
                for (int i=0;i<SPAN;i+=8) vst1_u8(p.y[y]+i,vld1_u8(l+i));
                for (int i=0;i<SPAN/2;i++) { p.u[y][i]=c[2*i]; p.v[y][i]=c[2*i+1]; }
            }
            colors(&p,&rgb);
            if (look) lookSpan(look,&rgb,x,top);
            if (glow) addGlow(glow,&rgb,x,top);
            for (int m=0;m<SPAN;m+=16) {
                Vec block[6][8];
                unit(&rgb,m,block);
                for (int k=0;k<6;k++) if (!code(&s,cfg,block[k],k,dc,0,info)) return 0;
            }
        }
        // Fill the last byte with ones, then mark the end of the row.
        int pad=(32-s.pending)&7;
        if (pad && !put(&s,(1u<<pad)-1,pad)) return 0;
        if (s.n>cap-16) return 0;
        while (s.pending>=8) {
            s.pending-=8;
            Byte v=(Byte)(s.bits>>s.pending);
            out[s.n++]=v;
            if (v==255) out[s.n++]=0;
        }
        if (s.pending) return 0;
        out[s.n++]=255;
        out[s.n++]=(Byte)(16*(row+1)==ch ? 0xd9 : 0xd0+(row&7));
        ends[row-from]=s.n;
    }
    return s.n;
}

#ifdef PANORAMA_JNI
#define PANORAMA(name) JNIEXPORT jint JNICALL Java_com_ecam_gc100_Panorama_##name
// Several threads write parts of one array. The camera's Java hands out the array itself. A PC's Java
// copies it unless it is asked for like this.
#ifdef HOST_TEST
#define BYTES(a) ((a) ? (Byte*)(*e)->GetPrimitiveArrayCritical(e,a,0) : 0)
#define DROP(a,p,mode) do { if (p) (*e)->ReleasePrimitiveArrayCritical(e,a,p,mode); } while (0)
#else
#define BYTES(a) ((a) ? (Byte*)(*e)->GetByteArrayElements(e,a,0) : 0)
#define DROP(a,p,mode) do { if (p) (*e)->ReleaseByteArrayElements(e,a,(jbyte*)(p),mode); } while (0)
#endif
#define LENGTH(a) (*e)->GetArrayLength(e,a)

PANORAMA(measure)(JNIEnv *e,jclass cls,jbyteArray jpeg,jintArray result) {
    int a[LAYOUT],len=LENGTH(jpeg);
    if (len>24000000 || LENGTH(result)!=433) return 0;
    Byte *src=BYTES(jpeg);
    if (!src) return 0;
    int ok=layout(src,len,a);
    DROP(jpeg,src,JNI_ABORT);
    if (ok) (*e)->SetIntArrayRegion(e,result,0,433,a+26);
    return ok;
}
static int goodRows(const jint *rows,int length) {
    if (rows[0]<4 || rows[432]>length-2) return 0;
    for (int i=0;i<432;i++) if (rows[i+1]<=rows[i]) return 0;
    return 1;
}
// The 576 x 432 picture in the photo's block averages.
PANORAMA(tiny)(JNIEnv *e,jclass cls,jbyteArray jpeg,jintArray ranges,jintArray output,jint from,jint to) {
    jint rows[433],line[MAP_W];
    if (from<0 || to>MAP_H || from>=to || LENGTH(ranges)!=433 || LENGTH(output)!=MAP_W*MAP_H) return 0;
    (*e)->GetIntArrayRegion(e,ranges,0,433,rows);
    if (!goodRows(rows,LENGTH(jpeg))) return 0;
    Byte *src=BYTES(jpeg);
    if (!src) return 0;
    Source s;
    int ok=source(&s,src,rows[0]);
    for (int y=from;ok && y<to;y++) {
        ok=guideRow(src,rows,y,&s,line);
        if (ok) (*e)->SetIntArrayRegion(e,output,y*MAP_W,MAP_W,line);
    }
    DROP(jpeg,src,JNI_ABORT);
    return ok;
}
// Without a map, prepares the tiny picture in place. Then any thread can write any rows of the map.
PANORAMA(guide)(JNIEnv *e,jclass cls,jintArray input,jintArray output,jint from,jint to) {
    jint row[MAP_W];
    if (from<0 || to>MAP_H || from>=to || LENGTH(input)!=MAP_W*MAP_H || (output && LENGTH(output)!=MAP_W*MAP_H)) return 0;
    jint *src=(*e)->GetIntArrayElements(e,input,0);
    if (!src) return 0;
    if (!output) colorSource(src);
    else for (int y=from;y<to;y++) { colorRow(src,row,y); (*e)->SetIntArrayRegion(e,output,y*MAP_W,MAP_W,row); }
    (*e)->ReleaseIntArrayElements(e,input,src,output ? JNI_ABORT : 0);
    return 1;
}
PANORAMA(unpack)(JNIEnv *e,jclass cls,jbyteArray jpeg,jintArray ranges,jint from,jint to,jintArray guide,jint strength,jbyteArray full,jbyteArray half) {
    jint rows[433];
    if (from<0 || to>216 || from>=to || strength<0 || strength>128 || LENGTH(ranges)!=433 || (guide && LENGTH(guide)!=MAP_W*MAP_H) ||
        (full && LENGTH(full)<PHOTO_W*PHOTO_H*3/2) || (half && LENGTH(half)<PHOTO_W*PHOTO_H/4)) return 0;
    (*e)->GetIntArrayRegion(e,ranges,0,433,rows);
    if (!goodRows(rows,LENGTH(jpeg))) return 0;
    Byte *src=BYTES(jpeg),*a=BYTES(full),*b=BYTES(half);
    jint *map=guide ? (*e)->GetIntArrayElements(e,guide,0) : 0;
    int ok=src && (!full || a) && (!half || b) && (!guide || map) && unpackRows(src,rows,from,to,map,strength,a,b);
    if (map) (*e)->ReleaseIntArrayElements(e,guide,map,JNI_ABORT);
    DROP(half,b,0);
    DROP(full,a,0);
    DROP(jpeg,src,JNI_ABORT);
    return ok;
}
PANORAMA(halve)(JNIEnv *e,jclass cls,jbyteArray input,jint w,jint h,jbyteArray output) {
    if (w<2 || h<2 || (w&1) || (h&1) || LENGTH(input)<w*h || LENGTH(output)<w*h/4) return 0;
    Byte *a=BYTES(input),*b=BYTES(output);
    if (a && b) halveGray(a,w,h,b);
    DROP(output,b,0);
    DROP(input,a,JNI_ABORT);
    return a && b;
}
PANORAMA(find)(JNIEnv *e,jclass cls,jbyteArray patch,jint n,jbyteArray window,jint m,jfloatArray result) {
    float out[8];
    if (n<8 || n>48 || m<n || m-n>40 || LENGTH(patch)<n*n || LENGTH(window)<m*m || LENGTH(result)<8) return 0;
    Byte *a=BYTES(patch),*b=BYTES(window);
    if (a && b) findPatch(a,n,b,m,out);
    int ok=a && b;
    DROP(window,b,JNI_ABORT);
    DROP(patch,a,JNI_ABORT);
    if (ok) (*e)->SetFloatArrayRegion(e,result,0,8,out);
    return ok;
}
PANORAMA(slide)(JNIEnv *e,jclass cls,jbyteArray first,jbyteArray second,jint w,jint h,jint rx,jint ry,jint minimum,jfloatArray result) {
    float out[3];
    if (w<16 || h<16 || w>4096 || h>4096 || rx<0 || ry<0 || rx>=w || ry>=h || LENGTH(first)<w*h || LENGTH(second)<w*h || LENGTH(result)<3) return 0;
    Byte *a=BYTES(first),*b=BYTES(second);
    if (a && b) slidePictures(a,b,w,h,rx,ry,minimum,out);
    int ok=a && b;
    DROP(second,b,JNI_ABORT);
    DROP(first,a,JNI_ABORT);
    if (ok) (*e)->SetFloatArrayRegion(e,result,0,3,out);
    return ok;
}
PANORAMA(paint)(JNIEnv *e,jclass cls,jbyteArray photo,jbyteArray canvas,jint cw,jint ch,jintArray mesh,jint nx,jint firstCell,jint from,jint to,jintArray seam) {
    int rows=(ch+CELL-1)/CELL;
    if (cw<SPAN || ch<16 || (cw&1) || (ch&1) || nx<2 || firstCell<0 || (firstCell+nx-2)*CELL>=cw || from<0 || to>rows || from>=to ||
        LENGTH(photo)<PHOTO_W*PHOTO_H*3/2 || LENGTH(canvas)/3<cw*(ch/2) || LENGTH(mesh)<(rows+1)*nx*NODE || LENGTH(seam)<ch) return 0;
    Byte *a=BYTES(photo),*b=BYTES(canvas);
    jint *m=(*e)->GetIntArrayElements(e,mesh,0),*s=(*e)->GetIntArrayElements(e,seam,0);
    int ok=a && b && m && s;
    if (ok) paintPhoto(a,b,cw,ch,m,nx,firstCell,from,to,s);
    if (s) (*e)->ReleaseIntArrayElements(e,seam,s,JNI_ABORT);
    if (m) (*e)->ReleaseIntArrayElements(e,mesh,m,JNI_ABORT);
    DROP(canvas,b,0);
    DROP(photo,a,JNI_ABORT);
    return ok;
}
PANORAMA(small)(JNIEnv *e,jclass cls,jbyteArray canvas,jint cw,jint ch,jint step,jintArray output) {
    if (step<2 || step>64 || (step&1) || cw<step || ch<step || LENGTH(canvas)/3<cw*(ch/2) || LENGTH(output)<(cw/step)*(ch/step)) return 0;
    Byte *a=BYTES(canvas);
    jint *out=(*e)->GetIntArrayElements(e,output,0);
    if (a && out) smallCanvas(a,cw,ch,step,out);
    int ok=a && out;
    if (out) (*e)->ReleaseIntArrayElements(e,output,out,0);
    DROP(canvas,a,JNI_ABORT);
    return ok;
}
// config is the film recipe as in ParallelJpeg.develop, or null to keep the colors as they are.
PANORAMA(encode)(JNIEnv *e,jclass cls,jbyteArray canvas,jint cw,jint ch,jint from,jint to,jbyteArray template,jintArray config,jintArray seeds,
        jintArray lut,jbyteArray tile,jintArray glow,jint gw,jint gh,jbyteArray output,jintArray lengths) {
    int length=LENGTH(template),params[774],n=0;
    Byte head[2048];
    if (cw<SPAN || (cw&(SPAN-1)) || (ch&15) || from<0 || to>ch/16 || from>=to || length>2048 || length<4 || LENGTH(canvas)/3<cw*(ch/2) ||
        LENGTH(lengths)<to-from) return 0;
    if (config) {
        if (LENGTH(config)!=774 || LENGTH(seeds)<ch) return 0;
        (*e)->GetIntArrayRegion(e,config,0,774,params);
        if (params[3]<0 || params[3]>127 || params[4]<0 || params[4]>256) return 0;
        if (params[5]) for (int j=518;j<774;j++) if ((unsigned)params[j]>255) return 0;
        if (!lut && (params[2]&255)>=8) return 0;
        if (lut && (!tile || LENGTH(lut)!=PACKED_WORDS || LENGTH(tile)!=65536)) return 0;
    }
    if (glow && (gw<2 || gh<2 || LENGTH(glow)<gw*gh)) return 0;
    (*e)->GetByteArrayRegion(e,template,0,length,(jbyte*)head);
    Config cfg={0};
    if (!setup(&cfg,head,length)) return 0;
    Byte *a=BYTES(canvas),*out=BYTES(output),*noise=lut ? BYTES(tile) : 0;
    jint *cube=lut ? (*e)->GetIntArrayElements(e,lut,0) : 0,*start=config ? (*e)->GetIntArrayElements(e,seeds,0) : 0;
    jint *map=glow ? (*e)->GetIntArrayElements(e,glow,0) : 0,*ends=(*e)->GetIntArrayElements(e,lengths,0);
    if (a && out && ends && (!lut || (cube && noise)) && (!config || start) && (!glow || map)) {
        Look look;
        Glow light={map,gw,gh,cw,ch};
        if (config) lookSetup(&look,params,cube,(jbyte*)noise);
        n=encodeRows(a,cw,ch,from,to,&cfg,config ? &look : 0,start,glow ? &light : 0,out,LENGTH(output),ends);
    }
    if (ends) (*e)->ReleaseIntArrayElements(e,lengths,ends,0);
    if (map) (*e)->ReleaseIntArrayElements(e,glow,map,JNI_ABORT);
    if (start) (*e)->ReleaseIntArrayElements(e,seeds,start,JNI_ABORT);
    if (cube) (*e)->ReleaseIntArrayElements(e,lut,cube,JNI_ABORT);
    if (noise) DROP(tile,noise,JNI_ABORT);
    DROP(output,out,0);
    DROP(canvas,a,JNI_ABORT);
    return n;
}
#endif
