package limn.backend.lwjgl;

import java.nio.FloatBuffer;

/**
 * Cuts triangles by the sides of a convex region before they are sent, for the one renderer that
 * cannot be left to do it (see {@link GlBatch#cutsTriangles}): what is inside is left as it is, and
 * the rest becomes the polygon inside, its new corners interpolated along the edges cut.
 *
 * <p>Two triangles that share an edge are cut at the same points of it, whichever way each goes round:
 * a corner is worked out from the end inside toward the end outside, one side of the region after
 * another. That is what keeps a gap, or a pixel drawn twice, from opening between them.
 */
abstract class PolygonCut {

    /** How many floats a vertex is, its position first. */
    final int floats;
    private final int sides;
    private float[] corners;
    private float[] next;

    /**
     * @param floats how many floats a vertex is
     * @param sides  how many sides the region has, each adding at most one corner to a triangle
     */
    PolygonCut(int floats, int sides) {
        this.floats = floats;
        this.sides = sides;
        corners = new float[(3 + sides) * floats];
        next = new float[(3 + sides) * floats];
    }

    /** How far inside one side the vertex at {@code at} of {@code of} is, linear along an edge; below 0 outside. */
    abstract float distance(float[] of, int at, int side);

    /** Moves the vertex at {@code at}, worked out to be on a side, onto it to the bit, where it can be. */
    void snap(float[] of, int at, int side) {
    }

    /**
     * Cuts the triangle of three of {@code vertices}, by index.
     *
     * @return -1 when all of it is inside, and it is to be drawn as it is; else the corners of what is
     *         left of it, 3 to three more than the sides, in order round it, or 0 for nothing
     */
    final int cut(FloatBuffer vertices, int a, int b, int c) {
        vertices.get(a * floats, corners, 0, floats);
        vertices.get(b * floats, corners, floats, floats);
        vertices.get(c * floats, corners, 2 * floats, floats);
        boolean inside = true;
        for (int side = 0; side < sides; side++) {
            float da = distance(corners, 0, side);
            float db = distance(corners, floats, side);
            float dc = distance(corners, 2 * floats, side);
            if (!(da > 0) && !(db > 0) && !(dc > 0)) {
                return 0;
            }
            inside &= da >= 0 && db >= 0 && dc >= 0;
        }
        if (inside) {
            return -1;
        }
        int count = 3;
        for (int side = 0; side < sides && count > 0; side++) {
            count = cutBy(side, count);
        }
        return count < 3 ? 0 : count;
    }

    /** Appends a corner of the last triangle cut to {@code out}. */
    final void put(int corner, FloatBuffer out) {
        out.put(corners, corner * floats, floats);
    }

    private int cutBy(int side, int count) {
        int kept = 0;
        for (int i = 0; i < count; i++) {
            int j = (i + 1) % count;
            float di = distance(corners, i * floats, side);
            float dj = distance(corners, j * floats, side);
            if (di >= 0) {
                System.arraycopy(corners, i * floats, next, kept++ * floats, floats);
            }
            if (di >= 0 != dj >= 0) {
                boolean out = di >= 0;
                cross(side, out ? i : j, out ? j : i, out ? di : dj, out ? dj : di, kept++);
            }
        }
        float[] cut = next;
        next = corners;
        corners = cut;
        return kept;
    }

    /** Writes where the edge from {@code in} to {@code out} crosses the side, as corner {@code at} of the next polygon. */
    private void cross(int side, int in, int out, float dIn, float dOut, int at) {
        float along = dIn / (dIn - dOut);
        int from = in * floats;
        int to = out * floats;
        int into = at * floats;
        for (int k = 0; k < floats; k++) {
            float a = corners[from + k];
            float b = corners[to + k];
            next[into + k] = a == b ? a : a + (b - a) * along; // alike at both ends, alike here: to the bit
        }
        snap(next, into, side);
    }
}
