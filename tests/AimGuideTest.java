package com.ecam.gc100;

import java.util.Random;

/** Turns a simulated camera by hand, with tremor and the GC100's gyroscope error, and lets the guide lead. */
final class AimGuideTest {
    private static int checks,wait;
    private static void check(boolean ok,String what) { checks++; if (!ok) throw new AssertionError(what); }
    private static final double DT=.01;

    /** Somebody who follows the dot with a delay, overshoots a little and never holds quite still. */
    private static final class Person {
        final Random dice;
        final AimGuide guide;
        final double[] error;
        double[] r;
        double vx,vy,vz,tx,ty,tz,shake=1;
        long time=1000000000L;
        Person(long seed,AimGuide guide,double[] error,double yaw,double pitch,double roll) {
            dice=new Random(seed); this.guide=guide; this.error=error; r=Stitch.turn(yaw,pitch,roll);
        }
        /** Moves toward a wanted rate in camera directions, radians per second. */
        boolean step(double wx,double wy,double wz) {
            vx+=(wx-vx)*DT/.15; vy+=(wy-vy)*DT/.15; vz+=(wz-vz)*DT/.15;
            tx+=(-tx/.12+dice.nextGaussian()*.11)*DT*3; ty+=(-ty/.12+dice.nextGaussian()*.11)*DT*3; tz+=(-tz/.12+dice.nextGaussian()*.06)*DT*3;
            double x=vx+shake*tx,y=vy+shake*ty,z=vz+shake*tz;
            r=Stitch.times(r,Stitch.small(x*DT,y*DT,z*DT));
            time+=10000000L;
            // Gravity in camera directions, with the shaking of a hand.
            double n=9.81;
            guide.gravity(-r[3]*n+dice.nextGaussian()*.25,-r[4]*n+dice.nextGaussian()*.25,-r[5]*n+dice.nextGaussian()*.25);
            return guide.rate(x+error[0]+dice.nextGaussian()*.004,y+error[1]+dice.nextGaussian()*.004,z+error[2]+dice.nextGaussian()*.004,time);
        }
        boolean still() { return step(0,0,0); }
        /** Turns so that the dot moves to the middle. */
        boolean follow(int dot,double halfW,double halfH) {
            AimGuide.View v=guide.view;
            if (v.dots==0) return still();
            int i=Math.min(dot,v.dots-1);
            double x=Math.max(-.5,Math.min(.5,v.x[i]))*2*halfW,y=Math.max(-.5,Math.min(.5,v.y[i]))*2*halfH;
            return step(-y*1.6,x*1.6,-Math.toRadians(v.roll)*.6);
        }
    }

    private static double[] run(long seed,double roll,int side,double[] error,boolean known,int photos,String name) { return run(seed,roll,side,error,known,photos,name,1,1/60.0); }
    private static double[] run(long seed,double roll,int side,double[] error,boolean known,int photos,String name,double shake,double seconds) {
        double focal=Stitch.FOCAL,halfW=Stitch.W/2/focal,halfH=Stitch.H/2/focal;
        float[] told=known ? new float[]{(float)error[0],(float)error[1],(float)error[2]} : null;
        AimGuide g=new AimGuide(focal,told);
        g.exposure(seconds);
        Person p=new Person(seed,g,error,40,3,roll);
        p.shake=shake;
        for (int i=0;i<200;i++) p.still(); // Two seconds of composing.
        g.begin();
        double[][] at=new double[photos][];
        double fastest=0;
        int longest=0;
        for (int n=0;n<photos;n++) {
            if (n>0) {
                int ticks=0;
                boolean fire=false;
                for (;ticks<1200 && !fire;ticks++) fire=p.follow(side>0 ? 1 : 0,halfW,halfH);
                check(fire,name+": photo "+n+" was never taken");
                longest=Math.max(longest,ticks);
                check(ticks>40,name+": photo "+n+" came too early");
                fastest=Math.max(fastest,g.view.moving);
            }
            g.shoot();
            double[] thought=g.where();
            at[n]=p.r.clone();
            check(g.view.state==AimGuide.BUSY,"busy");
            for (int i=0;i<130;i++) check(!p.still(),"no second photo while busy"); // The camera works.
            g.done(thought,true);
            check(g.view.count==n+1,"count");
            check(g.view.dots==(n==0 ? 2 : n+1==AimGuide.MOST ? 0 : 1),name+": dots after photo "+n);
        }
        double wide=2*.45*Math.toDegrees(Math.atan(Math.abs(roll)>45 ? halfH : halfW)),worst=0,tilt=0;
        for (int n=1;n<photos;n++) {
            double turned=Math.toDegrees(Stitch.near(Stitch.yawOf(at[n]),Stitch.yawOf(at[n-1]))-Stitch.yawOf(at[n-1]));
            worst=Math.max(worst,Math.abs(turned-side*wide));
            tilt=Math.max(tilt,Math.abs(Math.toDegrees(Math.asin(-at[n][5])-Math.asin(-at[0][5]))));
        }
        check(fastest<5*shake+2,name+": moving "+fastest);
        wait=Math.max(wait,longest);
        return new double[]{worst,tilt};
    }

