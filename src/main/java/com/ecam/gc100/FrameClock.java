package com.ecam.gc100;

/**
 * Predicts the sensor's frame edges from the times the kernel received the last frames. The
 * viewfinder runs at 30 fps, or slower when the exposure needs it.
 * No Android calls, so the host tests cover it.
 */
final class FrameClock {
    /** 30 fps, measured from the camera interface's hardware interrupts. */
    static final long FRAME_NS=33333500L;
    private static final long NEAR_NS=1500000, SHORTEST_NS=20000000, LONGEST_NS=150000000;
    private static final int KEEP=8, AVERAGE=4;
    private final long[] stamps=new long[KEEP];
    private int count;

    synchronized void add(long stamp) {
        if (stamp==0 || count>0 && stamp<=stamps[(count-1)%KEEP]) return;
        stamps[count++%KEEP]=stamp;
    }

    /** Frames seen from this time on. An exposure change can move the cycle, so older ones do not count. */
    synchronized int since(long from) {
        int n=0;
        while (n<Math.min(count,KEEP) && stamps[(count-1-n)%KEEP]>=from) n++;
        return n;
    }

    /** When the newest frame arrived, or 0. */
    synchronized long newest() { return count==0 ? 0 : stamps[(count-1)%KEEP]; }

    private long gap(int back) { return stamps[(count-1-back)%KEEP]-stamps[(count-2-back)%KEEP]; }
    private static boolean normal(long gap) {
        long frames=Math.round((double)gap/FRAME_NS);
        return frames>0 && Math.abs(gap-frames*FRAME_NS)<NEAR_NS;
    }

    /**
     * True once the last three frames are evenly spaced, at 30 fps or slower. A new exposure or
     * frame rate shifts the rhythm once, about 0.1 s later, so a single good gap proves nothing.
     */
    synchronized boolean steady(long from) {
        if (since(from)<3) return false;
        if (normal(gap(0)) && normal(gap(1))) return true;
        return gap(0)>SHORTEST_NS && gap(0)<LONGEST_NS && Math.abs(gap(0)-gap(1))<NEAR_NS;
    }

    /** Time between frames. A missed interrupt makes a gap of several whole frames. */
    synchronized long period(long from) {
        return since(from)<2 || normal(gap(0)) || !steady(from) ? FRAME_NS : gap(0);
    }

    /** First frame edge after a time, or 0 without any frame since from. */
    synchronized long next(long after,long from) {
        if (since(from)==0) return 0;
        long newest=stamps[(count-1)%KEEP],period=period(from),edge=newest;
        if (period==FRAME_NS) {
            // Average how far every recent frame is from the steady rhythm.
            long sum=0;
            int n=Math.min(since(from),AVERAGE);
            for (int i=1;i<n;i++) {
                if (!normal(gap(i-1))) { n=i; break; } // The rhythm was another one before that.
                long gap=newest-stamps[(count-1-i)%KEEP],frames=Math.round((double)gap/FRAME_NS);
                sum+=frames*FRAME_NS-gap;
            }
            edge+=sum/n;
        }
        return after<edge ? edge : edge+((after-edge)/period+1)*period;
    }

    /** How long to wait for a moment that is well inside a frame, or 0 if it is one now. */
    long untilBetween(long now,long from,long after,long before) {
        long next=next(now,from);
        if (next==0) return 0;
        long period=period(from),into=period-(next-now);
        return into<after ? after-into : next-now<before ? next-now+after : 0;
    }

    /** Gaps between the last frames in hundredths of a millisecond, oldest first, for the log. */
    synchronized String gaps(long from) {
        StringBuilder b=new StringBuilder();
        for (int i=since(from);i>1;i--) b.append((stamps[(count-i+1)%KEEP]-stamps[(count-i)%KEEP])/10000).append(' ');
        return b.toString().trim();
    }
}
