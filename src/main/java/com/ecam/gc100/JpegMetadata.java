package com.ecam.gc100;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;

/** Bounded TIFF reader for camera JPEGs. Only useSensorTime edits fresh captures. */
final class JpegMetadata {
    private final byte[] src;
    private final int base, end;
    private final boolean little;
    private int isoOffset = -1;
    private final ArrayList<Integer> primary = new ArrayList<Integer>();
    private final ArrayList<Integer> photo = new ArrayList<Integer>();

    static JpegMetadata read(byte[] b) {
        if (b == null || b.length < 4 || b[0] != -1 || b[1] != (byte)0xd8) return null;
        int p = 2;
        while (p < b.length && b[p] == -1) {
            while (p < b.length && b[p] == -1) p++;
            if (p > b.length - 3) break;
            int marker = b[p++] & 255;
            if (marker == 0xda || marker == 0xd9) break;
            int n = (b[p] & 255) * 256 + (b[p+1] & 255);
            if (n < 2 || n > b.length - p) break;
            if (marker == 0xe1 && n >= 16 && b[p+2]=='E' && b[p+3]=='x' && b[p+4]=='i'
                    && b[p+5]=='f' && b[p+6]==0 && b[p+7]==0) {
                try { return new JpegMetadata(b, p+8, p+n); }
                catch (IllegalArgumentException invalid) { return null; }
            }
            p += n;
        }
        return null;
    }

    private JpegMetadata(byte[] b, int start, int limit) {
        src = b; base = start; end = limit;
        little = b[start] == 'I';
        if ((!little && b[start] != 'M') || b[start] != b[start+1] || u16(start+2) != 42)
            throw new IllegalArgumentException();
        int sub = directory(u32(start+4), primary);
        if (sub != 0) directory(sub, photo);
    }

    // Only on a fresh 16MP capture, before dispatch to the save worker.
    // Some GC100 JPEGs retain the metering time even after a manual lock.
    // Reject missing or implausible readbacks and preserve the original header.
    boolean useSensorTime(int n, int d, double requested) {
        if (d != 20000 || n <= 0 || n > 16*d || !(requested > 0)
                || n < .5*d*requested || n > 1.5*d*requested) return false;
        for (int e : photo) {
            if (u16(e) != 0x829a || u16(e+2) != 5 || u32(e+4) != 1) continue;
            int p = checked(u32(e+8), 8);
            int a = n, b = d;
            while (b != 0) {
                int remainder = a % b;
                a = b;
                b = remainder;
            }
            put32(src, p, n/a);
            put32(src, p+4, d/a);
            return true;
        }
        return false;
    }

    private int u16(int p) {
        return ((src[p+(little?1:0)] & 255) << 8) | (src[p+(little?0:1)] & 255);
    }
    private int u32(int p) {
        return (u16(p+(little?2:0)) << 16) | u16(p+(little?0:2));
    }
    private int checked(int off, int size) {
        if (off < 8 || off > end-base-size) throw new IllegalArgumentException();
        return base+off;
    }
    private int size(int e) {
        int type = u16(e+2), count = u32(e+4);
        if (count < 1 || count > 256) return 0;
        switch (type) {
            case 2: return count;
            case 3: return 2*count;
            case 4: return 4*count;
            case 5: return 8*count;
            default: return 0;
        }
    }
    private int directory(int off, ArrayList<Integer> dst) {
        int count = u16(checked(off, 2));
        int pos = checked(off, 2 + 12*count + 4)+2;
        int sub = 0;
        for (int i=0; i<count; i++,pos+=12) {
            int tag = u16(pos);
            if (dst == primary) {
                if (tag == 0x8769) { sub = u32(pos+8); continue; }
                if (tag != 0x10f && tag != 0x110 && tag != 0x112 && tag != 0x132) continue;
            } else {
                if (tag != 0x829a && tag != 0x829d && tag != 0x8827 && tag != 0x9003
                        && tag != 0x9004 && tag != 0x9209 && tag != 0x920a) continue;
                if (tag == 0x8827 && u16(pos+2)==3 && u32(pos+4)==1) isoOffset = pos+8;
            }
            int bytes = size(pos);
            if (bytes == 0) continue;
            if (bytes > 4) checked(u32(pos+8), bytes);
            if (dst.size() >= 12) throw new IllegalArgumentException();
            dst.add(pos);
        }
        return sub;
    }

