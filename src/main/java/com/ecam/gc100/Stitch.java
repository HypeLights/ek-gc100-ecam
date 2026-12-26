package com.ecam.gc100;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Where every photo of a panorama points, and how the lens bends the picture. Pure math without
 * Android calls, so the host tests run it.
 *
 * Camera and world have x to the right, y down and z forward. A view's matrix turns camera
 * directions into world directions, and gravity is world y. The panorama is a cylinder around y:
 * canvas u is the angle and v the height, both in units of scale pixels per radian.
 */
final class Stitch {
    static final int W=4608, H=3456;
    /**
     * Pixels per radian at 23 mm, and the slight barrel bend. Measured on two photos of a street, one level
     * and one upright: four different starts all ended within 4 pixels and .001 of these.
     */
    static final double FOCAL=3054, BEND=-.031;

    static final class View {
        final double[] turn, start;
        double yaw; // Not wrapped, so a panorama can pass behind the camera.
        double light=1;
        View(double[] turn) { this.turn=turn.clone(); start=turn.clone(); yaw=yawOf(turn); }
    }

    static final class Match {
        final int a,b;
        final double ax,ay,bx,by; // Photo pixels.
        final double u,v,score;   // Where on the canvas it was found.
        double weight=1,miss;
        Match(int a,int b,double ax,double ay,double bx,double by,double u,double v,double score) {
            this.a=a; this.b=b; this.ax=ax; this.ay=ay; this.bx=bx; this.by=by; this.u=u; this.v=v; this.score=score;
        }
    }

    final List<View> views=new ArrayList<View>();
    double focal, bend, scale;
    final double firstFocal, firstBend;

    Stitch(double focal,double bend) {
        this.focal=firstFocal=scale=focal;
        this.bend=firstBend=bend;
    }

    static double yawOf(double[] r) { return Math.atan2(r[2],r[8]); }

    /** Turned by yaw to the right, then pitch up, then roll clockwise as seen from behind the camera. Degrees. */
    static double[] turn(double yaw,double pitch,double roll) {
        double a=Math.toRadians(yaw),b=Math.toRadians(pitch),c=Math.toRadians(roll);
        double[] y={Math.cos(a),0,Math.sin(a), 0,1,0, -Math.sin(a),0,Math.cos(a)};
        double[] p={1,0,0, 0,Math.cos(b),-Math.sin(b), 0,Math.sin(b),Math.cos(b)};
        double[] r={Math.cos(c),-Math.sin(c),0, Math.sin(c),Math.cos(c),0, 0,0,1};
        return times(times(y,p),r);
    }

    static double[] times(double[] a,double[] b) {
        double[] c=new double[9];
        for (int i=0;i<3;i++) for (int j=0;j<3;j++)
            c[3*i+j]=a[3*i]*b[j]+a[3*i+1]*b[3+j]+a[3*i+2]*b[6+j];
        return c;
    }

    /** Rotation by the vector's length around it. */
    static double[] small(double x,double y,double z) {
        double t=Math.sqrt(x*x+y*y+z*z);
        if (t<1e-12) return new double[]{1,-z,y, z,1,-x, -y,x,1};
        x/=t; y/=t; z/=t;
        double s=Math.sin(t),c=Math.cos(t),d=1-c;
        return new double[]{c+x*x*d,x*y*d-z*s,x*z*d+y*s, y*x*d+z*s,c+y*y*d,y*z*d-x*s, z*x*d-y*s,z*y*d+x*s,c+z*z*d};
    }

    private static void rotate(View v,double x,double y,double z) {
        double[] r=times(small(x,y,z),v.turn);
        // Rounding errors would add up over many steps.
        for (int i=0;i<3;i++) {
            for (int k=0;k<i;k++) {
                double dot=r[3*i]*r[3*k]+r[3*i+1]*r[3*k+1]+r[3*i+2]*r[3*k+2];
                for (int j=0;j<3;j++) r[3*i+j]-=dot*r[3*k+j];
            }
            double n=Math.sqrt(r[3*i]*r[3*i]+r[3*i+1]*r[3*i+1]+r[3*i+2]*r[3*i+2]);
            for (int j=0;j<3;j++) r[3*i+j]/=n;
        }
        System.arraycopy(r,0,v.turn,0,9);
        v.yaw=near(yawOf(r),v.yaw);
    }

