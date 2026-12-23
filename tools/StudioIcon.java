import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.io.File;

/** E-Cam Studio launcher artwork. Run from the repository root using Java 11+. */
class StudioIcon {
    static void fill(Graphics2D g,int rgb,Shape shape) {
        g.setColor(new Color(rgb));
        g.fill(shape);
    }
    static void disk(Graphics2D g,int rgb,int x,int y,int radius) {
        fill(g,rgb,new Ellipse2D.Float(x-radius,y-radius,2*radius,2*radius));
    }
    static void render(String density,int size) throws Exception {
        BufferedImage tile=new BufferedImage(1024,1024,BufferedImage.TYPE_INT_ARGB);
        Graphics2D g=tile.createGraphics();
        g.scale(4,4);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
        // A single cut in the circular lens forms a lower-case e. A small
        // negative-space gap separates the red record dot from the counter.
        int ink=0x161615, paper=0xfff4d9, orange=0xff552f;
        fill(g,ink,new RoundRectangle2D.Float(10,10,236,236,86,86));
        g.translate(128,128);
        g.rotate(-Math.PI/12);
        g.setStroke(new BasicStroke(31,BasicStroke.CAP_BUTT,BasicStroke.JOIN_ROUND));
        g.setColor(new Color(paper));
        g.draw(new Arc2D.Double(-68,-68,136,136,-4,326,Arc2D.OPEN));
        fill(g,paper,new Rectangle2D.Float(-72,-14,155,27));
        disk(g,orange,0,-33,13);
        g.dispose();
        BufferedImage icon=new BufferedImage(size,size,BufferedImage.TYPE_INT_ARGB);
        g=icon.createGraphics();
        g.drawImage(tile.getScaledInstance(size,size,Image.SCALE_AREA_AVERAGING),0,0,null);
        g.dispose();
        ImageIO.write(icon,"png",new File("src/main/res/drawable-"+density+"/ic_studio.png"));
    }
    public static void main(String[] args) throws Exception {
        render("mdpi",48); render("hdpi",72); render("xhdpi",96); render("xxhdpi",144);
    }
}
