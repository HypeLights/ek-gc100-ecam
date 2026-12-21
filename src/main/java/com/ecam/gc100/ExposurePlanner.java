package com.ecam.gc100;

/** One meter sample and one decision for the HUD, exposure preview and still camera.
 * The iris is fixed wide open. Only shutter time and ISO are controllable. */
final class ExposurePlanner {
    static final int[] MM={23,28,35,42,52,64,78,93,116,143,175,214,263,322,394,483};
    static final float[] APERTURE={2.8f,2.9f,3f,3.2f,3.4f,3.6f,3.8f,3.9f,4f,4.3f,4.6f,4.9f,5.2f,5.5f,5.7f,5.9f};
    static final int[] ISO={50,100,200,400,800,1600,3200,5000,10000};
    static final int[] FLOOR={0,-1,60,125,250,500};
    private static final int[] STOPS={40,50,60,80,100,125,160,200,250,320,400,500};
    private static final double[] LONG={0,16,13,10,8,6,5,4,3.2,2.5,2,1.6,1.3,1,.8,.6,.5,.4};
    private static final int[] SHORT={3,4,5,6,8,10,13,15,20,25,30,40,50,60,80,100,125,160,200,250,320,400,500,640,800,1000,1250,1600,2000};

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
        boolean valid(int step,long now){
            return sec>0 && sec<=16 && iso>0 && zoom==step && now>=at && now-at<=3000;
        }
    }

    static final class Plan {
        final int iso,hal,denom;
        final double sec,errorEv;
        final boolean belowFloor;
        Plan(int iso,int hal,int denom,double target,int floor){
            this.iso=iso;this.hal=hal;this.denom=denom;
            sec=denom>0?1.0/denom:hal<18?LONG[hal]:1.0/SHORT[hal-18];
            errorEv=target>0?Math.log(sec*hardwareIso()/target)/Math.log(2):0;
            belowFloor=floor>0 && sec*floor>1.001;
        }
        int hardwareIso(){return Math.min(5000,iso);}
        String isoText(){return iso>=10000?"H"+(iso/1000)+"K":String.valueOf(iso);}
        String timeText(){
            if(denom>1)return "1/"+denom;
            if(hal>=18)return "1/"+SHORT[hal-18];
            return (sec==(int)sec?String.valueOf((int)sec):String.valueOf(sec))+"\"";
        }
        int boost(){return iso>=5000?6400:0;}
        float push(){return iso==20000?2.50f:iso==10000?1.65f:1f;}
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
                    double e=Math.abs(Math.log(step/wanted));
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
            if(selected/target>8000 && target*8000<100)selected=50;
        }
        // H10K describes the digital push, not a real ISO 10000 sensor.
        double effective=selected==10000?5000*1.65:Math.min(5000,selected);
        double t=target/effective;
        int hal=closestTv(t);
        int denom=t<=1.0/3?Math.min(8000,Math.max(3,(int)Math.round(1/t))):0;
        return new Plan(selected,hal,denom,target,iso==0?floor:0);
    }
}
