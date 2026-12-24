package com.ecam.gc100;

import java.util.Random;

public class RestBiasTest {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        Random r=new Random(7);
        RestBias b=new RestBias();
        // At rest with the measured offset and noise. The camera's trigger smooths like this.
        float smooth=0;
        for (int i=0;i<400;i++) smooth=smooth*.35f+.65f*b.rate(-1.8f+.35f*(float)r.nextGaussian(),.6f+.35f*(float)r.nextGaussian(),.2f+.35f*(float)r.nextGaussian());
        check(b.known());
        int steady=0;
        for (int i=0;i<200;i++) {
            smooth=smooth*.35f+.65f*b.rate(-1.8f+.35f*(float)r.nextGaussian(),.6f+.35f*(float)r.nextGaussian(),.2f+.35f*(float)r.nextGaussian());
            if (smooth<.85f) steady++;
        }
        check(steady>150);
        // Real movement still shows at full size, and does not become the new rest.
        for (int i=0;i<300;i++) {
            double t=i*.01*2*Math.PI*4;
            float v=b.rate(-1.8f+6*(float)Math.sin(t),.6f+6*(float)Math.cos(t),.2f);
            if (i>50) check(v>5 && v<7);
        }
        // Hand tremor from the start never counts as rest.
        b=new RestBias();
        for (int i=0;i<1000;i++) { double t=i*.01*2*Math.PI*8; b.rate(-1.8f+3*(float)Math.sin(t),.6f+2*(float)Math.cos(t*.7),.2f); }
        check(!b.known());
        // Neither does a fast pan.
        for (int i=0;i<500;i++) b.rate(20,0,0);
        check(!b.known());
        System.out.println("PASS resting gyroscope offset, movement, tremor and panning");
    }
}
