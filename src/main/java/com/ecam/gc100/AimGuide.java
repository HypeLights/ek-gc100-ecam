package com.ecam.gc100;

/**
 * Leads the photographer from one panorama photo to the next. It follows the gyroscope and gravity,
 * fixes a dot in the scene where the next photo belongs, and says when the camera is on it and still.
 * No Android calls, so the host tests turn a simulated camera. One thread feeds it. View is a snapshot.
 */
final class AimGuide {
    static final int WAITING=0, FIRST=1, TURN=2, HOLD=3, BUSY=4, FULL=5;
    /** Photos in one panorama. Eight level ones already pass three quarters of a circle. */
    static final int MOST=8;
    /** Part of the field of view from one photo to the next. The rest overlaps. */
    private static final double STEP=.45;
    // The dot is inside the ring on the screen, then nearly so.
    private static final double CLOSE=Math.toRadians(2), NEAR=Math.toRadians(3.4);
    private static final int DWELL_MS=220, PATIENCE_MS=1300, ENOUGH_MS=2600;

    /** What the screen shows. Places are parts of the picture's width and height from its middle. */
    static final class View {
        final int state,count;
        final int dots;         // One once the direction is known, two before.
        final float[] x,y;
        final float roll;       // How far the camera leans from the first photo, degrees.
        final float progress;   // 0 to 1 while holding still on a dot.
        final float moving;     // Degrees per second.
        final float yaw;        // Since the first photo, degrees.
        final int direction;
        View(int state,int count,int dots,float[] x,float[] y,float roll,float progress,float moving,float yaw,int direction) {
            this.state=state; this.count=count; this.dots=dots; this.x=x; this.y=y; this.roll=roll;
            this.progress=progress; this.moving=moving; this.yaw=yaw; this.direction=direction;
        }
    }

    private final double halfW,halfH;       // Tangents of half the field of view.
    private double[] now={1,0,0, 0,1,0, 0,0,1};
    private boolean leveled;
    private long last;                       // Nanoseconds.
    private final double[] bias=new double[3], quiet=new double[3];
    private double spread=.2, moving;
    private int rest;
    private double waited;                   // Seconds of handheld readings behind the bias.
    private int state=WAITING,count,direction;
    private double[] first,previous;
    private double step,pitch;
    private long onSince,nearSince;
    private float limit=2.5f;                // Degrees per second that still give a sharp photo.
    volatile View view=new View(WAITING,0,0,new float[2],new float[2],0,0,0,0,0);

    /** @param focal pixels per radian of the 16 MP photo at this zoom */
    AimGuide(double focal,float[] knownBias) {
        halfW=Stitch.W/2/focal;
        halfH=Stitch.H/2/focal;
        if (knownBias!=null && knownBias.length==3) {
            for (int i=0;i<3;i++) bias[i]=knownBias[i];
            waited=1.5; // Worth about that much watching. It drifts with temperature.
        }
    }

    /** The exposure decides how still the camera must be. At most about two pixels of blur. */
    void exposure(double seconds) { limit=(float)Math.max(.9,Math.min(4,.036/Math.max(1e-4,seconds))); }

    float[] bias() { return new float[]{(float)bias[0],(float)bias[1],(float)bias[2]}; }

    /** Acceleration in camera directions: x right, y down, z forward. At rest it points up. */
    synchronized void gravity(double x,double y,double z) {
        double n=Math.sqrt(x*x+y*y+z*z);
        if (n<8.3 || n>11.3) return;
        x/=n; y/=n; z/=n;
        double ux=now[0]*x+now[1]*y+now[2]*z,uy=now[3]*x+now[4]*y+now[5]*z,uz=now[6]*x+now[7]*y+now[8]*z;
        // Up is -y. Turn the measured direction there, around a level axis, so the heading stays.
        double s=Math.sqrt(ux*ux+uz*uz),angle=Math.atan2(s,-uy);
        double k=(leveled ? .012 : 1)*angle/Math.max(1e-9,s);
        // Axis = u x (0,-1,0) = (uz, 0, -ux).
        if (s>1e-9) now=Stitch.times(Stitch.small(uz*k,0,-ux*k),now);
        leveled=true;
    }

    /** Turning rate in camera directions, radians per second. @return true when the next photo should be taken now */
    synchronized boolean rate(double x,double y,double z,long nanos) {
        double dt=last==0 ? 0 : (nanos-last)*1e-9;
        last=nanos;
        if (dt<=0 || dt>.25) return false;
        double[] w={x,y,z};
        learn(w,dt);
        double sx=x-bias[0],sy=y-bias[1],sz=z-bias[2];
        now=Stitch.times(now,Stitch.small(sx*dt,sy*dt,sz*dt));
        double speed=Math.toDegrees(Math.sqrt(sx*sx+sy*sy+sz*sz));
        moving+=(speed-moving)*Math.min(1,dt/.06);
        return look(nanos);
    }