    static double near(double angle,double to) {
        while (angle-to>Math.PI) angle-=2*Math.PI;
        while (angle-to<-Math.PI) angle+=2*Math.PI;
        return angle;
    }

    /** Photo place of a canvas place. False when it lies behind the camera. */
    boolean photo(View view,double u,double v,double[] out) {
        double angle=u/scale,h=v/scale,x=Math.sin(angle),z=Math.cos(angle);
        double[] r=view.turn;
        double cz=r[2]*x+r[5]*h+r[8]*z;
        if (cz<.17*Math.sqrt(1+h*h)) return false;
        double cx=(r[0]*x+r[3]*h+r[6]*z)/cz,cy=(r[1]*x+r[4]*h+r[7]*z)/cz;
        double k=focal*(1+bend*(cx*cx+cy*cy));
        out[0]=W*.5-.5+k*cx;
        out[1]=H*.5-.5+k*cy;
        return true;
    }

    /** World direction of a photo place, one long. */
    void direction(View view,double x,double y,double focal,double bend,double[] out) {
        x=(x-(W*.5-.5))/focal;
        y=(y-(H*.5-.5))/focal;
        double cx=x,cy=y;
        for (int i=0;i<4;i++) { double k=1+bend*(cx*cx+cy*cy); cx=x/k; cy=y/k; }
        double n=1/Math.sqrt(cx*cx+cy*cy+1);
        double[] r=view.turn;
        for (int i=0;i<3;i++) out[i]=n*(r[3*i]*cx+r[3*i+1]*cy+r[3*i+2]);
    }

    void canvas(View view,double x,double y,double[] out) {
        double[] d=new double[3];
        direction(view,x,y,focal,bend,d);
        out[0]=scale*near(Math.atan2(d[0],d[2]),view.yaw);
        out[1]=scale*d[1]/Math.sqrt(d[0]*d[0]+d[2]*d[2]);
    }

    /** Least and greatest u, then v, that a photo reaches. */
    double[] reach(View view) {
        double[] box={1e9,-1e9,1e9,-1e9},p=new double[2];
        for (int i=0;i<=16;i++) for (int side=0;side<4;side++) {
            double t=i/16.0;
            double x=side==0 ? 0 : side==1 ? W-1 : t*(W-1),y=side==2 ? 0 : side==3 ? H-1 : t*(H-1);
            canvas(view,x,y,p);
            box[0]=Math.min(box[0],p[0]); box[1]=Math.max(box[1],p[0]);
            box[2]=Math.min(box[2],p[1]); box[3]=Math.max(box[3],p[1]);
        }
        return box;
    }

    List<View> copy() {
        List<View> all=new ArrayList<View>();
        for (View v:views) { View c=new View(v.turn); c.yaw=v.yaw; all.add(c); }
        return all;
    }
    void restore(List<View> from) {
        for (int i=0;i<views.size();i++) {
            System.arraycopy(from.get(i).turn,0,views.get(i).turn,0,9);
            views.get(i).yaw=from.get(i).yaw;
        }
    }

    /** Turns a photo and all after it. The whole chain moves, because each was guided from the one before. */
    void shift(int from,double right,double down) {
        for (int i=from;i<views.size();i++) {
            View v=views.get(i);
            rotate(v,0,right,0);
            double yaw=yawOf(v.turn);
            rotate(v,-down*Math.cos(yaw),0,down*Math.sin(yaw));
        }
    }

