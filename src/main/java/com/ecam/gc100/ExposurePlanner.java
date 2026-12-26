package com.ecam.gc100;

/** One meter sample and one decision for the HUD, exposure preview and still camera.
 * The iris is fixed wide open. Only shutter time and ISO are controllable. */
final class ExposurePlanner {
    static final int[] MM={23,28,35,42,52,64,78,93,116,143,173,214,263,322,394,483};
    static final float[] APERTURE={2.8f,2.9f,3f,3.2f,3.4f,3.6f,3.8f,3.9f,4f,4.3f,4.6f,4.9f,5.2f,5.5f,5.7f,5.9f};
    static final int[] ISO={50,100,200,400,800,1600,3200,5000,10000};
    static final int[] FLOOR={0,-1,60,125,250,500};
    private static final int[] STOPS={40,50,60,80,100,125,160,200,250,320,400,500};
    private static final double[] LONG={0,16,13,10,8,6,5,4,3.2,2.5,2,1.6,1.3,1,.8,.6,.5,.4};
    private static final int[] SHORT={3,4,5,6,8,10,13,15,20,25,30,40,50,60,80,100,125,160,200,250,320,400,500,640,800,1000,1250,1600,2000};

    /** Mains frequency where the photos are taken. Lamps flicker twice per cycle. */
    static volatile int mains=50;

    /** 60 Hz in North and Central America, northern South America and a few Asian countries. */
    static int mainsAt(String zone,int offsetHours){
        if(zone==null)zone="";
        for(String z:new String[]{"Asia/Seoul","Asia/Taipei","Asia/Manila","Asia/Riyadh","Asia/Pyongyang"})if(z.equals(zone))return 60;
        if(!zone.startsWith("America/") && !zone.startsWith("US/") && !zone.startsWith("Canada/") && !zone.startsWith("Pacific/Honolulu"))return 50;
        for(String z:new String[]{"Buenos","Argentina","Santiago","Montevideo","Asuncion","La_Paz","Jamaica","Barbados","Martinique","Guadeloupe"})
            if(zone.contains(z))return 50;
        return offsetHours<=-3?60:50;
    }

    /**
     * With flicker reduction the sensor shortens every exposure slower than one lamp flash to a
     * whole number of flashes, 1/100 s each at 50 Hz and 1/120 s at 60 Hz. A planned 1/63 became
     * 1/100, two thirds of a stop too dark. Returns the table speed that is at least as long as
     * planned, or within a quarter stop of it, or 0 if the sensor keeps the planned one.
     */
    static int flickerSafe(double sec,int mains){
        double steps=sec*2*mains;
        int[] safe=safeSpeeds(mains);
        if(steps<=1+1e-6 || sec>1.0/30+1e-6)return 0;
        int n=(int)Math.ceil(steps-.17);
        return safe[Math.min(safe.length,Math.max(1,n))-1];
    }

    private static int[] safeSpeeds(int mains){return mains==60?new int[]{125,60,40,30}:new int[]{100,50,30};}

    static int floor(int idx,int mm){
        if(idx!=1)return FLOOR[idx];
        for(int d:STOPS)if(d>=Math.round(1.35*mm))return d;
        return 500;
    }

    static double seconds(String label){
        if(label==null)return 0;
        try{
            double t=label.startsWith("1/")?1/Double.parseDouble(label.substring(2)):
                    Double.parseDouble(label.replace("\"",""));
            return t>0 && t<=16?t:0;
        }catch(NumberFormatException e){return 0;}
    }

    static int closestTv(double seconds){
        double error=Double.MAX_VALUE;
        int best=13;
        for(int i=1;i<=46;i++){
            double t=i<18?LONG[i]:1.0/SHORT[i-18];
            double dist=Math.abs(Math.log(seconds/t));
            if(dist<error){error=dist;best=i;}
        }
        return best;
    }

