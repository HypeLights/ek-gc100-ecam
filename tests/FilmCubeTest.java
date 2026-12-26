package com.ecam.gc100;

import java.util.Arrays;
import java.util.Random;

public class FilmCubeTest {
    static void check(boolean yes) { if(!yes) throw new AssertionError(); }
    static int exact(int[] table,int r,int g,int b) {
        int[] steps={1,17,289}, frac={r%16,g%16,b%16};
        int base=r/16+g/16*17+b/16*289;
        int result=0;
        for(int channel=0;channel<24;channel+=8) {
            int sum=0;
            for(int slice=0;slice<16;slice++) {
                int j=base;
                for(int i=0;i<3;i++) if (frac[i]>slice) j+=steps[i];
                sum+=(table[j]>>channel)&255;
            }
            result|=((sum+8)/16)<<channel;
        }
        return result;
    }

    public static void main(String[] args) {
        Random random=new Random(110);
        check(!FilmCube.uses(0) && !FilmCube.uses(6) && !FilmCube.uses(FilmCube.SILVER+1));
        int profiles=0;
        for(int look=1;look<=FilmCube.SILVER;look++) for(int tone=0;tone<=2;tone++) {
            if (look==6) continue;
            profiles++;
            check(FilmCube.uses(look));
            int[] lut=FilmCube.table(look,tone);
            check(lut.length==4913 && lut==FilmCube.table(look,tone));
            if(tone>0) check(!Arrays.equals(lut,FilmCube.table(look,tone-1)));
            for(int prevLook=1;prevLook<look;prevLook++) if (FilmCube.uses(prevLook))
                check(!Arrays.equals(lut,FilmCube.table(prevLook,tone)));
            for(int i=0;i<65536;i++) {
                int r=random.nextInt(256),g=random.nextInt(256),b=random.nextInt(256);
                check(FilmCube.sample(lut,r,g,b)==exact(lut,r,g,b));
            }
            int prev=-1;
            for(int i=0;i<256;i++) {
                int c=FilmCube.sample(lut,i,i,i);
                int y=(77*(c>>16)+150*((c>>8)&255)+29*(c&255))>>8;
                check(y>=prev-1 && y-prev<15);
                prev=y;
            }
            int[] chart={0x161616,0x808080,0xfffaf4,0xb97f67,0x568a45,0x548bcf};
            System.out.printf("look %d tone %d",look,tone);
            FilmCube.apply(chart,6,1,0,look,0,tone,null,256);
            for(int c:chart) System.out.printf(" %06x",c&0xffffff);
            System.out.println();
            int[] image=new int[256*288];
            Arrays.fill(image,0xff878787);
            int[] copy=image.clone();
            FilmCube.apply(image,256,288,0,look,2,tone,null,256);
            for(int y=0;y<288;y+=144) {
                int[] part=Arrays.copyOfRange(copy,256*y,256*(y+144));
                FilmCube.apply(part,256,144,y,look,2,tone,null,256);
                for(int i=0;i<part.length;i++) check(part[i]==image[256*y+i]);
            }
        }
        double avg=0,var=0,cov=0;
        byte[] noise=FilmCube.noise;
        for(int i=0;i<noise.length;i++) {
            avg+=noise[i];var+=noise[i]*noise[i];cov+=noise[i]*noise[(i+1)&65535];
        }
        System.out.printf("Grain mean %.3f, 1px correlation %.3f%n",avg/65536,cov/var);
        check(Math.abs(avg/65536)<2 && cov/var>.3 && cov/var<.9);
        check(profiles==33);
        System.out.println("PASS "+profiles*65536+" interpolations, "+profiles+" tone ramps, continuous grain across 144-row tiles");
    }
}
