package com.ecam.gc100;

/** Original styling of the camera's already rendered sRGB JPEG.
 * R changes fastest, followed by G, then B. The LUTs are built on demand.
 * A single channel of periodic correlated grain preserves hue and strip continuity.
 */
final class FilmCube {
    static final int CHROME=8, NEG=9, PETAL=10, DUSK=11, SILVER=12, SIZE=17*17*17;
    private static final int[][] tables=new int[(SILVER+1)*3][];
    static final byte[] noise=grain();

    static boolean uses(int look) { return look>=1 && look<=SILVER && look!=6; }

    // Velvia's fine texture and the coarser tungsten stock share the same
    // correlated noise field. Keep the integer scaling in sync with film.h.
    static int amplitude(int look,int grain) {
        if (grain==0) return 0;
        int strong=look==5 ? 19 : look==4 ? 18 : look==1 ? 24 : look==7 ? 32 : 28;
        return grain==1 ? (strong+1)/2 : strong;
    }
    private static double unit(double v) { return Math.min(1,Math.max(0,v)); }
    private static double ramp(double x) { x=unit(x); return x*x*(3-2*x); }
    private static int rgb(double v) { return (int)(unit(v)*255+0.5); }
    private static int clip(int x) { return x<0?0:x>255?255:x; }

