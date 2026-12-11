package limn.backend.lwjgl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

/**
 * The table conversions at the two ends of a picture's trip, the readback's unpremultiply and
 * flip and the upload's premultiply, give the same bytes as the per-pixel arithmetic they
 * replaced, for every alpha and channel value.
 */
final class PixelConversionTest {

    /** Every (alpha, channel) pair once, then random pixels with a run of each alpha extreme. */
    private static byte[] pixels(int width, int height, long seed) {
        byte[] rgba = new byte[width * height * 4];
        Random random = new Random(seed);
        random.nextBytes(rgba);
        int pair = 0;
        for (int i = 0; i < rgba.length && pair < 256 * 256; i += 4, pair++) {
            rgba[i] = (byte) (pair & 0xff);
            rgba[i + 1] = (byte) (255 - (pair & 0xff));
            rgba[i + 2] = (byte) (pair * 7 & 0xff);
            rgba[i + 3] = (byte) (pair >>> 8);
        }
        for (int i = rgba.length / 2; i < rgba.length / 2 + 4000; i += 8) {
            rgba[i + 3] = 0;
            rgba[i + 7] = (byte) 255;
        }
        return rgba;
    }

    /** The readback conversion before the tables: per pixel, bottom row first in. */
    private static byte[] straightTopDownReference(byte[] read, int width, int height) {
        byte[] rgba = new byte[width * height * 4];
        int row = width * 4;
        for (int y = 0; y < height; y++) {
            int from = (height - 1 - y) * row;
            int to = y * row;
            for (int i = 0; i < row; i += 4) {
                int r = read[from + i] & 0xff;
                int g = read[from + i + 1] & 0xff;
                int b = read[from + i + 2] & 0xff;
                int a = read[from + i + 3] & 0xff;
                if (a == 0) {
                    continue;
                }
                if (a != 255) {
                    r = Math.min(255, (r * 255 + a / 2) / a);
                    g = Math.min(255, (g * 255 + a / 2) / a);
                    b = Math.min(255, (b * 255 + a / 2) / a);
                }
                rgba[to + i] = (byte) r;
                rgba[to + i + 1] = (byte) g;
                rgba[to + i + 2] = (byte) b;
                rgba[to + i + 3] = (byte) a;
            }
        }
        return rgba;
    }

    /** The upload conversion before the tables. */
    private static byte[] premultipliedReference(byte[] rgba) {
        byte[] out = new byte[rgba.length];
        for (int i = 0; i < rgba.length; i += 4) {
            int a = rgba[i + 3] & 0xff;
            for (int c = 0; c < 3; c++) {
                out[i + c] = a == 255 ? rgba[i + c] : (byte) (((rgba[i + c] & 0xff) * a + 127) / 255);
            }
            out[i + 3] = rgba[i + 3];
        }
        return out;
    }

    @Test
    void readbackMatchesThePerPixelArithmetic() {
        int width = 301;
        int height = 223; // 67 123 pixels: every pair, odd sizes
        byte[] read = pixels(width, height, 82);
        ByteBuffer buffer = MemoryUtil.memAlloc(read.length);
        try {
            buffer.put(0, read);
            assertArrayEquals(straightTopDownReference(read, width, height),
                    GlOffscreen.straightTopDown(buffer, width, height));
            assertEquals(0, buffer.position());
        } finally {
            MemoryUtil.memFree(buffer);
        }
    }

    @Test
    void uploadMatchesThePerPixelArithmetic() {
        byte[] rgba = pixels(301, 223, 14);
        ByteBuffer buffer = MemoryUtil.memAlloc(rgba.length);
        try {
            ImageTextureCache.premultiplied(rgba, buffer);
            assertEquals(0, buffer.position());
            assertEquals(rgba.length, buffer.limit());
            byte[] out = new byte[rgba.length];
            buffer.get(0, out);
            assertArrayEquals(premultipliedReference(rgba), out);
        } finally {
            MemoryUtil.memFree(buffer);
        }
    }
}
