package limn.components;

import limn.graphics.Canvas;
import limn.graphics.Color;
import limn.graphics.Paint;
import limn.graphics.Rect;
import limn.graphics.ShapedText;
import limn.scene.Constraints;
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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntUnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a partial frame leaves in the picture it repaints a part of is what a whole one draws.
 *
 * <p>The other damage tests ask whether a rectangle was repainted, which answers only about the
 * rectangle asked for. Here the picture itself is kept from frame to frame and compared, pixel by
 * pixel, with the same scene drawn whole, so a place nobody thought of counts too. Every mark mixes
 * into what is under it, so one painted twice, or in another order, shows as one missing does.
 */
class PartialFramePixelsTest extends ComponentTestBase {

    private static final int W = 300;
    private static final int H = 220;

    /** A canvas of real pixels, for boxes and text alone: axis-aligned, and no layer of its own. */
    private static final class Raster extends FakeCanvas {
        private final int[] pixels = new int[W * H];
        private final boolean tellsClip;
        private final ArrayDeque<float[]> saved = new ArrayDeque<>();
        private float sx = 1;
        private float sy = 1;
        private float tx;
        private float ty;
        private float cx0;
        private float cy0;
        private float cx1 = W;
        private float cy1 = H;

        /** @param tellsClip false to have nothing skipped for lying outside the clip */
        Raster(boolean tellsClip) {
            super(W, H);
            this.tellsClip = tellsClip;
        }

        @Override
        public void save() {
            saved.push(new float[] {sx, sy, tx, ty, cx0, cy0, cx1, cy1});
        }

        @Override
        public void restore() {
            float[] was = saved.pop();
            sx = was[0];
            sy = was[1];
            tx = was[2];
            ty = was[3];
            cx0 = was[4];
            cy0 = was[5];
            cx1 = was[6];
            cy1 = was[7];
        }

        @Override
        public int saveCount() {
            return saved.size();
        }

        @Override
        public void restoreToCount(int count) {
            while (saved.size() > count) {
                restore();
            }
        }

        @Override
        public void translate(float x, float y) {
            tx += sx * x;
            ty += sy * y;
        }

        @Override
        public void scale(float x, float y) {
            sx *= x;
            sy *= y;
        }

        @Override
        public void clipRect(float x, float y, float w, float h) {
            cx0 = Math.max(cx0, tx + sx * x);
            cy0 = Math.max(cy0, ty + sy * y);
            cx1 = Math.min(cx1, tx + sx * (x + w));
            cy1 = Math.min(cy1, ty + sy * (y + h));
        }

        @Override
        public Rect clipBounds() {
            if (!tellsClip) {
                return null;
            }
            return new Rect((cx0 - tx) / sx, (cy0 - ty) / sy,
                    Math.max(0, (cx1 - cx0) / sx), Math.max(0, (cy1 - cy0) / sy));
        }

        @Override
        public void saveLayer(float x, float y, float w, float h, float opacity) {
            save();
            clipRect(x, y, w, h);
        }

        @Override
        public void clear(Color color) {
            Arrays.fill(pixels, 0);
        }

        @Override
        public void clearRect(float x, float y, float w, float h, Color color) {
            each(x, y, w, h, was -> 0);
        }

        @Override
        public void drawText(ShapedText text, float x, float y, Paint paint) {
            mark(11, x, y - 8, 10f * text.text().length(), 10);
        }

        void mark(int id, float x, float y, float w, float h) {
            each(x, y, w, h, was -> was * 31 + id);
        }

        private void each(float x, float y, float w, float h, IntUnaryOperator change) {
            float x0 = Math.max(cx0, tx + sx * x);
            float y0 = Math.max(cy0, ty + sy * y);
            float x1 = Math.min(cx1, tx + sx * (x + w));
            float y1 = Math.min(cy1, ty + sy * (y + h));
            for (int row = 0; row < H; row++) {
                for (int column = 0; column < W; column++) {
                    float px = column + 0.5f;
                    float py = row + 0.5f;
                    if (px >= x0 && px < x1 && py >= y0 && py < y1) {
                        pixels[row * W + column] = change.applyAsInt(pixels[row * W + column]);
                    }
                }
            }
        }
    }