    static synchronized int[] table(int look,int tone) {
        int index=look*3+tone;
        if (tables[index]!=null) return tables[index];
        int[] out=new int[SIZE];
        boolean neg=look==NEG;
        int n=0;
        for (int b=0;b<=16;b++) for (int g=0;g<=16;g++) for (int r=0;r<=16;r++) {
            double R=r/16., G=g/16., B=b/16.;
            double l=.299*R+.587*G+.114*B;
            double max=Math.max(R,Math.max(G,B)), min=Math.min(R,Math.min(G,B));
            double chroma=max-min;
            double skin=ramp((R-G+.025)*7)*ramp((G-B+.035)*8)*(1-ramp((chroma-.38)*3));
            double leaf=ramp((G-R+.03)*4)*ramp((G-B+.035)*5);
            double blue=ramp((B-R)*3.2)*ramp((B-G+.14)*3);
            double shoulder=ramp((l-.63)/.37);
            double shadow=(1-ramp(l/.51))*(.25+.75*ramp(l/.13));
            double light=ramp((l-.45)/.37)*(1-shoulder*.83);
            double curve=l*(1-l)*(2*l-1)*((neg?.69:.47)+(tone-1)*.32);
            double toe=(neg?.036:.021)+(1-tone)*.009;
            double y=l+curve+toe*(1-l)*(1-l)-(.044+.016*(1-tone))*shoulder;
            y-=chroma*(neg?.044:.064)*(1-skin*.85)+blue*.044+leaf*.013;
            double sat=(neg?.97:.84)+skin*(neg?.015:.125)-leaf*.15-blue*.045-shoulder*.09;
            double red=y+(R-l)*sat + leaf*.086 - blue*.016
                    + (neg?.056:.032)*light - (neg?.049:.027)*shadow;
            double green=y+(G-l)*sat - leaf*.029 + blue*.018
                    + (neg?.014:.010)*light + (neg?.020:.005)*shadow;
            double navy=y+(B-l)*sat - leaf*.054 - blue*.032
                    - (neg?.056:.035)*light + (neg?.038:.044)*shadow;
            // Independent interpretations of soft portrait, low-contrast cinema
            // and silver-retention prints. All work on the ISP's rendered RGB.
            if (look>=PETAL) {
                boolean petal=look==PETAL, silver=look==SILVER;
                double contrast=(petal?.26:silver?.83:.14)+(tone-1)*.28;
                double lift=(petal?.032:silver?.012:.040)+(1-tone)*.010;
                double roll=(petal?.048:silver?.025:.081)+(1-tone)*.013;
                y=l+contrast*l*(1-l)*(2*l-1)+lift*(1-l)*(1-l)-roll*shoulder;
                if (petal) {
                    // Keep faces luminous and separate pinks from yellow-green.
                    y+=.038*light*skin;
                    sat=1.05-.16*skin-.16*shoulder-.12*leaf;
                    red=y+(R-l)*sat+.025*light+.056*leaf;
                    green=y+(G-l)*sat+.006*light-.011*shadow;
                    navy=y+(B-l)*sat+.042*skin-.016*light+.019*shadow;
                } else if (!silver) {
                    // Soft green-blue shadows and warm, gently desaturated lights.
                    sat=.74+.14*skin-.09*shoulder;
                    red=y+(R-l)*sat-.044*shadow+.042*light;
                    green=y+(G-l)*sat+.022*shadow+.013*light-.028*leaf;
                    navy=y+(B-l)*sat+.038*shadow-.048*light-.025*blue;
                } else {
                    // Mimic retained silver with dense shadows and cool neutrals.
                    sat=.47+.09*skin-.17*shoulder-.08*shadow;
                    y-=.052*chroma;
                    red=y+(R-l)*sat-.017*shadow;
                    green=y+(G-l)*sat+.008*shadow;
                    navy=y+(B-l)*sat+.032*shadow-.014*light;
                }
            }
            if (look<CHROME) {
                // Work in the rendered camera space. Apply contrast once to
                // brightness, then fit the color difference inside the gamut.
                double sourceL=l;
                double cyan=ramp((Math.min(B,G)-R)*5);
                double rose=ramp((R-G)*4)*ramp((B-G)*5);
                double warm=ramp((R-B)*4)*ramp((R-G+.035)*6);
                double density=ramp((chroma-.07)*2.4);
                double middle=4*l*(1-l);
                double dark=(1-ramp(l/.54))*ramp(l/.15);
                double high=ramp((l-.46)/.43)*(1-.72*shoulder);
                double skinBand=skin*ramp(chroma*10)*middle;
                double k,black,white,dr,dg,db;
                if (look==1) {
                    // Classic Chrome: dense blue, quieter greens and warm print whites.
                    k=.47; black=.021; white=.037;
                    sat=.79+.12*skinBand-.14*leaf+.035*blue;
                    dr=.025*high-.022*dark+.061*leaf;
                    dg=.012*high+.012*cyan-.014*leaf;
                    db=.032*dark-.031*high-.055*leaf-.016*blue;
                    l-=middle*(.036*blue+.034*density*(1-skinBand));
                } else if (look==2) {
                    // Classic Neg: cool low values, warm red crossover and a dense midrange.
                    k=.73; black=.041; white=.051;
                    sat=.94+.045*warm-.115*leaf-.06*blue;
                    dr=-.045*dark+.055*high+.044*leaf;
                    dg=.031*dark+.008*high-.031*warm;
                    db=.036*dark-.061*high-.044*leaf;
                    l-=.036*density*middle;
                } else if (look==3) {
                    // Nostalgic Neg: amber upper mids, less yellow at the paper white.
                    k=.31; black=.031; white=.054;
                    sat=.93-.10*skinBand-.08*leaf;
                    dr=.064*high+.021*middle+.03*leaf;
                    dg=.026*high+.009*dark;
                    db=.023*dark-.071*high-.03*warm;
                    l+=.021*skinBand;
                } else if (look==4) {
                    // Reala: low crossover, open faces and neutral light grays.
                    k=.22; black=.013; white=.028;
                    sat=.96-.12*skinBand-.07*leaf-.04*rose;
                    dr=.017*middle+.021*leaf;
                    dg=.008*middle;
                    db=.008*dark-.012*high+.018*skinBand;
                    l+=.032*skinBand;
                } else if (look==5) {
                    // Velvia: slide density without black speckling or blocked reds.
                    k=.57; black=.009; white=.019;
                    sat=1.23+.10*leaf+.065*blue-.22*skinBand-.18*density;
                    dr=.010*warm-.020*leaf-.013*cyan;
                    dg=.012*leaf-.015*rose+.009*cyan;
                    db=.014*blue-.038*leaf-.009*warm;
                    l-=middle*(.032*blue+.020*density*(1-skinBand));
                } else {
                    // 800T: cyan shadows, a cooler neutral axis and amber practical lights.
                    k=.41; black=.022; white=.044;
                    sat=.89+.09*warm-.13*leaf;
                    dr=-.056*dark+.042*high;
                    dg=.022*dark+.007*high;
                    db=.075*dark+.018*middle-.044*high;
                }
                l=unit(l);
                k+=(tone-1)*.24;
                y=l+k*l*(1-l)*(2*l-1)+(black+(1-tone)*.006)*(1-l)*(1-l)
                        -(white+(1-tone)*.012)*shoulder;
                // Restrict chroma in the toe where the sensor has least signal.
                sat*= (.66+.34*ramp(l/.23))*(1-.19*shoulder);
                red=y+(R-sourceL)*sat+dr;
                green=y+(G-sourceL)*sat+dg;
                navy=y+(B-sourceL)*sat+db;
                double top=Math.max(red,Math.max(green,navy))-y;
                double bottom=y-Math.min(red,Math.min(green,navy));
                double load=Math.max(top/Math.max(.001,1-y),bottom/Math.max(.001,y));
                double fit=load<=.78 ? 1 : (.78+.22*(load-.78)/(load-.56))/load;
                out[n++]=(rgb(y+(red-y)*fit)<<16)|(rgb(y+(green-y)*fit)<<8)|rgb(y+(navy-y)*fit);
                continue;
            }
            // Smoothly compress chroma before clipping a saturated channel.
            double peak=Math.max(red,Math.max(green,navy));
            double low=Math.min(red,Math.min(green,navy));
            double scale=1/(1+Math.max(0,peak-.94)*1.8+Math.max(0,.035-low)*1.35);
            out[n++]=(rgb(y+(red-y)*scale)<<16)|(rgb(y+(green-y)*scale)<<8)|rgb(y+(navy-y)*scale);
        }
        return tables[index]=out;
    }

