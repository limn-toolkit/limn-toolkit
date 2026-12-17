package limn.components;

import limn.graphics.Canvas;
import limn.graphics.Rect;
import limn.scene.Constraints;
import limn.scene.FrameDamage;
import limn.scene.Insets;
import limn.scene.Scene;
import limn.scene.Size;
import limn.scene.Widget;
import limn.scene.layout.Column;
import limn.scene.layout.Container;
import limn.scene.layout.Opacity;
import limn.scene.layout.Padding;
import limn.scene.layout.Row;
import limn.scene.layout.SizedBox;
import limn.scene.layout.Stack;
import limn.scene.layout.Transform;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A layout reaches as far as what it holds paints, with nobody declaring it on the layout.
 *
 * <p>A repaint pass skips a subtree whose box, grown by how far it paints outside itself, misses the
 * pass. A layout declared the focus ring's reach for its children whatever they were, so a row of
 * lifted surfaces was skipped by a pass landing in their shadows, below the row, and the pass wiped
 * the shadows there and drew nothing back.
 *
 * <p>The widget that paints far is a {@link Lamp}, which counts its paints; the pass is another
 * widget's repaint, {@link #BELOW} points under the layout: past a focus ring and inside the glow.
 */
class PaintReachTest extends ComponentTestBase {

    private static final int W = 600;
    private static final int H = 400;
    private static final float INSET = 100;
    private static final float GLOW = 40;
    /** Past what a layout declares by itself and short of the glow. */
    private static final float BELOW = 20;

    /** A widget that paints {@link #glow} points past its box, and counts its paints. */
    private static final class Lamp extends Widget<Lamp> {
        float glow;
        int paints;

        Lamp(float glow) {
            this.glow = glow;
            setAccessibleIgnored(true);
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(50, 30);
        }

        @Override
        protected float paintOutset() {
            return glow;
        }

        @Override
        protected void onPaint(Canvas canvas) {
            paints++;
        }
    }

    /** A layout that places its one child where it is told, and counts its paints. */
    private static final class Place extends Container<Place> {
        final Widget<?> child;
        final float w;
        final float h;
        float x;
        float y;
        boolean clips;
        int paints;

        Place(Widget<?> child, float w, float h) {
            this.child = child;
            this.w = w;
            this.h = h;
            add(child);
        }

        void slide(float toX, float toY) {
            moveChild(child, toX, toY);
        }

        void layOutTheChildAlone(float toX, float toY) {
            child.layoutBox(toX, toY, child.width(), child.height());
        }

        @Override
        protected boolean clipsChildren() {
            return clips;
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            child.measure(Constraints.loose(w, h));
            return constraints.constrain(w, h);
        }

        @Override
        protected void onLayout() {
            child.layoutBox(x, y, 50, 30);
        }

        @Override
        protected void onPaint(Canvas canvas) {
            paints++;
        }
    }

    private Scene scene;
    private FakeCanvas canvas;
    private SizedBox neighbour;

    /** {@code layout} with the neighbour {@link #BELOW} points under it, laid out and at rest. */
    private void mount(Widget<?> layout) {
        Column column = new Column();
        column.gap(BELOW);
        neighbour = new SizedBox(50, 10);
        column.add(layout);
        column.add(neighbour);
        show(new Padding(Insets.all(INSET), column));
    }

    private void show(Widget<?> root) {
        AtomicLong nanos = new AtomicLong();
        scene = new Scene(root, nanos::get);
        scene.setTextRuler(RULER);
        scene.setPartialRendering(true);
        canvas = new FakeCanvas(W, H);
        for (int i = 0; i < 4; i++) {
            frame();
        }
    }

    private FrameDamage frame() {
        scene.renderFrame(canvas, false, Float.NaN, 1);
        return scene.lastFrameDamage();
    }

    /** Repaints the neighbour alone, and holds that the lamp was painted again, or was not. */
    private void assertTheNeighboursRepaintReaches(boolean reaches, Lamp lamp, String why) {
        lamp.paints = 0;
        neighbour.invalidate();
        FrameDamage damage = frame();
        assertFalse(damage.whole(), "the fixture repaints the neighbour alone, or it proves nothing");
        assertEquals(reaches ? 1 : 0, lamp.paints, why);
    }

    /** Where {@code widget} is in the scene, grown by {@code by} and the pixel of antialiasing. */
    private static Rect grown(Widget<?> widget, float by) {
        return new Rect(widget.localToScene(0, 0).x(), widget.localToScene(0, 0).y(),
                widget.width(), widget.height()).inflate(by + 1);
    }

    private static void assertCovers(FrameDamage damage, Rect box) {
        assertFalse(damage.whole(), "the fixture changes a part of the scene, or it proves nothing");
        for (Rect rect : damage.rects()) {
            if (rect.x() <= box.x() && rect.y() <= box.y()
                    && rect.right() >= box.right() && rect.bottom() >= box.bottom()) {
                return;
            }
        }
        throw new AssertionError(box + " was not repainted: " + damage);
    }

