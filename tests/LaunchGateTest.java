package com.ecam.gc100;

public class LaunchGateTest {
    static void check(boolean ok) { if(!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        LaunchGate gate=new LaunchGate();
        check(!gate.key(533,1,90,false));
        check(gate.key(528,1,100,false));
        check(!gate.key(528,2,105,false));
        check(!gate.key(544,1,120,true));
        check(gate.launchKey(120,135));
        check(!gate.key(544,0,200,true));
        check(!gate.key(528,0,205,true));
        check(gate.launchKey(120,211));
        check(!gate.launchKey(225,230));
        check(!gate.key(544,1,225,true));
        check(!gate.key(544,0,232,true));
        check(gate.key(544,1,750,false));
        check(!gate.key(544,1,751,false));
        check(!gate.key(544,0,785,false));
        check(!gate.launchKey(800,810));
        gate.clear();
        check(!gate.launchKey(700,810));
        check(gate.begin(1000));
        check(!gate.begin(2000));
        check(!gate.begin(5000));
        check(gate.waiting(1000));
        gate.complete();
        check(!gate.waiting(1000));
        check(gate.begin(5100));
        check(gate.begin(12000));
        for (int bits=0;bits<16;bits++)
            check(LaunchGate.stockAllowed((bits&1)!=0,(bits&2)!=0,(bits&4)!=0,(bits&8)!=0)==(bits==7));
        System.out.println("PASS shutter, repeat, full-only, release race, next capture, queued launches and 16 handoff cases");
    }
}