    public static void main(String[] a) {
        // Rotations agree with each other.
        double[] t=Stitch.turn(30,10,-20),back=Stitch.vector(t);
        double[] again=Stitch.small(back[0],back[1],back[2]);
        for (int i=0;i<9;i++) check(Math.abs(again[i]-t[i])<1e-12,"rotation vector");
        check(Math.abs(Math.toDegrees(Stitch.yawOf(t))-30)<1e-9,"yaw");
        check(t[5]<0,"pitch up looks up");
        Stitch s=new Stitch(3054,-.031);
        s.views.add(new Stitch.View(t));
        double[] uv=new double[2],xy=new double[2];
        for (int x=0;x<4608;x+=921) for (int y=0;y<3456;y+=691) {
            s.canvas(s.views.get(0),x,y,uv);
            check(s.photo(s.views.get(0),uv[0],uv[1],xy) && Math.hypot(xy[0]-x,xy[1]-y)<.01,"there and back "+x+" "+y);
        }
        int[] box=Stitch.inside(new boolean[][]{{false,true,true,true},{true,true,true,true},{true,true,true,false}});
        check(java.util.Arrays.equals(box,new int[]{0,1,3,3}) || java.util.Arrays.equals(box,new int[]{1,0,3,3}) || java.util.Arrays.equals(box,new int[]{1,0,4,2}),"largest rectangle "+java.util.Arrays.toString(box));
        float[][] cost=new float[40][30];
        for (int y=0;y<40;y++) for (int x=0;x<30;x++) cost[y][x]=Math.abs(x-(10+y/4))*3;
        int[] path=Stitch.path(cost);
        for (int y=0;y<40;y++) check(Math.abs(path[y]-(10+y/4))<=1,"seam follows the cheapest way");

        // The camera's gyroscope is off by about 2 degrees per second.
        double[] two={.1*Math.PI/180,2*Math.PI/180,0},bad={-1.5*Math.PI/180,2.5*Math.PI/180,1*Math.PI/180};
        double worst=0,tilt=0;
        for (long seed=1;seed<=20;seed++) {
            double[] x=run(seed,0,seed%2==0 ? 1 : -1,two,false,5,"level "+seed);
            worst=Math.max(worst,x[0]); tilt=Math.max(tilt,x[1]);
            x=run(seed,-90,seed%2==0 ? 1 : -1,bad,false,5,"upright "+seed);
            worst=Math.max(worst,x[0]); tilt=Math.max(tilt,x[1]);
            x=run(seed,2,1,bad,true,8,"known error "+seed);
            worst=Math.max(worst,x[0]); tilt=Math.max(tilt,x[1]);
        }
        int usual=wait;
        wait=0;
        // Very shaky hands in the dark, where only a much steadier camera would be sharp.
        for (long seed=1;seed<=20;seed++) {
            double[] x=run(seed,0,1,two,false,4,"shaky "+seed,4,1/15.0);
            worst=Math.max(worst,x[0]); tilt=Math.max(tilt,x[1]);
        }
        check(usual<500,"usual wait "+usual*10+" ms");
        check(wait<800,"shaky wait "+wait*10+" ms");
        // Neighbors overlap by 41 degrees, or 32 upright. The joining searches 9 degrees each way.
        check(worst<6,"spacing off by "+worst);
        check(tilt<4,"height off by "+tilt);
        // A failed photo keeps its dot.
        AimGuide g=new AimGuide(3054,null);
        g.begin();
        g.shoot();
        g.done(null,false);
        check(g.view.count==0 && g.view.state==AimGuide.FIRST,"failed first photo");
        System.out.println(String.format(java.util.Locale.US,"AimGuide: %d checks passed, spacing within %.1f and height within %.1f degrees, next photo after at most %.1f s, shaky %.1f s",checks,worst,tilt,usual*.01,wait*.01));
    }
}