    private static byte[] grain() {
        byte[] raw=new byte[65536], tile=new byte[65536];
        int seed=0x539fd2a;
        for (int i=0;i<raw.length;i++) {
            seed^=seed<<13; seed^=seed>>>17; seed^=seed<<5;
            raw[i]=(byte)(seed>>24);
        }
        for (int y=0;y<256;y++) for (int x=0;x<256;x++) {
            int sum=0;
            for(int v=-1;v<=1;v++) for(int u=-1;u<=1;u++)
                sum+=raw[(((y+v)&255)<<8)|((x+u)&255)]*(u==0?2:1)*(v==0?2:1);
            int i=y*256+x;
            tile[i]=(byte)Math.max(-127,Math.min(127,(sum+raw[i]*2+12)>>3));
        }
        return tile;
    }

    // Sort the three fractional coordinates. The corresponding four vertices
    // and non-negative barycentric weights are identical in native/film.h.
    static int sample(int[] lut,int r,int g,int b) {
        int i=(r>>4)+17*(g>>4)+289*(b>>4);
        int x=r&15,y=g&15,z=b&15,a=1,d=17,f=289;
        if (x<y) { int t=x;x=y;y=t; a=17;d=1; }
        if (y<z) { int t=y;y=z;z=t; f=d;d=289; }
        if (x<y) { int t=x;x=y;y=t; t=a;a=d;d=t; }
        int p=lut[i],q=lut[i+a],s=lut[i+307-f],t=lut[i+307];
        int rb=(p&0xff00ff)*(16-x)+(q&0xff00ff)*(x-y)+(s&0xff00ff)*(y-z)+(t&0xff00ff)*z;
        int gr=(p&0xff00)*(16-x)+(q&0xff00)*(x-y)+(s&0xff00)*(y-z)+(t&0xff00)*z;
        return (((rb+0x80008)>>4)&0xff00ff)|(((gr+0x800)>>4)&0xff00);
    }

    static void apply(int[] pixels,int w,int h,int start,int look,int grain,int tone,int[] push,int keep) {
        int[] lut=table(look,tone);
        int amp=(amplitude(look,grain)*15+7)/14;
        for(int y=start,i=0;y<start+h;y++) for(int x=0;x<w;x++,i++) {
            int p=pixels[i],r=(p>>16)&255,g=(p>>8)&255,b=p&255;
            if (push!=null) {
                r=push[r];g=push[g];b=push[b];
                int l=((77*r+150*g+29*b)>>8)*(256-keep);
                r=(r*keep+l)>>8;g=(g*keep+l)>>8;b=(b*keep+l)>>8;
            }
            int c=sample(lut,r,g,b);
            if (amp!=0) {
                r=c>>16;g=(c>>8)&255;b=c&255;
                int l=(77*r+150*g+29*b)>>8;
                int weight=(l*(255-l)+32)>>6;
                int delta=(noise[((y&255)<<8)|(x&255)]*amp*weight+32768)>>16;
                c=(clip(r+delta)<<16)|(clip(g+delta)<<8)|clip(b+delta);
            }
            pixels[i]=0xff000000|c;
        }
    }
}
