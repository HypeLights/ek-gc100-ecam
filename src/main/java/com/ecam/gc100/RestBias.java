package com.ecam.gc100;

/**
 * Learns what the gyroscope reads at rest. The GC100's shows about 2 degrees per second while
 * lying still, so an uncorrected reading never looks steady. Hand tremor varies far more than
 * sensor noise, so only a second of nearly constant readings counts as rest.
 * No Android calls, so the host tests cover it.
 */
final class RestBias {
    static final int REST_SAMPLES=100;
    private static final float MAX_OFFSET=5f, QUIET_SPREAD=0.9f;
    private final float[] mean=new float[3], bias=new float[3];
    private float spread=10f;
    private int quiet;

    /** @return the turning rate without the resting offset. All values in degrees per second. */
    float rate(float x,float y,float z) {
        float[] v={x,y,z};
        float off=0;
        for (int i=0;i<3;i++) {
            float d=v[i]-mean[i];
            mean[i]+=0.05f*d;
            off+=d*d;
        }
        spread+=0.05f*((float)Math.sqrt(off)-spread);
        boolean small=Math.abs(mean[0])<MAX_OFFSET && Math.abs(mean[1])<MAX_OFFSET && Math.abs(mean[2])<MAX_OFFSET;
        quiet=small && spread<QUIET_SPREAD ? quiet+1 : 0;
        if (quiet>=REST_SAMPLES) System.arraycopy(mean,0,bias,0,3);
        float sum=0;
        for (int i=0;i<3;i++) sum+=(v[i]-bias[i])*(v[i]-bias[i]);
        return (float)Math.sqrt(sum);
    }

    boolean known() { return bias[0]!=0 || bias[1]!=0 || bias[2]!=0; }
}
