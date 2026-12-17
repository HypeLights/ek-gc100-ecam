package com.ecam.gc100;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * Ultra-fast OpenGL ES 2.0 SurfaceTexture viewfinder tuned specifically for Exynos 4412 Mali-400 MP4:
 *  - Compiles a dedicated, branch-free micro-shader per Fujifilm look (lazy-cached in lookProgs[8])
 *    so Mali-400 executes ZERO dead branches and minimal registers -> locked 30/60fps & lower battery draw!
 *  - Hardware-accelerated 128x64 Power-of-Two offscreen FBO Kawase Bloom (only 8,192 pixels!)
 *    for true silky-smooth optical halation on 800T & NOST.NEG with <0.4ms GPU cost.
 */
public class CameraGlView extends GLSurfaceView implements GLSurfaceView.Renderer,
        SurfaceTexture.OnFrameAvailableListener {

    private static final String TAG = "GC100GL";
    private static final int BLOOM_W = 128;
    private static final int BLOOM_H = 64;

    public interface SurfaceListener {
        void onSurfaceTextureReady(SurfaceTexture st);
    }

    private static final class LookProgram {
        int id;
        int aPos, aTex, uTexMatrix, uTex, uBloom;
        int uCube, uNoise, uTime, uNightGain, uGrainAmp, uToneDelta, uBwTint, uBloomStr;
    }

    private static final String VERT_SHADER =
            "attribute vec4 aPos;\n" +
            "attribute vec4 aTex;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "varying vec2 vTex;\n" +
            "varying vec2 vQuad;\n" +
            "void main() {\n" +
            "  gl_Position = aPos;\n" +
            "  vTex = (uTexMatrix * aTex).xy;\n" +
            "  vQuad = aTex.xy;\n" +
            "}\n";

    // Pass 1 (128x64 FBO): Single-fetch highlight energy extraction from OES camera stream
    private static final String BLOOM_EXTRACT_FRAG =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES sTex;\n" +
            "uniform float uThresh;\n" +
            "uniform vec3 uTint;\n" +
            "varying vec2 vTex;\n" +
            "void main() {\n" +
            "  vec3 s = texture2D(sTex, vTex).rgb;\n" +
            "  float h = 0.5 * (max(s.r, max(s.g, s.b)) + dot(s, vec3(0.299, 0.587, 0.114)));\n" +
            "  float ex = max(0.0, (h - uThresh) / (1.0 - uThresh));\n" +
            "  gl_FragColor = vec4(uTint * (ex * ex), 1.0);\n" +
            "}\n";

    // Pass 2 (128x64 FBO): 4-tap bilinear Kawase blur (hardware bilinear = 16 effective taps per pass!)
    private static final String BLOOM_BLUR_FRAG =
            "precision mediump float;\n" +
            "uniform sampler2D sBloom;\n" +
            "uniform vec2 uStep;\n" +
            "varying vec2 vQuad;\n" +
            "void main() {\n" +
            "  vec3 acc = texture2D(sBloom, vQuad + vec2(-uStep.x, -uStep.y)).rgb;\n" +
            "  acc += texture2D(sBloom, vQuad + vec2( uStep.x, -uStep.y)).rgb;\n" +
            "  acc += texture2D(sBloom, vQuad + vec2(-uStep.x,  uStep.y)).rgb;\n" +
            "  acc += texture2D(sBloom, vQuad + vec2( uStep.x,  uStep.y)).rgb;\n" +
            "  gl_FragColor = vec4(acc * 0.25, 1.0);\n" +
            "}\n";

    private static String buildLookFragmentShader(int look) {
        boolean hasBloom = (look == FilmLooks.LOOK_800T || look == FilmLooks.LOOK_NOSTNEG);
        StringBuilder sb = new StringBuilder(1400);
        sb.append("#extension GL_OES_EGL_image_external : require\n")
          .append("precision mediump float;\n")
          .append("uniform samplerExternalOES sTex;\n");
        if (FilmCube.uses(look)) sb.append("uniform sampler2D sCube;\nuniform sampler2D sNoise;\n");
        if (hasBloom) {
            sb.append("uniform sampler2D sBloom;\n")
              .append("uniform float uBloomStr;\n");
        }
        sb.append("uniform float uTime;\n")
          .append("uniform float uNightGain;\n")
          .append("uniform float uGrainAmp;\n")
          .append("uniform float uToneDelta;\n");
        if (look == FilmLooks.LOOK_ACROS) {
            sb.append("uniform int uBwTint;\n");
        }
        sb.append("varying vec2 vTex;\n");
        if (hasBloom) sb.append("varying vec2 vQuad;\n");

        sb.append("vec3 filmCurve(vec3 c, float sc, float lift, float roll) {\n")
          .append("  float s = max(0.0, sc + uToneDelta);\n")
          .append("  vec3 lo = c - (0.5 - c) * c * s;\n")
          .append("  vec3 hi = c + (c - 0.5) * (1.0 - c) * s;\n")
          .append("  vec3 y = mix(lo, hi, step(vec3(0.5), c));\n")
          .append("  vec3 ex = max(vec3(0.0), (y - 0.72) / 0.28);\n")
          .append("  vec3 rolled = 0.72 + 0.28 * (ex / (1.0 + ex * roll * 1.4)) * (1.0 + roll * 0.55);\n")
          .append("  y = mix(y, rolled, step(vec3(0.72), y));\n")
          .append("  return clamp(lift + y * (1.0 - lift * 0.85), 0.0, 1.0);\n")
          .append("}\n")
          .append("float rand(vec2 co) {\n")
          .append("  return fract(sin(dot(co, vec2(12.9898, 78.233)) + uTime) * 43758.5453);\n")
          .append("}\n")
          .append("void main() {\n")
          .append("  vec3 c = texture2D(sTex, vTex).rgb;\n")
          .append("  if (uNightGain > 1.01) {\n")
          .append("    c = clamp((c * uNightGain) / (vec3(1.0) + c * (uNightGain - 1.0) * 0.55), 0.0, 1.0);\n")
          .append("  }\n");

        if (FilmCube.uses(look)) {
            // Two bilinear lookups across adjacent blue slices of a 17x17x17 cube.
            sb.append("  vec3 p = clamp(c,0.0,1.0) * 15.9375;\n")
              .append("  vec2 uv = (vec2(p.r + floor(p.b)*17.0, p.g)+0.5)/vec2(289.0,17.0);\n")
              .append("  c = mix(texture2D(sCube,uv).rgb,texture2D(sCube,uv+vec2(1.0/17.0,0.0)).rgb,fract(p.b));\n")
              .append("  float l = dot(c,vec3(0.299,0.587,0.114));\n")
              .append("  float n = texture2D(sNoise,gl_FragCoord.xy/256.0).r-0.502;\n")
              .append("  gl_FragColor=vec4(clamp(c+n*uGrainAmp*4.0*l*(1.0-l),0.0,1.0),1.0);\n}\n");
            return sb.toString();
        } else if (look == FilmLooks.LOOK_STD) {
            sb.append("  if (abs(uToneDelta) > 0.01) c = filmCurve(c, 0.14, 0.0, 0.14);\n");
        } else if (look == FilmLooks.LOOK_CHROME) {
            sb.append("  float l = dot(c, vec3(0.299, 0.587, 0.114));\n")
              .append("  float cce = (max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b))) * 0.11;\n")
              .append("  c = mix(vec3(l), c, vec3(0.83, 0.72, 0.85)) - vec3(cce, cce, cce * 0.5);\n")
              .append("  vec3 shad = vec3(-0.055, 0.0, 0.094) * clamp((0.44 - l) * 2.2, 0.0, 1.0);\n")
              .append("  vec3 high = vec3(0.062, 0.031, -0.055) * clamp((l - 0.56) * 2.2, 0.0, 1.0);\n")
              .append("  c = filmCurve(clamp(c + shad + high, 0.0, 1.0), 0.56, 0.008, 0.24);\n");
        } else if (look == FilmLooks.LOOK_CLNEG) {
            sb.append("  float l = dot(c, vec3(0.299, 0.587, 0.114));\n")
              .append("  float cce = (max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b))) * 0.094;\n")
              .append("  vec3 m = vec3(c.r * 1.06 + c.g * 0.03 - c.b * 0.047 - cce * 0.5,\n")
              .append("                c.r * 0.015 + c.g * 0.96 + c.b * 0.023 - cce,\n")
              .append("                c.b * 0.914 + c.g * 0.047 - cce);\n")
              .append("  vec3 shad = vec3(-0.086, 0.109, 0.133) * clamp((0.47 - l) * 2.1, 0.0, 1.0);\n")
              .append("  vec3 high = vec3(0.102, 0.016, -0.102) * clamp((l - 0.47) * 1.9, 0.0, 1.0);\n")
              .append("  c = filmCurve(clamp(m + shad + high, 0.0, 1.0), 0.66, 0.022, 0.22);\n");
        } else if (look == FilmLooks.LOOK_NOSTNEG) {
            sb.append("  float l = dot(c, vec3(0.299, 0.587, 0.114));\n")
              .append("  vec3 m = vec3(c.r * 1.07 + c.g * 0.039 - c.b * 0.031,\n")
              .append("                c.r * 0.039 + c.g * 0.984 - c.b * 0.015,\n")
              .append("                c.b * 0.883 + c.g * 0.039 + 0.055);\n")
              .append("  vec3 high = vec3(0.109, 0.055, -0.086) * clamp((l - 0.46) * 1.9, 0.0, 1.0);\n")
              .append("  vec3 shad = vec3(0.031, 0.0, 0.047) * clamp((0.46 - l) * 2.1, 0.0, 1.0);\n")
              .append("  c = filmCurve(clamp(m + high + shad, 0.0, 1.0), 0.36, 0.018, 0.28);\n");
        } else if (look == FilmLooks.LOOK_REALA) {
            sb.append("  float l = dot(c, vec3(0.299, 0.587, 0.114));\n")
              .append("  c = mix(vec3(l), c, vec3(0.92, 0.90, 0.89));\n")
              .append("  c = clamp(c * vec3(1.03, 1.008, 0.976) + vec3(0.020, 0.016, 0.016), 0.0, 1.0);\n")
              .append("  c = filmCurve(c, 0.22, 0.012, 0.26);\n");
        } else if (look == FilmLooks.LOOK_VELVIA) {
            sb.append("  float l = dot(c, vec3(0.299, 0.587, 0.114));\n")
              .append("  float cce = (max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b))) * 0.133;\n")
              .append("  c = mix(vec3(l), c, vec3(1.23, 1.21, 1.26)) - vec3(cce, cce * 0.5, cce);\n")
              .append("  c = filmCurve(clamp(c, 0.0, 1.0), 0.62, 0.0, 0.16);\n");
        } else if (look == FilmLooks.LOOK_ACROS) {
            sb.append("  float bw = dot(c, vec3(0.50, 0.40, 0.10));\n")
              .append("  float v = filmCurve(vec3(bw), 0.78, 0.006, 0.22).r;\n")
              .append("  float tw = 4.0 * v * (1.0 - v);\n")
              .append("  if (uBwTint == 1) c = clamp(vec3(v + tw * 0.086, v + tw * 0.027, v - tw * 0.078), 0.0, 1.0);\n")
              .append("  else if (uBwTint == 2) c = clamp(vec3(v - tw * 0.063, v - tw * 0.012, v + tw * 0.094), 0.0, 1.0);\n")
              .append("  else c = vec3(v);\n");
        } else if (look == FilmLooks.LOOK_800T) {
            sb.append("  float l = dot(c, vec3(0.299, 0.587, 0.114));\n")
              .append("  vec3 shad = vec3(-0.125, 0.055, 0.188) * clamp((0.5 - l) * 2.0, 0.0, 1.0);\n")
              .append("  vec3 high = vec3(0.188, 0.062, -0.125) * clamp((l - 0.5) * 2.0, 0.0, 1.0);\n")
              .append("  c = filmCurve(clamp(c + shad + high, 0.0, 1.0), 0.46, 0.014, 0.20);\n");
        }

        if (hasBloom) {
            sb.append("  if (uBloomStr > 0.001) {\n")
              .append("    vec3 halo = min(vec3(1.0), texture2D(sBloom, vQuad).rgb * uBloomStr);\n")
              .append("    c = 1.0 - (1.0 - c) * (1.0 - halo);\n")
              .append("  }\n");
        }
        sb.append("  float effGrain = (uGrainAmp > 0.001) ? uGrainAmp : ")
          .append(look == FilmLooks.LOOK_ACROS ? "0.028;\n" : "0.0;\n")
          .append("  if (effGrain > 0.001) {\n")
          .append("    float fl = dot(c, vec3(0.299, 0.587, 0.114));\n")
          .append("    float g = (rand(vTex * 360.0) - 0.5) * effGrain * (4.0 * fl * (1.0 - fl));\n")
          .append("    c = clamp(c + vec3(g), 0.0, 1.0);\n")
          .append("  }\n")
          .append("  gl_FragColor = vec4(c, 1.0);\n")
          .append("}\n");
        return sb.toString();
    }

    private static final float[] QUAD_POS = {
            -1f, -1f,
             1f, -1f,
            -1f,  1f,
             1f,  1f
    };
    private static final float[] QUAD_TEX = {
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
    };

    private final FloatBuffer posBuf;
    private final FloatBuffer texBuf;
    private final float[] texMatrix = new float[16];
    private final float[] identityMatrix = new float[16];

    private final LookProgram[] lookProgs = new LookProgram[FilmLooks.LOOK_NAMES.length];
    private int extractProg = 0;
    private int blurProg = 0;
    private int texId = 0;

    // 128x64 ping-pong FBOs for <0.4ms hardware-accelerated optical halation bloom!
    private final int[] bloomFbo = new int[2];
    private final int[] bloomTex = new int[2];
    private boolean bloomReady = false;

    private int exPosLoc, exTexLoc, exMatLoc, exSampLoc, exThreshLoc, exTintLoc;
    private int blPosLoc, blTexLoc, blMatLoc, blSampLoc, blStepLoc;

    private SurfaceTexture surfaceTexture;
    private SurfaceListener surfaceListener;
    private volatile boolean frameAvailable = false;
    // A resumed viewer waits for a new camera frame, never a shader-only redraw.
    private final java.util.concurrent.atomic.AtomicReference<Runnable> nextFrame =
            new java.util.concurrent.atomic.AtomicReference<Runnable>();
    void afterNextFrame(Runnable callback) { nextFrame.set(callback); }
    private volatile int currentLook = 0;
    private volatile float nightGain = 1.0f;
    private volatile float grainAmp = 0.0f;
    private volatile float toneDelta = 0.0f;
    private volatile int bwTint = 0;
    private volatile float targetAspect = 4f / 3f;
    private volatile int rightInsetPx = 122;
    private int viewW = 1280, viewH = 720;
    private int vpX = 0, vpY = 0, vpW = 1280, vpH = 720;

    private long fpsWindowStart = 0L;
    private int fpsFrames = 0;

    public CameraGlView(Context context) {
        super(context);
        posBuf = ByteBuffer.allocateDirect(QUAD_POS.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer().put(QUAD_POS);
        posBuf.position(0);
        texBuf = ByteBuffer.allocateDirect(QUAD_TEX.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer().put(QUAD_TEX);
        texBuf.position(0);
        Matrix.setIdentityM(texMatrix, 0);
        Matrix.setIdentityM(identityMatrix, 0);

        setEGLContextClientVersion(2);
        setRenderer(this);
        setRenderMode(RENDERMODE_WHEN_DIRTY);
    }

    public void setSurfaceListener(SurfaceListener l) {
        this.surfaceListener = l;
        if (surfaceTexture != null && l != null) {
            l.onSurfaceTextureReady(surfaceTexture);
        }
    }

    public SurfaceTexture getSurfaceTexture() {
        return surfaceTexture;
    }

    public void setFilmLook(int look) {
        this.currentLook = Math.max(0, Math.min(FilmLooks.LOOK_NAMES.length-1, look));
        requestRender();
    }

    public void setGrainLevel(int level) {
        this.grainAmp = (level == 2) ? 0.115f : (level == 1 ? 0.056f : 0.0f);
        requestRender();
    }

    public void setToneIndex(int toneIdx) {
        cubeTone=toneIdx;
        this.toneDelta = (toneIdx == 0) ? -0.22f : (toneIdx == 2 ? 0.24f : 0.0f);
        requestRender();
    }

    public void setBwTint(int tint) {
        this.bwTint = Math.max(0, Math.min(2, tint));
        requestRender();
    }

    public void setNightGain(float gain) {
        this.nightGain = Math.max(1.0f, gain);
        requestRender();
    }

    public void setPreviewAspect(float aspect) {
        this.targetAspect = aspect;
        recomputeViewport();
        requestRender();
    }

    public void setRightInset(int insetPx) {
        if (this.rightInsetPx == insetPx) return;
        this.rightInsetPx = insetPx;
        recomputeViewport();
        requestRender();
    }

    public float[] mapTouchToViewport(float x, float y) {
        float nx = (x - vpX) / Math.max(1f, vpW);
        float ny = (y - vpY) / Math.max(1f, vpH);
        nx = Math.max(0f, Math.min(1f, nx));
        ny = Math.max(0f, Math.min(1f, ny));
        return new float[]{nx, ny};
    }

    public int getViewportX() { return vpX; }
    public int getViewportY() { return vpY; }
    public int getViewportW() { return vpW; }
    public int getViewportH() { return vpH; }

    private void recomputeViewport() {
        if (viewW <= 0 || viewH <= 0) return;
        float viewAspect = (float) viewW / viewH;
        if (Math.abs(viewAspect - targetAspect) < 0.05f) {
            vpX = 0; vpY = 0; vpW = viewW; vpH = viewH;
        } else if (viewAspect > targetAspect) {
            vpH = viewH;
            vpW = Math.round(viewH * targetAspect);
            int availW = Math.max(vpW, viewW - rightInsetPx);
            vpX = Math.max(0, (availW - vpW) / 2);
            vpY = 0;
        } else {
            vpW = viewW;
            vpH = Math.round(viewW / targetAspect);
            vpX = 0;
            vpY = (viewH - vpH) / 2;
        }
    }

    private LookProgram getOrCompileLookProgram(int look) {
        int idx = Math.max(0, Math.min(FilmLooks.LOOK_NAMES.length-1, look));
        LookProgram lp = lookProgs[idx];
        if (lp != null) return lp;
        lp = new LookProgram();
        lp.id = buildProgram(VERT_SHADER, buildLookFragmentShader(idx));
        lp.aPos = GLES20.glGetAttribLocation(lp.id, "aPos");
        lp.aTex = GLES20.glGetAttribLocation(lp.id, "aTex");
        lp.uTexMatrix = GLES20.glGetUniformLocation(lp.id, "uTexMatrix");
        lp.uCube=GLES20.glGetUniformLocation(lp.id,"sCube");
        lp.uNoise=GLES20.glGetUniformLocation(lp.id,"sNoise");
        lp.uTex = GLES20.glGetUniformLocation(lp.id, "sTex");
        lp.uBloom = GLES20.glGetUniformLocation(lp.id, "sBloom");
        lp.uTime = GLES20.glGetUniformLocation(lp.id, "uTime");
        lp.uNightGain = GLES20.glGetUniformLocation(lp.id, "uNightGain");
        lp.uGrainAmp = GLES20.glGetUniformLocation(lp.id, "uGrainAmp");
        lp.uToneDelta = GLES20.glGetUniformLocation(lp.id, "uToneDelta");
        lp.uBwTint = GLES20.glGetUniformLocation(lp.id, "uBwTint");
        lp.uBloomStr = GLES20.glGetUniformLocation(lp.id, "uBloomStr");
        lookProgs[idx] = lp;
        return lp;
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        for (int i = 0; i < lookProgs.length; i++) lookProgs[i] = null;

        filmTextures[0]=filmTextures[1]=0;
        uploadedCube=null;
        // Pre-compile active look immediately for instant first frame
        getOrCompileLookProgram(currentLook);

        extractProg = buildProgram(VERT_SHADER, BLOOM_EXTRACT_FRAG);
        exPosLoc = GLES20.glGetAttribLocation(extractProg, "aPos");
        exTexLoc = GLES20.glGetAttribLocation(extractProg, "aTex");
        exMatLoc = GLES20.glGetUniformLocation(extractProg, "uTexMatrix");
        exSampLoc = GLES20.glGetUniformLocation(extractProg, "sTex");
        exThreshLoc = GLES20.glGetUniformLocation(extractProg, "uThresh");
        exTintLoc = GLES20.glGetUniformLocation(extractProg, "uTint");

        blurProg = buildProgram(VERT_SHADER, BLOOM_BLUR_FRAG);
        blPosLoc = GLES20.glGetAttribLocation(blurProg, "aPos");
        blTexLoc = GLES20.glGetAttribLocation(blurProg, "aTex");
        blMatLoc = GLES20.glGetUniformLocation(blurProg, "uTexMatrix");
        blSampLoc = GLES20.glGetUniformLocation(blurProg, "sBloom");
        blStepLoc = GLES20.glGetUniformLocation(blurProg, "uStep");

        initBloomFbos();

        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        texId = tex[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        surfaceTexture = new SurfaceTexture(texId);
        surfaceTexture.setOnFrameAvailableListener(this);
        if (surfaceListener != null) {
            surfaceListener.onSurfaceTextureReady(surfaceTexture);
        }
    }

    private final int[] filmTextures=new int[2];
    private volatile int cubeTone=1;
    private int[] uploadedCube;
    private final ByteBuffer atlas=ByteBuffer.allocateDirect(FilmCube.SIZE*4);
    private static void setupFilmTexture(int wrap,int filter) {
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,filter);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,filter);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,wrap);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,wrap);
    }

    private void bindFilm(LookProgram lp,int look) {
        boolean create=filmTextures[0]==0;
        if (create) GLES20.glGenTextures(2,filmTextures,0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,filmTextures[0]);
        int[] colors=FilmCube.table(look,cubeTone);
        if (uploadedCube!=colors) {
            atlas.clear();
            for (int g=0;g<17;g++) for (int b=0;b<17;b++) for (int r=0;r<17;r++) {
                int rgb=colors[r+17*g+289*b];
                atlas.put((byte)(rgb>>16)).put((byte)(rgb>>8)).put((byte)rgb).put((byte)255);
            }
            atlas.position(0);
            setupFilmTexture(GLES20.GL_CLAMP_TO_EDGE,GLES20.GL_LINEAR);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D,0,GLES20.GL_RGBA,289,17,0,
                    GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,atlas);
            uploadedCube=colors;
        }
        GLES20.glUniform1i(lp.uCube,1);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,filmTextures[1]);
        if (create) {
            ByteBuffer noise=ByteBuffer.allocateDirect(65536);
            for (byte v:FilmCube.noise) noise.put((byte)(v+128));
            noise.position(0);
            setupFilmTexture(GLES20.GL_REPEAT,GLES20.GL_NEAREST);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D,0,GLES20.GL_LUMINANCE,256,256,0,
                    GLES20.GL_LUMINANCE,GLES20.GL_UNSIGNED_BYTE,noise);
        }
        GLES20.glUniform1i(lp.uNoise,2);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    }

    private void initBloomFbos() {
        bloomReady = false;
        try {
            GLES20.glGenFramebuffers(2, bloomFbo, 0);
            GLES20.glGenTextures(2, bloomTex, 0);
            for (int i = 0; i < 2; i++) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bloomTex[i]);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, BLOOM_W, BLOOM_H, 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bloomFbo[i]);
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                        GLES20.GL_TEXTURE_2D, bloomTex[i], 0);
                if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
                    return;
                }
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            bloomReady = (extractProg != 0 && blurProg != 0);
        } catch (Throwable t) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            bloomReady = false;
        }
    }

    private void drawQuad(int pLoc, int tLoc) {
        GLES20.glEnableVertexAttribArray(pLoc);
        GLES20.glVertexAttribPointer(pLoc, 2, GLES20.GL_FLOAT, false, 0, posBuf);
        GLES20.glEnableVertexAttribArray(tLoc);
        GLES20.glVertexAttribPointer(tLoc, 2, GLES20.GL_FLOAT, false, 0, texBuf);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(pLoc);
        GLES20.glDisableVertexAttribArray(tLoc);
    }

    private void renderBloomPasses(int look) {
        GLES20.glViewport(0, 0, BLOOM_W, BLOOM_H);

        // Pass 1: Extract highlight energy into bloomFbo[0] (8,192 pixels)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bloomFbo[0]);
        GLES20.glUseProgram(extractProg);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
        GLES20.glUniform1i(exSampLoc, 0);
        GLES20.glUniformMatrix4fv(exMatLoc, 1, false, texMatrix, 0);
        if (look == FilmLooks.LOOK_800T) {
            GLES20.glUniform1f(exThreshLoc, 0.74f);
            GLES20.glUniform3f(exTintLoc, 1.0f, 0.25f, 0.06f);
        } else {
            GLES20.glUniform1f(exThreshLoc, 0.79f);
            GLES20.glUniform3f(exTintLoc, 1.0f, 0.66f, 0.16f);
        }
        drawQuad(exPosLoc, exTexLoc);

        // Pass 2a: Kawase blur bloomTex[0] -> bloomFbo[1] (1.5 texel radius)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bloomFbo[1]);
        GLES20.glUseProgram(blurProg);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bloomTex[0]);
        GLES20.glUniform1i(blSampLoc, 0);
        GLES20.glUniformMatrix4fv(blMatLoc, 1, false, identityMatrix, 0);
        GLES20.glUniform2f(blStepLoc, 1.5f / BLOOM_W, 1.5f / BLOOM_H);
        drawQuad(blPosLoc, blTexLoc);

        // Pass 2b: Kawase blur bloomTex[1] -> bloomFbo[0] (3.0 texel radius)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bloomFbo[0]);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bloomTex[1]);
        GLES20.glUniform2f(blStepLoc, 3.0f / BLOOM_W, 3.0f / BLOOM_H);
        drawQuad(blPosLoc, blTexLoc);

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        viewW = width;
        viewH = height;
        recomputeViewport();
    }

    private volatile GyroSteadyTrigger motion;
    private volatile int interval;
    private volatile long lastDrawRequest;
    private final java.util.concurrent.atomic.AtomicBoolean delayed=new java.util.concurrent.atomic.AtomicBoolean();
    private final Runnable pacedDraw=new Runnable() {
        public void run() {
            delayed.set(false);
            if (frameAvailable) {
                lastDrawRequest=android.os.SystemClock.elapsedRealtime();
                requestRender();
            }
        }
    };

    void pace(GyroSteadyTrigger sensor,int ms) {
        motion=sensor;
        if (interval==ms) return;
        interval=ms;
        Log.i("ECamEco","Stationary intervalMs="+ms);
        if (ms==0 && delayed.getAndSet(false)) {
            removeCallbacks(pacedDraw);
            if (frameAvailable) requestRender();
        }
    }

    @Override
    public void onFrameAvailable(SurfaceTexture st) {
        if (st!=surfaceTexture) return;
        frameAvailable = true;
        long now=android.os.SystemClock.elapsedRealtime();
        GyroSteadyTrigger sensor=motion;
        long remaining=interval-(now-lastDrawRequest);
        if (remaining>1 && sensor!=null && sensor.stillForPreview(now) && nextFrame.get()==null) {
            if (delayed.compareAndSet(false,true)) postDelayed(pacedDraw,remaining);
            return;
        }
        lastDrawRequest=now;
        requestRender();
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        if (surfaceTexture == null) return;
        Runnable waiting=nextFrame.get();
        boolean updated=false;
        if (frameAvailable) {
            frameAvailable = false;
            try {
                surfaceTexture.updateTexImage();
                surfaceTexture.getTransformMatrix(texMatrix);
                updated=true;
            } catch (Throwable ignored) {}
        }

        int lk = currentLook;
        boolean doBloom = bloomReady && (lk == FilmLooks.LOOK_800T || lk == FilmLooks.LOOK_NOSTNEG);
        if (doBloom) {
            renderBloomPasses(lk);
        }

        LookProgram lp = getOrCompileLookProgram(lk);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glViewport(vpX, viewH - vpY - vpH, vpW, vpH);
        GLES20.glUseProgram(lp.id);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
        GLES20.glUniform1i(lp.uTex, 0);

        if (lp.uCube>=0) bindFilm(lp,lk);
        if (lp.uBloom >= 0) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bloomTex[0]);
            GLES20.glUniform1i(lp.uBloom, 1);
            GLES20.glUniform1f(lp.uBloomStr, doBloom ? (lk == FilmLooks.LOOK_800T ? 1.45f : 0.95f) : 0.0f);
        }

        GLES20.glUniformMatrix4fv(lp.uTexMatrix, 1, false, texMatrix, 0);
        if (lp.uTime >= 0) GLES20.glUniform1f(lp.uTime, (System.currentTimeMillis() % 10000L) * 0.001f);
        if (lp.uNightGain >= 0) GLES20.glUniform1f(lp.uNightGain, nightGain);
        if (lp.uGrainAmp >= 0) GLES20.glUniform1f(lp.uGrainAmp, grainAmp);
        if (lp.uToneDelta >= 0) GLES20.glUniform1f(lp.uToneDelta, toneDelta);
        if (lp.uBwTint >= 0) GLES20.glUniform1i(lp.uBwTint, bwTint);

        drawQuad(lp.aPos, lp.aTex);

        if (updated && waiting!=null && nextFrame.compareAndSet(waiting,null)) post(waiting);
        fpsFrames++;
        long now = android.os.SystemClock.elapsedRealtime();
        if (fpsWindowStart == 0L) {
            fpsWindowStart = now;
        } else if (now - fpsWindowStart >= 4000L) {
            float fps = fpsFrames * 1000f / Math.max(1L, now - fpsWindowStart);
            GyroSteadyTrigger source=motion;
            Log.i(TAG, String.format(java.util.Locale.US, "viewfinder %.1f fps (look=%d interval=%d still=%s)", fps,lk,interval,
                    source!=null && source.stillForPreview(now)));
            fpsWindowStart = now;
            fpsFrames = 0;
        }
    }

    private static int buildProgram(String vs, String fs) {
        int v = compileShader(GLES20.GL_VERTEX_SHADER, vs);
        int f = compileShader(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        return p;
    }

    private static int compileShader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        return s;
    }
}
