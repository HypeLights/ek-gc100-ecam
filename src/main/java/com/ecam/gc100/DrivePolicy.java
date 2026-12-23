package com.ecam.gc100;

/** Pure decisions for the shutter drive. No Android or camera calls, so the host tests cover it. */
final class DrivePolicy {
    static final int QUICK=0, QUALITY=1, BURST=2;
    static final String[] LABELS={"Quick","Quality","Burst"};
    static final int BURST_FRAMES=12;
    /** Quick needs the third frame to judge the first. See firstFrameGood. */
    static final int QUICK_FRAMES=3;
    /** The ISP takes up a new exposure lock within about 100 ms. */
    static final int SETTLE_FRAMES=2;
    static final long SETTLE_MS=110, SETTLE_MAX_MS=500;
    private static final long FOCUS_MEMORY_MS=6000;

    /** The burst pipeline cannot expose for longer than one slow viewfinder frame. */
    static final int SLOWEST_DENOMINATOR=15;
    /** Darker automatic scenes need Quality. */
    static final double DARKEST_AUTO=1.0/8;

    static boolean useBurst(int drive,double seconds) {
        return drive!=QUALITY && seconds>0 && seconds<=1.0/SLOWEST_DENOMINATOR+1e-6;
    }

    /**
     * Shutter denominator for a dim automatic scene, or 0 to keep the planned one. The first burst
     * frame has either the locked exposure or the viewfinder's own, which is 0.7 stops below the
     * planned one. Locking close to the viewfinder's makes both look alike, and 1/30 s is quicker.
     * Leaving the exposure unlocked is no option: the ISP's automatic burst exposure is far too dark.
     */
    static int dimDenominator(int drive,boolean auto,double seconds) {
        if (drive==QUALITY || !auto || seconds<=1.0/30+1e-6 || seconds>DARKEST_AUTO+1e-6) return 0;
        double wanted=2/seconds; // One stop below the plan, 0.3 below the viewfinder.
        return wanted>=27.5 ? 30 : wanted>=22.5 ? 25 : wanted>=17.5 ? 20 : SLOWEST_DENOMINATOR;
    }

    /**
     * With automatic exposure both possible first frames suit the scene, so one frame is enough
     * and the live view comes back sooner. Manual settings can be far from the viewfinder's, so
     * they need the third frame. See firstFrameGood.
     */
    static int quickFrames(boolean auto) { return auto ? 1 : QUICK_FRAMES; }

    /** True once a new exposure lock applies. The viewfinder fades more slowly, but the burst does not follow it. */
    static boolean settled(int frames,long elapsedMs) {
        return elapsedMs>=SETTLE_MAX_MS || elapsedMs>=SETTLE_MS && frames>=SETTLE_FRAMES;
    }

    /** Denominator of a shutter label such as 1/60, or 1 for a second and longer. */
    static int denominator(String label) {
        if (label==null || !label.startsWith("1/")) return 1;
        try { return Integer.parseInt(label.substring(2)); } catch (NumberFormatException e) { return 1; }
    }

    /** HAL names are date_time_N.JPG, counting from 1. Returns 0 for anything else. */
    static int frameIndex(String name) {
        if (name==null) return 0;
        int dot=name.lastIndexOf('.'),bar=name.lastIndexOf('_');
        if (bar<0 || dot<=bar+1 || !name.substring(dot).equalsIgnoreCase(".jpg")) return 0;
        int value=0;
        for (int i=bar+1;i<dot;i++) {
            char c=name.charAt(i);
            if (c<'0' || c>'9' || value>99) return 0;
            value=value*10+c-'0';
        }
        return value;
    }

    /** The ISP delivers its first exposure twice. The repeat can also be torn by an exposure change. */
    static boolean keepFrame(int index) { return index==1 || index>2; }

    /**
     * A start that reaches the ISP late in a sensor frame gets about three times too much light in
     * its first picture, at any shutter speed or ISO. QuickBurst times the start to avoid it. This
     * checks the result: the third picture is always back to normal, so the first is good only if
     * it is not clearly brighter. Values are mean levels, 0 to 255.
     */
    static boolean firstFrameGood(double first,double settled) { return first<=settled*1.10+2; }

    /** Reuse a recent focus while the camera has stayed still at the same focal length. */
    static boolean focusStillGood(long now,long focusedAt,int focusedZoom,int zoom,long lastMotion,boolean sensing) {
        return sensing && focusedAt>0 && now>=focusedAt && now-focusedAt<=FOCUS_MEMORY_MS
                && focusedZoom==zoom && lastMotion<focusedAt;
    }
}
