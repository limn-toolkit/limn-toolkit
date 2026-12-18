package limn.components;

import limn.backend.CrashHandler;
import limn.backend.Crashes;
import limn.graphics.Canvas;
import limn.graphics.Color;
import limn.graphics.Rect;
import limn.i18n.I18n;
import limn.scene.Constraints;
import limn.scene.FrameDamage;
import limn.scene.Insets;
import limn.scene.Scene;
import limn.scene.Size;
import limn.scene.Widget;
import limn.scene.layout.Column;
import limn.scene.layout.Opacity;
import limn.scene.layout.Padding;
import limn.scene.layout.SizedBox;
import limn.scene.layout.Transform;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
    void aFrameDrawnByItsAgeAloneIsOneForContentWithNoGpuTime() {
        Label label = new Label("Channel 12");
        Column column = new Column();
        column.add(new Button("Watch"));
        column.add(new SizedBox(200, 20, label));
        Scene scene = scene(column);
        settle(scene);
        int frames = scene.metrics().frameTime().count();

        label.setText("Channel 13");
        assertTrue(scene.isFrameRequested());
        nanos.addAndGet(16_000_000L);
        canvas.reset();
        scene.renderFrame(canvas, 1);

        assertFalse(canvas.cleared, "age 1: drawn over the frame the canvas holds");
        assertTrue(canvas.paints > 0, "and the label was painted");
        FrameDamage changed = scene.lastFrameDamage();
        assertEquals(1, changed.rects().size(), changed.toString());
        assertFalse(scene.isFrameRequested(), "it is the frame that was owed, not one drawn again");
        assertEquals(frames + 1, scene.metrics().frameTime().count(), "and it counts as a frame of content");
        assertEquals(0, scene.metrics().gpuTime().count(), "with no time of a device nobody measured");

        label.setText("Channel 14");
        nanos.addAndGet(16_000_000L);
        canvas.reset();
        scene.renderFrame(canvas, 0);

        assertTrue(canvas.cleared, "age 0: the canvas holds nothing, so everything is drawn");
        assertEquals(changed, scene.lastFrameDamage(), "though what changed is the label again");
        assertEquals(frames + 2, scene.metrics().frameTime().count());
        assertEquals(0, scene.metrics().gpuTime().count());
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

    /**
     * Past the number of frames in a row that may throw nothing more is asked for, and the next
     * frame may repaint one small rectangle of a picture half drawn: a whole one follows it.
     */
    @Test
    void aPictureLeftHalfDrawnByFramesThatThrewIsRepaintedWhole() {
        Fragile fragile = new Fragile();
        Label label = new Label("a");
        Column column = new Column();
        column.add(fragile);
        column.add(new SizedBox(200, 20)); // or the label's frame would touch what throws
        column.add(new SizedBox(200, 20, label));
        Scene scene = settledAndHeard(column);
        CrashHandler keepGoing = (phase, error) -> true;
        Crashes.install(keepGoing);
        try {
            fragile.broken = true;
            fragile.invalidate();
            drawWhileAsked(scene);
            fragile.broken = false;
            label.setText("b");
            assertFalse(frame(scene, 1).whole(), "what it was asked for");
            assertTrue(scene.isFrameRequested());
            assertTrue(frame(scene, 1).whole(), "and then everything");
            assertFalse(scene.isFrameRequested());

            // One that never heals leaves the rest of the window usable, and asks once.
            fragile.broken = true;
            fragile.invalidate();
            drawWhileAsked(scene);
            for (String text : List.of("c", "d", "e")) {
                label.setText(text);
                assertFalse(frame(scene, 1).whole(), text + " is drawn: the frame misses what throws");
                drawWhileAsked(scene);
            }
        } finally {
            Crashes.uninstall(keepGoing);
        }
    }

    private void drawWhileAsked(Scene scene) {
        for (int frames = 0; scene.isFrameRequested(); frames++) {
            assertTrue(frames < 30, "the frames never end");
            frame(scene, 1);
        }
    }

    /** Throws while it is told to, as it is laid out; lays itself out alone when asked. */
    private static final class Laid extends Widget<Laid> {
        private boolean broken;
        private int layouts;

        void layOutAlone() {
            markNeedsContainedLayout();
        }

        void layOutInPlace() {
            markNeedsLayoutInPlace();
        }

        @Override
        protected boolean clipsChildren() {
            return true;
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(50, 50);
        }

        @Override
        protected void onLayout() {
            if (broken) {
                throw new IllegalStateException("broken");
            }
            layouts++;
        }
    }

    @Test
    void aLayoutThatThrewIsStillOwed() {
        Laid laid = new Laid();
        Scene scene = settledAndHeard(laid);
        laid.broken = true;
        assertThrows(IllegalStateException.class, () -> scene.layoutPass(W - 100, H));
        laid.broken = false;
        laid.layouts = 0;
        scene.layoutPass(W - 100, H);
        assertEquals(1, laid.layouts, "the size is the same, and the boxes were not for it");
    }

    @Test
    void aLayoutInPlaceThatThrewIsStillOwed() {
        Laid laid = new Laid();
        Column column = new Column();
        column.add(laid);
        Scene scene = settledAndHeard(column);
        laid.broken = true;
        laid.layOutInPlace();
        assertThrows(IllegalStateException.class, () -> scene.layoutPass(W, H));
        laid.broken = false;
        laid.layouts = 0;
        scene.layoutPass(W, H);
        assertEquals(1, laid.layouts);
    }

    /** One that throws again is let go, so a row that cannot be made does not stop the others. */
    @Test
    void contentsOwedALayoutOfTheirOwnGetItThoughAnotherThrows() {
        Laid first = new Laid();
        Laid second = new Laid();
        Column column = new Column();
        column.add(first);
        column.add(second);
        Scene scene = settledAndHeard(column);
        first.broken = true;
        first.layouts = 0;
        second.layouts = 0;
        first.layOutAlone();
        second.layOutAlone();
        assertThrows(IllegalStateException.class, () -> scene.layoutPass(W, H));
        assertEquals(0, second.layouts);
        assertThrows(IllegalStateException.class, () -> scene.layoutPass(W, H), "tried once more");
        scene.layoutPass(W, H);
        assertEquals(1, second.layouts);
        assertEquals(0, first.layouts);

        first.broken = false;
        first.layOutAlone();
        scene.layoutPass(W, H);
        assertEquals(1, first.layouts);
    }

    @Test
    void aLayoutAtAnotherSizeAsksForAFrame() {
        Scene scene = settledAndHeard(new Label("a"));
        scene.layoutPass(W, H);
        assertEquals(0, told, "the size it has");
        scene.layoutPass(W - 100, H);
        assertEquals(1, told);
        assertTrue(scene.isFrameRequested());
    }

    @Test
    void anotherBackgroundRepaintsEverything() {
        Scene scene = settledAndHeard(new Label("a"));
        scene.setBackground(scene.background());
        assertEquals(0, told, "the colour it has");
        scene.setBackground(Color.rgba(0xFF0000, 1f));
        assertEquals(1, told);
        assertTrue(frame(scene, 1).whole());
    }

    /** The system's setting for the letters Alt reaches, which a button draws. */
    @Test
    void theSystemsUnderlinesRepaintTheLetters() {
        Scene scene = settledAndHeard(new Button("&Save"));
        try (limn.testing.TestPreferences preferences = new limn.testing.TestPreferences()) {
            preferences.underlineAccessKeys(true);
            assertEquals(1, told);
        }
    }

    /** Runs what it is told to, in its paint. */
    private static final class Painter extends Widget<Painter> {
        private Runnable paint = () -> {
        };

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(50, 50);
        }

        @Override
        protected void onPaint(Canvas canvas) {
            paint.run();
        }
    }

    /** What a widget's paint draws of another scene speaks that scene's language. */
    @Test
    void aFrameDrawnFromAnothersPaintKeepsItsOwnLanguage() {
        List<Locale> seen = new ArrayList<>();
        Scene inner = scene(new Label("a"));
        inner.addTicker(dt -> seen.add(I18n.locale()));
        frame(inner, 0);
        Painter painter = new Painter();
        painter.setLocale(Locale.JAPANESE);
        RecordingTestCanvas surface = new RecordingTestCanvas(W, H);
        List<Locale> after = new ArrayList<>();
        painter.paint = () -> {
            inner.renderFrame(surface, false, Float.NaN, 0);
            inner.layoutPass(W, H);
            after.add(I18n.locale());
        };
        frame(scene(painter), 0);
        painter.setLocale(null);
        assertEquals(List.of(I18n.locale(), I18n.locale()), seen);
        assertEquals(List.of(Locale.JAPANESE), after, "and the paint goes on in its own");
    }

    /** It would take the damage, and move the widgets, of the frame being drawn. */
    @Test
    void aSceneIsNotDrawnFromItsOwnPaint() {
        Painter painter = new Painter();
        Scene scene = settledAndHeard(painter);
        RecordingTestCanvas surface = new RecordingTestCanvas(W, H);
        List<Class<?>> refused = new ArrayList<>();
        painter.paint = () -> {
            refused.add(assertThrows(IllegalStateException.class,
                    () -> scene.renderFrame(surface, false, Float.NaN, 0)).getClass());
            refused.add(assertThrows(IllegalStateException.class, () -> scene.layoutPass(W, H)).getClass());
        };
        painter.invalidate();
        assertFalse(frame(scene, 1).whole(), "the frame being drawn is untouched");
        assertEquals(2, refused.size());
        assertFalse(scene.isFrameRequested());
    }

    /** A fade, or a slide, has frames to be stepped on where the owner asked to hear of them. */
    @Test
    void aMotionIsSteppedWhereTheOwnerHearsOfFrames() {
        for (boolean heard : new boolean[] {true, false}) {
            Opacity fading = new Opacity(new Label("a"));
            Transform sliding = new Transform(new Label("b"));
            Column column = new Column();
            column.add(fading);
            column.add(sliding);
            Scene scene = scene(column);
            settle(scene);
            scene.onFrameRequested(heard ? () -> told++ : null);
            fading.fadeTo(0, 0.2, null);
            sliding.slideTo(100, 0, 0.2, null);
            assertEquals(heard ? 1 : 0, fading.opacity());
            for (int i = 0; i < 6; i++) {
                frame(scene, 1);
            }
            assertEquals(heard, fading.opacity() > 0, "halfway: " + fading.opacity());
            assertEquals(heard, scene.isFrameRequested());
            settle(scene);
            assertEquals(0, fading.opacity());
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
