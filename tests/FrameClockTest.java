package com.ecam.gc100;

public final class FrameClockTest {
    private static final long F=FrameClock.FRAME_NS, MS=1000000;
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    static boolean near(long a,long b) { return Math.abs(a-b)<MS/2; }

    public static void main(String[] args) {
        FrameClock c=new FrameClock();
        check(c.next(5*MS,0)==0 && c.since(0)==0 && c.period(0)==F && c.newest()==0);
        long base=1000*MS;
        c.add(base);
        check(c.since(0)==1 && near(c.next(base+5*MS,0),base+F) && near(c.next(base+F+MS,0),base+2*F));
        check(c.next(base-MS,0)==base && c.next(base+MS,base+1)==0);
        // Ordinary jitter keeps the known rate. A repeated or older stamp changes nothing.
        c.add(base+F+MS/4); c.add(base+F+MS/4); c.add(base);
        check(c.since(0)==2 && c.period(0)==F && c.gaps(0).equals("3358") && c.newest()==base+F+MS/4);
        check(!c.steady(0)); // One good gap proves nothing.
        c.add(base+2*F);
        check(c.steady(0) && !c.steady(base+F));
        // A missed frame is still 30 fps.
        c.add(base+4*F);
        check(c.steady(0) && c.period(0)==F && near(c.next(base+4*F+6*MS,0),base+5*F));
        // A long exposure slows the viewfinder, and the prediction follows.
        c.add(base+4*F+50*MS);
        check(!c.steady(0) && c.period(0)==F);
        c.add(base+4*F+100*MS);
        check(c.steady(0));
        check(c.period(0)==50*MS && near(c.next(base+4*F+106*MS,0),base+4*F+150*MS) && near(c.next(base+4*F+260*MS,0),base+4*F+300*MS));
        // A shifted rhythm counts from the shift on, without the frames before it.
        FrameClock d=new FrameClock();
        for (int i=0;i<4;i++) d.add(base+i*F);
        long moved=base+3*F+42*MS;
        d.add(moved); check(!d.steady(0));
        d.add(moved+F); check(!d.steady(0));
        d.add(moved+2*F); check(d.steady(0) && near(d.next(moved+2*F+MS,0),moved+3*F));
        // Nonsense falls back to 30 fps. Only recent frames count.
        c.add(base+4*F+110*MS);
        check(!c.steady(0));
        check(c.period(0)==F && c.since(base+4*F+100*MS)==2);
        for (int i=1;i<30;i++) c.add(base+10*F+i*F);
        check(c.since(0)==8 && c.period(0)==F);
        long at=base+39*F; // The newest frame.
        check(near(c.untilBetween(at+MS,0,4*MS,7*MS),3*MS) && c.untilBetween(at+10*MS,0,4*MS,7*MS)==0);
        check(near(c.untilBetween(at+F-3*MS,0,4*MS,7*MS),7*MS) && c.untilBetween(at,at+1,4*MS,7*MS)==0);
        System.out.println("PASS frame clock with jitter, missed frames and a slow viewfinder");
    }
}
