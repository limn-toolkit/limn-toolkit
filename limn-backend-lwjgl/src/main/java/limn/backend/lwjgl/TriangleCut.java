package limn.backend.lwjgl;

/** {@link PolygonCut} to a rectangle of the canvas's, in the device pixels its vertices are in. */
final class TriangleCut extends PolygonCut {

    /** The most corners a triangle has once cut by four sides, each adding one at most. */
    static final int MAX_CORNERS = 7;

    private final int wAt;
    private float x0;
    private float y0;
    private float x1;
    private float y1;

    /**
     * @param floats how many floats a vertex is, its position x and y first
     * @param wAt    which of them is the w its x and y are multiplied by, or -1 when they are not
     */
    TriangleCut(int floats, int wAt) {
        super(floats, MAX_CORNERS - 3);
        this.wAt = wAt;
    }

    /** Sets the rectangle, in the vertices' own units. */
    void to(float left, float top, float right, float bottom) {
        x0 = left;
        y0 = top;
        x1 = right;
        y1 = bottom;
    }

    @Override
    float distance(float[] of, int at, int side) {
        float w = wAt < 0 ? 1 : of[at + wAt];
        return switch (side) {
            case 0 -> of[at] - x0 * w;
            case 1 -> of[at + 1] - y0 * w;
            case 2 -> x1 * w - of[at];
            default -> y1 * w - of[at + 1];
        };
    }

    @Override
    void snap(float[] of, int at, int side) {
        float w = wAt < 0 ? 1 : of[at + wAt];
        switch (side) {
            case 0 -> of[at] = x0 * w;
            case 1 -> of[at + 1] = y0 * w;
            case 2 -> of[at] = x1 * w;
            default -> of[at + 1] = y1 * w;
        }
    }
}
