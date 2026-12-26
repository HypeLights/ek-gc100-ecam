package com.ecam.gc100;

public class DrivePolicyTest {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        check(DrivePolicy.LABELS.length==3);
        // Fast drives work down to 1/15 s. Quality never uses the burst pipeline.
        for (int d:new int[]{DrivePolicy.QUICK,DrivePolicy.BURST}) {
            for (double t:new double[]{1/8000.0,1/125.0,1/30.0,1/15.0}) check(DrivePolicy.useBurst(d,t));
            for (double t:new double[]{0,1/13.0,1/4.0,1}) check(!DrivePolicy.useBurst(d,t));
            for (double t:new double[]{1/28.0,1/20.0,1/13.0,1/8.0}) check(DrivePolicy.dim(d,true,t) && !DrivePolicy.dim(d,false,t));
            for (double t:new double[]{1/30.0,1/125.0,1/6.0,1}) check(!DrivePolicy.dim(d,true,t));
        }
        for (double t:new double[]{1/8000.0,1/60.0,1}) check(!DrivePolicy.useBurst(DrivePolicy.QUALITY,t));
        check(!DrivePolicy.dim(DrivePolicy.QUALITY,true,1/13.0));
        check(DrivePolicy.quickFrames(1/15.0)==1 && DrivePolicy.quickFrames(1/1000.0)==1 && DrivePolicy.quickFrames(1/1250.0)==3);
        // Too much light is found against the viewfinder. Dark scenes and far-off manual settings are left alone.
        check(DrivePolicy.excess(.2,.21,0)==1 && DrivePolicy.excess(.2,.15,-.4)==1 && DrivePolicy.excess(.2,.30,.5)==1);
        check(Math.abs(DrivePolicy.excess(.1,.22,0)-2.2)<.01 && DrivePolicy.excess(.1,.5,0)==3);
        check(DrivePolicy.excess(.001,.1,0)==1 && DrivePolicy.excess(.1,.4,2)==1 && DrivePolicy.excess(.1,0,0)==1);
        check(DrivePolicy.denominator("1/60")==60 && DrivePolicy.denominator("1/2000")==2000);
        for (String slow:new String[]{null,"AUTO","0.5\"","1\"","16\"","1/x"}) check(DrivePolicy.denominator(slow)==1);
        // File names written by the HAL.
        check(DrivePolicy.frameIndex("20261223_151012_1.JPG")==1);
        check(DrivePolicy.frameIndex("20261223_151012_12.jpg")==12);
        for (String bad:new String[]{null,"","IMG.JPG","20261223_.JPG","a_1x.JPG","20261223_1.png","_99999999999.JPG"})
            check(DrivePolicy.frameIndex(bad)==0);
        // The second frame is always the repeat.
        check(DrivePolicy.keepFrame(1) && !DrivePolicy.keepFrame(2) && DrivePolicy.keepFrame(3) && !DrivePolicy.keepFrame(0));
        // Measured pairs: normal starts, then starts with too much gain, from dark to nearly white.
        for (double[] v:new double[][]{{5.9,5.0},{7.5,7.8},{30,28},{36,34},{20.6,20.5},{200,198}}) check(DrivePolicy.firstFrameGood(v[0],v[1]));
        for (double[] v:new double[][]{{7.6,1.8},{14.8,6.7},{38.7,19.7},{54,31},{12,5.5},{250,220}}) check(!DrivePolicy.firstFrameGood(v[0],v[1]));
        check(DrivePolicy.CHECKED_FRAMES==3);
        // At least 110 ms and two frames, never more than half a second.
        check(!DrivePolicy.settled(3,100) && DrivePolicy.settled(3,110) && !DrivePolicy.settled(1,125));
        check(DrivePolicy.settled(2,250) && !DrivePolicy.settled(1,490) && DrivePolicy.settled(0,500));
        // Focus memory ends with motion, zoom, age, or a missing sensor.
        check(DrivePolicy.focusStillGood(5000,4000,3,3,3500,true));
        check(!DrivePolicy.focusStillGood(5000,4000,3,3,4500,true));
        check(!DrivePolicy.focusStillGood(5000,4000,3,4,3500,true));
        check(!DrivePolicy.focusStillGood(11000,4000,3,3,3500,true));
        check(!DrivePolicy.focusStillGood(5000,4000,3,3,3500,false));
        check(!DrivePolicy.focusStillGood(5000,0,3,3,0,true));
        // Ahead of a press: once after the camera or the lens comes to rest, not while either moves.
        check(DrivePolicy.focusAhead(5000,0,0,3,0,4000,true));
        check(!DrivePolicy.focusAhead(5000,0,0,3,0,4800,true) && !DrivePolicy.focusAhead(5000,0,0,3,4800,4000,true));
        check(!DrivePolicy.focusAhead(9000,4500,3,3,1000,4000,true)); // Already done for this view, good or bad.
        check(DrivePolicy.focusAhead(9000,4500,3,3,1000,6000,true) && DrivePolicy.focusAhead(9000,4500,3,4,1000,4000,true));
        check(DrivePolicy.focusAhead(9000,4500,3,3,6000,4000,true) && !DrivePolicy.focusAhead(5000,0,0,3,0,4000,false));
        System.out.println("PASS drive selection, burst file names, repeated frame, first frame exposure and focus memory");
    }
}