    /**
     * Finds the directions, focal length and bend that make all matches meet. Matches far off the
     * rest count for little, because close objects move against the background.
     * @return the typical miss of the good matches, in pixels
     */
    double solve(List<Match> matches,boolean lens,double widest) {
        final int n=3*views.size(),size=n+2;
        double miss=1e9;
        for (int round=0;round<14;round++) {
            double typical=misses(matches);
            double limit=Math.max(1.5,Math.min(widest,3*typical));
            double[][] m=new double[size][size+1];
            double[] da=new double[3],db=new double[3],fa=new double[3],fb=new double[3],ka=new double[3],kb=new double[3];
            double[][] row=new double[3][size];
            for (Match k:matches) {
                View a=views.get(k.a),b=views.get(k.b);
                direction(a,k.ax,k.ay,focal,bend,da);
                direction(b,k.bx,k.by,focal,bend,db);
                double q=k.miss/limit,w=k.score/((1+q*q)*(1+q*q));
                k.weight=1/(1+q*q);
                for (double[] r:row) Arrays.fill(r,0);
                cross(row,3*k.a,da,-focal);
                cross(row,3*k.b,db,focal);
                if (lens) {
                    direction(a,k.ax,k.ay,focal*1.0001,bend,fa); direction(b,k.bx,k.by,focal*1.0001,bend,fb);
                    direction(a,k.ax,k.ay,focal,bend+1e-4,ka); direction(b,k.bx,k.by,focal,bend+1e-4,kb);
                    for (int i=0;i<3;i++) {
                        row[i][n]=focal*(1.0001*(fa[i]-fb[i])-(da[i]-db[i]))*1e4; // Per whole change of the focal length.
                        row[i][n+1]=focal*(ka[i]-da[i]-kb[i]+db[i])*1e4;
                    }
                }
                for (int i=0;i<3;i++) add(m,row[i],focal*(da[i]-db[i]),w,3*k.a,3*k.b,n);
            }
            // What the sensors said. Gravity is good to a degree, the turn since the last photo less so.
            for (int i=0;i<views.size();i++) {
                View v=views.get(i);
                double[] off=vector(times(v.turn,transposed(v.start)));
                double level=1/square(Math.toRadians(1)),around=1/square(Math.toRadians(i==0 ? .001 : 20));
                for (int j=0;j<3;j++) {
                    double w=j==1 ? around : level;
                    m[3*i+j][3*i+j]+=w;
                    m[3*i+j][size]-=w*off[j];
                }
            }
            m[n][n]+=1/square(lens ? .02 : 1e-9);
            m[n][size]-=(focal/firstFocal-1)/square(lens ? .02 : 1e-9);
            m[n+1][n+1]+=1/square(lens ? .02 : 1e-9);
            m[n+1][size]-=(bend-firstBend)/square(lens ? .02 : 1e-9);
            double[] step=eliminate(m);
            if (step==null) break;
            for (int i=0;i<views.size();i++) rotate(views.get(i),step[3*i],step[3*i+1],step[3*i+2]);
            focal*=1+step[n];
            bend+=step[n+1];
            miss=typical;
            double most=0;
            for (int i=0;i<n;i++) most=Math.max(most,Math.abs(step[i]));
            if (most*scale<.02 && round>3) break;
        }
        return matches.isEmpty() ? miss : misses(matches);
    }

    /** Updates every match's miss, in photo pixels. Returns the median. */
    double misses(List<Match> matches) {
        double[] a=new double[3],b=new double[3],all=new double[matches.size()];
        int i=0;
        for (Match k:matches) {
            direction(views.get(k.a),k.ax,k.ay,focal,bend,a);
            direction(views.get(k.b),k.bx,k.by,focal,bend,b);
            k.miss=focal*Math.sqrt(square(a[0]-b[0])+square(a[1]-b[1])+square(a[2]-b[2]));
            all[i++]=k.miss;
        }
        Arrays.sort(all);
        return all.length==0 ? 0 : all[all.length/2];
    }