    @Test
    void aPassInTheGlowOfAChildReachesItThroughEveryLayoutAroundIt() {
        Lamp lamp = new Lamp(GLOW);
        Widget<?> layout = lamp;
        for (int i = 0; i < 6; i++) {
            Container<?> around = i % 2 == 0 ? new Row() : new Stack();
            around.add(layout);
            layout = i == 3 ? new SizedBox(50, 30, around) : around;
        }
        mount(layout);
        assertTheNeighboursRepaintReaches(true, lamp, "the glow under the layouts was wiped and not drawn");
    }

    /** What the layout declares is not the whole of it: a child that says otherwise is believed. */
    @Test
    void aLayoutToldItsChildrenStayInsideStillReachesOneThatDoesNot() {
        Lamp lamp = new Lamp(GLOW);
        Row row = new Row();
        row.add(lamp);
        row.paintOverflow(0);
        mount(row);
        assertTheNeighboursRepaintReaches(true, lamp, "the row's own number hid the child's");
    }

    @Test
    void aPassPastEveryGlowSkipsTheLayout() {
        Place near = new Place(new Lamp(BELOW - 5), 200, 30);
        mount(near);
        near.paints = 0;
        assertTheNeighboursRepaintReaches(false, (Lamp) near.child, "nothing of it is in the pass");
        assertEquals(0, near.paints, "the layout was walked for nothing");
    }

    /** Room inside the layout counts: the glow that ends before its edge reaches nothing outside. */
    @Test
    void aChildFarFromTheEdgeReachesNoFartherThanItsGlowDoes() {
        Place deep = new Place(new Lamp(GLOW), 200, 100);
        deep.x = 75;
        deep.y = 30;
        mount(deep);
        deep.paints = 0;
        assertTheNeighboursRepaintReaches(false, (Lamp) deep.child, "its glow ends inside the layout");
        assertEquals(0, deep.paints, "the layout was walked for nothing");
    }

    @Test
    void aLayoutThatClipsItsChildrenReachesNoFartherThanItDeclares() {
        Place clipping = new Place(new Lamp(GLOW), 200, 30);
        clipping.clips = true;
        mount(clipping);
        clipping.paints = 0;
        assertTheNeighboursRepaintReaches(false, (Lamp) clipping.child, "the clip ends the glow at the box");
        assertEquals(0, clipping.paints);
    }

    @Test
    void aLayoutsOwnRepaintCoversWhatItsChildrenPaintPastIt() {
        Lamp lamp = new Lamp(GLOW);
        Row row = new Row();
        row.add(lamp);
        mount(row);
        row.setEnabled(false); // everything under it may look different, the glow included
        assertCovers(frame(), grown(lamp, GLOW));
    }

    @Test
    void aChildThatComesToPaintFartherSaysSoWithItsRepaint() {
        for (boolean region : new boolean[] {false, true}) {
            Lamp lamp = new Lamp(0);
            Row row = new Row();
            row.add(lamp);
            Stack stack = new Stack();
            stack.add(row);
            mount(stack);
            assertTheNeighboursRepaintReaches(false, lamp, "it paints nothing there yet");
            lamp.glow = GLOW;
            if (region) {
                lamp.invalidate(0, 0, 1, 1);
            } else {
                lamp.invalidate();
            }
            frame();
            assertTheNeighboursRepaintReaches(true, lamp, "no layout ran, and none is needed");
        }
    }

    @Test
    void aChildMovedOrLaidOutByItselfTakesItsReachAlong() {
        for (boolean moved : new boolean[] {true, false}) {
            Place place = new Place(new Lamp(GLOW), 200, 100);
            place.x = 75;
            place.y = 30; // the glow ends inside the layout
            Stack stack = new Stack();
            stack.add(place);
            mount(stack);
            if (moved) {
                place.slide(75, 70);
            } else {
                place.layOutTheChildAlone(75, 70);
            }
            assertTheNeighboursRepaintReaches(true, (Lamp) place.child, "moved: " + moved);
        }
    }

    /**
     * A child that went far and came back: the frame that brings it back still covers where it was,
     * and the ones after no longer do.
     */
    @Test
    void theReachFallsAgainOnceTheChildIsBack() {
        Lamp lamp = new Lamp(0);
        Place place = new Place(lamp, 200, 30);
        Row row = new Row();
        row.add(place);
        mount(row);
        row.invalidate();
        Rect atRest = onlyRect(frame());
        place.slide(0, 200);
        row.invalidate();
        assertCovers(frame(), grown(lamp, 0));
        Rect far = grown(lamp, 0);
        place.slide(0, 0);
        row.invalidate(); // asked of the row alone, after its child left
        assertCovers(frame(), far);
        row.invalidate();
        assertEquals(atRest, onlyRect(frame()));
    }

