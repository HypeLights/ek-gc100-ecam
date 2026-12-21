package com.ecam.gc100;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

public final class JpegMetadataTest {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}

    static byte[] capture(ByteOrder order) {
        ByteBuffer b=ByteBuffer.allocate(66);
        b.putShort((short)0xffd8).putShort((short)0xffe1).putShort((short)60);
        b.putInt(0x45786966).putShort((short)0);
        b.order(order).putShort((short)(order==ByteOrder.LITTLE_ENDIAN?0x4949:0x4d4d));
        b.putShort((short)42).putInt(8);
        b.putShort((short)1).putShort((short)0x8769).putShort((short)4).putInt(1).putInt(26).putInt(0);
        b.putShort((short)1).putShort((short)0x829a).putShort((short)5).putInt(1).putInt(44).putInt(0);
        b.putInt(1).putInt(20).put((byte)0xff).put((byte)0xd9);
        return b.array();
    }

    public static void main(String[] args) {
        for(ByteOrder order:new ByteOrder[]{ByteOrder.LITTLE_ENDIAN,ByteOrder.BIG_ENDIAN}){
            byte[] jpeg=capture(order),expected=jpeg.clone();
            JpegMetadata meta=JpegMetadata.read(jpeg);
            check(meta!=null && !meta.useSensorTime(0,20000,.004)
                    && !meta.useSensorTime(80,0,.004) && !meta.useSensorTime(1000,20000,.004)
                    && Arrays.equals(jpeg,expected),"failed sensor read changed capture");
            check(meta.useSensorTime(80,20000,.004),"valid sensor read rejected");
            ByteBuffer.wrap(expected).order(order).putInt(60,250);
            check(Arrays.equals(jpeg,expected),"only exposure rational should change");
            byte[] header=meta.gradedHeader(0);
            check(ByteBuffer.wrap(header).order(order).getInt(header.length-4)==250,"graded JPEG time");
            check(meta.useSensorTime(200,20000,1.0/60)
                    && ByteBuffer.wrap(jpeg).order(order).getInt(60)==100,"actual shutter rounding");
            ByteBuffer.wrap(jpeg).order(order).putInt(48,9999);
            check(JpegMetadata.read(jpeg)==null,"invalid offset");
            check(JpegMetadata.read(Arrays.copyOf(jpeg,40))==null,"truncated header");
        }
        System.out.println("PASS sensor time, EXIF byte order, graded output and invalid readings");
    }
}
