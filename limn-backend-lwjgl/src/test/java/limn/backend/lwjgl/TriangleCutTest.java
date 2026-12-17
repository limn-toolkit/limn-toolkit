package limn.backend.lwjgl;

import org.junit.jupiter.api.Test;

import java.nio.FloatBuffer;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Triangles cut to a rectangle on the processor: what is left, and that neighbours stay joined. */
class TriangleCutTest {

    /** x, y, then two values: one linear in position, one the same at every vertex. */
    private static final int FLOATS = 4;

    private static FloatBuffer vertices(float... xy) {
        FloatBuffer made = FloatBuffer.allocate(xy.length / 2 * FLOATS);
        for (int i = 0; i < xy.length; i += 2) {
            made.put(xy[i]).put(xy[i + 1]).put(3 * xy[i] - 2 * xy[i + 1]).put(0.1f);
        }
        return made;
    }

    private static float[][] corners(TriangleCut cut, int count) {
        FloatBuffer out = FloatBuffer.allocate(count * FLOATS);
        float[][] corners = new float[count][FLOATS];
        for (int i = 0; i < count; i++) {
            cut.put(i, out);
            out.get(i * FLOATS, corners[i]);
        }
        return corners;
    }

    private static double area(float[][] polygon) {
        double twice = 0;
        for (int i = 0; i < polygon.length; i++) {
            float[] a = polygon[i];
            float[] b = polygon[(i + 1) % polygon.length];
            twice += (double) a[0] * b[1] - (double) b[0] * a[1];
        }
        return twice / 2;
    }

    @Test
    void whatIsInsideIsLeftAndWhatIsOutsideIsDropped() {
        TriangleCut cut = new TriangleCut(FLOATS, -1);
        cut.to(10, 20, 110, 80);
        assertEquals(-1, cut.cut(vertices(10, 20, 110, 20, 60, 80), 0, 1, 2), "on the edges is inside");
        assertEquals(0, cut.cut(vertices(0, 0, 5, 90, 10, 40), 0, 1, 2), "touching an edge leaves nothing");
        assertEquals(0, cut.cut(vertices(0, 60, 0, 200, 60, 200), 0, 1, 2), "past a corner, across two sides");
    }

    @Test
    void aTriangleOverTheRectangleBecomesIt() {
        TriangleCut cut = new TriangleCut(FLOATS, -1);
        cut.to(10, 20, 110, 80);
        int count = cut.cut(vertices(-500, -500, 1500, -500, -500, 1500), 0, 1, 2);
        assertEquals(100 * 60, Math.abs(area(corners(cut, count))), 1e-3);
    }

    /** A quad's two triangles cover the rectangle's part of it, meeting at the same points, with its values. */
    @Test
    void theHalvesOfAQuadStayJoined() {
        Random random = new Random(8);
        TriangleCut cut = new TriangleCut(FLOATS, -1);
        for (int round = 0; round < 2000; round++) {
            float x = random.nextFloat() * 300 - 200;
            float y = random.nextFloat() * 300 - 200;
            float right = x + 250 + random.nextFloat() * 300;
            float bottom = y + 250 + random.nextFloat() * 300;
            int left = random.nextInt(100);
            int top = random.nextInt(100);
            int width = 5 + random.nextInt(200);
            int height = 5 + random.nextInt(200);
            cut.to(left, top, left + width, top + height);
            FloatBuffer quad = vertices(x, y, right, y, right, bottom, x, bottom);
            double covered = 0;
            float[][][] halves = new float[2][][];
            int[][] triangles = {{0, 1, 2}, {0, 2, 3}};
            for (int half = 0; half < 2; half++) {
                int count = cut.cut(quad, triangles[half][0], triangles[half][1], triangles[half][2]);
                if (count < 0) {
                    halves[half] = new float[3][FLOATS];
                    for (int i = 0; i < 3; i++) {
                        quad.get(triangles[half][i] * FLOATS, halves[half][i]);
                    }
                } else {
                    halves[half] = corners(cut, count);
                }
                assertTrue(area(halves[half]) >= -1e-3, "turned the same way");
                covered += area(halves[half]);
                for (float[] corner : halves[half]) {
                    assertEquals(3 * corner[0] - 2 * corner[1], corner[2], 0.01, "a value linear in position");
                    assertEquals(0.1f, corner[3], "a value alike at every vertex, to the bit");
                }
            }
            double expected = Math.max(0, Math.min(right, left + width) - Math.max(x, left))
                    * Math.max(0, Math.min(bottom, top + height) - Math.max(y, top));
            assertEquals(expected, covered, 0.05, "round " + round);
            assertSharedEdgeMeets(halves, x, y, right, bottom);
        }
    }

    /** The corners of each half that lie on the diagonal are the other's too, to the bit. */
    private static void assertSharedEdgeMeets(float[][][] halves, float x, float y, float right, float bottom) {
        for (int half = 0; half < 2; half++) {
            for (float[] corner : halves[half]) {
                double off = ((double) right - x) * ((double) corner[1] - y)
                        - ((double) bottom - y) * ((double) corner[0] - x);
                if (halves[1 - half].length == 0 || Math.abs(off) > 1e-2) {
                    continue;
                }
                boolean met = false;
                for (float[] other : halves[1 - half]) {
                    met |= other[0] == corner[0] && other[1] == corner[1];
                }
                assertTrue(met, "a corner on the shared edge that only one half has");
            }
        }
    }

    /** With a w, the cut is made where the corner lands, and a value is interpolated in perspective. */
    @Test
    void aCutInPerspectiveFallsOnTheEdge() {
        TriangleCut cut = new TriangleCut(6, 3);
        cut.to(0, 0, 100, 100);
        FloatBuffer made = FloatBuffer.allocate(18);
        float[][] points = {{-50, 10, 1}, {150, 10, 4}, {40, 90, 2}};
        for (float[] p : points) {
            made.put(p[0] * p[2]).put(p[1] * p[2]).put(0).put(p[2]).put(p[2] * 5).put(1);
        }
        int count = cut.cut(made, 0, 1, 2);
        FloatBuffer out = FloatBuffer.allocate(count * 6);
        int onEdge = 0;
        for (int i = 0; i < count; i++) {
            cut.put(i, out);
            float w = out.get(i * 6 + 3);
            float px = out.get(i * 6) / w;
            assertTrue(px >= -1e-4 && px <= 100.0001, "x " + px);
            onEdge += px == 0 || Math.abs(px - 100) < 1e-4 ? 1 : 0;
            assertEquals(5, out.get(i * 6 + 4) / w, 1e-4);
        }
        assertEquals(4, onEdge, "two corners on each side it crosses");
    }
}
