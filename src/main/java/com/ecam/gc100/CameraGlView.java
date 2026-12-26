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

/** GL preview grades the incoming OES frame with a LUT built from the still recipe. */
public class CameraGlView extends GLSurfaceView implements QuickBurst.Viewfinder, GLSurfaceView.Renderer,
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
        int uCube, uNoise, uGrainAmp, uBloomStr, uExposure, uProof, uZebra;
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
        boolean bloom=FilmLooks.hasHalation(look);
        return "#extension GL_OES_EGL_image_external : require\n"
             + "precision mediump float;\n"
             + "uniform samplerExternalOES sTex;\n"
             + "uniform sampler2D sCube;\nuniform sampler2D sNoise;\n"
             + "uniform float uProof;\nuniform float uZebra;\nuniform float uExposure;\nuniform float uGrainAmp;\nvarying vec2 vTex;\n"
             + (bloom ? "uniform sampler2D sBloom;\nuniform float uBloomStr;\nvarying vec2 vQuad;\n" : "")
             + "void main() {\n"
             + "  vec3 p=clamp(texture2D(sTex,vTex).rgb*uExposure,0.0,1.0)*15.9375;\n"
             + "  if (uProof > 0.5) { gl_FragColor=vec4(p/15.9375,1.0); return; }\n"
             + "  vec2 uv=(vec2(p.r+floor(p.b)*17.0,p.g)+0.5)/vec2(289.0,17.0);\n"
             + "  vec3 c=mix(texture2D(sCube,uv).rgb,texture2D(sCube,uv+vec2(1.0/17.0,0.0)).rgb,fract(p.b));\n"
             + "  if (uGrainAmp>0.0) {\n"
             + "    float l=dot(c,vec3(0.299,0.587,0.114));\n"
             + "    float n=texture2D(sNoise,gl_FragCoord.xy/256.0).r-0.502;\n"
             + "    c=clamp(c+n*uGrainAmp*4.0*l*(1.0-l),0.0,1.0);\n"
             + "  }\n"
             + (bloom ? "  if (uBloomStr>0.0) {\n"
             + "    vec3 glow=min(vec3(1.0),texture2D(sBloom,vQuad).rgb*uBloomStr);\n"
             + "    c=1.0-(1.0-c)*(1.0-glow);\n  }\n" : "")
             + "  if (uZebra>0.5 && fract((gl_FragCoord.x+gl_FragCoord.y)/12.0)<0.42) {\n"
             + "    float y=dot(c,vec3(0.299,0.587,0.114));\n"
             + "    if (y>0.96) c=vec3(1.0,0.25,0.07);\n"
             + "    if (y<0.035) c=vec3(0.12,0.77,1.0);\n"
             + "  }\n"
             + "  gl_FragColor=vec4(c,1.0);\n}\n";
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

    // Only the small loupe uses this shader. Measure local contrast before grain,
    // bloom and the film LUT so the effects don't get highlighted as detail.
    private static final String LOUPE_FRAG =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES sTex;\n" +
            "uniform vec2 stepUV;\n" +
            "uniform float gain;\n" +
            "varying vec2 vTex;\n" +
            "float luma(vec2 uv){return dot(texture2D(sTex,uv).rgb,vec3(.299,.587,.114));}\n" +
            "void main(){\n" +
            "  vec2 x=vec2(stepUV.x,0.0), y=vec2(0.0,stepUV.y);\n" +
            "  vec3 p=texture2D(sTex,vTex).rgb;\n" +
            "  float edge=max(abs(luma(vTex+x)-luma(vTex-x)),abs(luma(vTex+y)-luma(vTex-y)));\n" +
            "  float peak=smoothstep(.15,.34,edge)*.86;\n" +
            "  gl_FragColor=vec4(mix(clamp(p*gain,0.0,1.0),vec3(.23,1.0,.79),peak),1.0);\n" +
            "}\n";
    private volatile FinderTools.Loupe loupe;
    private final FloatBuffer crop=ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private int detailProgram,detailPos,detailTex,detailMat,detailStep,detailGain;
    void setLoupe(FinderTools.Loupe value) {
        loupe=value;
        requestRender();
    }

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
    private volatile int grainLevel;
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

    private volatile boolean zebra;
    void setZebra(boolean enabled) {
        if (zebra==enabled) return;
        zebra=enabled;
        requestRender();
    }

    static final int PROOF_W=112, PROOF_H=84;
    interface ProofListener { void onProof(int[] pixels); }
    private final java.util.concurrent.atomic.AtomicReference<ProofListener> proof =
            new java.util.concurrent.atomic.AtomicReference<ProofListener>();

    void requestProof(ProofListener listener) {
        proof.set(listener);
        if (listener!=null) requestRender();
    }

    static final int GLIMPSE_W=144, GLIMPSE_H=108;
    private static final int LEVEL_W=32, LEVEL_H=24;
    interface PhotoListener {
        /** @param level linear mean brightness as the camera delivered it, 0 to 1. */
        void onPhoto(int[] finished,double level);
    }
    private volatile PhotoListener photo;
    private volatile int photoAfter=Integer.MAX_VALUE;
    /** Asks for a small finished copy of the next photo that a burst shows in the viewfinder. */
    void photoShown(PhotoListener listener) { photoAfter=Integer.MAX_VALUE; photo=listener; }

    private volatile boolean levelWanted;
    private volatile double level;
    private volatile long levelAt;
    /** Measures the picture now in the viewfinder, before an exposure lock can change it. */
    void takeLevel() { levelAt=0; levelWanted=true; requestRender(); }
    /** @return the last measurement if it was made after a time, or 0. */
    double levelSince(long time) { return levelAt>=time && levelAt!=0 ? level : 0; }

    private double readLevel(LookProgram lp) {
        final double[] sum=new double[1];
        GLES20.glUniform1f(lp.uExposure,1f);
        readProof(lp,new ProofListener() {
            public void onProof(int[] pixels) {
                for (int p:pixels) sum[0]+=Math.pow((77*(p>>16&255)+150*(p>>8&255)+29*(p&255))/65280.0,2.2);
            }
        },LEVEL_W,LEVEL_H,true);
        GLES20.glUniform1f(lp.uExposure,exposureScale);
        return sum[0]/(LEVEL_W*LEVEL_H);
    }
    /** The next frame is the burst's own picture. */
    @Override public void expectPhoto() { photoAfter=framesSeen; }

    // One small readback when the strip opens. No full-resolution frame, extra
    // camera callbacks or disk writes. The normal draw covers this scratch area.
    private void readProof(LookProgram lp, ProofListener listener, int w, int h, boolean plain) {
        ByteBuffer buf=ByteBuffer.allocateDirect(w*h*4);
        GLES20.glViewport(0,0,w,h);
        GLES20.glUniform1f(lp.uProof,plain ? 1f : 0f);
        drawQuad(lp.aPos,lp.aTex);
        GLES20.glReadPixels(0,0,w,h,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,buf);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glViewport(vpX,viewH-vpY-vpH,vpW,vpH);
        byte[] raw=new byte[w*h*4];
        buf.get(raw);
        int[] pixels=new int[w*h];
        for (int y=h-1,i=0;y>=0;y--) for (int x=0;x<w;x++,i+=4)
            pixels[y*w+x]=0xff000000|((raw[i]&255)<<16)|((raw[i+1]&255)<<8)|(raw[i+2]&255);
        listener.onProof(pixels);
    }

    public void setFilmLook(int look) {
        this.currentLook = Math.max(0, Math.min(FilmLooks.LOOK_NAMES.length-1, look));
        requestRender();
    }

    public void setGrainLevel(int level) {
        this.grainLevel = level;
        requestRender();
    }

    public void setToneIndex(int toneIdx) {
        cubeTone=toneIdx;
        requestRender();
    }

    public void setBwTint(int tint) {
        this.bwTint = Math.max(0, Math.min(2, tint));
        requestRender();
    }

    // Predict brightness relative to the continuously metered preview.
    // The cube applies any digital push separately, just like the still path.
    private volatile float exposureScale=1f;
    public void setPreviewEv(float ev){
        float scale=(float)Math.pow(2,Math.max(-8,Math.min(6,ev))/2.2);
        if(Math.abs(exposureScale-scale)<.001f)return;
        exposureScale=scale;
        requestRender();
    }

    public void setNightGain(float gain) {
        if (nightGain==gain) return;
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
        lp.uZebra=GLES20.glGetUniformLocation(lp.id,"uZebra");
        lp.uProof=GLES20.glGetUniformLocation(lp.id,"uProof");
        lp.uExposure=GLES20.glGetUniformLocation(lp.id,"uExposure");
        lp.uGrainAmp = GLES20.glGetUniformLocation(lp.id, "uGrainAmp");
        lp.uBloomStr = GLES20.glGetUniformLocation(lp.id, "uBloomStr");
        lookProgs[idx] = lp;
        return lp;
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        for (int i = 0; i < lookProgs.length; i++) lookProgs[i] = null;

        detailProgram=0;
        filmTextures[0]=filmTextures[1]=0;
        paletteKey=-1;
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
    private int paletteKey=-1;
    private float paletteGain;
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
        int tone=cubeTone, tint=bwTint;
        boolean grain=grainLevel>0;
        float gain=nightGain;
        int key=look*32+tone*8+tint*2+(grain?1:0);
        if (paletteKey!=key || paletteGain!=gain) {
            int[] colors=FilmLooks.previewTable(look,tone,tint,grain,gain);
            atlas.clear();
            for (int g=0;g<17;g++) for (int b=0;b<17;b++) for (int r=0;r<17;r++) {
                int rgb=colors[r+17*g+289*b];
                atlas.put((byte)(rgb>>16)).put((byte)(rgb>>8)).put((byte)rgb).put((byte)255);
            }
            atlas.position(0);
            setupFilmTexture(GLES20.GL_CLAMP_TO_EDGE,GLES20.GL_LINEAR);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D,0,GLES20.GL_RGBA,289,17,0,
                    GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,atlas);
            paletteKey=key;
            paletteGain=gain;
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

    private void drawLoupe(FinderTools.Loupe glass,LookProgram lp) {
        if (detailProgram==0) {
            int id=buildProgram(VERT_SHADER,LOUPE_FRAG);
            int[] ok=new int[1];
            GLES20.glGetProgramiv(id,GLES20.GL_LINK_STATUS,ok,0);
            if (ok[0]==0) {
                android.util.Log.w("GC100GL","Loupe fallback "+GLES20.glGetProgramInfoLog(id));
                GLES20.glDeleteProgram(id);
                detailProgram=-1;
            } else {
                detailProgram=id;
                detailPos=GLES20.glGetAttribLocation(id,"aPos");
                detailTex=GLES20.glGetAttribLocation(id,"aTex");
                detailMat=GLES20.glGetUniformLocation(id,"uTexMatrix");
                detailStep=GLES20.glGetUniformLocation(id,"stepUV");
                detailGain=GLES20.glGetUniformLocation(id,"gain");
                GLES20.glUseProgram(id);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(id,"sTex"),0);
            }
        }
        float u=glass.u, v=glass.v, r=u+glass.du, t=v+glass.dv;
        crop.position(0);
        crop.put(u).put(v).put(r).put(v).put(u).put(t).put(r).put(t).position(0);
        GLES20.glViewport(glass.left,viewH-glass.top-FinderTools.Loupe.H,FinderTools.Loupe.W,FinderTools.Loupe.H);
        if (detailProgram>0) {
            GLES20.glUseProgram(detailProgram);
            GLES20.glUniformMatrix4fv(detailMat,1,false,texMatrix,0);
            GLES20.glUniform2f(detailStep,1f/vpW,1f/vpH);
            GLES20.glUniform1f(detailGain,exposureScale);
            drawQuad(detailPos,detailTex,crop);
        } else {
            GLES20.glUseProgram(lp.id);
            drawQuad(lp.aPos,lp.aTex,crop);
        }
        GLES20.glViewport(vpX,viewH-vpY-vpH,vpW,vpH);
    }

    private void drawQuad(int pLoc, int tLoc) {
        drawQuad(pLoc,tLoc,texBuf);
    }

    private void drawQuad(int pLoc, int tLoc, FloatBuffer uv) {
        GLES20.glEnableVertexAttribArray(pLoc);
        GLES20.glVertexAttribPointer(pLoc, 2, GLES20.GL_FLOAT, false, 0, posBuf);
        GLES20.glEnableVertexAttribArray(tLoc);
        GLES20.glVertexAttribPointer(tLoc, 2, GLES20.GL_FLOAT, false, 0, uv);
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
            GLES20.glUniform1f(exThreshLoc, 190f/255f);
            GLES20.glUniform3f(exTintLoc, 1.0f, 0.25f, 0.06f);
        } else {
            GLES20.glUniform1f(exThreshLoc, 202f/255f);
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

    private volatile int framesSeen;
    /** Sensor frames delivered, whether or not they were drawn. */
    int framesSeen() { return framesSeen; }
    @Override public int frames() { return framesSeen; }

    private volatile long pressedAt;
    private long lastFrameAt;
    private volatile Runnable whenLive;
    /** Call just before restarting preview. Logs how long the view was frozen, then runs the callback. */
    void expectLive(long pressed,Runnable live) { whenLive=live; pressedAt=pressed; }

    @Override
    public void onFrameAvailable(SurfaceTexture st) {
        if (st!=surfaceTexture) return;
        frameAvailable = true;
        framesSeen++;
        long now=android.os.SystemClock.elapsedRealtime();
        if (lastFrameAt!=0 && now-lastFrameAt>150) Log.i("ECamReview","view gap ms="+(now-lastFrameAt));
        lastFrameAt=now;
        long pressed=pressedAt;
        if (pressed!=0) {
            pressedAt=0;
            Log.i("ECamReview","liveMs="+(now-pressed));
            Runnable live=whenLive;
            whenLive=null;
            if (live!=null) live.run();
        }
        GyroSteadyTrigger sensor=motion;
        long remaining=interval-(now-lastDrawRequest);
        if (remaining>1 && sensor!=null && sensor.stillForPreview(now) && nextFrame.get()==null && photo==null) {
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
        boolean doBloom = bloomReady && FilmLooks.hasHalation(lk);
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
            // Unit 1 holds the grade and unit 2 holds grain. Keep bloom independent.
            GLES20.glActiveTexture(GLES20.GL_TEXTURE3);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bloomTex[0]);
            GLES20.glUniform1i(lp.uBloom, 3);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glUniform1f(lp.uBloomStr, doBloom ? (lk == FilmLooks.LOOK_800T ? 310f/256f : 215f/256f) : 0.0f);
        }

        GLES20.glUniformMatrix4fv(lp.uTexMatrix, 1, false, texMatrix, 0);
        // The full JPEG is reduced by ~4.8x at fit-to-screen. Avoid
        // magnifying its grain into full-size viewfinder speckles.
        float amplitude=FilmLooks.grainAmplitude(lk,grainLevel);
        GLES20.glUniform1f(lp.uExposure,exposureScale);
        GLES20.glUniform1f(lp.uGrainAmp,amplitude*(FilmCube.uses(lk)?0.0021f:0.0029f));

        ProofListener listener=proof.getAndSet(null);
        if (listener!=null) readProof(lp,listener,PROOF_W,PROOF_H,true);
        if (levelWanted) {
            levelWanted=false;
            level=readLevel(lp);
            levelAt=android.os.SystemClock.elapsedRealtime();
        }
        final PhotoListener shown=photo;
        if (shown!=null && updated && framesSeen>photoAfter) {
            photo=null;
            final double bright=readLevel(lp);
            GLES20.glUniform1f(lp.uZebra,0f);
            readProof(lp,new ProofListener() {
                public void onProof(int[] pixels) { shown.onPhoto(pixels,bright); }
            },GLIMPSE_W,GLIMPSE_H,false);
        }
        GLES20.glUniform1f(lp.uZebra,zebra ? 1f : 0f);
        GLES20.glUniform1f(lp.uProof,0f);
        drawQuad(lp.aPos, lp.aTex);
        // Last pass only. No meter, thumbnail or save path reads these pixels.
        FinderTools.Loupe glass=loupe;
        if (glass!=null) drawLoupe(glass,lp);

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