    /** A box that marks its place and {@link #glow} points past it, as far as its state says. */
    private static final class Lamp extends Widget<Lamp> {
        private final int id;
        private final float glow;
        private final float glowDisabled;
        private float w = 50;

        Lamp(int id, float glow) {
            this(id, glow, glow);
        }

        Lamp(int id, float glow, float glowDisabled) {
            this.id = id;
            this.glow = glow;
            this.glowDisabled = glowDisabled;
            setAccessibleIgnored(true);
        }

        void resize(float to) {
            w = to;
            markNeedsLayoutInPlace();
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(w, 30);
        }

        @Override
        protected float paintOutset() {
            return isEnabled() ? glow : glowDisabled;
        }

        @Override
        protected void onPaint(Canvas canvas) {
            float g = Math.min(1000, paintOutset());
            ((Raster) canvas).mark(isEnabled() ? id : id + 7, -g, -g, width() + 2 * g, height() + 2 * g);
        }
    }

    private Scene scene;
    private Raster kept;

    private void show(Widget<?> root) {
        AtomicLong nanos = new AtomicLong();
        scene = new Scene(root, nanos::get);
        scene.setTextRuler(RULER);
        scene.setPartialRendering(true);
        kept = new Raster(true);
        for (int i = 0; i < 3; i++) {
            frame();
        }
        assertSameAsWhole("at rest");
    }

    private void frame() {
        scene.renderFrame(kept, false, Float.NaN, 1); // the picture of the frame before, kept
    }

    private void assertSameAsWhole(String why) {
        Raster whole = new Raster(false);
        scene.renderFrame(whole, true, Float.NaN, 0);
        int stale = 0;
        for (int i = 0; i < kept.pixels.length; i++) {
            if (kept.pixels[i] != whole.pixels[i]) {
                stale++;
            }
        }
        assertEquals(0, stale, why + ": stale pixels");
    }

    /** One frame after {@code change}, partial, against a whole one. */
    private void change(String why, Runnable change) {
        change.run();
        frame();
        assertTrue(!scene.lastFrameDamage().whole(), why + ": a whole frame says nothing here");
        assertSameAsWhole(why);
    }

    private static Widget<?> inset(Widget<?> widget) {
        return new Padding(Insets.all(60), widget);
    }

    /** {@code widget} in a box that keeps its size whatever the widget does. */
    private static Widget<?> fixed(Widget<?> widget) {
        Stack stack = new Stack();
        stack.add(widget);
        stack.add(new SizedBox(120, 60));
        return stack;
    }

    private static Row row(Widget<?>... widgets) {
        Row row = new Row();
        for (Widget<?> widget : widgets) {
            row.add(widget);
        }
        return row;
    }

    private static Column column(Widget<?>... widgets) {
        Column column = new Column();
        for (Widget<?> widget : widgets) {
            column.add(widget);
        }
        return column;
    }

    // --------------------------------------------------- one widget shown, hidden or resized

    /**
     * Content shorter than its view is laid out as tall as the view, so the column keeps its box and
     * moves its rows: what stopped the change was the scroll view, whose only child had not moved.
     */
    @Test
    void aRowHiddenAndShownInContentShorterThanItsView() {
        Lamp first = new Lamp(3, 0);
        show(new ScrollView(column(first, new Lamp(5, 0), new Lamp(7, 0))));
        change("hidden", () -> first.setVisible(false));
        change("shown", () -> first.setVisible(true));
    }

    @Test
    void theChildOfASlidDrawerHidden() {
        Lamp child = new Lamp(5, 0);
        Transform drawer = new Transform(child);
        show(inset(fixed(drawer)));
        change("slid", () -> drawer.setTranslation(100, 0));
        change("hidden", () -> child.setVisible(false));
        change("shown", () -> child.setVisible(true));
        change("hidden, and the drawer moved in the same frame", () -> {
            child.setVisible(false);
            drawer.setTranslation(20, 40);
        });
    }

    @Test
    void theChildrenOfAScaledBoxMovedByASibling() {
        Lamp first = new Lamp(3, 0);
        Transform scaled = new Transform(new SizedBox(110, 60, row(first, new Lamp(5, 0))));
        show(inset(scaled));
        change("scaled", () -> scaled.setScale(1.5f, 1.5f));
        change("hidden", () -> first.setVisible(false));
        change("shown", () -> first.setVisible(true));
    }

