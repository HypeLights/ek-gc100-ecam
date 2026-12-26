package com.ecam.gc100;

/** Pure decisions for the shutter drive. No Android or camera calls, so the host tests cover it. */
final class DrivePolicy {
    static final int QUICK=0, QUALITY=1, BURST=2;
    static final String[] LABELS={"Quick","Quality","Burst"};
    static final int BURST_FRAMES=12;
    /** Frames when the first needs checking: the third judges it. See firstFrameGood. */
    static final int CHECKED_FRAMES=3;
    /** Up to this speed the timed start is right 97 times in 100. See QuickBurst. */
    private static final double FASTEST_SURE=1.0/1000;
    /** The ISP takes up a new exposure lock within about 100 ms. */
    static final int SETTLE_FRAMES=2;
    static final long SETTLE_MS=110, SETTLE_MAX_MS=500;
    private static final long FOCUS_MEMORY_MS=6000;
    /** How long the camera must be still, and the lens stopped, before it focuses ahead of a press. */
    static final long FOCUS_STILL_MS=300;

    /** The burst pipeline cannot expose for longer than one slow viewfinder frame. */
    static final int SLOWEST_DENOMINATOR=15;
    /** Darker automatic scenes need Quality. */
    static final double DARKEST_AUTO=1.0/8;

    static boolean useBurst(int drive,double seconds) {
        return drive!=QUALITY && seconds>0 && seconds<=1.0/SLOWEST_DENOMINATOR+1e-6;
    }

    /** Automatic exposures between 1/30 and 1/8 s, which Plan.dim adapts to a burst. */
    static boolean dim(int drive,boolean auto,double seconds) {
        return drive!=QUALITY && auto && seconds>1.0/30+1e-6 && seconds<=DARKEST_AUTO+1e-6;
    }

    /** One frame brings the live view back sooner. Very fast speeds need the third as a check. */
    static int quickFrames(double seconds) { return seconds>=FASTEST_SURE-1e-9 ? 1 : CHECKED_FRAMES; }

    /**
     * How much brighter a photo is than planned, judged by its first small picture against the
     * viewfinder just before. A start that missed its moment gives more than twice the light.
     * Levels are linear averages, 0 to 1. @return the factor, or 1 when nothing is clearly wrong.
     */
    static double excess(double finder,double photo,double errorEv) {
        if (finder<.002 || photo<=0 || Math.abs(errorEv)>1.5) return 1;
        double factor=photo/(finder*Math.pow(2,errorEv));
        return factor>1.75 && factor<8 ? Math.min(factor,3) : 1;
    }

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
     * A start that reaches the ISP at the wrong point of a sensor frame gets 2.2 times too much light
     * in its first picture. QuickBurst times the start to avoid it. This
     * checks the result: the third picture is always back to normal, so the first is good only if
     * it is not clearly brighter. Values are mean levels, 0 to 255.
     */
    static boolean firstFrameGood(double first,double settled) { return first<=settled*1.10+2; }

    /**
     * Focus ahead of the press once per composition: after the lens stops or the camera comes to
     * rest, never while it moves and never again until it has moved.
     */
    static boolean focusAhead(long now,long triedAt,int triedZoom,int zoom,long zoomMovedAt,long lastMotion,boolean sensing) {
        if (!sensing || now-lastMotion<FOCUS_STILL_MS || now-zoomMovedAt<FOCUS_STILL_MS) return false;
        return triedAt==0 || triedZoom!=zoom || lastMotion>triedAt || zoomMovedAt>triedAt;
    }

    /** Reuse a recent focus while the camera has stayed still at the same focal length. */
    static boolean focusStillGood(long now,long focusedAt,int focusedZoom,int zoom,long lastMotion,boolean sensing) {
        return sensing && focusedAt>0 && now>=focusedAt && now-focusedAt<=FOCUS_MEMORY_MS
                && focusedZoom==zoom && lastMotion<focusedAt;
    }
}
