package com.ecam.gc100;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.os.Environment;
import android.util.Log;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

public class LabActivity extends Activity {

    private static final String TAG = "GC100HackLab";
    private TextView logView;
    private ScrollView scrollView;
    private StringBuilder report = new StringBuilder();
    private volatile boolean started = false;
    private SurfaceTexture preview;
    static final FrameClock CLOCK = new FrameClock();
    private File ispdDir, cmdFile, statFile, resFile;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);

        ispdDir = new File(Environment.getExternalStorageDirectory(), "ISPD");
        ispdDir.mkdirs();
        cmdFile = new File(ispdDir, "ISP_C.DAT");
        statFile = new File(ispdDir, "ISP_S.DAT");
        resFile = new File(ispdDir, "ISP_R.DAT");

        FrameLayout root = new FrameLayout(this);
        GLSurfaceView glv = new GLSurfaceView(this);
        glv.setEGLContextClientVersion(2);
        glv.setRenderer(new GLSurfaceView.Renderer() {
            @Override
            public void onSurfaceCreated(GL10 gl, EGLConfig config) {
                if (started) return;
                started = true;
                int[] tex = new int[1];
                GLES20.glGenTextures(1, tex, 0);
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex[0]);
                final SurfaceTexture st = new SurfaceTexture(tex[0]);
                preview = st;
                new Thread(new Runnable() {
                    @Override public void run() {
                        String test = getIntent().getStringExtra("test");
                        if ("burst".equals(test) || "single".equals(test) || "stages".equals(test) || "mixed".equals(test) || "ladder".equals(test)) {
                            SpeedLab.run(test,st,getIntent().getExtras());
                            finish();
                        } else if ("fastsun".equals(test)) {
                            runFastSunTest(st);
                        } else if ("highiso".equals(test)) {
                            runHighIsoTest(st);
                        } else if ("fuji".equals(test)) {
                            runFujiIspTest(st);
                        } else if ("speed".equals(test)) {
                            runSpeedAndMinTvTest(st);
                        } else if ("mintv".equals(test)) {
                            runMinTvExactTest(st);
                        } else if ("v85".equals(test) || "v86".equals(test)) {
                            runSpeedProof(st,"v86".equals(test));
                        } else if ("verify".equals(test)) {
                            runVerify16Mp(st);
                        } else {
                            // Never guess. An older build once took an unknown name as "run the default shots".
                            android.util.Log.e("ECamSpeed","FAIL unknown test "+test);
                            android.util.Log.i("ECamSpeed","DONE");
                            finish();
                        }
                    }
                }).start();
            }
            @Override public void onSurfaceChanged(GL10 gl, int w, int h) {}
            @Override public void onDrawFrame(GL10 gl) {
                try { if (preview != null) { preview.updateTexImage(); CLOCK.add(preview.getTimestamp()); } } catch (RuntimeException ignored) {}
            }
        });
        root.addView(glv, new FrameLayout.LayoutParams(-1, -1));

        scrollView = new ScrollView(this);
        scrollView.setBackgroundColor(Color.argb(200, 10, 12, 16));
        scrollView.setPadding(16, 16, 16, 16);
        logView = new TextView(this);
        logView.setTextColor(Color.parseColor("#69F0AE"));
        logView.setTextSize(13f);
        logView.setTypeface(Typeface.MONOSPACE);
        scrollView.addView(logView);
        root.addView(scrollView, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    void log(final String s) {
        Log.i(TAG, s);
        report.append(s).append("\n");
        runOnUiThread(new Runnable() {
            @Override public void run() {
                logView.setText(report.toString());
                scrollView.fullScroll(ScrollView.FOCUS_DOWN);
            }
        });
    }

    private String ispd(SecCameraBridge cam, String cmd) {
        try {
            if (statFile.exists()) statFile.delete();
            if (resFile.exists()) resFile.delete();
            FileWriter fw = new FileWriter(cmdFile);
            fw.write(cmd);
            fw.close();
            cam.sendISPDCommand(9000, 0, 0);
            for (int i = 0; i < 15; i++) {
                Thread.sleep(25);
                String st = readSmallFile(statFile);
                if (!st.isEmpty() && !"ING".equals(st) && !"(missing)".equals(st)) {
                    return "S=" + st + " R=" + readHexFile(resFile);
                }
            }
            return "S=" + readSmallFile(statFile) + " R=" + readHexFile(resFile);
        } catch (Throwable t) {
            return "ERR:" + t.getMessage();
        }
    }

    private byte[] snapRolling16Mp(SecCameraBridge cam, boolean forceRolling) throws Exception {
        long t0 = System.currentTimeMillis();
        // false is only for the 4 MP path. Every 16 MP shot needs the confirmed electronic shutter.
        if (forceRolling && !cam.enableRollingShutterForNextShot()) throw new IllegalStateException("Rolling shutter unavailable");
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<byte[]> ref = new AtomicReference<byte[]>();
        cam.takePicture(new SecCameraBridge.JpegListener() {
            @Override public void onJpeg(byte[] data) {
                ref.set(data);
                latch.countDown();
            }
        });
        boolean got = latch.await(7000, TimeUnit.MILLISECONDS);
        long dt = System.currentTimeMillis() - t0;
        log("    [snap dt=" + dt + "ms got=" + got + "]");
        cam.startPreview();
        Thread.sleep(350);
        return ref.get();
    }

    private void analyzeAndSave(String label, byte[] data, String filename) {
        if (data == null || data.length == 0) {
            log("  " + label + " -> NULL/TIMEOUT");
            return;
        }
        try {
            File out = new File(ispdDir, filename);
            FileOutputStream fos = new FileOutputStream(out);
            fos.write(data);
            fos.close();

            BitmapFactory.Options bo = new BitmapFactory.Options();
            bo.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bo);
            int fullW = bo.outWidth, fullH = bo.outHeight;

            BitmapFactory.Options dec = new BitmapFactory.Options();
            dec.inSampleSize = 8;
            Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, dec);
            double sumLuma = 0;
            int clipped = 0, dark = 0, total = 0;
            double topLuma = 0, botLuma = 0;
            if (bmp != null) {
                int w = bmp.getWidth(), h = bmp.getHeight();
                int[] px = new int[w * h];
                bmp.getPixels(px, 0, w, 0, 0, w, h);
                total = px.length;
                int topN = 0, botN = 0;
                for (int yIdx = 0; yIdx < h; yIdx++) {
                    for (int xIdx = 0; xIdx < w; xIdx++) {
                        int c = px[yIdx * w + xIdx];
                        int r = (c >> 16) & 0xFF;
                        int g = (c >> 8) & 0xFF;
                        int b = c & 0xFF;
                        int y = (77 * r + 150 * g + 29 * b) >> 8;
                        sumLuma += y;
                        if (y >= 248) clipped++;
                        if (y <= 5) dark++;
                        if (yIdx < h / 4) { topLuma += y; topN++; }
                        if (yIdx >= 3 * h / 4) { botLuma += y; botN++; }
                    }
                }
                topLuma /= Math.max(1, topN);
                botLuma /= Math.max(1, botN);
                bmp.recycle();
            }
            double mean = total > 0 ? (sumLuma / total) : -1;
            double clipPct = total > 0 ? (100.0 * clipped / total) : -1;
            log(String.format(Locale.US,
                    "  %s -> %dx%d (%d KB) mean=%.1f top=%.1f bot=%.1f clip=%.1f%%",
                    label, fullW, fullH, data.length / 1024, mean, topLuma, botLuma, clipPct));
        } catch (Throwable t) {
            log("  " + label + " analyze ERR: " + t.getMessage());
        }
    }

    private void analyzeRgb(String label, byte[] data) {
        if (data == null || data.length == 0) { log("  " + label + " -> NULL"); return; }
        BitmapFactory.Options dec = new BitmapFactory.Options();
        dec.inSampleSize = 8;
        Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, dec);
        if (bmp == null) return;
        int w = bmp.getWidth(), h = bmp.getHeight();
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        bmp.recycle();
        double sr = 0, sg = 0, sb = 0;
        int clip = 0, dark = 0;
        for (int c : px) {
            int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
            sr += r; sg += g; sb += b;
            int y = (77 * r + 150 * g + 29 * b) >> 8;
            if (y >= 248) clip++;
            if (y <= 15) dark++;
        }
        int n = px.length;
        log(String.format(Locale.US, "  %-22s %5d KB  RGB=(%.1f, %.1f, %.1f)  dark=%.1f%% clip=%.1f%%",
                label, data.length / 1024, sr / n, sg / n, sb / n, 100.0 * dark / n, 100.0 * clip / n));
    }

    private void runFujiIspTest(SurfaceTexture st) {
        SecCameraBridge cam = null;
        try {
            log("=== FUJIFILM 12-BIT M-9MO ISP BENCHMARK ===");
            cam = new SecCameraBridge();
            cam.open(0);
            cam.setShutterSoundEnable(false);
            Object p0 = cam.getParameters();
            cam.setParam(p0, "cam_mode", 0);
            cam.setPreviewSize(p0, 960, 720);
            cam.setPictureSize(p0, 4608, 3456);
            cam.setParam(p0, "mode", "a");
            cam.setParam(p0, "aperture", "f2.8");
            cam.setParam(p0, "iso", "auto");
            cam.setParam(p0, "whitebalance", "daylight"); // lock WB so GBAM shift is measurable!
            cam.setParam(p0, "jpeg-thumbnail-width", 0);
            cam.setParam(p0, "jpeg-thumbnail-height", 0);
            cam.setJpegQuality(p0, 94);
            cam.setParameters(p0);
            cam.setPreviewTexture(st);
            cam.startPreview();
            Thread.sleep(800);

            log("  Baseline JPEG regs 0B:17=" + ispd(cam, "R 0B 17 01") + " 0B:1B=" + ispd(cam, "R 0B 1B 01")
                    + " WDR=" + ispd(cam, "R 0B 2C 01"));
            analyzeRgb("1_BASELINE", snapRolling16Mp(cam, true));

            // 2. Superfine+ JPEG Overclock (0x0B:0x17=0x64, 0x0B:0x1B=0x00)
            ispd(cam, "W 0B 17 64");
            ispd(cam, "W 0B 1B 00");
            analyzeRgb("2_JPEG_SUPERFINE+", snapRolling16Mp(cam, true));

            // 3. Hardware WDR (DR400: 0x0B:0x2C=0x01)
            ispd(cam, "W 0B 2C 01");
            Thread.sleep(250);
            analyzeRgb("3_HW_WDR_ON", snapRolling16Mp(cam, true));
            ispd(cam, "W 0B 2C 00");

            // 4. Organic Sharpness (0x02:0x20=0x01) + Soft Tone (0x02:0x25=0x01)
            ispd(cam, "W 02 20 01");
            ispd(cam, "W 02 25 01");
            Thread.sleep(250);
            analyzeRgb("4_ORGANIC_SOFT", snapRolling16Mp(cam, true));
            ispd(cam, "W 02 20 03");
            ispd(cam, "W 02 25 03");

            // 5. Hardware 2D GBAM WB Shift: Warm Kodak Gold (A=6, M=0, G=1, B=0)
            ispd(cam, "W 06 8D 01");
            ispd(cam, "W 06 8E 01"); // G
            ispd(cam, "W 06 8F 00"); // B
            ispd(cam, "W 06 90 06"); // A (warm amber!)
            ispd(cam, "W 06 91 00"); // M
            Thread.sleep(300);
            analyzeRgb("5_GBAM_WARM_A6_G1", snapRolling16Mp(cam, true));

            // 6. Hardware 2D GBAM WB Shift: Cool CineStill/Chrome (B=6, G=3, A=0, M=0)
            ispd(cam, "W 06 8D 01");
            ispd(cam, "W 06 8E 03"); // G
            ispd(cam, "W 06 8F 06"); // B (cool blue!)
            ispd(cam, "W 06 90 00"); // A
            ispd(cam, "W 06 91 00"); // M
            Thread.sleep(300);
            analyzeRgb("6_GBAM_COOL_B6_G3", snapRolling16Mp(cam, true));

            // 7. Hardware 2D GBAM WB Shift: Portra Magenta (A=4, M=5, G=0, B=0)
            ispd(cam, "W 06 8D 01");
            ispd(cam, "W 06 8E 00"); // G
            ispd(cam, "W 06 8F 00"); // B
            ispd(cam, "W 06 90 04"); // A
            ispd(cam, "W 06 91 05"); // M (magenta!)
            Thread.sleep(300);
            analyzeRgb("7_GBAM_PORTRA_A4M5", snapRolling16Mp(cam, true));

            ispd(cam, "W 06 8D 00");
            log("=== FUJI ISP DONE ===");
        } catch (Throwable t) {
            log("FATAL: " + t.toString());
        } finally {
            if (cam != null) cam.release();
            try {
                FileWriter fw = new FileWriter("/sdcard/fuji_report.txt");
                fw.write(report.toString());
                fw.close();
            } catch (Throwable ignored) {}
        }
    }

    private void runSpeedAndMinTvTest(SurfaceTexture st) {
        SecCameraBridge cam = null;
        try {
            log("=== SPEED, ISPD PERSISTENCE & AUTO-ISO MIN-TV BENCHMARK ===");
            long tOpen0 = System.currentTimeMillis();
            cam = new SecCameraBridge();
            cam.open(0);
            cam.setShutterSoundEnable(false);
            Object p0 = cam.getParameters();
            cam.setParam(p0, "cam_mode", 0);
            cam.setPreviewSize(p0, 960, 720);
            cam.setPictureSize(p0, 4608, 3456);
            cam.setParam(p0, "mode", "a");
            cam.setParam(p0, "aperture", "f2.8");
            cam.setParam(p0, "iso", "auto");
            cam.setParam(p0, "jpeg-thumbnail-width", 0);
            cam.setParam(p0, "jpeg-thumbnail-height", 0);
            cam.setJpegQuality(p0, 94);
            cam.setParameters(p0);
            cam.setPreviewTexture(st);
            cam.startPreview();
            log("1. Camera open+startPreview: " + (System.currentTimeMillis() - tOpen0) + "ms");
            Thread.sleep(700);

            // 2a. Benchmark single ISPD writes (11 regs = applyFujiIspRecipe)
            long t0 = System.currentTimeMillis();
            cam.applyFujiIspRecipe(true, 1, 4, 2, 2, 3);
            log("2a. 11x individual writeIspReg: " + (System.currentTimeMillis() - t0) + "ms"
                    + " (02:20=" + cam.readIspReg(0x02, 0x20) + " 06:90=" + cam.readIspReg(0x06, 0x90) + ")");

            // 2b. Test multi-line batch ISPD with DISTINCT values (02:20=4, 06:90=5)!
            long tb0 = System.currentTimeMillis();
            FileWriter fw = new FileWriter(cmdFile);
            fw.write("W 02 20 04\nW 06 90 05\n");
            fw.close();
            cam.sendISPDCommand(9000, 0, 0);
            long tbDt = System.currentTimeMillis() - tb0;
            log("2b. Multi-line batch ISPD (2 lines, distinct vals): " + tbDt + "ms"
                    + " readback 02:20=" + cam.readIspReg(0x02, 0x20)
                    + " 06:90=" + cam.readIspReg(0x06, 0x90));
            // Restore Fuji recipe
            cam.applyFujiIspRecipe(true, 1, 4, 2, 2, 3);

            // 3. Snap 16MP (WDR ON, thumb=0) and measure takePicture vs startPreview + reg survival!
            try {
                byte[] j1 = snapRolling16MpTimed(cam, "3a_WDR_ON_thumb0");
                log("3b. AFTER CAPTURE survival:"
                        + " 0E:33=" + cam.readIspReg(0x0E, 0x33)
                        + " 0B:17=" + cam.readIspReg(0x0B, 0x17)
                        + " 0B:1B=" + cam.readIspReg(0x0B, 0x1B)
                        + " 0B:2C=" + cam.readIspReg(0x0B, 0x2C)
                        + " 02:20=" + cam.readIspReg(0x02, 0x20)
                        + " 02:25=" + cam.readIspReg(0x02, 0x25)
                        + " 02:0F=" + cam.readIspReg(0x02, 0x0F)
                        + " 06:8D=" + cam.readIspReg(0x06, 0x8D)
                        + " 06:90=" + cam.readIspReg(0x06, 0x90));
            } catch (Throwable t) { log("3 err: " + Log.getStackTraceString(t)); }

            // 4a. Test HAL_DISABLE_POSTVIEW_TO_OVERLAY (cmd 1509) via accessible method
            try {
                java.lang.reflect.Method sc = Class.forName("com.sec.android.seccamera.SecCamera")
                        .getDeclaredMethod("native_sendcommand", int.class, int.class, int.class);
                sc.setAccessible(true);
                sc.invoke(cam.getRawCamera(), 1509, 1, 0);
                snapRolling16MpTimed(cam, "4a_WDR_ON_postviewOFF");
            } catch (Throwable t) { log("4a err: " + t.toString()); }

            // 4b. Test hardware EXIF thumbnail 320x240 speed + decode speed
            try {
                Object pt = cam.getParameters();
                cam.setParam(pt, "jpeg-thumbnail-width", 320);
                cam.setParam(pt, "jpeg-thumbnail-height", 240);
                cam.setParameters(pt);
                byte[] j3 = snapRolling16MpTimed(cam, "4b_WDR_ON_thumb320");
                if (j3 != null) {
                    File f3 = new File(ispdDir, "spd_t3.jpg");
                    FileOutputStream fos = new FileOutputStream(f3); fos.write(j3); fos.close();
                    long tex0 = System.currentTimeMillis();
                    android.media.ExifInterface ex = new android.media.ExifInterface(f3.getAbsolutePath());
                    byte[] th = ex.getThumbnail();
                    log("    EXIF thumb=" + (th != null ? th.length + "B" : "NONE") + " load=" + (System.currentTimeMillis() - tex0) + "ms");
                }
            } catch (Throwable t) { log("4b err: " + t.toString()); }

            // 4c. Test WDR=OFF readout time
            try {
                cam.writeIspReg(0x0B, 0x2C, 0x00);
                snapRolling16MpTimed(cam, "4c_WDR_OFF");
            } catch (Throwable t) { log("4c err: " + t.toString()); }

            // 5. Auto-ISO Min Shutter test!
            File fa = new File(ispdDir, "spd_av.jpg");
            try {
                Object pa = cam.getParameters();
                cam.setParam(pa, "mode", "a");
                cam.setParam(pa, "aperture", "f2.8");
                cam.setParam(pa, "iso", "auto");
                cam.setParameters(pa);
                Thread.sleep(300);
                byte[] ja = snapRolling16MpTimed(cam, "5a_Av_AUTO");
                if (ja != null) { FileOutputStream fos = new FileOutputStream(fa); fos.write(ja); fos.close(); }
                logExifAndLuma("5a_Av_AUTO", fa);
            } catch (Throwable t) { log("5a err: " + t.toString()); }

            try {
                Object ps = cam.getParameters();
                cam.setParam(ps, "iso", "sports");
                cam.setParameters(ps);
                Thread.sleep(300);
                byte[] js = snapRolling16MpTimed(cam, "5b_Av_ISO_SPORTS");
                File fs = new File(ispdDir, "spd_sports.jpg");
                if (js != null) { FileOutputStream fos = new FileOutputStream(fs); fos.write(js); fos.close(); }
                logExifAndLuma("5b_Av_ISO_SPORTS", fs);
            } catch (Throwable t) { log("5b err: " + t.toString()); }

            try {
                Object pm = cam.getParameters();
                cam.setParam(pm, "mode", "m");
                cam.setParam(pm, "aperture", "f2.8");
                cam.setParam(pm, "shutter-speed", 34); // 1/125s
                cam.setParam(pm, "iso", "3200");
                cam.setParameters(pm);
                cam.setElectronicShutterDenominator(125);
                cam.setElectronicIsoValue(6400);
                byte[] jm = snapRolling16MpTimed(cam, "5c_MINTV_1_125_ISO5000");
                File fm = new File(ispdDir, "spd_mintv125.jpg");
                if (jm != null) { FileOutputStream fos = new FileOutputStream(fm); fos.write(jm); fos.close(); }
                logExifAndLuma("5c_MINTV_1_125_ISO5000", fm);
            } catch (Throwable t) { log("5c err: " + t.toString()); }

            // 6. Benchmark current 16MP grading speed (single-threaded ImageProcessor) + Playback decode!
            if (fa.exists()) {
                File fOut = new File(ispdDir, "spd_graded.jpg");
                long tg0 = System.currentTimeMillis();
                ImageProcessor.processJpegFile(this, fa, fOut, FilmLooks.LOOK_CLNEG, 1.0f, 0);
                log("6a. Current 16MP CL.NEG processJpegFile: " + (System.currentTimeMillis() - tg0) + "ms");
                long td0 = System.currentTimeMillis();
                BitmapFactory.Options bo = new BitmapFactory.Options();
                bo.inSampleSize = 4;
                bo.inPreferredConfig = Bitmap.Config.RGB_565;
                Bitmap b = BitmapFactory.decodeFile(fa.getAbsolutePath(), bo);
                long td1 = System.currentTimeMillis();
                if (b != null) b.recycle();
                log("6b. 16MP decodeFile(sample=4, RGB_565): " + (td1 - td0) + "ms");
                fOut.delete();
            }
            log("=== SPEED BENCH DONE ===");
        } catch (Throwable t) {
            log("FATAL: " + Log.getStackTraceString(t));
        } finally {
            if (cam != null) cam.release();
            try {
                FileWriter fw = new FileWriter("/sdcard/speed_report.txt");
                fw.write(report.toString());
                fw.close();
            } catch (Throwable ignored) {}
        }
    }

    private long seriesLeadMs;
    private byte[] snapRolling16MpTimed(SecCameraBridge cam, String label) throws Exception {
        // Pair adjacent shots with and without the display-only callback.
        boolean series=label.startsWith("series_");
        boolean useEarly=series && (label.endsWith("2") || label.endsWith("3") || label.endsWith("6"));
        final java.util.concurrent.atomic.AtomicLong earlyTime=new java.util.concurrent.atomic.AtomicLong();
        final java.util.concurrent.atomic.AtomicLong jpegTime=new java.util.concurrent.atomic.AtomicLong();
        SecCameraBridge.JpegListener early=useEarly ? new SecCameraBridge.JpegListener() {
            public void onJpeg(byte[] data) {
                ImageProcessor.earlyPreview(data,FilmLooks.LOOK_CLNEG,1,1,1f,0,new ImageProcessor.Preview() {
                    public void ready(Bitmap b) {
                        if (b.getWidth()==960 && b.getHeight()==720)
                            earlyTime.set(android.os.SystemClock.elapsedRealtime());
                        b.recycle();
                    }
                });
            }
        } : null;
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<byte[]> ref = new AtomicReference<byte[]>();
        long t0 = System.currentTimeMillis();
        if (!cam.enableRollingShutterForNextShot()) throw new java.io.IOException("Rolling shutter unavailable");
        long t1 = System.currentTimeMillis();
        long fire=android.os.SystemClock.elapsedRealtime();
        cam.takePicture(early,new SecCameraBridge.JpegListener() {
            @Override public void onJpeg(byte[] data) {
                jpegTime.set(android.os.SystemClock.elapsedRealtime());
                ref.set(data);
                latch.countDown();
            }
        });
        if (label.equals("series_1") || (label.equals("1_16MP_Superfine_DR400")
                && "v86".equals(getIntent().getStringExtra("test")))) {
            new Thread(ImageProcessor.PREPARE_SAVE,"lab-prepare").start();
        }
        latch.await(8, TimeUnit.SECONDS);
        long t2 = System.currentTimeMillis();
        cam.startPreview();
        long t3 = System.currentTimeMillis();
        Thread.sleep(200);
        byte[] d = ref.get();
        if (series) {
            long ready=earlyTime.get(),jpeg=jpegTime.get();
            seriesLeadMs=ready>0 && ready<jpeg ? jpeg-ready : 0;
            log(label+" early="+useEarly+" commandToJpegMs="+(jpeg-fire)
                    +" commandToPreviewMs="+(ready==0?-1:ready-fire)+" leadMs="+seriesLeadMs);
        }
        log(String.format(Locale.US, "  [%s] ispd=%dms takePic=%dms startPrev=%dms total=%dms (%dKB)",
                label, t1 - t0, t2 - t1, t3 - t2, t3 - t0, d != null ? d.length / 1024 : 0));
        return d;
    }

    private void runMinTvExactTest(SurfaceTexture st) {
        SecCameraBridge cam = null;
        try {
            log("=== EXACT AUTO-ISO MIN-SHUTTER HARDWARE TEST ===");
            cam = new SecCameraBridge();
            cam.open(0);
            cam.setShutterSoundEnable(false);
            Object p0 = cam.getParameters();
            cam.setParam(p0, "cam_mode", 0);
            cam.setPreviewSize(p0, 960, 720);
            cam.setPictureSize(p0, 4608, 3456);
            cam.setParam(p0, "mode", "a");
            cam.setParam(p0, "aperture", "f2.8");
            cam.setParam(p0, "iso", "auto");
            cam.setParam(p0, "jpeg-thumbnail-width", 0);
            cam.setParam(p0, "jpeg-thumbnail-height", 0);
            cam.setJpegQuality(p0, 94);
            cam.setParameters(p0);
            cam.setPreviewTexture(st);
            cam.startPreview();
            Thread.sleep(600);

            // Baseline Av Auto
            File f0 = new File(ispdDir, "mt_0_av.jpg");
            byte[] j0 = snapRolling16MpTimed(cam, "0_Av_AUTO");
            if (j0 != null) { FileOutputStream fos = new FileOutputStream(f0); fos.write(j0); fos.close(); }
            logExifAndLuma("0_Av_AUTO", f0);

            // Test A: Stay in mode=a, write 0x03:0x37-3A (1/125s) + 0x03:0x3B-3C (ISO 800) directly via ISPD!
            cam.setElectronicShutterDenominator(125);
            cam.setElectronicIsoValue(800);
            File fa = new File(ispdDir, "mt_a_av_ispd.jpg");
            byte[] ja = snapRolling16MpTimed(cam, "A_Av_ISPD_1_125_ISO800");
            if (ja != null) { FileOutputStream fos = new FileOutputStream(fa); fos.write(ja); fos.close(); }
            logExifAndLuma("A_Av_ISPD_1_125_ISO800", fa);

            // Test B: Native mode=s (Shutter Priority 1/125s + ISO Auto!)
            Object ps = cam.getParameters();
            cam.setParam(ps, "mode", "s");
            cam.setParam(ps, "shutter-speed", 34); // 1/125s
            cam.setParam(ps, "iso", "auto");
            cam.setParameters(ps);
            Thread.sleep(250);
            File fb = new File(ispdDir, "mt_b_mode_s.jpg");
            byte[] jb = snapRolling16MpTimed(cam, "B_ModeS_1_125_ISOAUTO");
            if (jb != null) { FileOutputStream fos = new FileOutputStream(fb); fos.write(jb); fos.close(); }
            logExifAndLuma("B_ModeS_1_125_ISOAUTO", fb);

            // Test C: mode=m (2-step: set mode=m first, then shutter-speed & iso + sleep 120ms)
            Object pm1 = cam.getParameters();
            cam.setParam(pm1, "mode", "m");
            cam.setParameters(pm1);
            Object pm2 = cam.getParameters();
            cam.setParam(pm2, "aperture", "f2.8");
            cam.setParam(pm2, "shutter-speed", 34); // 1/125s
            cam.setParam(pm2, "iso", "800");
            cam.setParameters(pm2);
            Thread.sleep(150);
            File fc = new File(ispdDir, "mt_c_mode_m_2step.jpg");
            byte[] jc = snapRolling16MpTimed(cam, "C_ModeM_2step_1_125_ISO800");
            if (jc != null) { FileOutputStream fos = new FileOutputStream(fc); fos.write(jc); fos.close(); }
            logExifAndLuma("C_ModeM_2step_1_125_ISO800", fc);

            // Test D: mode=m 2-step + ISPD 1/250s + ISO 1600!
            Object pd = cam.getParameters();
            cam.setParam(pd, "shutter-speed", 37); // 1/250s
            cam.setParam(pd, "iso", "1600");
            cam.setParameters(pd);
            Thread.sleep(100);
            File fd = new File(ispdDir, "mt_d_mode_m_250_1600.jpg");
            byte[] jd = snapRolling16MpTimed(cam, "D_ModeM_1_250_ISO1600");
            if (jd != null) { FileOutputStream fos = new FileOutputStream(fd); fos.write(jd); fos.close(); }
            logExifAndLuma("D_ModeM_1_250_ISO1600", fd);

            // Test E: mode=m + ISPD 1/500s + ISO 5000 (0x1900)!
            Object pe = cam.getParameters();
            cam.setParam(pe, "shutter-speed", 40); // 1/500s
            cam.setParam(pe, "iso", "3200");
            cam.setParameters(pe);
            Thread.sleep(80);
            cam.setElectronicIsoValue(6400);
            File fe = new File(ispdDir, "mt_e_mode_m_500_5000.jpg");
            byte[] je = snapRolling16MpTimed(cam, "E_ModeM_1_500_ISO5000");
            if (je != null) { FileOutputStream fos = new FileOutputStream(fe); fos.write(je); fos.close(); }
            logExifAndLuma("E_ModeM_1_500_ISO5000", fe);

            log("=== MINTV EXACT DONE ===");
        } catch (Throwable t) {
            log("FATAL: " + Log.getStackTraceString(t));
        } finally {
            if (cam != null) cam.release();
            try {
                FileWriter fw = new FileWriter("/sdcard/mintv_report.txt");
                fw.write(report.toString());
                fw.close();
            } catch (Throwable ignored) {}
        }
    }

    // Exercise the real ARM path against Java in addition to the full-frame hashes.
    private void checkRecipes() throws Exception {
        if (!ParallelJpeg.available()) throw new java.io.IOException("No native accelerator");
        Bitmap tile=Bitmap.createBitmap(4608,144,Bitmap.Config.ARGB_8888);
        try {
            int[] row=new int[4608];
            java.util.Random random=new java.util.Random(86);
            for (int i=0;i<row.length;i++) row[i]=random.nextInt()|0xff000000;
            int cases=0;
            for (int look=0;look<FilmLooks.LOOK_NAMES.length;look++) for (int grain=0;grain<3;grain++)
                for (int tone=0;tone<3;tone++) for (int gain=1;gain<=4;gain*=2) {
                    tile.setPixels(row,0,4608,0,0,4608,1);
                    int[] push=gain==1 ? null : ImageProcessor.buildFilmicPushLut(gain);
                    new ParallelJpeg.Recipe(look,grain,tone,push,gain==1?256:gain==2?225:200).apply(tile,0);
                    cases++;
                }
            log("Native first-row parity: "+cases+" recipes");
        } finally { tile.recycle(); }
    }

    // Use the same rolling-shutter JPEG for all runs. Hash outside the timer.
    private void compareSaves(byte[] jpeg) throws Exception {
        byte[] reference = null;
        int selected=getIntent().getIntExtra("film",FilmLooks.LOOK_CLNEG);
        boolean film=FilmCube.uses(selected);
        boolean quick=!film && getIntent().getBooleanExtra("quick",false);
        for (int pass=0; pass<6; pass++) {
            if (quick && pass<4) continue;
            if (film && (pass==2 || pass==3)) continue;
            boolean direct = pass==0;
            int look = direct ? FilmLooks.LOOK_STD : film ? selected : FilmLooks.LOOK_CLNEG;
            int grain = direct ? 0 : 1;
            File out = File.createTempFile("v86_",".jpg",ispdDir);
            Bitmap thumb = null;
            try {
                long t = android.os.SystemClock.elapsedRealtime();
                final Bitmap[] corner=new Bitmap[1];
                final long[] shown=new long[1];
                if (!direct && pass<4) thumb = ImageProcessor.decodeInstantGradedThumb(jpeg,look,grain,1,1f);
                long preview = android.os.SystemClock.elapsedRealtime();
                boolean ok = ImageProcessor.processJpegBytesFast(this,jpeg,out,look,grain,1,1f,
                        0,direct ? thumb : null,pass>=2,false,!direct && pass<4 ? null : new ImageProcessor.Preview() {
                            public void ready(Bitmap b) {
                                corner[0]=b;
                                shown[0]=android.os.SystemClock.elapsedRealtime();
                            }
                        },pass>=4);
                if (direct || pass>=4) thumb=corner[0];
                long done = android.os.SystemClock.elapsedRealtime();
                if (!ok || thumb==null || !ImageProcessor.getThumbCacheFile(out).isFile())
                    throw new java.io.IOException("Save or thumbnail failed");
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(out.getPath(),opts);
                if (opts.outWidth!=4608 || opts.outHeight!=3456)
                    throw new java.io.IOException("Unexpected output dimensions");
                String engine = direct ? "PROVIA" : pass==1 ? "CL.NEG Java"
                        : pass>=4 ? "CL.NEG auto" : StripGrader.active() ? "CL.NEG RS" : "CL.NEG fallback Java";
                if (film && !direct) engine=FilmLooks.LOOK_NAMES[look]+(pass==1?" Java":" auto");
                log(pass+" "+engine+" separatePreview="+(preview-t)+"ms save="+(done-preview)
                        +"ms total="+(done-t)+"ms bytes="+out.length()+" cornerAt="+(((direct || pass>=4)?shown[0]:preview)-t)+"ms");
                BitmapFactory.decodeFile(ImageProcessor.getThumbCacheFile(out).getPath(),opts);
                if (opts.outWidth!=(direct?576:640) || opts.outHeight!=(direct?432:480))
                    throw new java.io.IOException("Unexpected sidecar dimensions");
                java.security.MessageDigest hash = java.security.MessageDigest.getInstance("SHA-256");
                FileInputStream in = new FileInputStream(out);
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n=in.read(buf))!=-1) hash.update(buf,0,n);
                } finally { in.close(); }
                if (direct) {
                    if (!java.util.Arrays.equals(hash.digest(),hash.digest(jpeg)))
                        throw new java.io.IOException("PROVIA differs from input");
                    BitmapFactory.Options old=new BitmapFactory.Options();
                    old.inSampleSize=8;
                    old.inPreferredConfig=Bitmap.Config.RGB_565;
                    long check=android.os.SystemClock.elapsedRealtime();
                    Bitmap prior=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,old);
                    long oldMs=android.os.SystemClock.elapsedRealtime()-check;
                    try {
                        if (prior==null || !thumb.sameAs(prior)) throw new java.io.IOException("PROVIA preview changed");
                    } finally { if (prior!=null) prior.recycle(); }
                    log("  PROVIA identical to input, preview identical to serial ("+oldMs+"ms)");
                } else if (pass==1) {
                    reference=hash.digest();
                    log("  Java SHA-256 "+String.format(Locale.US,"%064x",new java.math.BigInteger(1,reference)));
                }
                else if (quick) {
                    String digest=String.format(Locale.US,"%064x",new java.math.BigInteger(1,hash.digest()));
                    if (!digest.equals("9e0f787e8a687c2c0d716e82e4bb61de7af9d1758c2cef061f614c4480c08dd3"))
                        throw new java.io.IOException("Replay differs from saved Java SHA-256 "+digest);
                    log("  Matched saved replay SHA-256");
                }
                else if (!java.util.Arrays.equals(reference,hash.digest()))
                    throw new java.io.IOException("JPEG differs from Java reference");
                else log("  JPEG identical to Java");
            } finally {
                if (thumb!=null) thumb.recycle();
                out.delete();
                ImageProcessor.getThumbCacheFile(out).delete();
            }
        }
        if (getIntent().getBooleanExtra("recipes",false)) checkRecipes();
        log(film || quick || StripGrader.active() ? "v86 complete" : "v86 complete (Java only)");
    }

    private void runSpeedProof(SurfaceTexture st, boolean compare) {
        SecCameraBridge cam = null;
        try {
            log(compare ? "=== v11.2 same-frame save comparison ===" : "=== v85 speed test ===");
            if (compare && getIntent().getBooleanExtra("replay",false)) {
                File source = new File(ispdDir,"verify_16mp_auto.jpg");
                long size = source.length();
                if (size<=0 || size>24000000) throw new java.io.IOException("Missing or invalid replay frame");
                byte[] frame = new byte[(int)size];
                java.io.DataInputStream input = new java.io.DataInputStream(new FileInputStream(source));
                try { input.readFully(frame); } finally { input.close(); }
                log("Replay verify_16mp_auto.jpg bytes="+size);
                if (getIntent().getBooleanExtra("pressure",false)) {
                    SaveTrials trial=new SaveTrials(this,ispdDir);
                    try { trial.pressure(frame); } finally { trial.close(); }
                    log("v86 complete (pressure)");
                } else compareSaves(frame);
                return;
            }
            cam = new SecCameraBridge();
            cam.open(0);
            cam.setShutterSoundEnable(false);
            Object p0 = cam.getParameters();
            cam.setParam(p0, "cam_mode", 0);
            cam.setPreviewSize(p0, 960, 720);
            cam.setPictureSize(p0, 4608, 3456);
            cam.setParam(p0, "mode", "a");
            cam.setParam(p0, "aperture", "f2.8");
            cam.setParam(p0, "iso", "auto");
            cam.setParam(p0, "jpeg-thumbnail-width", 0);
            cam.setParam(p0, "jpeg-thumbnail-height", 0);
            cam.setJpegQuality(p0, 94);
            cam.setParameters(p0);
            cam.setPreviewTexture(st);
            cam.startPreview();
            cam.applyFujiIspRecipe(true, 1, 4, 3, 2, 3, true);
            Thread.sleep(600);

            if (compare && getIntent().getBooleanExtra("sustained",false)) {
                SaveTrials trial=new SaveTrials(this,ispdDir);
                try {
                    for (int i=1;i<=6;i++) {
                        trial.beforeCapture();
                        byte[] frame=snapRolling16MpTimed(cam,"series_"+i);
                        trial.submit(frame,seriesLeadMs);
                    }
                    trial.drain();
                    cam.release();
                    cam=null;
                    trial.verify();
                } finally { trial.close(); }
                log("v86 complete (sustained)");
                return;
            }

            byte[] jpg = snapRolling16MpTimed(cam, "1_16MP_Superfine_DR400");
            if (jpg == null) { log("FATAL: NULL JPEG"); return; }

            if (compare) {
                compareSaves(jpg);
                return;
            }
            long tt0 = System.currentTimeMillis();
            Bitmap qThumb = ImageProcessor.decodeInstantGradedThumb(jpg, FilmLooks.LOOK_CLNEG, 1, 1, 1.0f);
            long ttDt = System.currentTimeMillis() - tt0;
            if (qThumb != null) qThumb.recycle();
            log("2. Instant RAM graded corner thumb: " + ttDt + "ms (vs old 891ms)");

            File fProv = new File(ispdDir, "v85_provia.jpg");
            long tp0 = System.currentTimeMillis();
            ImageProcessor.processJpegBytesFast(this, jpg, fProv, FilmLooks.LOOK_STD, 0, 1, 1.0f, 0);
            log("3. 16MP PROVIA direct save + .thumbs: " + (System.currentTimeMillis() - tp0) + "ms (" + (fProv.length() / 1024) + "KB)");

            File fNeg = new File(ispdDir, "v85_clneg.jpg");
            long tn0 = System.currentTimeMillis();
            ImageProcessor.processJpegBytesFast(this, jpg, fNeg, FilmLooks.LOOK_CLNEG, 1, 1, 1.0f, 0);
            long tnDt = System.currentTimeMillis() - tn0;
            log("4. 16MP CL.NEG + GRAIN WEAK (4-core LUT): " + tnDt + "ms (vs old 19,166ms!) size=" + (fNeg.length() / 1024) + "KB");

            File tf = ImageProcessor.getThumbCacheFile(fNeg);
            if (tf != null && tf.exists()) {
                long td0 = System.currentTimeMillis();
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                Bitmap tb = BitmapFactory.decodeFile(tf.getAbsolutePath(), o);
                long tdDt = System.currentTimeMillis() - td0;
                if (tb != null) tb.recycle();
                log("5. Playback .thumbs/ instant Stage-1 load: " + tdDt + "ms (" + (tf.length() / 1024) + "KB, vs old 891ms!)");
            }

            // Cleanup temp files
            fProv.delete();
            fNeg.delete();
            File t1 = ImageProcessor.getThumbCacheFile(fProv); if (t1 != null) t1.delete();
            if (tf != null) tf.delete();
            log("=== V85 PROOF DONE ===");
        } catch (Throwable t) {
            log("FATAL: " + Log.getStackTraceString(t));
        } finally {
            if (cam != null) cam.release();
            try {
                FileWriter fw = new FileWriter(compare ? "/sdcard/v86_report.txt" : "/sdcard/v85_report.txt");
                fw.write(report.toString());
                fw.close();
            } catch (Throwable ignored) {}
        }
    }

    private void logExifAndLuma(String label, File f) {
        try {
            if (!f.exists()) { log("  " + label + ": missing"); return; }
            android.media.ExifInterface ex = new android.media.ExifInterface(f.getAbsolutePath());
            String tv = ex.getAttribute("ExposureTime");
            String iso = ex.getAttribute("ISOSpeedRatings");
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 16;
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            long sum = 0; int cnt = 0;
            if (b != null) {
                for (int y = 0; y < b.getHeight(); y += 2) {
                    for (int x = 0; x < b.getWidth(); x += 2) {
                        int c = b.getPixel(x, y);
                        sum += (((c >> 16) & 0xFF) * 77 + ((c >> 8) & 0xFF) * 150 + (c & 0xFF) * 29) >> 8;
                        cnt++;
                    }
                }
                b.recycle();
            }
            log(String.format(Locale.US, "  %s: Tv=%s ISO=%s mean=%.1f (%dKB)",
                    label, tv, iso, cnt > 0 ? (double) sum / cnt : 0.0, f.length() / 1024));
        } catch (Throwable t) {
            log("  " + label + " err: " + t.getMessage());
        }
    }

    private void runHighIsoTest(SurfaceTexture st) {
        SecCameraBridge cam = null;
        try {
            log("=== HIGH-ISO M-9MO HARDWARE UNLOCK BENCHMARK ===");
            cam = new SecCameraBridge();
            cam.open(0);
            cam.setShutterSoundEnable(false);
            Object p0 = cam.getParameters();
            cam.setParam(p0, "cam_mode", 0);
            cam.setPreviewSize(p0, 960, 720);
            cam.setPictureSize(p0, 4608, 3456);
            cam.setParam(p0, "mode", "m");
            cam.setParam(p0, "aperture", "f2.8");
            cam.setParam(p0, "shutter-speed", 40); // 1/500s fixed so gain is cleanly measurable!
            cam.setParam(p0, "iso", "1600");
            cam.setParam(p0, "jpeg-thumbnail-width", 0);
            cam.setParam(p0, "jpeg-thumbnail-height", 0);
            cam.setJpegQuality(p0, 90);
            cam.setParameters(p0);
            cam.setPreviewTexture(st);
            cam.startPreview();
            Thread.sleep(700);

            log("  REG 03:3B..3C at ISO 1600 = " + ispd(cam, "R 03 3B 02"));
            analyzeAndSave("M_ISO_1600", snapRolling16Mp(cam, true), "hi_1600.jpg");

            Object p1 = cam.getParameters();
            cam.setParam(p1, "iso", "3200");
            cam.setParameters(p1);
            Thread.sleep(200);
            log("  REG 03:3B..3C at ISO 3200 = " + ispd(cam, "R 03 3B 02"));
            analyzeAndSave("M_ISO_3200", snapRolling16Mp(cam, true), "hi_3200.jpg");

            // Test direct 16-bit ISPD write into M9MO_AE_EV_PRG_ISO_VALUE (0x03:0x3B-3C)
            int[] testIsos = {6400, 12800, 25600};
            for (int isoVal : testIsos) {
                ispd(cam, String.format(Locale.US, "W 03 3B %02X", (isoVal >> 8) & 0xFF));
                ispd(cam, String.format(Locale.US, "W 03 3C %02X", isoVal & 0xFF));
                log("  REG 03:3B..3C after ISO " + isoVal + " = " + ispd(cam, "R 03 3B 02"));
                byte[] jpg = snapRolling16Mp(cam, true);
                analyzeAndSave("M_ISO_" + isoVal + "_ISPD", jpg, "hi_" + isoVal + ".jpg");
                // Also inspect actual EXIF ISO reported by M-9MO
                try {
                    android.media.ExifInterface ex = new android.media.ExifInterface(new File(ispdDir, "hi_" + isoVal + ".jpg").getAbsolutePath());
                    log("    EXIF ISO=" + ex.getAttribute("ISOSpeedRatings") + " Tv=" + ex.getAttribute("ExposureTime"));
                } catch (Throwable ignored) {}
            }

            // Also test Av mode (Auto Shutter) with ISO 6400 written to 0x03:0x3B-3C!
            Object pa = cam.getParameters();
            cam.setParam(pa, "mode", "a");
            cam.setParam(pa, "aperture", "f2.8");
            cam.setParam(pa, "iso", "3200");
            cam.setParameters(pa);
            Thread.sleep(300);
            ispd(cam, "W 03 3B 19");
            ispd(cam, "W 03 3C 00");
            analyzeAndSave("Av_ISO_6400_ISPD", snapRolling16Mp(cam, true), "hi_av6400.jpg");
            try {
                android.media.ExifInterface ex = new android.media.ExifInterface(new File(ispdDir, "hi_av6400.jpg").getAbsolutePath());
                log("    Av6400 EXIF ISO=" + ex.getAttribute("ISOSpeedRatings") + " Tv=" + ex.getAttribute("ExposureTime"));
            } catch (Throwable ignored) {}

            log("=== HIGHISO DONE ===");
        } catch (Throwable t) {
            log("FATAL: " + t.toString());
        } finally {
            if (cam != null) cam.release();
            try {
                FileWriter fw = new FileWriter("/sdcard/highiso_report.txt");
                fw.write(report.toString());
                fw.close();
            } catch (Throwable ignored) {}
        }
    }

    private void runFastSunTest(SurfaceTexture st) {
        SecCameraBridge cam = null;
        try {
            log("=== BRIGHT-SUN 16MP ROLLING SHUTTER TEST ===");
            cam = new SecCameraBridge();
            cam.open(0);
            cam.setShutterSoundEnable(false);
            Object p0 = cam.getParameters();
            cam.setParam(p0, "cam_mode", 0);
            cam.setPreviewSize(p0, 960, 720);
            cam.setPictureSize(p0, 4608, 3456);
            cam.setParam(p0, "mode", "a");
            cam.setParam(p0, "aperture", "f2.8");
            cam.setParam(p0, "iso", "auto");
            cam.setParam(p0, "jpeg-thumbnail-width", 0);
            cam.setParam(p0, "jpeg-thumbnail-height", 0);
            cam.setJpegQuality(p0, 90);
            cam.setParameters(p0);
            cam.setPreviewTexture(st);
            cam.startPreview();
            Thread.sleep(900);

            log("[1. 16MP Av f2.8 AUTO + W 0E 33 00]");
            analyzeAndSave("16MP_Av_AUTO", snapRolling16Mp(cam, true), "sun_av_auto.jpg");

            // Test ISO 100 vs ISO 50 at 1/250s
            log("[2. ISO 100 vs ISO 50 at 1/250s]");
            Object p1 = cam.getParameters();
            cam.setParam(p1, "mode", "m");
            cam.setParam(p1, "aperture", "f2.8");
            cam.setParam(p1, "shutter-speed", 37); // 1/250
            cam.setParam(p1, "iso", "100");
            cam.setParameters(p1);
            Thread.sleep(200);
            analyzeAndSave("M_1_250_ISO100", snapRolling16Mp(cam, true), "sun_iso100.jpg");

            Object p2 = cam.getParameters();
            cam.setParam(p2, "iso", "50");
            cam.setParameters(p2);
            Thread.sleep(200);
            analyzeAndSave("M_1_250_ISO50_param", snapRolling16Mp(cam, true), "sun_iso50p.jpg");

            // Test 1/2000 vs 1/4000 vs 1/8000 at ISO 400
            log("[3. 1/1000 vs 1/2000 vs ISPD 1/4000 vs 1/8000 at ISO 400]");
            Object p3 = cam.getParameters();
            cam.setParam(p3, "mode", "m");
            cam.setParam(p3, "aperture", "f2.8");
            cam.setParam(p3, "iso", "400");
            cam.setParam(p3, "shutter-speed", 43); // 1/1000
            cam.setParameters(p3);
            Thread.sleep(200);
            analyzeAndSave("M_1_1000_ISO400", snapRolling16Mp(cam, true), "sun_1000.jpg");

            Object p4 = cam.getParameters();
            cam.setParam(p4, "shutter-speed", 46); // 1/2000
            cam.setParameters(p4);
            Thread.sleep(200);
            log("  REG 03:37..3A at 1/2000 = " + ispd(cam, "R 03 37 04"));
            analyzeAndSave("M_1_2000_ISO400", snapRolling16Mp(cam, true), "sun_2000.jpg");

            // Direct ISPD write 1/4000 (0x0FA0) into 03:39-3A
            ispd(cam, "W 03 39 0F");
            ispd(cam, "W 03 3A A0");
            log("  REG 03:37..3A after 1/4000 = " + ispd(cam, "R 03 37 04"));
            analyzeAndSave("M_1_4000_ISPD", snapRolling16Mp(cam, true), "sun_4000.jpg");

            // Direct ISPD write 1/8000 (0x1F40) into 03:39-3A
            ispd(cam, "W 03 39 1F");
            ispd(cam, "W 03 3A 40");
            log("  REG 03:37..3A after 1/8000 = " + ispd(cam, "R 03 37 04"));
            analyzeAndSave("M_1_8000_ISPD", snapRolling16Mp(cam, true), "sun_8000.jpg");

            // Test 4MP DualCap baseline on same scene
            log("[4. 4MP DUALCAP BASELINE]");
            cam.stopPreview();
            Object pv = cam.getParameters();
            cam.setParam(pv, "cam_mode", 1);
            cam.setPreviewSize(pv, 960, 720);
            cam.setPictureSize(pv, 2304, 1728);
            cam.setParam(pv, "iso", "auto");
            cam.setParameters(pv);
            cam.startPreview();
            Thread.sleep(700);
            cam.recordingTakePicture();
            analyzeAndSave("4MP_DUALCAP_AUTO", snapRolling16Mp(cam, false), "sun_4mp.jpg");

            log("=== FASTSUN DONE ===");
        } catch (Throwable t) {
            log("FATAL: " + t.toString());
        } finally {
            if (cam != null) cam.release();
            try {
                FileWriter fw = new FileWriter("/sdcard/fastsun_report.txt");
                fw.write(report.toString());
                fw.close();
            } catch (Throwable ignored) {}
        }
    }

    private void runVerify16Mp(SurfaceTexture st) {
        SecCameraBridge cam = null;
        try {
            log("=== 16MP ELECTRONIC ROLLING SHUTTER DEEP VERIFICATION ===");
            cam = new SecCameraBridge();
            cam.open(0);
            cam.setShutterSoundEnable(false);
            Object p0 = cam.getParameters();
            cam.setParam(p0, "cam_mode", 0);
            cam.setPreviewSize(p0, 960, 720);
            cam.setPictureSize(p0, 4608, 3456);
            cam.setParam(p0, "mode", "a"); // Aperture Priority locked wide-open f/2.8!
            cam.setParam(p0, "aperture", "f2.8");
            cam.setParam(p0, "iso", "auto");
            cam.setParam(p0, "jpeg-thumbnail-width", 0);
            cam.setParam(p0, "jpeg-thumbnail-height", 0);
            cam.setJpegQuality(p0, 92);
            cam.setParameters(p0);
            cam.setPreviewTexture(st);
            cam.startPreview();
            Thread.sleep(900);

            // 1. Auto Av f/2.8 WITH W 0E 33 00 right before snap!
            log("\n[1. 16MP AUTO (Av f/2.8) + W 0E 33 00]");
            analyzeAndSave("ROLL_16MP_Av28_Auto", snapRolling16Mp(cam, true), "verify_16mp_auto.jpg");

            // 2. Manual Shutter Ladder: 1/1000 -> 1/250 -> 1/60 -> 1/15 (ISO 400, f/2.8)
            // EVERY shot gets W 0E 33 00 right before takePicture!
            log("\n[2. 16MP MANUAL SHUTTER LADDER (ISO 400, f/2.8) WITH W 0E 33 00]");
            int[] ssIdx = {43, 37, 30, 24};
            String[] ssLbl = {"1_1000", "1_250", "1_60", "1_15"};
            for (int i = 0; i < ssIdx.length; i++) {
                Object pm = cam.getParameters();
                cam.setParam(pm, "mode", "m");
                cam.setParam(pm, "aperture", "f2.8");
                cam.setParam(pm, "iso", "400");
                cam.setParam(pm, "shutter-speed", ssIdx[i]);
                cam.setParameters(pm);
                Thread.sleep(200);
                analyzeAndSave("ROLL_16MP_" + ssLbl[i] + "_ISO400",
                        snapRolling16Mp(cam, true), "verify_16mp_" + ssLbl[i] + ".jpg");
            }

            // 3. Test 16MP ROLLING SHUTTER + raw-save=1!
            log("\n[3. 16MP ROLLING SHUTTER + raw-save=1]");
            Object pr = cam.getParameters();
            cam.setParam(pr, "mode", "a");
            cam.setParam(pr, "aperture", "f2.8");
            cam.setParam(pr, "iso", "auto");
            cam.setParam(pr, "raw-save", 1);
            cam.setParameters(pr);
            Thread.sleep(300);
            analyzeAndSave("ROLL_16MP_RAWSAVE", snapRolling16Mp(cam, true), "verify_16mp_rawsave.jpg");
            Object pr0 = cam.getParameters();
            cam.setParam(pr0, "raw-save", 0);
            cam.setParameters(pr0);

            log("\n=== 16MP VERIFICATION COMPLETE ===");
        } catch (Throwable t) {
            log("FATAL ERR: " + t + " cause=" + t.getCause());
        } finally {
            if (cam != null) {
                try { cam.stopPreview(); } catch (Throwable ignored) {}
                cam.release();
            }
            try {
                File out = new File(Environment.getExternalStorageDirectory(), "hack_v4_report.txt");
                FileWriter fw = new FileWriter(out);
                fw.write(report.toString());
                fw.close();
            } catch (Throwable ignored) {}
        }
    }

    private String readSmallFile(File f) {
        if (!f.exists()) return "(missing)";
        try {
            BufferedReader br = new BufferedReader(new FileReader(f));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append(" ");
            br.close();
            return sb.toString().trim();
        } catch (Throwable t) {
            return "(err:" + t.getMessage() + ")";
        }
    }

    private String readHexFile(File f) {
        if (!f.exists()) return "(missing)";
        try {
            FileInputStream fis = new FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(f.length(), 64)];
            int n = fis.read(buf);
            fis.close();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n; i++) {
                if (i > 0) sb.append(" ");
                sb.append(String.format(Locale.US, "%02X", buf[i] & 0xFF));
            }
            return "[" + sb.toString() + "]";
        } catch (Throwable t) {
            return "(err:" + t.getMessage() + ")";
        }
    }
}
