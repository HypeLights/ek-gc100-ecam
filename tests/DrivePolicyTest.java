package com.ecam.gc100;

public class DrivePolicyTest {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        check(DrivePolicy.LABELS.length==3);
        // Fast drives work down to 1/15 s. Quality never uses the burst pipeline.
        for (int d:new int[]{DrivePolicy.QUICK,DrivePolicy.BURST}) {
            for (double t:new double[]{1/8000.0,1/125.0,1/30.0,1/15.0}) check(DrivePolicy.useBurst(d,t));
            for (double t:new double[]{0,1/13.0,1/4.0,1}) check(!DrivePolicy.useBurst(d,t));
            check(DrivePolicy.dimDenominator(d,true,1/20.0)==30 && DrivePolicy.dimDenominator(d,true,1/15.0)==30);
            check(DrivePolicy.dimDenominator(d,true,1/13.0)==25 && DrivePolicy.dimDenominator(d,true,1/10.0)==20 && DrivePolicy.dimDenominator(d,true,1/8.0)==15);
            for (double t:new double[]{1/30.0,1/125.0,1/6.0,1}) check(DrivePolicy.dimDenominator(d,true,t)==0);
            check(DrivePolicy.dimDenominator(d,false,1/13.0)==0);
        }
        for (double t:new double[]{1/8000.0,1/60.0,1}) check(!DrivePolicy.useBurst(DrivePolicy.QUALITY,t));
        check(DrivePolicy.dimDenominator(DrivePolicy.QUALITY,true,1/13.0)==0);
        check(DrivePolicy.quickFrames(true)==1 && DrivePolicy.quickFrames(false)==3);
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
        check(DrivePolicy.QUICK_FRAMES==3);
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
        System.out.println("PASS drive selection, burst file names, repeated frame, first frame exposure and focus memory");
    }
}
