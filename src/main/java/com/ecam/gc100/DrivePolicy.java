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

    /**
     * The burst pipeline skips the still pipeline's slow noise reduction and cannot
     * expose for longer than a preview frame. Quick uses it only with enough light.
     */
    static boolean useBurst(int drive,double seconds,int hardwareIso,boolean digitalGain) {
        if (drive==QUALITY || seconds<=0) return false;
        if (drive==BURST) return seconds<=1.0/15+1e-6;
        return seconds<=1.0/30+1e-6 && hardwareIso<=800 && !digitalGain;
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
