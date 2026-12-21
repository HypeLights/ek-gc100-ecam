package com.ecam.gc100;

/** Checks the electronic level's sign and display-rotation handling. */
public class HorizonTest {
    private static final float G = 9.81f;
    private static int failures;

    public static void main(String[] args) {
        for (int rot = 0; rot < 4; rot++) {
            for (float tilt : new float[]{0f, 5f, -12f, 30f}) {
                // Camera turned clockwise by `tilt`: the true horizon appears turned
                // counter-clockwise on screen, so the canvas rotation is -tilt.
                float[] g = deviceGravity(rot, tilt);
                expect("rot " + rot + " tilt " + tilt, -tilt, Horizon.canvasDegrees(g[0], g[1], g[2], rot));
            }
        }
        // Pointing straight down: no horizon
        if (!Float.isNaN(Horizon.canvasDegrees(0.3f, 0.2f, G, 1))) fail("flat camera should report NaN");
        if (failures > 0) throw new AssertionError(failures + " HorizonTest failures");
        System.out.println("HorizonTest OK");
    }

    /** Up-vector in device axes for a camera at display rotation `rot`, rolled clockwise by `tiltDeg`. */
    private static float[] deviceGravity(int rot, float tiltDeg) {
        double t = Math.toRadians(tiltDeg);
        float sx = (float) (-G * Math.sin(t)), sy = (float) (G * Math.cos(t));
        switch (rot) { // invert the screen->device remap
            case 1:  return new float[]{sy, -sx, 0f};
            case 2:  return new float[]{-sx, -sy, 0f};
            case 3:  return new float[]{-sy, sx, 0f};
            default: return new float[]{sx, sy, 0f};
        }
    }

    private static void expect(String what, float want, float got) {
        if (Math.abs(want - got) > 0.01f) fail(what + ": want " + want + " got " + got);
    }

    private static void fail(String msg) { failures++; System.out.println("FAIL " + msg); }
}