    // Only the two inline ISO bytes change on the direct-save path.
    boolean writeWithIso(OutputStream out, int iso) throws IOException {
        if (isoOffset < 0 || iso < 1 || iso > 65535) return false;
        out.write(src, 0, isoOffset);
        out.write(little ? iso : iso >>> 8);
        out.write(little ? iso >>> 8 : iso);
        out.write(src, isoOffset+2, src.length-isoOffset-2);
        return true;
    }

    private void put16(byte[] b, int p, int v) {
        b[p+(little?0:1)] = (byte)v;
        b[p+(little?1:0)] = (byte)(v >>> 8);
    }
    private void put32(byte[] b, int p, int v) {
        put16(b, p+(little?0:2), v);
        put16(b, p+(little?2:0), v >>> 16);
    }

    // Rebuild only basic camera metadata. Do not copy GPS, stale dimensions,
    // offsets, maker notes or an ungraded embedded thumbnail into the new file.
    byte[] gradedHeader(int iso) {
        if (iso > 65535 || (iso > 0 && isoOffset < 0)) return null;
        int sub = 8+6+12*(primary.size()+1);
        int tail = sub+6+12*photo.size();
        int total = tail;
        for (ArrayList<Integer> dir : java.util.Arrays.asList(primary, photo)) {
            for (int e : dir) if (size(e)>4) total += (size(e)+1)&~1;
        }
        if (total > 65527) return null;
        byte[] b = new byte[10+total];
        b[0]=-1; b[1]=(byte)0xe1; b[2]=(byte)((total+8)>>>8); b[3]=(byte)(total+8);
        System.arraycopy(src, base-6, b, 4, 10);
        put32(b,14,8);
        int p=18;
        for (ArrayList<Integer> dir : java.util.Arrays.asList(primary, photo)) {
            put16(b,p,dir.size()+(dir==primary?1:0)); p+=2;
            for (int e : dir) {
                System.arraycopy(src,e,b,p,12);
                int n=size(e);
                if (n>4) {
                    put32(b,p+8,tail);
                    System.arraycopy(src,base+u32(e+8),b,10+tail,n);
                    tail += (n+1)&~1;
                } else if (iso>0 && e+8==isoOffset) put16(b,p+8,iso);
                p+=12;
            }
            if (dir==primary) {
                put16(b,p,0x8769); put16(b,p+2,4); put32(b,p+4,1); put32(b,p+8,sub);
                p=10+sub;
            }
        }
        return b;
    }

    /** Marks a header from gradedHeader as the right way up, because the picture itself already is. */
    static byte[] upright(byte[] app1) {
        JpegMetadata m=new JpegMetadata(app1,10,app1.length);
        for (int e : m.primary) if (m.u16(e)==0x112 && m.u16(e+2)==3) m.put16(app1,e+8,1);
        return app1;
    }

    /** Insert APP1 immediately after SOI, even when the encoder splits the marker. */
    static final class Splice extends OutputStream {
        private final OutputStream dest;
        private final byte[] app1;
        private int seen;
        Splice(OutputStream dest, byte[] header) { this.dest=dest; app1=header; }
        @Override public void write(int val) throws IOException {
            if (seen<2) {
                if ((val&255)!=(seen==0?255:216)) throw new IOException("Missing JPEG SOI");
                dest.write(val);
                if (++seen==2) dest.write(app1);
            } else dest.write(val);
        }
        @Override public void write(byte[] b,int off,int len) throws IOException {
            while (seen<2 && len>0) { write(b[off++]); len--; }
            if (len>0) dest.write(b,off,len);
        }
        @Override public void flush() throws IOException { dest.flush(); }
    }
}