    // -------------------------------------------------------------- several in one frame

    @Test
    void twoWidgetsResizedInOneFrame() {
        Lamp outer = new Lamp(5, 0);
        Lamp inner = new Lamp(9, 0);
        inner.w = 90;
        show(new Padding(Insets.all(30), column(row(outer), fixed(row(inner)))));
        change("resized", () -> {
            outer.resize(60);
            inner.resize(20);
        });
    }

    @Test
    void twoLabelsShorterInOneFrame() {
        Label first = new Label("aaaaaaaaaa");
        Label second = new Label("bbbbbbbbbb");
        show(new Padding(Insets.all(20), column(fixed(row(first)), fixed(row(second)))));
        change("in boxes of their own", () -> {
            first.setText("a");
            second.setText("b");
        });
        Label above = new Label("cccccccccc");
        Label below = new Label("dddddddddd");
        show(new Padding(Insets.all(20), column(row(above), fixed(row(below)))));
        change("one box holding the other's", () -> {
            above.setText("c");
            below.setText("d");
        });
    }

    @Test
    void aWidgetAndTheBoxAroundItHiddenInOneFrame() {
        for (boolean childFirst : new boolean[] {true, false}) {
            for (boolean boxKeepsItsSize : new boolean[] {true, false}) {
                Lamp child = new Lamp(5, 40);
                Widget<?> box = boxKeepsItsSize ? new SizedBox(50, 30, child) : row(child);
                show(inset(fixed(box)));
                change("child first " + childFirst + ", fixed " + boxKeepsItsSize, () -> {
                    (childFirst ? child : box).setVisible(false);
                    (childFirst ? box : child).setVisible(false);
                });
            }
        }
    }

    // ------------------------------------------------------------- how far a widget paints

    /** The drawer is drawn past the row, which repaints for a reason of its own. */
    @Test
    void aRowRoundASlidDrawerRepaintsIt() {
        Transform drawer = new Transform(new Lamp(5, 0));
        Row row = row(drawer);
        show(inset(fixed(row)));
        change("slid", () -> drawer.setTranslation(100, 0));
        change("disabled", () -> row.setEnabled(false));
        change("back, and enabled", () -> {
            drawer.setTranslation(0, 0);
            row.setEnabled(true);
        });
    }

    @Test
    void anOutsetThatFollowsWhetherTheWidgetIsEnabled() {
        for (boolean farther : new boolean[] {true, false}) {
            Row row = row(farther ? new Lamp(5, 0, 40) : new Lamp(5, 40, 0));
            show(inset(fixed(row)));
            change("disabled, farther " + farther, () -> row.setEnabled(false));
            change("enabled, farther " + farther, () -> row.setEnabled(true));
        }
    }

    /** It reaches past the window, and the row round it and the widget beside it still repaint. */
    @Test
    void anOutsetWithoutEnd() {
        Row row = row(new Lamp(5, 0), new Lamp(3, Float.POSITIVE_INFINITY));
        show(inset(fixed(row)));
        row.setEnabled(false);
        frame();
        assertSameAsWhole("disabled");
    }

    // ------------------------------------------------------------------------ anything

    /** A box that places its children where it is told, marks its place, and may clip them. */
    private static final class Node extends Container<Node> {
        private final int id;
        private float glow;
        private float px;
        private float py;
        private float pw;
        private float ph;
        private boolean clips;

        Node(int id) {
            this.id = id;
            setAccessibleIgnored(true);
            paintOverflow(0);
        }

        static Node in(Widget<?> widget) {
            return widget instanceof Node node ? node : in(widget.children().get(0));
        }

        void move(Widget<?> child, float x, float y, boolean layOut) {
            Node node = in(child);
            child.invalidate();
            node.px = x;
            node.py = y;
            if (layOut) {
                child.layoutBox(x, y, node.pw, node.ph);
            } else {
                moveChild(child, x, y);
            }
            child.invalidate();
        }

        void glow(float to) {
            invalidate();
            glow = to;
            invalidate();
        }

        void widen(float to) {
            pw = to;
            markNeedsLayoutInPlace();
        }