    // A camera on a table reads exactly its error. In a hand that is trying to hold still, the
    // average over some seconds comes close. Never learn while the camera is being turned.
    private void learn(double[] w,double dt) {
        double off=0;
        for (int i=0;i<3;i++) { double d=w[i]-quiet[i]; quiet[i]+=d*Math.min(1,dt/.2); off+=d*d; }
        spread+=(Math.sqrt(off)-spread)*Math.min(1,dt/.2);
        boolean small=true;
        for (double q:quiet) small&=Math.abs(q)<.09;
        rest=small && spread<.016 ? rest+1 : 0;
        if (rest*dt>1) {
            for (int i=0;i<3;i++) bias[i]=quiet[i];
            waited=Math.max(waited,4);
            return;
        }
        if (state!=WAITING) return;
        double far=0;
        for (int i=0;i<3;i++) far+=(w[i]-bias[i])*(w[i]-bias[i]);
        if (Math.sqrt(far)>.09 || !small) return;
        waited=Math.min(6,waited+dt);
        for (int i=0;i<3;i++) bias[i]+=(w[i]-bias[i])*dt/Math.max(.4,waited);
    }

    /** The shutter was pressed. The first photo is taken where the camera points. */
    synchronized void begin() { state=FIRST; count=0; direction=0; view=draw(0); }

    /** A photo is being taken. No other one starts before done(). */
    synchronized void shoot() { state=BUSY; view=draw(0); }
    /** Where the camera points now. */
    synchronized double[] where() { return now.clone(); }

    /** The photo arrived, or failed. */
    synchronized void done(double[] turn,boolean good) {
        onSince=nearSince=0;
        if (good) {
            count++;
            if (count==1) {
                first=turn;
                // Held upright, the narrower side of the picture leads.
                double across=Math.abs(turn[0]),up=Math.abs(turn[1]);
                step=2*STEP*Math.atan(across>=up ? halfW : halfH);
                pitch=Math.asin(Math.max(-1,Math.min(1,-turn[5])));
            } else if (count==2) direction=Stitch.near(Stitch.yawOf(turn),Stitch.yawOf(previous))>Stitch.yawOf(previous) ? 1 : -1;
            previous=turn;
        }
        state=count==0 ? FIRST : count>=MOST ? FULL : TURN;
        view=draw(0);
    }

    // Where a direction of the world appears. x and y in halves of the picture, from the middle.
    private boolean project(double yaw,double pitch,double[] out) {
        double wx=Math.sin(yaw)*Math.cos(pitch),wy=-Math.sin(pitch),wz=Math.cos(yaw)*Math.cos(pitch);
        double cx=now[0]*wx+now[3]*wy+now[6]*wz,cy=now[1]*wx+now[4]*wy+now[7]*wz,cz=now[2]*wx+now[5]*wy+now[8]*wz;
        out[2]=Math.acos(Math.max(-1,Math.min(1,cz)));
        double near=Math.max(.05,cz);
        out[0]=cx/near/halfW/2;
        out[1]=cy/near/halfH/2;
        return cz>.05;
    }

    private boolean look(long nanos) {
        if (state!=TURN && state!=HOLD) { if (state==BUSY || state==WAITING) view=draw(0); return false; }
        double[] p=new double[3];
        double from=Stitch.yawOf(previous),best=9;
        for (int side=-1;side<=1;side+=2) {
            if (direction!=0 && side!=direction) continue;
            project(from+side*step,pitch,p);
            best=Math.min(best,p[2]);
        }
        boolean on=best<CLOSE,near=best<NEAR;
        nearSince=!near ? 0 : nearSince==0 ? nanos : nearSince;
        boolean calm=moving<limit;
        onSince=on && calm ? onSince==0 ? nanos : onSince : 0;
        state=on ? HOLD : TURN;
        float progress=onSince==0 ? 0 : Math.min(1,(nanos-onSince)/1e6f/DWELL_MS);
        view=draw(progress);
        // Nobody holds perfectly still. After a while nearly there is good enough, and some hands
        // always shake. A slightly soft photo is better than one that is never taken.
        long tried=nearSince==0 ? 0 : (nanos-nearSince)/1000000;
        return progress>=1 || tried>PATIENCE_MS && moving<2*limit || tried>ENOUGH_MS && moving<9;
    }

    private View draw(float progress) {
        float[] x=new float[2],y=new float[2];
        int dots=0;
        double[] p=new double[3];
        if (first!=null && count>0 && count<MOST && state!=WAITING) {
            double from=Stitch.yawOf(previous);
            for (int side=-1;side<=1;side+=2) {
                if (direction!=0 && side!=direction) continue;
                project(from+side*step,pitch,p);
                x[dots]=(float)p[0]; y[dots++]=(float)p[1];
            }
        }
        float roll=0,yaw=0;
        if (first!=null && count>0) {
            roll=(float)Math.toDegrees(lean(now)-lean(first));
            while (roll>180) roll-=360;
            while (roll<-180) roll+=360;
            yaw=(float)Math.toDegrees(Stitch.near(Stitch.yawOf(now),Stitch.yawOf(first))-Stitch.yawOf(first));
        }
        return new View(state,count,dots,x,y,roll,progress,(float)moving,yaw,direction);
    }
    private static double lean(double[] r) { return Math.atan2(r[3],r[4]); }
}
