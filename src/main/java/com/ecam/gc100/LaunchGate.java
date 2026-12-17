package com.ecam.gc100;

/** One request per physical squeeze. Both detents can reach Android as separate keys. */
final class LaunchGate {
    static final int FOCUS=528, CAMERA=544;
    private boolean focus, full, launching;
    private long pending=-10000;

    // Android can defer background launches for several seconds just after Home.
    synchronized boolean begin(long now) {
        if (now-pending<6500) return false;
        pending=now;
        return true;
    }

    synchronized boolean waiting(long request) { return pending==request; }
    synchronized void complete() { pending=-10000; }
    private long started=-10000;
    private long released=-10000;

    synchronized boolean key(int code, int value, long now, boolean inApp) {
        if ((code!=FOCUS && code!=CAMERA) || (value!=0 && value!=1)) return false;
        boolean held=focus || full;
        if (code==FOCUS) focus=value==1;
        else full=value==1;
        if (!focus && !full) {
            if (launching) released=now;
            launching=false;
        }
        if (value!=1 || held || inApp) return false;
        launching=true;
        started=now;
        return true;
    }

    // A release can reach the reader before Android delivers its queued down event.
    synchronized boolean launchKey(long downTime, long now) {
        return now-started<5000 && (launching || downTime<=released);
    }

    synchronized void clear() {
        focus=full=launching=false;
        started=released=-10000;
    }

    static boolean stockAllowed(boolean enabled, boolean booted, boolean ready, boolean foreground) {
        return enabled && booted && ready && !foreground;
    }
}
