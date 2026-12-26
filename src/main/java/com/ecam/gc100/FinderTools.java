package com.ecam.gc100;

/** Pure gesture and framing math. Coordinates are in the displayed preview, starting at top left. */
final class FinderTools {
    private FinderTools() {}
    static final int TAP=1, FILM=2, SWAP=3, CLEAN=4, IGNORE=0;
    static int gesture(float dx,float dy,long duration) {
        float x=Math.abs(dx), y=Math.abs(dy);
        if (x*x+y*y<28*28) return TAP;
        if (y>95 && y>x*1.4f) return dy<0 ? FILM : CLEAN;
        if (x>145 && x>y*2 && duration<=550) return SWAP;
        return IGNORE;
    }

    /** Whether a tap here should focus and shoot. Only inside the picture, never in the black margins. */
    static boolean shoots(boolean on,boolean stillMode,float x,float y,int left,int top,int w,int h) {
        return on && stillMode && x>=left && y>=top && x<left+w && y<top+h;
    }

    static boolean centered(float x,float y) { return Math.abs(x-.5f)<.01f && Math.abs(y-.5f)<.01f; }

    /** Quarter turns that set a picture taken upright the right way up, from the level's reading. */
    static int uprightTurn(float tilt,boolean known) {
        float a=Math.abs(tilt);
        return !known || a<50 || a>130 ? 0 : tilt>0 ? -1 : 1;
    }

    // Stable partition. IDs in saved photos and recipes never depend on the display order.
    static int[] order(int[] base,int pinned) {
        int[] out=new int[base.length];
        int n=0;
        for (int id:base) if ((pinned & (1<<id))!=0) out[n++]=id;
        for (int id:base) if ((pinned & (1<<id))==0) out[n++]=id;
        return out;
    }

    static final class Loupe {
        static final int W=312, H=234, ZOOM=3;
        final int left,top,sourceX,sourceY;
        final boolean onRight;
        final float u,v,du,dv;
        Loupe(int x,int y,int w,int h,int touchX,int touchY,Loupe last) {
            int sw=W/ZOOM, sh=H/ZOOM;
            sourceX=Math.max(x,Math.min(x+w-sw,touchX-sw/2));
            sourceY=Math.max(y,Math.min(y+h-sh,touchY-sh/2));
            // A dead band in the middle keeps the glass steady while inspecting a face.
            int dx=touchX-(x+w/2);
            onRight=last!=null && Math.abs(dx)<80 ? last.onRight : dx<0;
            left=onRight ? x+w-W-24 : x+24;
            top=y+(h-H)/2;
            du=sw/(float)w;
            dv=sh/(float)h;
            u=(sourceX-x)/(float)w;
            v=1f-(sourceY-y+sh)/(float)h;
        }
    }
}