    private static double square(double x) { return x*x; }
    private static double[] transposed(double[] r) { return new double[]{r[0],r[3],r[6],r[1],r[4],r[7],r[2],r[5],r[8]}; }
    /** The rotation vector of a matrix. */
    static double[] vector(double[] r) {
        double x=r[7]-r[5],y=r[2]-r[6],z=r[3]-r[1],s=Math.sqrt(x*x+y*y+z*z)/2,c=(r[0]+r[4]+r[8]-1)/2;
        double k=s<1e-9 ? .5 : Math.atan2(s,c)/(2*s);
        return new double[]{k*x,k*y,k*z};
    }
    // The change of a direction d when its view turns a little: turn x d.
    private static void cross(double[][] row,int at,double[] d,double s) {
        row[0][at+1]+=-s*d[2]; row[0][at+2]+=s*d[1];
        row[1][at]+=s*d[2]; row[1][at+2]+=-s*d[0];
        row[2][at]+=-s*d[1]; row[2][at+1]+=s*d[0];
    }
    private static void add(double[][] m,double[] row,double miss,double w,int a,int b,int n) {
        int[] at={a,a+1,a+2,b,b+1,b+2,n,n+1};
        int size=row.length;
        for (int i:at) {
            double x=w*row[i];
            if (x==0) continue;
            for (int j:at) m[i][j]+=x*row[j];
            m[i][size]-=x*miss;
        }
    }
    private static double[] eliminate(double[][] m) {
        int n=m.length;
        for (int i=0;i<n;i++) {
            int best=i;
            for (int j=i+1;j<n;j++) if (Math.abs(m[j][i])>Math.abs(m[best][i])) best=j;
            double[] t=m[i]; m[i]=m[best]; m[best]=t;
            if (Math.abs(m[i][i])<1e-12) return null;
            for (int j=i+1;j<n;j++) {
                double f=m[j][i]/m[i][i];
                if (f!=0) for (int k=i;k<=n;k++) m[j][k]-=f*m[i][k];
            }
        }
        double[] x=new double[n];
        for (int i=n-1;i>=0;i--) {
            double s=m[i][n];
            for (int j=i+1;j<n;j++) s-=m[i][j]*x[j];
            x[i]=s/m[i][i];
        }
        return x;
    }

    /** The largest rectangle of true cells: left, top, right, bottom, with the last two outside it. */
    static int[] inside(boolean[][] full) {
        int h=full.length,w=full[0].length,most=0;
        int[] tall=new int[w+1],from=new int[w+1],best={0,0,0,0};
        for (int y=0;y<h;y++) {
            int top=0;
            int[] stack=new int[w+1];
            for (int x=0;x<=w;x++) {
                int now=x<w && full[y][x] ? tall[x]+1 : 0;
                if (x<w) tall[x]=now;
                int start=x;
                while (top>0 && stack[top-1]>=now) {
                    top--;
                    int area=stack[top]*(x-from[top]);
                    if (area>most) { most=area; best=new int[]{from[top],y+1-stack[top],x,y+1}; }
                    start=from[top];
                }
                stack[top]=now;
                from[top++]=start;
            }
        }
        return best;
    }

    /** The cheapest path from the top row to the bottom one, moving at most two columns a row. */
    static int[] path(float[][] cost) {
        int h=cost.length,w=cost[0].length;
        float[] now=cost[0].clone();
        byte[][] step=new byte[h][w];
        for (int y=1;y<h;y++) {
            float[] next=new float[w];
            for (int x=0;x<w;x++) {
                float least=Float.MAX_VALUE;
                for (int d=-2;d<=2;d++) {
                    if (x+d<0 || x+d>=w) continue;
                    float c=now[x+d]+Math.abs(d)*.6f;
                    if (c<least) { least=c; step[y][x]=(byte)d; }
                }
                next[x]=least+cost[y][x];
            }
            now=next;
        }
        int x=0;
        for (int i=1;i<w;i++) if (now[i]<now[x]) x=i;
        int[] out=new int[h];
        for (int y=h-1;y>=0;y--) { out[y]=x; x+=step[y][x]; }
        return out;
    }
}
