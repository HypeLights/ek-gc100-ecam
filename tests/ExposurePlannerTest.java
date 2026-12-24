package com.ecam.gc100;
import com.ecam.gc100.ExposurePlanner.Meter;
import com.ecam.gc100.ExposurePlanner.Plan;
public final class ExposurePlannerTest {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static Meter meter(double sec,int iso){return new Meter(sec,iso,2.8f,0,200);}
    static Plan auto(Meter m,int floor,int limit){return ExposurePlanner.plan(m,0,0,0,floor,limit);}
    public static void main(String[] args){
        check(ExposurePlanner.seconds("1/125")==.008 && ExposurePlanner.seconds("0.8\"")==.8
            && ExposurePlanner.seconds("1/0")==0 && ExposurePlanner.seconds("--")==0,"meter parser");
        Meter dark=meter(.25,800),bright=meter(.01,100);
        check(dark.valid(0,500) && !dark.valid(1,500) && !dark.valid(0,5000),"stale meter");
        check(ExposurePlanner.floor(1,23)==40 && ExposurePlanner.floor(1,483)==500,"zoom");
        Plan cap=auto(dark,125,1600);
        check(cap.iso==1600 && cap.belowFloor && cap.denom==8,"slow below 1/15 at ISO limit");
        check(auto(meter(.5,1600),0,400).sec==2,"long exposure with cap");
        Plan tv1=ExposurePlanner.plan(dark,31,0,0,0,3200),tv2=ExposurePlanner.plan(bright,31,0,0,0,3200);
        check(tv1.iso==3200 && tv2.iso<tv1.iso && tv1.sec==tv2.sec && tv1.errorEv<0,"Tv follows light");
        check(ExposurePlanner.plan(null,31,0,0,0,3200)==null,"Tv requires meter");
        for(Meter m:new Meter[]{null,bright,dark}){
            Plan man=ExposurePlanner.plan(m,34,0,400,500,100);
            check(man.iso==400 && man.sec==1.0/125 && !man.belowFloor,"locked settings");
            check(ExposurePlanner.plan(m,46,8000,50,500,5000).denom==8000,"manual fast");
        }
        check(ExposurePlanner.plan(dark,0,0,400,500,100).sec==.5,"ISO priority");
        Meter room=meter(1.0/15,400);
        Plan indoor=auto(room,60,3200);
        check(indoor.iso==3200 && indoor.denom==125 && Math.abs(indoor.errorEv)<.1,"avoid rounded indoor shutter");
        check(auto(room,60,1600).iso==1600 && auto(room,60,1600).denom==60,"respect indoor ceiling");
        check(ExposurePlanner.plan(room,31,0,1600,60,3200).timeText().equals("1/60"),"keep manual shutter");
        check(ExposurePlanner.plan(meter(1,100),0,0,20000,0,400).denom==125,"digital ISO push");
        check(ExposurePlanner.previewEv(room,indoor)<0,"indoor preview");
        Meter blended=Meter.next(room,1.0/20,400,2.8f,0,300);
        check(blended.sec>1.0/20 && blended.sec<room.sec,"smooth adjacent stops");
        check(Meter.next(blended,.004,400,2.8f,0,400).sec==.004,"fast light change");
        check(Meter.next(blended,.05,400,3.4f,4,400).sec==.05,"zoom resets filter");
        check(Meter.next(blended,.05,400,2.8f,0,2000).sec==.05,"stale filter reset");
        check(auto(room,125,3200).denom==120,"no extra slowdown below high floor");
        check(auto(meter(1.0/30,100),60,3200).iso==200,"avoid daylight ISO increase");
        check(ExposurePlanner.previewEv(bright,tv2)==(float)tv2.errorEv,"daylight preview unchanged");
        int count=0;
        for(int limit:new int[]{400,800,1600,3200,5000,10000})
        for(int floor:new int[]{0,40,60,125,250,500})
        for(int i=0;i<16;i++)for(int iso=100;iso<=3200;iso*=2)
        for(int d:new int[]{3,6,10,15,30,40,60,80,100,125,200,400,500,1000,2000}){
            Meter m=new Meter(1.0/d,iso,ExposurePlanner.APERTURE[i],i,0);
            Plan p=auto(m,floor,limit);
            check(p.iso<=limit && p.iso>=50 && p.hal>=1 && p.hal<=46,"range");
            check(p.sec>=1.0/8000 && p.sec<=16,"time bounds");
            check(!p.belowFloor || p.iso==limit,"floor relaxed prematurely");
            check(p.iso>5000 || Math.abs(p.errorEv)<.25,"avoidable auto exposure error "+p.errorEv);
            count++;
        }
        for(int d:new int[]{8000,125,100,30,25,15,4})if(ExposurePlanner.flickerSafe(1.0/d)!=0)throw new AssertionError(d);
        int[][] safe={{95,100},{86,100},{80,50},{63,50},{60,50},{50,50},{45,30},{40,30},{34,30}};
        for(int[] v:safe)if(ExposurePlanner.flickerSafe(1.0/v[0])!=v[1])throw new AssertionError(v[0]);
        System.out.println("PASS "+count+" auto exposures, priority modes, manual locks and stale samples");
    }
}
