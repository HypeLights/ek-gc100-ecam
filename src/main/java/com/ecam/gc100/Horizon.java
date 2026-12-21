package com.ecam.gc100;

/** Pure math for the electronic level, kept free of Android types so it can be unit tested. */
final class Horizon {
    private Horizon() {}

    /**
     * Horizon rotation in canvas degrees (clockwise positive, 0 = level) for an
     * accelerometer reading in device axes and a display rotation of 0..3
     * (Surface.ROTATION_0..ROTATION_270). Returns NaN when the camera points
     * too steeply up or down for a meaningful horizon.
     */
    static float canvasDegrees(float gx, float gy, float gz, int rotation) {
        float sx, sy;
        switch (rotation & 3) {
            case 1:  sx = -gy; sy = gx;  break;
            case 2:  sx = -gx; sy = -gy; break;
            case 3:  sx = gy;  sy = -gx; break;
            default: sx = gx;  sy = gy;  break;
        }
        float inPlane = (float) Math.sqrt(sx * sx + sy * sy);
        float total = (float) Math.sqrt(sx * sx + sy * sy + gz * gz);
        if (total <= 0f || inPlane < 0.45f * total) return Float.NaN;
        return (float) Math.toDegrees(Math.atan2(sx, sy));
    }
}