        @Override
        protected float paintOutset() {
            return glow;
        }

        @Override
        protected boolean clipsChildren() {
            return clips;
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            for (Widget<?> child : children()) {
                child.measure(Constraints.loose(500, 500));
            }
            return constraints.constrain(pw, ph);
        }

        @Override
        protected void onLayout() {
            for (Widget<?> child : children()) {
                Node node = in(child);
                child.layoutBox(node.px, node.py, node.pw, node.ph);
            }
        }

        @Override
        protected void onPaint(Canvas canvas) {
            ((Raster) canvas).mark(id, -glow, -glow, width() + 2 * glow, height() + 2 * glow);
        }

        @Override
        protected void paintChildren(Canvas canvas) {
            canvas.save();
            if (clips) {
                canvas.clipRect(0, 0, width(), height());
            }
            super.paintChildren(canvas);
            canvas.restore();
        }
    }

    /** Trees and changes drawn at random, the same at every run, one to three changes a frame. */
    @Test
    void whateverChangesInWhateverTree() {
        for (int seed = 0; seed < 300; seed++) {
            new Story(seed).play();
        }
    }

    private final class Story {
        private final long seed;
        private final Random random;
        private final List<Node> nodes = new ArrayList<>();
        private final List<Transform> transforms = new ArrayList<>();
        private final List<Opacity> opacities = new ArrayList<>();
        private final List<String> done = new ArrayList<>();

        Story(long seed) {
            this.seed = seed;
            this.random = new Random(seed);
        }

        void play() {
            Node root = new Node(1);
            root.pw = W;
            root.ph = H;
            nodes.add(root);
            for (int i = 0; i < 9; i++) {
                grow();
            }
            show(root);
            for (int step = 0; step < 20; step++) {
                for (int i = random.nextInt(3); i >= 0; i--) {
                    changeSomething();
                }
                frame();
                assertSameAsWhole("seed " + seed + ", after " + done);
                done.clear();
            }
        }

        private void grow() {
            Node node = new Node(nodes.size() + 1);
            node.pw = 5 + random.nextInt(80);
            node.ph = 5 + random.nextInt(60);
            node.px = random.nextInt(100) - 20;
            node.py = random.nextInt(80) - 20;
            node.glow = random.nextInt(3) == 0 ? random.nextInt(40) : 0;
            node.clips = random.nextInt(6) == 0;
            Widget<?> held = node;
            switch (random.nextInt(8)) {
                case 0 -> {
                    Transform transform = new Transform(node);
                    transforms.add(transform);
                    held = transform;
                }
                case 1 -> {
                    Opacity opacity = new Opacity(node);
                    opacities.add(opacity);
                    held = opacity;
                }
                default -> {
                }
            }
            nodes.get(random.nextInt(nodes.size())).add(held);
            nodes.add(node);
        }

        private void changeSomething() {
            Node node = nodes.get(1 + random.nextInt(nodes.size() - 1));
            Widget<?> held = node.parent() instanceof Node ? node : node.parent();
            Node parent = (Node) held.parent();
            float x = random.nextInt(140) - 40;
            float y = random.nextInt(120) - 40;
            int what = random.nextInt(9);
            done.add(what + " on " + node.id);
            switch (what) {
                case 0 -> node.setVisible(!node.isVisible());
                case 1 -> held.setVisible(!held.isVisible());
                case 2 -> node.glow(random.nextInt(45));
                case 3 -> parent.move(held, x, y, false);
                case 4 -> parent.move(held, x, y, true);
                case 5 -> node.widen(5 + random.nextInt(80));
                case 6 -> {
                    if (!transforms.isEmpty()) {
                        Transform transform = transforms.get(random.nextInt(transforms.size()));
                        if (random.nextBoolean()) {
                            transform.setTranslation(x, y);
                        } else {
                            transform.setScale(random.nextInt(3) / 2f + 0.5f, random.nextInt(3) / 2f + 0.5f);
                        }
                    }
                }
                case 7 -> {
                    if (!opacities.isEmpty()) {
                        opacities.get(random.nextInt(opacities.size())).setOpacity(random.nextInt(3) / 2f);
                    }
                }
                default -> node.setEnabled(!node.isEnabled());
            }
        }
    }
}
