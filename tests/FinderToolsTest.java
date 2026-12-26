package com.ecam.gc100;

import java.util.Arrays;

public final class FinderToolsTest {
    private static void check(boolean valid) {
        if (!valid) throw new AssertionError();
    }

    public static void main(String[] args) {
        int[] ids={0,10,11,12,8,9,1,2,3,4,5,6,7};
        for (int mask=0;mask<8192;mask++) {
            int[] sorted=FinderTools.order(ids,mask);
            int n=0;
            for (int id:ids) if ((mask & (1<<id))!=0) check(sorted[n++]==id);
            check(n==Integer.bitCount(mask));
            for (int id:ids) if ((mask & (1<<id))==0) check(sorted[n++]==id);
        }
        check(Arrays.equals(ids,FinderTools.order(ids,0)));
        check(FinderTools.gesture(12,-12,180)==FinderTools.TAP);
        check(FinderTools.gesture(-200,20,300)==FinderTools.SWAP);
        check(FinderTools.gesture(215,25,300)==FinderTools.SWAP);
        check(FinderTools.gesture(220,0,700)==FinderTools.IGNORE);
        check(FinderTools.gesture(210,181,290)==FinderTools.IGNORE);
        check(FinderTools.gesture(12,160,280)==FinderTools.CLEAN);
        check(FinderTools.gesture(-12,-160,280)==FinderTools.FILM);
        for (int x=0;x<=1196;x+=4) for (int y=0;y<=720;y+=4) {
            FinderTools.Loupe g=new FinderTools.Loupe(118,0,960,720,x,y,null);
            check(g.left>=118 && g.left+g.W<=1078 && g.top>=0 && g.top+g.H<=720);
            check(g.u>=0 && g.v>=0 && g.u+g.du<=1.000001 && g.v+g.dv<=1.000001);
            check(Math.abs(g.sourceX-118-g.u*960)<.001);
            check(Math.abs(g.sourceY-(1-g.v-g.dv)*720)<.001);
            check(g.sourceX+104<=g.left || g.sourceX>=g.left+g.W);
        }
        FinderTools.Loupe a=new FinderTools.Loupe(118,0,960,720,540,360,null);
        FinderTools.Loupe b=new FinderTools.Loupe(118,0,960,720,610,360,a);
        check(a.onRight && b.onRight && b.sourceX==558 && b.sourceY==321);
        // Touch shutter: only when on, in a still mode, and inside the 4:3 picture.
        check(FinderTools.shoots(true,true,118,0,118,0,960,720));
        check(FinderTools.shoots(true,true,1077,719,118,0,960,720));
        check(!FinderTools.shoots(true,true,1078,300,118,0,960,720));
        check(!FinderTools.shoots(true,true,60,300,118,0,960,720));
        check(!FinderTools.shoots(false,true,600,300,118,0,960,720));
        check(!FinderTools.shoots(true,false,600,300,118,0,960,720));
        check(FinderTools.centered(.5f,.5f) && !FinderTools.centered(.5f,.55f) && !FinderTools.centered(.1f,.5f));
        // A horizon turned clockwise is set right by a counterclockwise turn. Level and upside down stay.
        check(FinderTools.uprightTurn(90,true)==-1 && FinderTools.uprightTurn(-88,true)==1);
        check(FinderTools.uprightTurn(4,true)==0 && FinderTools.uprightTurn(179,true)==0);
        check(FinderTools.uprightTurn(90,false)==0);
        for (int r=0;r<4;r++) {
            // Turning the picture by the answer must bring the horizon level, for every display rotation.
            for (int k=-1;k<=1;k+=2) {
                double level=new double[]{Math.PI/2,0,-Math.PI/2,Math.PI}[r],at=level+k*Math.PI/2;
                float deg=Horizon.canvasDegrees((float)(9.8*Math.cos(at)),(float)(9.8*Math.sin(at)),0,r);
                check(Math.abs(Math.abs(deg)-90)<.1 && Math.abs(deg+90*FinderTools.uprightTurn(deg,true))<.1);
            }
        }
        System.out.println("PASS 8192 pin sets, gestures, loupe mapping, edge clamps, touch shutter and upright turns");
    }
}