    static final class Meter {
        final double sec;
        final int iso,zoom;
        final float iris;
        final long at;
        Meter(double sec,int iso,float iris,int zoom,long at){
            this.sec=sec;this.iso=iso;this.iris=iris;this.zoom=zoom;this.at=at;
        }
        // The meter can alternate between adjacent stops (e.g. 1/15 and
        // 1/20) even on a steady scene. Blend small changes in EV, reset
        // immediately for new scenes, zoom steps and stale readings.
        static Meter next(Meter prev,double sec,int iso,float iris,int zoom,long now){
            if(prev!=null && prev.valid(zoom,now) && now-prev.at<700 && iso==prev.iso){
                double change=Math.log(sec/prev.sec);
                if(Math.abs(change)<.55){
                    double weight=1-Math.exp(-Math.max(25,now-prev.at)/280.0);
                    sec=prev.sec*Math.exp(weight*change);
                }
            }
            return new Meter(sec,iso,iris,zoom,now);
        }
        /** The same light through the lens at another focal length, until the camera has measured again. */
        Meter at(int step){
            if(step==zoom)return this;
            double ratio=APERTURE[step]/APERTURE[zoom];
            return new Meter(sec*ratio*ratio,iso,(float)(iris*ratio),step,at);
        }
        boolean valid(int step,long now){
            return sec>0 && sec<=16 && iso>0 && zoom==step && now>=at && now-at<=3000;
        }
    }

    static final class Plan {
        final int iso,hal,denom;
        final double sec,errorEv;
        final boolean belowFloor;
        private final float gain; // Brightening when developing, for light the exposure could not collect.
        Plan(int iso,int hal,int denom,double target,int floor){ this(iso,hal,denom,target,floor,1); }
        private Plan(int iso,int hal,int denom,double target,int floor,float gain){
            this.iso=iso;this.hal=hal;this.denom=denom;this.gain=gain;
            sec=denom>0?1.0/denom:hal<18?LONG[hal]:1.0/SHORT[hal-18];
            errorEv=target>0?Math.log(sec*hardwareIso()/target)/Math.log(2):0;
            belowFloor=floor>0 && sec*floor>1.001;
        }
        /** The same ISO at another table speed. */
        Plan at(int d){
            int i=0;
            while(SHORT[i]!=d)i++;
            return new Plan(iso,18+i,0,sec*hardwareIso()/Math.pow(2,errorEv),0);
        }
        /** Another table speed with the ISO that keeps the brightness closest, never a higher one. */
        Plan balanced(int d){
            Plan best=at(d);
            double target=sec*hardwareIso()/Math.pow(2,errorEv);
            if(iso<=5000)for(int step:ISO)if(step>=100 && step<iso){
                Plan p=new Plan(step,best.hal,best.denom,target,0);
                if(Math.abs(p.errorEv)<Math.abs(best.errorEv)-.01)best=p;
            }
            return best;
        }
        /**
         * The fast drives' version of an automatic exposure slower than 1/30 s. Bursts end at 1/15 s,
         * and long lenses blur sooner. Only speeds the sensor keeps under lamps. Developing makes up
         * for the missing light, up to a stop and a half.
         */
        Plan dim(int mm,int mains){
            int slowest=mm<=35?15:mm<=64?20:30,best=30;
            for(int d:mains==60?new int[]{20,15}:new int[]{25,20,15})
                if(d>=slowest && Math.abs(Math.log(sec*d))<Math.abs(Math.log(sec*best)))best=d;
            return at(best).leveled();
        }
        /**
         * Shutter and ISO come in steps, and a dim scene can be out of reach. Developing makes up the
         * difference, so photos of one scene match: up to a stop and a half brighter or half a stop darker.
         */
        Plan leveled(){
            if(Math.abs(errorEv)<.04)return this;
            return new Plan(iso,hal,denom,sec*hardwareIso()/Math.pow(2,errorEv),0,
                    (float)Math.pow(2,Math.max(-.5,Math.min(1.5,-errorEv))/2.2));
        }
        /** The closest exposure the sensor really keeps under lamps. */
        Plan flickerFree(int mains){
            int d=flickerSafe(sec,mains);
            if(d==0)return this;
            Plan p=balanced(d);
            // At the lowest ISO a longer speed can be clearly too bright. The next faster one is closer.
            int faster=0;
            for(int s:safeSpeeds(mains)){if(s==d)break;faster=s;}
            if(p.errorEv<=.5 || faster==0)return p;
            Plan q=at(faster);
            return Math.abs(q.errorEv)<Math.abs(p.errorEv)?q:p;
        }
        boolean same(Plan p){return p.iso==iso && p.hal==hal && p.denom==denom;}
        int hardwareIso(){return Math.min(5000,iso);}
        String isoText(){return iso>=10000?"H"+(iso/1000)+"K":String.valueOf(iso);}
        String timeText(){
            if(denom>1)return "1/"+denom;
            if(hal>=18)return "1/"+SHORT[hal-18];
            return (sec==(int)sec?String.valueOf((int)sec):String.valueOf(sec))+"\"";
        }
        int boost(){return iso>=5000?6400:0;}
        float push(){return (iso==20000?2.50f:iso==10000?1.65f:1f)*gain;}
        int exif(){return iso>=10000?iso:0;}
    }

