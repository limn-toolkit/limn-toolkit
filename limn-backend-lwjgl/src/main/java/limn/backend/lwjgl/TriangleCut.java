package limn.backend.lwjgl;

import java.nio.FloatBuffer;

/**
 * Cuts triangles to a rectangle before they are sent, for the one renderer that cannot be left to do
 * it (see {@link GlBatch#cutsTriangles}): what is inside is left as it is, and the rest becomes the
 * polygon inside, its new corners interpolated along the edges cut.
 *
 * <p>Two triangles that share an edge are cut at the same points of it, whichever way each goes round:
 * a corner is worked out from the end inside toward the end outside, one side of the rectangle after
 * another. That is what keeps a gap, or a pixel drawn twice, from opening between them.
 */
final class TriangleCut {

    /** The most corners a triangle has once cut by four sides, each adding one at most. */
    static final int MAX_CORNERS = 7;

    private final int floats;
    private final int wAt;
    private float x0;
    private float y0;
    private float x1;
    private float y1;
    private float[] corners;
    private float[] next;

    /**
     * @param floats how many floats a vertex is, its position x and y first
     * @param wAt    which of them is the w its x and y are multiplied by, or -1 when they are not
     */
    TriangleCut(int floats, int wAt) {
        this.floats = floats;
        this.wAt = wAt;
        corners = new float[MAX_CORNERS * floats];
        next = new float[MAX_CORNERS * floats];
    }

    /** Sets the rectangle, in the vertices' own units. */
    void to(float left, float top, float right, float bottom) {
        x0 = left;
        y0 = top;
        x1 = right;
        y1 = bottom;
    }

    /**
     * Cuts the triangle of three of {@code vertices}, by index.
     *
     * @return -1 when all of it is inside, and it is to be drawn as it is; else the corners of what
     *         is left of it, 3 to {@link #MAX_CORNERS}, in order round it, or 0 for nothing
     */
    int cut(FloatBuffer vertices, int a, int b, int c) {
        vertices.get(a * floats, corners, 0, floats);
        vertices.get(b * floats, corners, floats, floats);
        vertices.get(c * floats, corners, 2 * floats, floats);
        boolean inside = true;
        for (int side = 0; side < 4; side++) {
            float da = distance(corners, 0, side);
            float db = distance(corners, 1, side);
            float dc = distance(corners, 2, side);
            if (!(da > 0) && !(db > 0) && !(dc > 0)) {
                return 0;
            }
            inside &= da >= 0 && db >= 0 && dc >= 0;
        }
        if (inside) {
            return -1;
        }
        int count = 3;
        for (int side = 0; side < 4 && count > 0; side++) {
            count = cutBy(side, count);
        }
        return count < 3 ? 0 : count;
    }

    /** Appends a corner of the last triangle cut to {@code out}. */
    void put(int corner, FloatBuffer out) {
        out.put(corners, corner * floats, floats);
    }

    private int cutBy(int side, int count) {
        int kept = 0;
        for (int i = 0; i < count; i++) {
            int j = (i + 1) % count;
            float di = distance(corners, i, side);
            float dj = distance(corners, j, side);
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
        float w = wAt < 0 ? 1 : next[into + wAt];
        switch (side) {
            case 0 -> next[into] = x0 * w;
            case 1 -> next[into + 1] = y0 * w;
            case 2 -> next[into] = x1 * w;
            default -> next[into + 1] = y1 * w;
        }
    }

    /** How far inside one side a corner is, times its w; below 0 outside. */
    private float distance(float[] of, int corner, int side) {
        int at = corner * floats;
        float w = wAt < 0 ? 1 : of[at + wAt];
        return switch (side) {
            case 0 -> of[at] - x0 * w;
            case 1 -> of[at + 1] - y0 * w;
            case 2 -> x1 * w - of[at];
            default -> y1 * w - of[at + 1];
        };
    }
}
