package limn.components;

import limn.backend.CrashHandler;
import limn.backend.Crashes;
import limn.graphics.Canvas;
import limn.graphics.Rect;
import limn.scene.Constraints;
import limn.scene.FrameDamage;
import limn.scene.Insets;
import limn.scene.Scene;
import limn.scene.Size;
import limn.scene.Widget;
import limn.scene.layout.Column;
import limn.scene.layout.Padding;
import limn.scene.layout.SizedBox;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A scene in no window, drawn by whoever owns it: it says when it wants a frame, says nothing while
 * nothing moves, and answers after each frame what the frame changed.
 */
class SceneWithoutAWindowTest extends ComponentTestBase {

    private static final int W = 640;
    private static final int H = 480;

    private final AtomicLong nanos = new AtomicLong();
    private final RecordingTestCanvas canvas = new RecordingTestCanvas(W, H);
    private int told;

    private Scene scene(Widget<?> root) {
        Scene scene = new Scene(new Padding(Insets.all(40), root), nanos::get);
        scene.setTextRuler(RULER);
        return scene;
    }

    private FrameDamage frame(Scene scene, int bufferAge) {
        nanos.addAndGet(16_000_000L);
        canvas.reset();
        scene.renderFrame(canvas, false, Float.NaN, bufferAge);
        return scene.lastFrameDamage();
    }

    /** Draws while a frame is owed, as an owner would; how many it took. */
    private int settle(Scene scene) {
        int frames = 0;
        while (scene.isFrameRequested()) {
            frame(scene, 0);
            assertTrue(++frames < 300, "the scene never settles");
        }
        return frames;
    }

    private Scene settledAndHeard(Widget<?> root) {
        Scene scene = scene(root);
        settle(scene);
        told = 0;
        scene.onFrameRequested(() -> told++);
        assertEquals(0, told, "nothing is owed, so nothing is told");
        return scene;
    }

    private static Rect sceneBox(Widget<?> w) {
        return new Rect(w.localToScene(0, 0).x(), w.localToScene(0, 0).y(), w.width(), w.height());
    }

    @Test
    void aSceneNeverDrawnOwesItsFirstFrame() {
        Scene scene = scene(new Label("a"));
        assertTrue(scene.isFrameRequested());
        assertTrue(scene.lastFrameDamage().whole(), "and has nothing to say yet but everything");
        scene.onFrameRequested(() -> told++);
        assertEquals(1, told, "told at once");
        assertTrue(frame(scene, 0).whole(), "the first frame is the whole scene");
    }

    @Test
    void aSceneWhereNothingMovesAsksForNoFrame() {
        Column column = new Column();
        column.add(new Label("Channel 12"));
        column.add(new Button("Watch"));
        column.add(new TextField());
        Scene scene = settledAndHeard(column);
        for (int i = 0; i < 100; i++) {
            nanos.addAndGet(33_000_000L);
            runtime.drain();
        }
        assertEquals(0, told);
        assertFalse(scene.isFrameRequested());
        assertTrue(frame(scene, 0).isEmpty(), "and a frame drawn anyway, whole, changes nothing");
        assertFalse(scene.isFrameRequested(), "nor does drawing it ask for another");
    }

    @Test
    void whateverChangesAsksOnceUntilAFrameIsDrawn() {
        Label label = new Label("Channel 12");
        Scene scene = settledAndHeard(new SizedBox(200, 20, label));
        for (int i = 0; i < 50; i++) {
            label.setText("Channel " + i);
        }
        assertEquals(1, told, "fifty changes before a frame are one notice");
        settle(scene);

        List<Runnable> asks = List.of(label::invalidate, scene::requestRender, scene::relayout,
                () -> scene.damage(new Rect(0, 0, 10, 10)), () -> Theme.setCurrent(Theme.light()));
        for (int i = 0; i < asks.size(); i++) {
            told = 0;
            asks.get(i).run();
            assertEquals(1, told, "request " + i);
            assertTrue(scene.isFrameRequested());
            settle(scene);
        }
        told = 0;
        scene.onFrameRequested(null);
        label.invalidate();
        assertEquals(0, told, "let go of");
        assertTrue(scene.isFrameRequested(), "and still answered when asked");
    }

    @Test
    void aLabelsTextDamagesItsAreaAndNoMore() {
        Label label = new Label("Channel 12");
        Column column = new Column();
        column.add(new Button("Watch"));
        column.add(new SizedBox(200, 20, label));
        Scene scene = settledAndHeard(column);

        label.setText("Channel 13");
        FrameDamage damage = frame(scene, 0);

        assertFalse(damage.whole());
        assertTrue(canvas.cleared, "the frame itself was drawn whole, as its buffer's age asked");
        assertEquals(1, damage.rects().size(), damage.toString());
        Rect changed = damage.rects().get(0);
        Rect box = sceneBox(label);
        assertTrue(changed.x() <= box.x() && changed.y() <= box.y() && changed.right() >= box.right()
                && changed.bottom() >= box.bottom(), changed + " covers " + box);
        assertTrue(changed.width() <= box.width() + 4 && changed.height() <= box.height() + 4,
                changed + " is little more than " + box);
        canvas.reset();
        scene.renderFrame(canvas, true, Float.NaN, 0);
        assertEquals(damage, scene.lastFrameDamage(), "the same frame drawn again leaves the answer alone");
    }

