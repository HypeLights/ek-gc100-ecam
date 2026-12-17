package com.ecam.gc100;

import android.graphics.Bitmap;
import android.graphics.Color;

/**
 * Zero-dependency ISO/IEC 18004 QR Code encoder (Version 3-M, 29x29 modules, up to 42 UTF-8 bytes).
 * Purpose-built for instant local Wi-Fi Photo Drop URLs (e.g. "http://192.168.1.7:8080/") with
 * 15% Medium error correction so iOS & Android cameras lock on instantly even at an angle.
 */
public final class QrCodeGen {

    private static final int SIZE = 29;       // Version 3 = 4*3 + 17
    private static final int DATA_CW = 44;    // Version 3-M data codewords
    private static final int EC_CW = 26;      // Version 3-M Reed-Solomon EC codewords

    private QrCodeGen() {}

    /** Encodes a short ASCII/UTF-8 string (<= 42 bytes) into a 29x29 boolean module matrix (true = dark). */
    public static boolean[][] encode(String text) {
        byte[] raw;
        try {
            raw = text.getBytes("UTF-8");
        } catch (Exception e) {
            raw = text.getBytes();
        }
        int len = Math.min(raw.length, 42);

        // 1. Build 44-byte data stream: Mode=0100 (Byte), Count=8 bits, payload, terminator, 0xEC/0x11 pad
        byte[] data = new byte[DATA_CW];
        int bitPos = 0;
        bitPos = appendBits(data, bitPos, 0x4, 4);
        bitPos = appendBits(data, bitPos, len, 8);
        for (int i = 0; i < len; i++) {
            bitPos = appendBits(data, bitPos, raw[i] & 0xFF, 8);
        }
        int remBits = DATA_CW * 8 - bitPos;
        if (remBits > 0) {
            bitPos = appendBits(data, bitPos, 0, Math.min(4, remBits));
        }
        while ((bitPos & 7) != 0) bitPos++;
        int bytePos = bitPos >> 3;
        boolean alt = true;
        while (bytePos < DATA_CW) {
            data[bytePos++] = (byte) (alt ? 0xEC : 0x11);
            alt = !alt;
        }

        // 2. Compute 26 Reed-Solomon EC codewords over GF(256) (poly 0x11D)
        byte[] ec = computeRsEc(data, EC_CW);
        byte[] codewords = new byte[DATA_CW + EC_CW];
        System.arraycopy(data, 0, codewords, 0, DATA_CW);
        System.arraycopy(ec, 0, codewords, DATA_CW, EC_CW);

        // 3. Place function patterns (finders, separators, alignment @(22,22), timing, dark module)
        boolean[][] func = new boolean[SIZE][SIZE];
        boolean[][] base = new boolean[SIZE][SIZE];
        drawFinder(base, func, 0, 0);
        drawFinder(base, func, SIZE - 7, 0);
        drawFinder(base, func, 0, SIZE - 7);
        drawAlignment(base, func, 22, 22);
        for (int i = 8; i < SIZE - 8; i++) {
            boolean dark = ((i & 1) == 0);
            base[6][i] = dark; func[6][i] = true;
            base[i][6] = dark; func[i][6] = true;
        }
        // Reserve format info areas + fixed dark module at (8, 21)
        for (int i = 0; i <= 8; i++) {
            func[8][i] = true;
            func[i][8] = true;
        }
        for (int i = SIZE - 8; i < SIZE; i++) {
            func[8][i] = true;
            func[i][8] = true;
        }
        base[SIZE - 8][8] = true; // Dark module (y=21, x=8)

        // 4. Evaluate all 8 ISO masks and pick the cleanest (lowest penalty)
        boolean[][] best = null;
        int bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] m = copyMatrix(base);
            placeCodewords(m, func, codewords, mask);
            drawFormatBits(m, 0, mask); // EC Level M = 0b00
            int pen = penaltyScore(m);
            if (pen < bestPenalty) {
                bestPenalty = pen;
                best = m;
            }
        }
        return best;
    }

    /** Renders a razor-sharp nearest-neighbor QR Bitmap with standard 4-module white quiet zone. */
    public static Bitmap renderBitmap(String text, int scalePx) {
        boolean[][] m = encode(text);
        int quiet = 4;
        int total = SIZE + quiet * 2;
        int dim = total * scalePx;
        int[] px = new int[dim * dim];
        for (int i = 0; i < px.length; i++) px[i] = Color.WHITE;
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                if (m[y][x]) {
                    int py0 = (y + quiet) * scalePx;
                    int px0 = (x + quiet) * scalePx;
                    for (int dy = 0; dy < scalePx; dy++) {
                        int row = (py0 + dy) * dim + px0;
                        for (int dx = 0; dx < scalePx; dx++) {
                            px[row + dx] = Color.BLACK;
                        }
                    }
                }
            }
        }
        Bitmap bmp = Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888);
        bmp.setPixels(px, 0, dim, 0, 0, dim, dim);
        return bmp;
    }

    private static int appendBits(byte[] buf, int bitPos, int val, int count) {
        for (int i = count - 1; i >= 0; i--) {
            if (((val >> i) & 1) != 0) {
                buf[bitPos >> 3] |= (byte) (1 << (7 - (bitPos & 7)));
            }
            bitPos++;
        }
        return bitPos;
    }

    private static void drawFinder(boolean[][] m, boolean[][] func, int ox, int oy) {
        for (int dy = -1; dy <= 7; dy++) {
            int y = oy + dy;
            if (y < 0 || y >= SIZE) continue;
            for (int dx = -1; dx <= 7; dx++) {
                int x = ox + dx;
                if (x < 0 || x >= SIZE) continue;
                int dist = Math.max(Math.abs(dx - 3), Math.abs(dy - 3));
                m[y][x] = (dist != 2 && dist != 4);
                func[y][x] = true;
            }
        }
    }

    private static void drawAlignment(boolean[][] m, boolean[][] func, int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                m[cy + dy][cx + dx] = (dist != 1);
                func[cy + dy][cx + dx] = true;
            }
        }
    }

    private static void placeCodewords(boolean[][] m, boolean[][] func, byte[] cw, int mask) {
        int bitIdx = 0;
        int totalBits = cw.length * 8;
        boolean upward = true;
        for (int right = SIZE - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int step = 0; step < SIZE; step++) {
                int y = upward ? (SIZE - 1 - step) : step;
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    if (!func[y][x]) {
                        boolean bit = false;
                        if (bitIdx < totalBits) {
                            bit = (((cw[bitIdx >> 3] >> (7 - (bitIdx & 7))) & 1) != 0);
                            bitIdx++;
                        }
                        if (maskBit(mask, x, y)) bit = !bit;
                        m[y][x] = bit;
                    }
                }
            }
            upward = !upward;
        }
    }

    private static boolean maskBit(int mask, int x, int y) {
        switch (mask) {
            case 0: return ((x + y) & 1) == 0;
            case 1: return (y & 1) == 0;
            case 2: return (x % 3) == 0;
            case 3: return ((x + y) % 3) == 0;
            case 4: return (((y / 2) + (x / 3)) & 1) == 0;
            case 5: return ((x * y) % 2 + (x * y) % 3) == 0;
            case 6: return ((((x * y) % 2) + ((x * y) % 3)) & 1) == 0;
            default: return ((((x + y) % 2) + ((x * y) % 3)) & 1) == 0;
        }
    }

    private static void drawFormatBits(boolean[][] m, int ecBits, int mask) {
        int data = (ecBits << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) {
            rem = (rem << 1) ^ (((rem >> 9) & 1) * 0x537);
        }
        int bits = ((data << 10) | rem) ^ 0x5412;

        // Copy 1: around top-left finder
        for (int i = 0; i <= 5; i++) m[8][i] = ((bits >> (14 - i)) & 1) != 0;
        m[8][7] = ((bits >> 8) & 1) != 0;
        m[8][8] = ((bits >> 7) & 1) != 0;
        m[7][8] = ((bits >> 6) & 1) != 0;
        for (int i = 0; i <= 5; i++) m[5 - i][8] = ((bits >> (5 - i)) & 1) != 0;

        // Copy 2: bottom-left (bits 14..8 going up) & top-right (bits 7..0 going right)
        for (int i = 0; i < 7; i++) m[SIZE - 1 - i][8] = ((bits >> (14 - i)) & 1) != 0;
        for (int i = 0; i < 8; i++) m[8][SIZE - 8 + i] = ((bits >> (7 - i)) & 1) != 0;
    }

    private static int penaltyScore(boolean[][] m) {
        int score = 0;
        // N1: Adjacent same-color runs >= 5
        for (int y = 0; y < SIZE; y++) {
            int run = 1;
            for (int x = 1; x < SIZE; x++) {
                if (m[y][x] == m[y][x - 1]) {
                    run++;
                    if (run == 5) score += 3;
                    else if (run > 5) score += 1;
                } else run = 1;
            }
        }
        for (int x = 0; x < SIZE; x++) {
            int run = 1;
            for (int y = 1; y < SIZE; y++) {
                if (m[y][x] == m[y - 1][x]) {
                    run++;
                    if (run == 5) score += 3;
                    else if (run > 5) score += 1;
                } else run = 1;
            }
        }
        // N2: 2x2 same-color blocks
        for (int y = 0; y < SIZE - 1; y++) {
            for (int x = 0; x < SIZE - 1; x++) {
                boolean c = m[y][x];
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) score += 3;
            }
        }
        return score;
    }

    private static boolean[][] copyMatrix(boolean[][] src) {
        boolean[][] dst = new boolean[SIZE][SIZE];
        for (int y = 0; y < SIZE; y++) System.arraycopy(src[y], 0, dst[y], 0, SIZE);
        return dst;
    }

    private static byte[] computeRsEc(byte[] data, int ecLen) {
        int[] gen = new int[ecLen + 1];
        gen[0] = 1;
        int root = 1;
        for (int i = 0; i < ecLen; i++) {
            for (int j = i + 1; j >= 1; j--) {
                gen[j] = gen[j - 1] ^ gfMul(gen[j], root);
            }
            gen[0] = gfMul(gen[0], root);
            root = gfMul(root, 2);
        }
        // Wait: gen above is in ascending degree (gen[ecLen]=1 is x^ecLen); reverse for division!
        int[] poly = new int[ecLen];
        for (int i = 0; i < ecLen; i++) poly[i] = gen[ecLen - 1 - i];

        int[] rem = new int[ecLen];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, ecLen - 1);
            rem[ecLen - 1] = 0;
            if (factor != 0) {
                for (int i = 0; i < ecLen; i++) {
                    rem[i] ^= gfMul(poly[i], factor);
                }
            }
        }
        byte[] out = new byte[ecLen];
        for (int i = 0; i < ecLen; i++) out[i] = (byte) rem[i];
        return out;
    }

    private static int gfMul(int a, int b) {
        int res = 0;
        for (int i = 0; i < 8; i++) {
            if ((b & 1) != 0) res ^= a;
            boolean hi = (a & 0x80) != 0;
            a = (a << 1) & 0xFF;
            if (hi) a ^= 0x1D; // x^8 + x^4 + x^3 + x^2 + 1 (0x11D)
            b >>= 1;
        }
        return res;
    }
}
