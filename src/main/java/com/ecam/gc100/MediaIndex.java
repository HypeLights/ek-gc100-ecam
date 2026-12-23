package com.ecam.gc100;

import android.os.Environment;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

final class MediaIndex {
    static boolean studio(android.content.Context context) {
        return "com.ecam.studio".equals(context.getPackageName());
    }

    static File folder(android.content.Context context) {
        return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                studio(context) ? "ECamStudio" : "ECam");
    }

    static List<File> scan(android.content.Context context) {
        File dir=folder(context);
        List<File> media=new ArrayList<File>();
        File[] files=dir.listFiles();
        if (files==null) return media;
        final HashMap<File,Long> time=new HashMap<File,Long>();
        for (File f:files) {
            String name=f.getName().toLowerCase(Locale.US);
            if ((name.endsWith(".jpg") || name.endsWith(".mp4")) && f.isFile()) {
                media.add(f);
                time.put(f,f.lastModified());
            }
        }
        Collections.sort(media,new Comparator<File>() {
            public int compare(File a,File b) {
                int cmp=time.get(b).compareTo(time.get(a));
                return cmp!=0?cmp:b.getName().compareTo(a.getName());
            }
        });
        return media;
    }
}
