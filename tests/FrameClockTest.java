package com.ecam.gc100;

public class FrameClockTest {
    static final long F=FrameClock.FRAME_NS;
    static void near(long got,long want,long limit) { if (Math.abs(got-want)>limit) throw new AssertionError(got-want); }
    public static void main(String[] args) {
        FrameClock c=new FrameClock();
        if (c.edge(0)!=0 || c.since(0)!=0) throw new AssertionError();
        long start=80662000000000L;
        // Late timestamps do not move the edge. One of the last eight is on time.
        long[] late={0,2100000,900000,4000000,300000,7000000,1500000,3000000,2500000,5000000};
        for (int i=0;i<late.length;i++) c.add(start+i*F+late[i]);
        near(c.edge(0),start+9*F,300001);
        near(c.next(start+9*F+10000000,0),start+10*F,300001);
        near(c.next(start+11*F+1000000,0),start+12*F,300001);
        // The same frame twice counts once.
        int n=c.since(0); c.add(start+9*F+5000000); if (c.since(0)!=n) throw new AssertionError();
        // Only timestamps after an exposure change count.
        near(c.edge(start+9*F),start+9*F+5000000,0);
        if (c.since(start+7*F)!=3 || c.next(0,start+20*F)!=0) throw new AssertionError();
        c=new FrameClock();
        c.add(start); c.add(start); if (c.since(0)!=1) throw new AssertionError();
        near(c.edge(0),start,0);
        // A dropped frame keeps the cycle.
        c.add(start+3*F+1200000); near(c.edge(0),start+3*F,1);
        System.out.println("PASS frame clock with late, repeated and dropped timestamps");
    }
}
