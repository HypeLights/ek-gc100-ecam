package com.ecam.gc100;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * Settings in a few short pages. Every row shows all its choices, so nothing has to be tapped through,
 * and a sentence says what the chosen one does. White marks the usual choice, amber a changed one.
 */
final class SettingsPanel extends LinearLayout {
    static final int WIDTH=720;
    private static final int PAPER=0xfff6f2e9, QUIET=0xffa9b3b1, AMBER=0xffffb763, ROW=90, TABS=58, HEAD=64;

    abstract static class Row {
        final String title;
        Row(String title) { this.title=title; }
        boolean shown() { return true; }
        abstract String hint();
        abstract View control(Context c);
        abstract void refresh();
        private View line;
        private TextView hintText;
    }

    /** A few choices side by side. */
    abstract static class Choice extends Row {
        private final String[] options;
        private final TextView[] keys;
        Choice(String title,String... options) { super(title); this.options=options; keys=new TextView[options.length]; }
        abstract int now();
        abstract void choose(int i);
        int usual() { return 0; }
        @Override View control(Context c) {
            LinearLayout box=new LinearLayout(c);
            box.setGravity(Gravity.CENTER_VERTICAL);
            int letters=0;
            for (String s:options) letters=Math.max(letters,s.length());
            for (int i=0;i<options.length;i++) {
                final int at=i;
                TextView t=keys[i]=key(c,options[i],options.length>4 ? 10.5f : letters>8 ? 11f : 12.5f);
                t.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { if (now()!=at) choose(at); } });
                LayoutParams lp=new LayoutParams(0,58,options.length>4 ? 2+options[i].length()*.42f : 1);
                if (i>0) lp.leftMargin=6;
                box.addView(t,lp);
            }
            return box;
        }
        @Override void refresh() {
            int now=now();
            for (int i=0;i<keys.length;i++) mark(keys[i],i==now,i!=usual());
        }
    }

    /** Several things that can be on together. */
    abstract static class Toggles extends Row {
        private final String[] options;
        private final TextView[] keys;
        Toggles(String title,String... options) { super(title); this.options=options; keys=new TextView[options.length]; }
        abstract boolean on(int i);
        abstract void flip(int i);
        @Override View control(Context c) {
            LinearLayout box=new LinearLayout(c);
            for (int i=0;i<options.length;i++) {
                final int at=i;
                TextView t=keys[i]=key(c,options[i],10.5f);
                t.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { flip(at); } });
                LayoutParams lp=new LayoutParams(0,58,2+options[i].length()*.42f);
                if (i>0) lp.leftMargin=6;
                box.addView(t,lp);
            }
            return box;
        }
        @Override void refresh() { for (int i=0;i<keys.length;i++) mark(keys[i],on(i),false); }
    }

    /** Opens something else. Shows what is chosen there. */
    abstract static class Link extends Row {
        private TextView value;
        Link(String title) { super(title); }
        abstract String value();
        boolean changed() { return false; }
        abstract void open();
        @Override View control(Context c) {
            value=key(c,"",13.5f);
            value.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
            value.setPadding(20,0,20,0);
            value.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { open(); } });
            return value;
        }
        @Override void refresh() {
            value.setText(value()+"   ›");
            value.setTextColor(changed() ? AMBER : PAPER);
            value.setBackgroundDrawable(plate(0x14ffffff));
        }
    }

    private static GradientDrawable plate(int color) {
        GradientDrawable d=new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(8);
        return d;
    }
    private static TextView key(Context c,String text,float size) {
        TextView t=new TextView(c);
        t.setText(text);
        t.setTextSize(size);
        t.setTypeface(UiType.body);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setIncludeFontPadding(false);
        return t;
    }
    private static void mark(TextView t,boolean chosen,boolean changed) {
        t.setTypeface(chosen ? UiType.bold : UiType.body);
        t.setTextColor(!chosen ? QUIET : changed ? AMBER : PAPER);
        t.setBackgroundDrawable(plate(!chosen ? 0x0affffff : changed ? 0x3affb763 : 0x34ffffff));
        t.setSelected(chosen);
    }

    private final List<Row[]> pages=new ArrayList<Row[]>();
    private final List<TextView> tabs=new ArrayList<TextView>();
    private final List<LinearLayout> sheets=new ArrayList<LinearLayout>();
    private final LinearLayout tabRow;
    private int page;

    SettingsPanel(Context c,OnClickListener done) {
        super(c);
        setOrientation(VERTICAL);
        addView(header(c,"Settings",done),new LayoutParams(-1,HEAD));
        tabRow=new LinearLayout(c);
        LayoutParams lp=new LayoutParams(-1,TABS);
        lp.bottomMargin=8;
        addView(tabRow,lp);
    }

    static LinearLayout header(Context c,String title,OnClickListener done) {
        LinearLayout head=new LinearLayout(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t=new TextView(c);
        t.setText(title);
        t.setTextColor(PAPER);
        t.setTextSize(21);
        t.setTypeface(UiType.heading);
        head.addView(t,new LayoutParams(0,-2,1));
        TextView d=key(c,"Done",14);
        d.setTextColor(PAPER);
        d.setBackgroundDrawable(plate(0x1cffffff));
        d.setOnClickListener(done);
        head.addView(d,new LayoutParams(124,54));
        return head;
    }

    void page(String name,Row... rows) {
        Context c=getContext();
        final int at=pages.size();
        TextView tab=key(c,name,13);
        tab.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { show(at); } });
        tabs.add(tab);
        tabRow.addView(tab,new LayoutParams(0,-1,1));
        LinearLayout sheet=new LinearLayout(c);
        sheet.setOrientation(VERTICAL);
        for (Row r:rows) {
            LinearLayout line=new LinearLayout(c) {
                private final Paint rule=new Paint();
                @Override protected void dispatchDraw(Canvas canvas) {
                    super.dispatchDraw(canvas);
                    rule.setColor(0x1effffff);
                    canvas.drawLine(0,getHeight()-1,getWidth(),getHeight()-1,rule);
                }
            };
            line.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout words=new LinearLayout(c);
            words.setOrientation(VERTICAL);
            TextView title=new TextView(c);
            title.setText(r.title);
            title.setTextColor(PAPER);
            title.setTextSize(13);
            title.setTypeface(UiType.bold);
            title.setSingleLine(true);
            title.setIncludeFontPadding(false);
            words.addView(title);
            r.hintText=new TextView(c);
            r.hintText.setTextColor(QUIET);
            r.hintText.setTextSize(9.5f);
            r.hintText.setTypeface(UiType.body);
            r.hintText.setMaxLines(2);
            r.hintText.setEllipsize(TextUtils.TruncateAt.END);
            r.hintText.setIncludeFontPadding(false);
            r.hintText.setPadding(0,5,0,0);
            words.addView(r.hintText);
            boolean many=r instanceof Toggles || r instanceof Choice && ((Choice)r).options.length>4;
            LayoutParams lp=new LayoutParams(many ? 232 : 292,-2);
            lp.rightMargin=14;
            line.addView(words,lp);
            line.addView(r.control(c),new LayoutParams(0,58,1));
            r.line=line;
            sheet.addView(line,new LayoutParams(-1,ROW));
        }
        sheets.add(sheet);
        pages.add(rows);
        // A steady height, so the tabs never move under the finger.
        addView(sheet,new LayoutParams(-1,6*ROW));
        sheet.setVisibility(at==0 ? VISIBLE : GONE);
    }

    void show(int at) {
        page=Math.max(0,Math.min(pages.size()-1,at));
        for (int i=0;i<sheets.size();i++) sheets.get(i).setVisibility(i==page ? VISIBLE : GONE);
        refresh();
    }

    void refresh() {
        for (int i=0;i<tabs.size();i++) {
            boolean on=i==page;
            tabs.get(i).setTypeface(on ? UiType.bold : UiType.body);
            tabs.get(i).setTextColor(on ? AMBER : QUIET);
            tabs.get(i).setBackgroundDrawable(on ? plate(0x16ffb763) : null);
        }
        for (Row r:pages.get(page)) {
            boolean shown=r.shown();
            r.line.setVisibility(shown ? VISIBLE : GONE);
            if (!shown) continue;
            r.refresh();
            r.hintText.setText(r.hint());
        }
    }

    // --- Modes ---

    interface Picked { void mode(int id); }

    /** What the camera can do, one line each. */
    static final class Modes extends LinearLayout {
        private final List<Line> lines=new ArrayList<Line>();
        private final List<Integer> ids=new ArrayList<Integer>();
        Modes(Context c,OnClickListener done) {
            super(c);
            setOrientation(VERTICAL);
            addView(header(c,"Choose a mode",done),new LayoutParams(-1,HEAD+8));
        }
        void add(final int id,int icon,String name,String what,final Picked picked) {
            Line l=new Line(getContext(),icon,name,what);
            l.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { picked.mode(id); } });
            lines.add(l);
            ids.add(id);
            LayoutParams lp=new LayoutParams(-1,88);
            lp.topMargin=8;
            addView(l,lp);
        }
        void choose(int id) { for (int i=0;i<ids.size();i++) lines.get(i).choose(ids.get(i)==id); }
    }

    static final int ICON_PHOTO=0, ICON_PANO=1, ICON_VIDEO=2, ICON_RAPID=3, ICON_DOUBLE=4, ICON_SLIT=5;

    private static final class Line extends View {
        private final int icon;
        private final String name,what;
        private boolean chosen;
        private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box=new RectF();
        private final Path path=new Path();
        Line(Context c,int icon,String name,String what) {
            super(c);
            this.icon=icon; this.name=name; this.what=what;
            setContentDescription(name+". "+what);
        }
        void choose(boolean on) { chosen=on; setSelected(on); invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float h=getHeight();
            box.set(0,0,getWidth(),h);
            ink.setStyle(Paint.Style.FILL);
            ink.setColor(chosen ? 0x2effb763 : 0x10ffffff);
            c.drawRoundRect(box,10,10,ink);
            ink.setColor(chosen ? AMBER : PAPER);
            glyph(c,50,h/2);
            ink.setStyle(Paint.Style.FILL);
            float d=getResources().getDisplayMetrics().scaledDensity;
            ink.setTypeface(UiType.bold);
            ink.setTextSize(15*d);
            c.drawText(name,104,h/2-6,ink);
            ink.setTypeface(UiType.body);
            ink.setTextSize(11*d);
            ink.setColor(QUIET);
            c.drawText(what,104,h/2+25,ink);
        }
        private void glyph(Canvas c,float x,float y) {
            ink.setStyle(Paint.Style.STROKE);
            ink.setStrokeWidth(3);
            ink.setStrokeCap(Paint.Cap.ROUND);
            switch (icon) {
                case ICON_PHOTO:
                    box.set(x-23,y-13,x+23,y+18);
                    c.drawRoundRect(box,5,5,ink);
                    c.drawCircle(x,y+2,9,ink);
                    c.drawLine(x-8,y-18,x+8,y-18,ink);
                    break;
                case ICON_PANO: // Three photos side by side, bent like the view around you.
                    path.reset();
                    path.moveTo(x-26,y-15); path.quadTo(x,y-7,x+26,y-15);
                    path.lineTo(x+26,y+15); path.quadTo(x,y+7,x-26,y+15); path.close();
                    c.drawPath(path,ink);
                    c.drawLine(x-9,y-10,x-9,y+10,ink);
                    c.drawLine(x+9,y-10,x+9,y+10,ink);
                    break;
                case ICON_VIDEO:
                    box.set(x-24,y-13,x+9,y+13);
                    c.drawRoundRect(box,4,4,ink);
                    path.reset();
                    path.moveTo(x+14,y-3); path.lineTo(x+24,y-11); path.lineTo(x+24,y+11); path.lineTo(x+14,y+3); path.close();
                    c.drawPath(path,ink);
                    break;
                case ICON_RAPID:
                    path.reset();
                    path.moveTo(x+5,y-20); path.lineTo(x-12,y+3); path.lineTo(x,y+3); path.lineTo(x-5,y+20); path.lineTo(x+12,y-4); path.lineTo(x,y-4); path.close();
                    c.drawPath(path,ink);
                    break;
                case ICON_DOUBLE:
                    c.drawCircle(x-8,y,14,ink);
                    c.drawCircle(x+8,y,14,ink);
                    break;
                default:
                    box.set(x-22,y-15,x+22,y+15);
                    c.drawRoundRect(box,4,4,ink);
                    for (int i=-1;i<=1;i++) c.drawLine(x+i*10,y-15,x+i*10,y+15,ink);
            }
        }
    }

    /** Short explanations, two columns. */
    static LinearLayout help(Context c,OnClickListener back,String[][] lines) {
        LinearLayout page=new LinearLayout(c);
        page.setOrientation(VERTICAL);
        page.addView(header(c,"Touch shortcuts",back),new LayoutParams(-1,HEAD+8));
        for (String[] l:lines) {
            LinearLayout row=new LinearLayout(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            for (int i=0;i<2;i++) {
                TextView t=new TextView(c);
                t.setTypeface(i==0 ? UiType.bold : UiType.body);
                t.setTextSize(11.5f);
                t.setTextColor(i==0 ? AMBER : PAPER);
                t.setText(l[i]);
                row.addView(t,new LayoutParams(i==0 ? 236 : -1,-2));
            }
            page.addView(row,new LayoutParams(-1,66));
        }
        return page;
    }

    static void swap(ViewGroup parent,View shown) {
        for (int i=0;i<parent.getChildCount();i++) parent.getChildAt(i).setVisibility(parent.getChildAt(i)==shown ? VISIBLE : GONE);
    }
}
