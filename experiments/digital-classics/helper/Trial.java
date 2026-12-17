package com.ecam.gc100;
import android.app.Activity;
import android.os.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.concurrent.*;
import android.util.Log;

public class Trial extends Activity implements TextureView.SurfaceTextureListener {
  static final int[][] SETTINGS={{0,1,3,3,3,0,0},{0,0,4,4,4,3,0},{1,0,4,3,4,1,-1},{-1,1,4,4,4,-2,-1},{-1,1,3,4,2,0,2},{0,1,1,2,4,1,1},{1,0,3,4,5,4,1},{1,0,1,5,2,-1,-2},{-1,0,5,5,3,-3,1}};
  volatile boolean active;
  volatile String meter="auto";
  boolean started;
  TextureView preview;
  TextView label;
  SurfaceTexture retained;
  public void onCreate(Bundle b){
    super.onCreate(b);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON|WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
    FrameLayout root=new FrameLayout(this);
    preview=new TextureView(this);
    preview.setSurfaceTextureListener(this);
    root.addView(preview,new FrameLayout.LayoutParams(960,720,Gravity.CENTER));
    label=new TextView(this); label.setTextColor(Color.WHITE); label.setBackgroundColor(0xcd101313);
    label.setTextSize(20); label.setPadding(24,18,24,18);label.setGravity(Gravity.CENTER);
    label.setText("E-CAM   /   Start nine exposures");
    root.addView(label,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
    label.setOnClickListener(new View.OnClickListener(){public void onClick(View v){
      if(!started && active && preview.isAvailable() && android.os.Build.MODEL.equals("EK-GC100")) {
        started=true;label.setClickable(false);
        label.setLayoutParams(new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER_HORIZONTAL|Gravity.BOTTOM));
        final SurfaceTexture surface=preview.getSurfaceTexture();
        new Thread(new Runnable(){public void run(){shoot(surface);}},"CameraTrial").start();
      }
    }});
    setContentView(root);
  }
  public void onResume(){super.onResume();active=true;}
  public void onPause(){active=false;super.onPause();}
  public void onSurfaceTextureAvailable(SurfaceTexture st,int w,int h){}
  public void onSurfaceTextureSizeChanged(SurfaceTexture st,int w,int h){}
  public void onSurfaceTextureUpdated(SurfaceTexture st){}
  public boolean onSurfaceTextureDestroyed(SurfaceTexture st){active=false;if(started){retained=st;return false;}return true;}
  void show(final String t){Log.i("ClassicTrial",t);runOnUiThread(new Runnable(){public void run(){label.setText(t);}});}
  void shoot(SurfaceTexture surface) {
    SecCameraBridge c=null;
    boolean ok=false;
    try {
      File dir=getExternalFilesDir(null);
      if(dir==null || dir.getUsableSpace()<256000000L)throw new IOException("Storage");
      if(new File(dir,"0.jpg").exists()) throw new IOException("Existing trial");
      show("Opening camera");
      c=new SecCameraBridge();c.open(0);
      c.setTelemetryListener(new SecCameraBridge.TelemetryListener(){public void onTelemetry(String speed,float f,int iso,float lv,int p,int q){meter=speed+" ISO "+iso;}});
      Object p=c.getParameters();
      c.setParam(p,"cam_mode",0); c.setPreviewSize(p,960,720); c.setPictureSize(p,4608,3456);
      c.setParam(p,"mode","a"); c.setParam(p,"aperture","f2.8"); c.setParam(p,"iso","auto");
      c.setParam(p,"flash-standby","off");c.setParam(p,"flash-mode","off");
      c.setParam(p,"whitebalance","auto"); c.setParam(p,"ois","still");
      c.setParam(p,"jpeg-thumbnail-width",0);c.setParam(p,"jpeg-thumbnail-height",0);
      c.setJpegQuality(p,94); c.setExposureCompensation(p,0);c.setParameters(p);
      c.setPreviewTexture(surface);c.startPreview();Thread.sleep(1300);
      final CountDownLatch af=new CountDownLatch(1);
      c.autoFocus(new SecCameraBridge.AfListener(){public void onAutoFocus(boolean success){Log.i("ClassicTrial","AF "+success);af.countDown();}});
      af.await(2200,TimeUnit.MILLISECONDS);
      for(int i=0;i<SETTINGS.length&&active;i++){
        int[] v=SETTINGS[i];
        show("DIGITAL CLASSICS     "+(i+1)+" / 9");
        if(i!=0)c.startPreview();
        Thread.sleep(220);
        p=c.getParameters();c.setExposureCompensation(p,v[0]);c.setParameters(p);
        c.applyFujiIspRecipe(v[1]!=0,v[2],v[3],v[4],v[5],v[6],true);
        Thread.sleep(850);
        if(!active)break;
        final byte[][] data=new byte[1][];
        final CountDownLatch ready=new CountDownLatch(1);
        SecCameraBridge.JpegListener jpeg=new SecCameraBridge.JpegListener(){public void onJpeg(byte[] b){data[0]=b;ready.countDown();}};
        String reading=meter;
        if(!c.enableRollingShutterForNextShot())throw new IOException("Rolling shutter unavailable");
        c.takePicture(jpeg);
        if(!ready.await(12,TimeUnit.SECONDS)||data[0]==null)throw new IOException("Frame missing");
        BitmapFactory.Options opt=new BitmapFactory.Options();opt.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(data[0],0,data[0].length,opt);
        if(opt.outWidth!=4608||opt.outHeight!=3456)throw new IOException("Dimensions");
        FileOutputStream stream=new FileOutputStream(new File(dir,i+".jpg"));
        try{stream.write(data[0]);}finally{stream.close();}
        Log.i("ClassicTrial","Frame "+i+" 4608x3456 "+data[0].length+" "+reading+" "+java.util.Arrays.toString(v));
        data[0]=null; ok=i==8;
      }
    }catch(Throwable t){Log.e("ClassicTrial","Capture failed",t);}
    finally{
      if(c!=null){c.setTelemetryListener(null);c.release();}
      show(ok?"Nine frames saved":"Stopped");
      runOnUiThread(new Runnable(){public void run(){started=false;if(retained!=null)retained.release();finish();}});
    }
  }
}