    // The metered speed assumes a mechanical closing tail. Use the GC100
    // daylight calibration, interpolated to avoid jumps at the old thresholds.
    static double target(Meter m){
        double d=1/m.sec;
        double leaf=d<=60?1:d<100?1+.25*(d-60)/40:d<200?1.25+.35*(d-100)/100:
                d<500?1.60+.40*(d-200)/300:2;
        double f=APERTURE[m.zoom];
        double excess=d>=1800 && m.iris>f+.6?m.iris*m.iris/(f*f):1;
        return m.iso*m.sec*leaf/excess;
    }

    private static double effectiveIso(int iso){
        return iso==20000?5000*2.5:iso==10000?5000*1.65:Math.min(5000,iso);
    }

    static boolean dim(Meter m){
        return m!=null && m.iso>=200 && m.sec>=1.0/50;
    }

    // The wide-angle preview in dim light was 5-8 luma levels above the
    // JPEG. The difference increased in deep shadows with a locked shutter.
    // Keep this bounded correction out of the file and the EV meter.
    static float previewEv(Meter m,Plan p){
        if(p==null)return 0;
        double ev=p.errorEv;
        if(dim(m)){
            ev-=.15*Math.max(0,1-m.zoom/4.0);
            ev+=Math.max(-.65,Math.min(0,ev*.30));
        }
        return (float)ev;
    }

    // tvHal=0 follows the scene, iso=0 permits auto ISO. The shutter floor
    // is a preference. The ISO limit is hard and the user's locks always win.
    static Plan plan(Meter m,int tvHal,int tvExtra,int iso,int floor,int ceiling){
        double target=m==null?0:target(m);
        if(tvHal>0){
            int fixed=iso;
            if(fixed==0){
                if(target==0)return null;
                double t=tvExtra>0?1.0/tvExtra:tvHal<18?LONG[tvHal]:1.0/SHORT[tvHal-18];
                double wanted=target/t,best=Double.MAX_VALUE;
                for(int step:ISO)if(step<=ceiling){
                    double e=Math.abs(Math.log(effectiveIso(step)/wanted));
                    if(e<best){fixed=step;best=e;}
                }
            }
            return new Plan(fixed,tvHal,tvExtra,target,0);
        }
        if(target<=0)return null;
        int selected=iso;
        if(iso==0){
            if(floor==0)selected=Math.min(ceiling,Math.min(m.iso,5000));
            else {
                selected=ceiling;
                for(int step:ISO)if(step>=100 && step<=ceiling && step>=floor*target-1e-6){
                    selected=step;break;
                }
            }
            // In indoor light the GC100 shortened both 1/60 and 1/80 to 1/100.
            // Where possible use the next native stop with the same exposure
            // budget. Never override a lock or invoke digital gain for this.
            double speed=selected/target;
            if(dim(m) && floor>0 && speed>=(mains==60?62:59) && speed<=81 && selected<=1600 && selected*2<=ceiling)
                selected*=2;
            if(selected/target>8000 && target*8000<100)selected=50;
        }
        // H10K describes the digital push, not a real ISO 10000 sensor.
        double effective=effectiveIso(selected);
        double t=target/effective;
        // Avoid the observed 1/120 -> 1/100 rounding. Prefer native
        // steps around that boundary, without crossing the requested floor.
        if(iso==0 && floor>0 && floor<=100 && dim(m)){
            double speed=1/t;
            if(mains==60){
                if(speed>100 && speed<=132)t=1.0/125;
                else if(floor<=60 && speed>54 && speed<62)t=1.0/60;
            }else if(speed>100 && speed<=112)t=1.0/100;
            else if(speed>112 && speed<=132)t=1.0/125;
            else if(floor<=50 && speed>50 && speed<59)t=1.0/50;
        }
        int hal=closestTv(t);
        int denom=t<=1.0/3?Math.min(8000,Math.max(3,(int)Math.round(1/t))):0;
        return new Plan(selected,hal,denom,target,iso==0?floor:0);
    }
}
