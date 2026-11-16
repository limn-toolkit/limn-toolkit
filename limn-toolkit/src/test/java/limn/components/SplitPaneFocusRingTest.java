package limn.components;

import limn.scene.LayoutDirection;
import limn.scene.Scene;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A pane cuts its content at the side facing the other pane and lets a focus ring hang
 * {@link Strokes#FOCUS_RING_OUTSET} past its three other sides, so a control flush against the
 * split's outer edge has its ring drawn whole without a padding added by hand.
 */
class SplitPaneFocusRingTest extends ComponentTestBase {

    private static final float R = Strokes.FOCUS_RING_OUTSET;

    /** Every clip the frame pushes, in the coordinates it was pushed in. */
    private static final class ClipCanvas extends FakeCanvas {
        final List<float[]> clips = new ArrayList<>();

        ClipCanvas() {
            super(400, 300);
        }

        @Override
        public void clipRect(float x, float y, float w, float h) {
            clips.add(new float[] {x, y, w, h});
        }
    }

    private List<float[]> clipsOf(SplitPane split) {
        Scene scene = new Scene(split);
        scene.setTextRuler(RULER);
        scene.layoutPass(400, 300);
        ClipCanvas canvas = new ClipCanvas();
        scene.renderFrame(canvas);
        return canvas.clips;
    }

    private static void assertClip(float[] clip, float x, float y, float right, float bottom, String what) {
        assertEquals(x, clip[0], 1e-3, what + ": left");
        assertEquals(y, clip[1], 1e-3, what + ": top");
        assertEquals(right, clip[0] + clip[2], 1e-3, what + ": right");
        assertEquals(bottom, clip[1] + clip[3], 1e-3, what + ": bottom");
    }

    @Test
    void sideBySideEachPaneIsCutOnlyAtTheDivider() {
        SplitPane split = SplitPane.horizontal(new Button("A"), new Button("B"));
        List<float[]> clips = clipsOf(split);
        limn.scene.Widget<?> first = split.children().get(0);
        limn.scene.Widget<?> second = split.children().get(2);
        assertClip(clips.get(0), -R, -R, first.width(), first.height() + R, "first pane");
        assertClip(clips.get(1), 0, -R, second.width() + R, second.height() + R, "second pane");
    }

    @Test
    void rightToLeftTheFirstPaneIsCutOnItsLeft() {
        SplitPane split = SplitPane.horizontal(new Button("A"), new Button("B"));
        split.setLayoutDirection(LayoutDirection.RTL);
        List<float[]> clips = clipsOf(split);
        limn.scene.Widget<?> first = split.children().get(0);
        assertClip(clips.get(0), 0, -R, first.width() + R, first.height() + R, "first pane, right to left");
    }

    @Test
    void stackedTheFirstPaneIsCutAtItsBottom() {
        SplitPane split = SplitPane.vertical(new Button("A"), new Button("B"));
        List<float[]> clips = clipsOf(split);
        limn.scene.Widget<?> first = split.children().get(0);
        assertClip(clips.get(0), -R, -R, first.width() + R, first.height(), "top pane");
    }
}
