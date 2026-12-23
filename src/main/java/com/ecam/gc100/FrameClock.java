package com.ecam.gc100;

/**
 * Finds the sensor's frame edges from viewfinder timestamps. Software delays can make a
 * timestamp late but never early, so the earliest one within the frame cycle is the best.
 * No Android calls, so the host tests cover it.
 */
final class FrameClock {
    /** 30 fps viewfinder, measured from the camera interface's hardware interrupts. */
    static final long FRAME_NS=33333500L;
    private static final int KEEP=8;
    private final long[] stamps=new long[KEEP];
    private int count;

    synchronized void add(long stamp) {
        if (count>0 && stamp==stamps[(count-1)%KEEP]) return;
        stamps[count++%KEEP]=stamp;
    }

    /** Timestamps kept from this time on. An exposure change can move the cycle, so older ones do not count. */
    synchronized int since(long from) {
        int n=0;
        while (n<Math.min(count,KEEP) && stamps[(count-1-n)%KEEP]>=from) n++;
        return n;
    }

    /** Estimated time of the frame edge near the newest timestamp, or 0 without any. */
    synchronized long edge(long from) {
        int usable=since(from);
        if (usable==0) return 0;
        long newest=stamps[(count-1)%KEEP],best=0;
        for (int i=1;i<=usable;i++) {
            long age=newest-stamps[(count-i)%KEEP];
            long off=(age+FRAME_NS/2)%FRAME_NS-FRAME_NS/2; // How much later in the cycle the newest one is.
            best=Math.max(best,off);
        }
        return newest-best;
    }

    /** Gaps between the kept timestamps in hundredths of a millisecond, oldest first, for the log. */
    synchronized String gaps(long from) {
        StringBuilder b=new StringBuilder();
        for (int i=since(from);i>1;i--) b.append((stamps[(count-i+1)%KEEP]-stamps[(count-i)%KEEP])/10000).append(' ');
        return b.toString().trim();
    }

    /** First frame edge after a time, or 0 without timestamps. */
    long next(long after,long from) {
        long edge=edge(from);
        if (edge==0) return 0;
        long frames=(after-edge)/FRAME_NS;
        if (after<edge) frames--;
        return edge+(frames+1)*FRAME_NS;
    }
}
