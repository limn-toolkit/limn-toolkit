package limn.backend.lwjgl;

import limn.math.Aabb;
import limn.math.Mat4;

/**
 * {@link PolygonCut} to what a mesh's view holds, the six planes OpenGL clips to, in the mesh's own
 * space: how far a point lies inside each is linear in its position there, so what is left is cut
 * where it would have been after the projection, and every attribute with it.
 */
final class FrustumCut extends PolygonCut {

    static final int SIDES = 6;
    /** The most corners a triangle has once cut by the six, each adding one at most. */
    static final int MAX_CORNERS = 3 + SIDES;

    /** Four to a side: the distance of (x, y, z) is the first three by them, plus the fourth. */
    private final float[] planes = new float[SIDES * 4];
    private final float[] mvp = new float[16];

    /**
     * How far inside the left, right, top and bottom the cut is made, by the size of the terms a
     * position's sum is made of: the shader works the position of a new corner out again, rounding,
     * and a corner that came out past the edge by a millionth lost its triangle all over again, in 20
     * of 1 500 views; half this still did in 5 of 2 000. It is far under a pixel for a mesh of everyday
     * size near the origin, and a pixel or two for one a thousand units from it that the eye almost
     * touches. The near and far planes are cut where they are: an inset there kept no triangle that
     * was lost, and moved the far edge of a floor.
     */
    private static final float ROUNDING = 4 * 0x1p-24f;

    /** @param floats how many floats a vertex is, its position x, y and z first */
    FrustumCut(int floats) {
        super(floats, SIDES);
    }

    /**
     * Sets the view of a mesh.
     *
     * @param viewProjection what takes the world to clip space
     * @param model          what takes the mesh to the world
     * @param box            the mesh's bounds
     */
    void to(Mat4 viewProjection, Mat4 model, Aabb box) {
        Mat4.multiplyInto(viewProjection, model, mvp);
        float ex = Math.max(Math.abs(box.min().x()), Math.abs(box.max().x()));
        float ey = Math.max(Math.abs(box.min().y()), Math.abs(box.max().y()));
        float ez = Math.max(Math.abs(box.min().z()), Math.abs(box.max().z()));
        for (int side = 0; side < SIDES; side++) {
            int row = side / 2; // x, y, z: -w <= each <= w
            float sign = side % 2 == 0 ? 1 : -1;
            for (int column = 0; column < 4; column++) {
                planes[side * 4 + column] = mvp[column * 4 + 3] + sign * mvp[column * 4 + row];
            }
            if (row < 2) {
                float terms = 0;
                for (int k = 0; k < 4; k++) {
                    terms += (Math.abs(viewProjection.get(3, k)) + Math.abs(viewProjection.get(row, k)))
                            * (Math.abs(model.get(k, 0)) * ex + Math.abs(model.get(k, 1)) * ey
                                    + Math.abs(model.get(k, 2)) * ez + Math.abs(model.get(k, 3)));
                }
                planes[side * 4 + 3] -= ROUNDING * terms;
            }
        }
    }

    @Override
    float distance(float[] of, int at, int side) {
        return distance(of[at], of[at + 1], of[at + 2], side);
    }

    private float distance(float x, float y, float z, int side) {
        int p = side * 4;
        return planes[p] * x + planes[p + 1] * y + planes[p + 2] * z + planes[p + 3];
    }

    /** Whether a box in the mesh's space is inside the view, so that nothing within it need be cut. */
    boolean holds(Aabb box) {
        for (int side = 0; side < SIDES; side++) {
            for (int corner = 0; corner < 8; corner++) {
                float x = (corner & 1) == 0 ? box.min().x() : box.max().x();
                float y = (corner & 2) == 0 ? box.min().y() : box.max().y();
                float z = (corner & 4) == 0 ? box.min().z() : box.max().z();
                if (!(distance(x, y, z, side) >= 0)) {
                    return false;
                }
            }
        }
        return true;
    }
}