    @Test
    void anAnimationAsksUntilItEnds() {
        Label label = new Label("Channel 12");
        Scene scene = settledAndHeard(new SizedBox(200, 20, label));
        int[] steps = {0};
        scene.addTicker(dt -> {
            label.invalidate();
            return ++steps[0] < 10;
        });
        assertEquals(1, told);
        for (int i = 1; i < 10; i++) {
            assertFalse(frame(scene, 0).isEmpty(), "step " + i + " moved");
            assertTrue(scene.isFrameRequested(), "another follows step " + i);
            assertEquals(i + 1, told, "told of the next, once");
        }
        int after = settle(scene);
        assertEquals(10, steps[0]);
        assertTrue(after <= 2, "the last step, and at most one empty frame: " + after);
        told = 0;
        nanos.addAndGet(1_000_000_000L);
        runtime.drain();
        assertEquals(0, told, "and then nothing");
    }

    @Test
    void aPausedAnimationAsksForNothingAndAsksAgainWhenResumed() {
        Scene scene = settledAndHeard(new Label("a"));
        scene.addTicker(dt -> true);
        frame(scene, 0);
        scene.setPaused(true);
        settle(scene);
        told = 0;
        nanos.addAndGet(1_000_000_000L);
        assertEquals(0, told);
        scene.setPaused(false);
        assertEquals(1, told);
    }

    @Test
    void whatIsDeclaredOutsideTheWidgetsIsInTheDamage() {
        Scene scene = settledAndHeard(new Label("a"));
        scene.damage(new Rect(10, 10, 20, 20));
        scene.damage(new Rect(500, 400, 30, 30));
        assertEquals(new FrameDamage(false, List.of(new Rect(10, 10, 20, 20), new Rect(500, 400, 30, 30))),
                frame(scene, 0));
        scene.damage(new Rect(-5, -5, W + 10, H + 10));
        assertTrue(frame(scene, 0).whole(), "a rectangle over everything is everything");
    }

    @Test
    void aLayoutAndPartialRenderingOffAreTheWholeScene() {
        Label label = new Label("a");
        Scene scene = settledAndHeard(new SizedBox(200, 20, label));
        scene.relayout();
        assertTrue(frame(scene, 0).whole());
        assertTrue(frame(scene, 0).isEmpty());
        scene.setPartialRendering(false);
        frame(scene, 0);
        label.setText("b"); // records no rectangle in this mode, so nothing may not be the answer
        assertTrue(frame(scene, 0).whole());
    }

    /** Asks for a pass over itself alone, as a list does, and comes out of it another size. */
    private static final class Growing extends Widget<Growing> {
        private float height = 20;

        void grow() {
            height += 30;
            markNeedsContainedLayout();
        }

        @Override
        public boolean clipsChildren() {
            return true;
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(50, height);
        }
    }

    /**
     * An owner may lay the scene out itself before it draws, to read where things are. The frame then
     * finds nothing to lay out, and still has to say that a pass moved things.
     */
    @Test
    void aLayoutTheOwnerRanFirstIsTheWholeSceneToo() {
        Growing growing = new Growing();
        Column column = new Column();
        column.add(growing);
        column.add(new Label("below"));
        Scene scene = settledAndHeard(column);

        growing.grow();
        scene.layoutPass(W, H);
        assertTrue(frame(scene, 0).whole(), "the label below moved");

        scene.layoutPass(W, H);
        assertTrue(frame(scene, 0).isEmpty(), "a pass with nothing to do changes nothing");

        scene.layoutPass(W - 100, H);
        scene.layoutPass(W, H);
        assertTrue(frame(scene, 0).whole(), "laid out at another size since");
    }

    /** Throws while it is told to. */
    private static final class Fragile extends Widget<Fragile> {
        private boolean broken;

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(50, 50);
        }

        @Override
        protected void onPaint(Canvas canvas) {
            if (broken) {
                throw new IllegalStateException("broken");
            }
        }
    }

    @Test
    void aFrameThatThrewIsTheWholeSceneAndAsksForAnother() {
        Fragile fragile = new Fragile();
        Scene scene = settledAndHeard(fragile);
        CrashHandler keepGoing = (phase, error) -> true;
        Crashes.install(keepGoing);
        try {
            fragile.broken = true;
            fragile.invalidate();
            told = 0;
            assertTrue(frame(scene, 0).whole());
            assertEquals(1, told);
            fragile.broken = false;
            assertTrue(frame(scene, 0).whole(), "the one that heals it repaints everything");
        } finally {
            Crashes.uninstall(keepGoing);
        }
    }

    @Test
    void aHandlerThatThrowsDoesNotReachWhateverAsked() {
        Label label = new Label("a");
        Scene scene = settledAndHeard(new SizedBox(200, 20, label));
        scene.onFrameRequested(() -> {
            throw new IllegalStateException("the handler's own");
        });
        label.setText("b");
        assertEquals("b", label.text());
        assertTrue(scene.isFrameRequested());
    }

    @Test
    void damageIsEverythingOrAListAndNotBoth() {
        Rect rect = new Rect(0, 0, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> new FrameDamage(true, List.of(rect)));
        assertTrue(FrameDamage.NOTHING.isEmpty());
        assertFalse(FrameDamage.WHOLE.isEmpty());
        assertFalse(new FrameDamage(false, List.of(rect)).isEmpty());
    }
}
