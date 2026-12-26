package com.ecam.gc100;

import java.io.*;
import java.nio.file.*;
import java.util.concurrent.*;

/** Runs the app's panorama code on a PC. See check-stitch.py. */
final class StitchHost {
    public static void main(String[] a) throws Exception {
        System.load(new File(a[0]).getAbsolutePath());
        ExecutorService pool=Executors.newFixedThreadPool(4);
        Panorama p=new Panorama(Double.parseDouble(a[3]),Double.parseDouble(a[4]),pool,new Panorama.Host() {
            public Panorama.Film film(Panorama p) { return null; }
            public void progress(int percent) {}
            public void log(String line) { System.out.println(line); }
        });
        p.enough=Integer.getInteger("enough",40);
        int most=Integer.parseInt(a[5]),iso=Integer.parseInt(a[6]);
        for (int i=7;i+3<a.length;i+=4) p.add(new File(a[i]),Stitch.turn(Double.parseDouble(a[i+1]),Double.parseDouble(a[i+2]),Double.parseDouble(a[i+3])),iso);
        try {
            OutputStream out=new BufferedOutputStream(new FileOutputStream(a[2]));
            p.write(out,Files.readAllBytes(Paths.get(a[1])),most);
            out.close();
        } finally { pool.shutdown(); }
        for (Stitch.View v:p.stitch.views) {
            StringBuilder s=new StringBuilder("turn");
            for (double d:v.turn) s.append(' ').append(d);
            System.out.println(s);
        }
        System.out.println("lens "+p.stitch.focal+" "+p.stitch.bend+" miss "+p.miss+" of "+p.compared+" size "+p.width+" "+p.height+" at "+p.originU+" "+p.originV+" "+p.stitch.scale);
    }
}
