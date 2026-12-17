package limn.backend.lwjgl;

import limn.math.Aabb;
import limn.math.Mat4;
import limn.math.Vec3;
import limn.math.Vec4;
import org.junit.jupiter.api.Test;

import java.nio.FloatBuffer;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Meshes' triangles cut to the view, in the mesh's own space. */
class FrustumCutTest {

    /** x, y, z, then a value linear in position. */
    private static final int FLOATS = 4;
    private static final Mat4 PROJECTION = Mat4.perspective(1, 1.5f, 0.1f, 100);

    private static FloatBuffer vertices(float... xyz) {
        FloatBuffer made = FloatBuffer.allocate(xyz.length / 3 * FLOATS);
        for (int i = 0; i < xyz.length; i += 3) {
            made.put(xyz[i]).put(xyz[i + 1]).put(xyz[i + 2]).put(xyz[i] - 2 * xyz[i + 1] + 3 * xyz[i + 2]);
        }
        return made;
    }

    private static Aabb around(float reach) {
        return Aabb.of(new Vec3(-reach, -reach, -reach), new Vec3(reach, reach, reach));
    }

    private static float[][] corners(FrustumCut cut, int count) {
        FloatBuffer out = FloatBuffer.allocate(count * FLOATS);
        float[][] corners = new float[count][FLOATS];
        for (int i = 0; i < count; i++) {
            cut.put(i, out);
            out.get(i * FLOATS, corners[i]);
        }
        return corners;
    }

    @Test
    void aMeshInTheViewIsHeldAndOneAcrossItsEdgeIsNot() {
        FrustumCut cut = new FrustumCut(FLOATS);
        cut.to(PROJECTION, Mat4.translation(new Vec3(0, 0, -10)), around(1));
        assertTrue(cut.holds(around(1)));
        cut.to(PROJECTION, Mat4.translation(new Vec3(8, 0, -10)), around(1));
        assertFalse(cut.holds(around(1)), "across the right edge");
        cut.to(PROJECTION, Mat4.IDENTITY, around(1));
        assertFalse(cut.holds(around(1)), "round the eye");
    }

    /** What is left never reaches past the view once its corners go through the projection in floats. */
    @Test
    void whatIsLeftProjectsInsideTheView() {
        Random random = new Random(6);
        FrustumCut cut = new FrustumCut(FLOATS);
        int cutUp = 0;
        for (int round = 0; round < 20_000; round++) {
            float[] xyz = new float[9];
            for (int i = 0; i < 9; i++) {
                xyz[i] = random.nextFloat() * 200 - 100;
            }
            Vec3 eye = new Vec3(random.nextFloat() * 6, random.nextFloat() * 6, random.nextFloat() * 6);
            Mat4 view = PROJECTION.multiply(Mat4.lookAt(eye, new Vec3(random.nextFloat() * 9 - 9, 0, 9), Vec3.UNIT_Y));
            cut.to(view, Mat4.IDENTITY, around(100));
            int count = cut.cut(vertices(xyz), 0, 1, 2);
            if (count <= 0) {
                continue;
            }
            cutUp++;
            assertTrue(count >= 3 && count <= FrustumCut.MAX_CORNERS, "corners: " + count);
            for (float[] corner : corners(cut, count)) {
                Vec4 clip = view.transform(new Vec4(corner[0], corner[1], corner[2], 1));
                assertTrue(Math.abs(clip.x()) <= clip.w() && Math.abs(clip.y()) <= clip.w(),
                        "round " + round + ": " + clip);
                assertEquals(corner[0] - 2 * corner[1] + 3 * corner[2], corner[3], 2e-3, "a value linear in position");
            }
        }
        assertTrue(cutUp > 2000, "triangles cut: " + cutUp);
    }

    /** A triangle behind the eye, or beside the view, leaves nothing. */
    @Test
    void whatIsOutOfTheViewIsDropped() {
        FrustumCut cut = new FrustumCut(FLOATS);
        cut.to(PROJECTION, Mat4.IDENTITY, around(20));
        assertEquals(0, cut.cut(vertices(-5, 0, 5, 5, 0, 5, 0, 5, 9), 0, 1, 2), "behind the eye");
        assertEquals(0, cut.cut(vertices(20, 0, -5, 20, 5, -5, 20, 0, -9), 0, 1, 2), "to the right");
        assertEquals(-1, cut.cut(vertices(-1, 0, -5, 1, 0, -5, 0, 1, -9), 0, 1, 2), "in front of it");
    }
}
