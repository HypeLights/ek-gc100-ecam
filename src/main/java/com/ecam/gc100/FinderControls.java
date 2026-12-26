package com.ecam.gc100;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.View;

/** Fixed-pixel instruments for the 720p Galaxy Camera display. */
final class FinderControls {
    private FinderControls() {}

    // Display order is independent of the IDs saved with existing photos and recipes.
    static final int[] FILM_ORDER={
        0, FilmCube.PETAL, FilmCube.DUSK, FilmCube.SILVER, FilmCube.CHROME, FilmCube.NEG,
        1, 2, 3, 4, 5, 6, 7
    };

    static final String PINS="pinned_films";
    static int[] filmOrder(Context c) {
        int pins=c.getSharedPreferences(MainActivity.PREFS,Context.MODE_PRIVATE).getInt(PINS,0);
        return FinderTools.order(FILM_ORDER,pins);
    }

    /** Line icons drawn at native resolution, with separate large touch targets. */
    static final class RailKey extends android.widget.Button {
        static final int TIMER=0, DISPLAY=1, ADJUST=2, TOUCH=3;
        private final int kind;
        private int page;
        private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        RailKey(Context context,int kind,String label) {
            super(context);
            this.kind=kind;
            setContentDescription(label);
            setBackgroundDrawable(null);
            setTextColor(0xfff6f4ec);
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,20);
            setAllCaps(false);
            setTypeface(UiType.bold);
            setIncludeFontPadding(false);
            setGravity(android.view.Gravity.CENTER);
            setPadding(0,0,0,0);
            ink.setStrokeWidth(3f);
            ink.setStrokeCap(Paint.Cap.ROUND);
        }
        void setPage(int value) { page=value; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            float x=getWidth()/2f,y=getHeight()/2f;
            ink.setColor(getCurrentTextColor());
            ink.setStyle(Paint.Style.STROKE);
            if (kind==TIMER) {
                c.drawCircle(x,y+2,17,ink);
                c.drawLine(x-5,y-21,x+5,y-21,ink);
                if (length()==0) c.drawLine(x,y+2,x+6,y-7,ink);
            } else if (kind==ADJUST) {
                for(int i=-1;i<=1;i++) {
                    float line=y+i*14,knob=x+(i==0?9:-7);
                    c.drawLine(x-20,line,knob-6,line,ink);
                    c.drawLine(knob+6,line,x+20,line,ink);
                    c.drawCircle(knob,line,5,ink);
                }
            } else if (kind==TOUCH) {
                // A fingertip on the focus frame. Struck through while off, amber while on.
                ink.setColor(0x8a000000);
                ink.setStyle(Paint.Style.FILL);
                c.drawCircle(x,y,31,ink);
                ink.setColor(page!=0 ? 0xffffae73 : 0xffdcdad3);
                c.drawCircle(x,y,6,ink);
                ink.setStyle(Paint.Style.STROKE);
                c.drawCircle(x,y,13,ink);
                for(int i=-1;i<=1;i+=2) for(int j=-1;j<=1;j+=2) {
                    c.drawLine(x+i*20,y+j*20,x+i*12,y+j*20,ink);
                    c.drawLine(x+i*20,y+j*20,x+i*20,y+j*12,ink);
                }
                if (page==0) c.drawLine(x-19,y+19,x+19,y-19,ink);
            } else {
                for(int i=-1;i<=1;i+=2) for(int j=-1;j<=1;j+=2) {
                    c.drawLine(x+i*20,y+j*14,x+i*10,y+j*14,ink);
                    c.drawLine(x+i*20,y+j*14,x+i*20,y+j*6,ink);
                }
                for(int i=0;i<3;i++) {
                    ink.setStyle(Paint.Style.FILL);
                    ink.setColor(i==page?0xffffae73:0xff71716e);
                    c.drawCircle(x+10*(i-1),y,2.75f,ink);
                }
            }
        }
    }

    /** The ring reads out optical zoom position, independent of capture state. */
    static final class ZoomRing extends View {
        private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int step, last=1;
        ZoomRing(Context c) { super(c); }
        void update(int step,int last) {
            if (this.step==step && this.last==last) return;
            this.step=step;
            this.last=Math.max(1,last);
            invalidate();
        }
        @Override protected void onDraw(Canvas canvas) {
            float r=getWidth()/2f;
            canvas.save();
            canvas.translate(r,r);
            canvas.rotate(-135);
            for(int i=0;i<=last;i++) {
                ink.setColor(i<=step?0xffffb763:0x849aabae);
                ink.setStrokeWidth(i==step?4:2);
                canvas.drawLine(0,-r+2,0,-r+(i==step?12:i%5==0?9:6),ink);
                canvas.rotate(270f/last);
            }
            canvas.restore();
            ink.setStyle(Paint.Style.STROKE);
            ink.setStrokeWidth(2);
            ink.setColor(0xe6ffffff);
            canvas.drawCircle(r,r,r-15,ink);
            ink.setStyle(Paint.Style.FILL);
        }
    }

    /** Scrolls by whole cards. A thin line shows where you are when there are more. */
    static final class TrayStrip extends android.widget.HorizontalScrollView {
        private static final int LINE=3;
        private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        private int pitch;
        private boolean flung;
        TrayStrip(Context c) { super(c); }
        void setPitch(int px) {
            pitch=px;
            setPadding(0,0,0,px>0?LINE*2:0);
            invalidate();
        }
        private int range() {
            return getChildCount()==0 ? 0 : Math.max(0,getChildAt(0).getWidth()-getWidth());
        }
        int snap(int x) {
            if (pitch<=0) return x;
            return Math.max(0,Math.min(range(),Math.round(x/(float)pitch)*pitch));
        }
        @Override public void fling(int velocity) {
            if (pitch<=0) { super.fling(velocity); return; }
            flung=true;
            // A flick always moves at least one card.
            int x=getScrollX(), far=snap(x+velocity/4);
            int next=velocity>0 ? (x/pitch+1)*pitch : (x-1)/pitch*pitch;
            int target=velocity>0 ? Math.max(far,next) : Math.min(far,next);
            smoothScrollTo(Math.max(0,Math.min(range(),target)),0);
        }
        @Override public boolean onTouchEvent(android.view.MotionEvent e) {
            int action=e.getActionMasked();
            boolean ended=action==android.view.MotionEvent.ACTION_UP ||
                    action==android.view.MotionEvent.ACTION_CANCEL;
            if (ended) flung=false;
            boolean handled=super.onTouchEvent(e);
            if (ended && !flung && pitch>0) {
                int target=snap(getScrollX());
                if (target!=getScrollX()) smoothScrollTo(target,0);
            }
            return handled;
        }
        @Override protected void onScrollChanged(int x,int y,int oldX,int oldY) {
            super.onScrollChanged(x,y,oldX,oldY);
            if (pitch>0) invalidate();
        }
        @Override protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            int range=range(), w=getWidth();
            if (pitch<=0 || range==0) return;
            // Drawing is in scrolled coordinates.
            float x=getScrollX(), y=getHeight()-LINE;
            float thumb=w*(float)w/(w+range);
            float at=(w-thumb)*Math.max(0,Math.min(range,getScrollX()))/range;
            ink.setColor(0x24ffffff);
            canvas.drawRect(x,y,x+w,getHeight(),ink);
            ink.setColor(0x99ffffff);
            canvas.drawRect(x+at,y,x+at+thumb,getHeight(),ink);
        }
    }

    static final class FilmFrame extends View {
        private final String title;
        private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Rect image=new Rect();
        private Bitmap frame;
        private boolean pinned;
        private final android.graphics.Path fold=new android.graphics.Path();
        void setPinned(boolean value) {
            pinned=value;
            setContentDescription(pinned ? title+", pinned" : title);
            invalidate();
        }
        FilmFrame(Context c,int look,boolean active) {
            super(c);
            title=FilmLooks.DISPLAY_NAMES[look];
            ink.setTypeface(UiType.heading);
            ink.setTextAlign(Paint.Align.CENTER);
            ink.setTextSize(21);
            setContentDescription(title);
            setSelected(active);
        }
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) {
            fold.reset();
            fold.moveTo(w-26,0);
            fold.lineTo(w,0);
            fold.lineTo(w,26);
            fold.close();
            ink.setTextSize(21);
            float width=ink.measureText(title), room=w-4;
            if (width>room) ink.setTextSize(21*room/width);
        }
        void show(Bitmap bitmap) { frame=bitmap; invalidate(); }
        @Override protected void onDraw(Canvas canvas) {
            int w=getWidth(), h=getHeight();
            image.set(0,0,w,h-40);
            boolean selected=isSelected();
            ink.setColor(0xffffffff);
            if(frame!=null) canvas.drawBitmap(frame,null,image,ink);
            else {
                ink.setColor(0xff232321);
                canvas.drawRect(image,ink);
            }
            if (pinned) {
                ink.setColor(0xffffb578);
                canvas.drawPath(fold,ink);
            }
            ink.setColor(selected?0xffffb578:0xffefede8);
            if(selected) canvas.drawRect(0,h-43,w,h-39,ink);
            canvas.drawText(title,w/2f,h-10,ink);
        }
    }
}
