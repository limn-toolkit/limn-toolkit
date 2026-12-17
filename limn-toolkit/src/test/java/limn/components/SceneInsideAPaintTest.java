package limn.components;

import limn.backend.CrashHandler;
import limn.backend.Crashes;
import limn.graphics.Canvas;
import limn.scene.Constraints;
import limn.scene.Insets;
import limn.scene.Scene;
import limn.scene.Size;
import limn.scene.Widget;
import limn.scene.layout.Column;
import limn.scene.layout.Opacity;
import limn.scene.layout.Padding;
import limn.scene.layout.Transform;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A widget that draws a second scene from its own paint, as one does into a surface of its window's.
 * The inner frame ticks, lays out and announces as any frame does, and what the rule that a paint
 * announces nothing protects stays protected: every widget of a scene that is being painted.
 */
class SceneInsideAPaintTest extends ComponentTestBase {

    private static final int W = 320;
    private static final int H = 240;

    private final AtomicLong nanos = new AtomicLong();
    private final List<Throwable> crashes = new ArrayList<>();
    private final CrashHandler keepGoing = (phase, error) -> {
        crashes.add(error);
        return true;
    };

    @BeforeEach
    void listen() {
        Crashes.install(keepGoing);
    }

    @AfterEach
    void stopListening() {
        Crashes.uninstall(keepGoing);
    }

    /** Runs what it is told to while it paints. */
    private static final class Painting extends Widget<Painting> {
        private Runnable body = () -> { };

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(100, 100);
        }

        @Override
        protected void onPaint(Canvas canvas) {
            body.run();
        }
    }

    private Scene scene(Widget<?> root) {
        Scene scene = new Scene(new Padding(Insets.all(10), root), nanos::get);
        scene.setTextRuler(RULER);
        return scene;
    }

    private RecordingTestCanvas frame(Scene scene) {
        nanos.addAndGet(16_000_000L);
        RecordingTestCanvas canvas = new RecordingTestCanvas(W, H);
        scene.renderFrame(canvas, false, Float.NaN, 0);
        return canvas;
    }

    private static void assertRefused(Runnable write) {
        String said = assertThrows(IllegalStateException.class, write::run).getMessage();
        assertTrue(said.contains("a paint may not announce a change"), said);
    }

    @Test
    void itsFirstFrameIsLaidOutAndDrawn() {
        Label label = new Label("inner");
        Scene inner = scene(label);
        Painting outer = new Painting();
        outer.body = () -> frame(inner);

        frame(scene(outer));

        assertEquals(List.of(), crashes);
        assertTrue(label.width() > 0, "laid out");
        assertFalse(inner.isFrameRequested(), "and drawn: nothing is left owed");
    }

    @Test
    void itsOwnerMayLayItOutThereToo() {
        Label label = new Label("inner");
        Scene inner = scene(label);
        Painting outer = new Painting();
        outer.body = () -> inner.layoutPass(W, H);

        frame(scene(outer));

        assertEquals(List.of(), crashes);
        assertTrue(label.width() > 0);
    }

    @Test
    void whatItsTickersChangeIsAnnounced() {
        Label label = new Label("inner");
        Scene inner = scene(label);
        frame(inner);
        inner.addTicker(dt -> {
            label.setText("moved on");
            return false;
        });
        Painting outer = new Painting();
        outer.body = () -> frame(inner);

        frame(scene(outer));

        assertEquals(List.of(), crashes);
        assertEquals("moved on", label.text());
    }

    @Test
    void aPaintOfTheInnerSceneStillAnnouncesNothing() {
        Label ofNone = new Label("b");
        Painting within = new Painting();
        int[] asked = {0};
        within.body = () -> {
            asked[0]++;
            assertRefused(() -> within.setEnabled(false));
            assertRefused(() -> ofNone.setText("c"));
        };
        Scene inner = scene(within);
        Painting outer = new Painting();
        outer.body = () -> frame(inner);

        frame(scene(outer));

        assertEquals(List.of(), crashes);
        assertEquals(1, asked[0]);
    }

    /** The inner frame's ticker is outside every paint of its own, and the outer scene is still being painted. */
    @Test
    void theInnerFrameMayNotWriteToTheSceneBeingPainted() {
        Label label = new Label("outer");
        Opacity fading = new Opacity(label);
        Transform moving = new Transform(fading);
        Column column = new Column();
        Painting outer = new Painting();
        column.add(moving);
        column.add(outer);
        Scene inner = scene(new Label("inner"));
        int[] asked = {0};
        inner.addTicker(dt -> {
            asked[0]++;
            assertRefused(() -> label.setText("written"));
            assertRefused(() -> fading.setOpacity(0.5f));
            assertRefused(() -> fading.setOpacity(1f));
            assertRefused(() -> fading.fadeTo(0.5f));
            assertRefused(() -> moving.setTranslation(5, 5));
            assertRefused(() -> moving.setScale(1));
            return false;
        });
        outer.body = () -> frame(inner);

        frame(scene(column));

        assertEquals(List.of(), crashes);
        assertEquals(1, asked[0]);
        assertEquals(1f, fading.opacity());
    }

    @Test
    void thePaintGoesOnRefusingAfterTheInnerFrame() {
        Label ofNone = new Label("a");
        Scene inner = scene(new Label("inner"));
        Painting broken = new Painting();
        broken.body = () -> {
            throw new IllegalStateException("the inner scene's own");
        };
        Scene throwing = scene(broken);
        Painting outer = new Painting();
        int[] asked = {0};
        outer.body = () -> {
            frame(inner);
            assertRefused(() -> ofNone.setText("refused 1"));
            inner.layoutPass(W + 1, H);
            assertRefused(() -> ofNone.setText("refused 2"));
            frame(throwing);
            assertRefused(() -> ofNone.setText("refused 3"));
            asked[0]++;
        };
        Scene scene = scene(outer);

        frame(scene);

        assertEquals(1, crashes.size(), "the inner scene's own: " + crashes);
        assertEquals(1, asked[0]);
        ofNone.setText("b");
        outer.setEnabled(false);
        assertEquals("b", ofNone.text(), "and outside every paint nothing is refused");
    }

    @Test
    void aSceneMayNotBeLaidOutFromItsOwnPaint() {
        Painting outer = new Painting();
        Scene scene = scene(outer);
        int[] asked = {0};
        outer.body = () -> {
            asked[0]++;
            assertRefused(() -> scene.layoutPass(W + 1, H));
        };
        frame(scene);
        assertEquals(1, asked[0]);
    }

    /** What asks for the outer scene's next frame while it is being painted: an inner animation going on. */
    @Test
    void anInnerAnimationKeepsTheOuterSceneDrawing() {
        Painting outer = new Painting();
        Scene window = scene(outer);
        Label label = new Label("inner");
        Scene inner = scene(label);
        int[] steps = {0};
        inner.addTicker(dt -> {
            label.invalidate();
            return ++steps[0] < 5;
        });
        inner.onFrameRequested(outer::invalidate);
        outer.body = () -> {
            if (inner.isFrameRequested()) {
                frame(inner);
            }
        };
        int frames = 0;
        while (window.isFrameRequested()) {
            frame(window);
            assertTrue(++frames < 50, "never settles");
        }
        assertEquals(List.of(), crashes);
        assertEquals(5, steps[0]);
    }
}