    private static Rect onlyRect(FrameDamage damage) {
        assertFalse(damage.whole());
        assertEquals(1, damage.rects().size());
        return damage.rects().get(0);
    }

    /** Nothing announces a reach that fell by itself; a layout, or a whole repaint, finds it. */
    @Test
    void theReachFallsAgainAtTheNextLayoutOrWholeRepaint() {
        for (boolean layout : new boolean[] {true, false}) {
            Place place = new Place(new Lamp(GLOW), 200, 30);
            mount(place);
            ((Lamp) place.child).glow = 0;
            if (layout) {
                place.markNeedsLayout();
            } else {
                scene.requestRender();
            }
            frame();
            place.paints = 0;
            neighbour.invalidate();
            frame();
            assertEquals(0, place.paints, "layout: " + layout);
        }
    }

    /** A palette with larger shadows repaints the scene whole and lays nothing out. */
    @Test
    void aWholeRepaintFindsOutWhatNoWidgetSaid() {
        Lamp lamp = new Lamp(0);
        Row row = new Row();
        row.add(lamp);
        mount(row);
        lamp.glow = GLOW;
        Theme.setCurrent(Theme.current());
        assertTrue(frame().whole());
        assertTheNeighboursRepaintReaches(true, lamp, "the palette made the glow larger");
    }

    @Test
    void aLayoutHiddenInItsPlaceLeavesNothingOfItsChildrensGlow() {
        Lamp lamp = new Lamp(GLOW);
        Row row = new Row();
        row.add(lamp);
        Stack fixed = new Stack();
        fixed.add(row);
        fixed.add(new SizedBox(200, 60));
        mount(fixed);
        Rect glow = grown(lamp, GLOW);
        row.setVisible(false);
        assertCovers(frame(), glow);
        row.setVisible(true);
        assertCovers(frame(), glow);
    }

    @Test
    void aLayoutMovedByASiblingTakesItsChildrensGlowAlong() {
        Lamp lamp = new Lamp(GLOW);
        Row row = new Row();
        row.add(lamp);
        SizedBox first = new SizedBox(50, 60);
        Column column = new Column();
        column.add(first);
        column.add(row);
        mount(new SizedBox(200, 200, column));
        Rect before = grown(lamp, GLOW);
        first.setVisible(false);
        FrameDamage damage = frame();
        assertCovers(damage, before);
        assertCovers(damage, grown(lamp, GLOW));
    }

    /** A drawer slid past its place carries a layout whose child glows past it. */
    @Test
    void aLayoutDrawnElsewhereByATransformIsReachedWhereItsChildGlows() {
        Lamp lamp = new Lamp(GLOW);
        Row row = new Row();
        row.add(lamp);
        Transform drawer = new Transform(row);
        Stack stack = new Stack();
        stack.add(drawer);
        mount(stack);
        drawer.setTranslation(200, 0);
        frame();
        neighbour.invalidate();
        frame();
        lamp.paints = 0;
        // In the glow, to the right of where the lamp is drawn, and in no box.
        scene.damage(new Rect(INSET + 200 + 50 + BELOW, INSET + 5, 10, 10));
        assertFalse(frame().whole());
        assertEquals(1, lamp.paints);
        drawer.invalidate();
        assertCovers(frame(), grown(lamp, GLOW));
    }

    /** Scrolled to, a container that only draws its child shows as much of it as the child would. */
    @Test
    void aWrapperIsRevealedWithWhatItsChildPaints() {
        for (int wrapper = 0; wrapper < 3; wrapper++) {
            Lamp lamp = new Lamp(GLOW);
            Widget<?> held = switch (wrapper) {
                case 0 -> lamp;
                case 1 -> new Opacity(lamp);
                default -> new Transform(lamp);
            };
            Column column = new Column();
            column.add(new SizedBox(50, 500));
            column.add(held);
            column.add(new SizedBox(50, 500));
            ScrollView view = new ScrollView(column);
            mount(new SizedBox(200, 200, view));
            held.revealInView();
            assertEquals(500 + 30 + GLOW - 200, view.offsetY(), 0.01f, "wrapper " + wrapper);
        }
    }

    /** An outset that is no number is the widget's own trouble, and not its ancestors'. */
    @Test
    void anOutsetThatIsNoNumberDoesNotReachTheLayout() {
        Lamp broken = new Lamp(Float.NaN);
        Lamp lamp = new Lamp(GLOW);
        Row row = new Row();
        row.add(broken);
        row.add(lamp);
        mount(row);
        assertTheNeighboursRepaintReaches(true, lamp, "the other child's reach was lost with it");
        row.invalidate();
        assertCovers(frame(), grown(lamp, GLOW));
    }
}
