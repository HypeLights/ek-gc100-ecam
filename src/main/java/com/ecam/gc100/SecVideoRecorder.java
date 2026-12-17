package com.ecam.gc100;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.util.Log;

import java.io.File;
import java.lang.reflect.Method;

/**
 * Barebones 1080p / 720p H.264 + AAC video recorder built directly on Samsung's SecMediaRecorder
 * so it shares the active SecCamera instance (keeping live GPU viewfinder, 21x optical zoom, and CAF!).
 */
public class SecVideoRecorder {
    private static final String TAG = "GC100Video";

    private Object recorder;
    private File currentOutput;
    private volatile boolean recording = false;

    public boolean isRecording() {
        return recording;
    }

    public File getCurrentOutput() {
        return currentOutput;
    }

    public boolean start(SecCameraBridge cam, File outputFile, int width, int height, int fps, int bitRate) {
        if (recording || cam == null) return false;
        try {
            outputFile.getParentFile().mkdirs();
            Class<?> recClass = Class.forName("com.sec.android.secmediarecorder.SecMediaRecorder");
            Class<?> secCamClass = Class.forName("com.sec.android.seccamera.SecCamera");

            // Unlock SecCamera so SecMediaRecorder can attach to its stream
            cam.unlock();

            Object rec = recClass.newInstance();
            recClass.getMethod("setCamera", secCamClass).invoke(rec, cam.getRawCamera());
            try {
                Method mfcOpen = recClass.getMethod("mfc_open");
                mfcOpen.invoke(null);
            } catch (Throwable ignored) {}

            // AudioSource.CAMCORDER = 5, VideoSource.CAMERA = 1, OutputFormat.MPEG_4 = 2
            recClass.getMethod("setAudioSource", int.class).invoke(rec, 5);
            recClass.getMethod("setVideoSource", int.class).invoke(rec, 1);
            recClass.getMethod("setOutputFormat", int.class).invoke(rec, 2);

            recClass.getMethod("setVideoSize", int.class, int.class).invoke(rec, width, height);
            recClass.getMethod("setVideoFrameRate", int.class).invoke(rec, fps);
            recClass.getMethod("setVideoEncodingBitRate", int.class).invoke(rec, bitRate);
            // VideoEncoder.H264 = 2
            recClass.getMethod("setVideoEncoder", int.class).invoke(rec, 2);

            recClass.getMethod("setAudioEncodingBitRate", int.class).invoke(rec, 128000);
            recClass.getMethod("setAudioChannels", int.class).invoke(rec, 2);
            recClass.getMethod("setAudioSamplingRate", int.class).invoke(rec, 48000);
            // AudioEncoder.AAC = 3
            recClass.getMethod("setAudioEncoder", int.class).invoke(rec, 3);

            try {
                recClass.getMethod("setOrientationHint", int.class).invoke(rec, 0);
            } catch (Throwable ignored) {}

            recClass.getMethod("setOutputFile", String.class).invoke(rec, outputFile.getAbsolutePath());
            recClass.getMethod("prepare").invoke(rec);
            recClass.getMethod("start").invoke(rec);

            recorder = rec;
            currentOutput = outputFile;
            recording = true;
            Log.i(TAG, "Recording started: " + outputFile.getName() + " (" + width + "x" + height + "@" + fps + ")");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "start recording failed", t);
            cleanupQuietly(cam);
            return false;
        }
    }

    public File stop(Context ctx, SecCameraBridge cam) {
        if (!recording && recorder == null) return null;
        File saved = currentOutput;
        recording = false;
        try {
            if (recorder != null) {
                Class<?> recClass = recorder.getClass();
                try { recClass.getMethod("stop").invoke(recorder); } catch (Throwable t) { Log.w(TAG, "stop warn", t); }
                try { recClass.getMethod("reset").invoke(recorder); } catch (Throwable ignored) {}
                try { recClass.getMethod("release").invoke(recorder); } catch (Throwable ignored) {}
                recorder = null;
            }
        } finally {
            try { if (cam != null) cam.reconnect(); } catch (Throwable t) { Log.w(TAG, "reconnect warn", t); }
        }
        if (saved != null && saved.exists() && saved.length() > 4096) {
            try {
                MediaScannerConnection.scanFile(ctx, new String[]{saved.getAbsolutePath()},
                        new String[]{"video/mp4"}, null);
            } catch (Throwable ignored) {}
            return saved;
        } else {
            if (saved != null && saved.exists()) saved.delete();
            return null;
        }
    }

    private void cleanupQuietly(SecCameraBridge cam) {
        recording = false;
        if (recorder != null) {
            try { recorder.getClass().getMethod("reset").invoke(recorder); } catch (Throwable ignored) {}
            try { recorder.getClass().getMethod("release").invoke(recorder); } catch (Throwable ignored) {}
            recorder = null;
        }
        try { if (cam != null) cam.reconnect(); } catch (Throwable ignored) {}
    }
}
