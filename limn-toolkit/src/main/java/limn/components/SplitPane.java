package limn.components;

import limn.accessibility.Accessibility;
import limn.accessibility.Accessible;
import limn.components.internal.a11y.ValueAccessibility;
import limn.animation.Transition;
import limn.backend.Cursor;
import limn.concurrent.Ui;
import limn.graphics.Canvas;
import limn.graphics.Color;
import limn.input.Keys;
import limn.internal.lang.Checks;
import limn.math.Vec2;
import limn.scene.Constraints;
import limn.scene.Size;
import limn.scene.Change;
import limn.scene.FloatConsumer;
import limn.scene.Widget;
import limn.scene.event.KeyEvent;
import limn.scene.event.MouseEvent;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * Two panes and a divider the user drags to share the space between them.
 *
 * <pre>{@code
 * SplitPane split = SplitPane.horizontal(sidebar, editor).setRatio(0.25f);
 * split.setMinimums(180, 320);          // neither pane below this
 * split.onRatioChange(app::rememberLayout);
 * }</pre>
 *
 * <p><b>The orientation names the axis the panes are arranged along</b>, not the
 * divider: {@link #horizontal} puts them side by side, so the divider is the
 * vertical line between them.
 *
 * <p><b>The first pane takes the leading edge.</b> Reading left to right that is the
 * left, and reading right to left it is the right; the ratio, the minimums and the
 * divider's position are all magnitudes along the divided axis and mean the same thing
 * either way. A stacked split has no reading axis at all and is untouched by the
 * layout direction.
 *
 * <p><b>The split is a ratio, not a width</b>, so growing the window grows both panes.
 * An application that wants a sidebar to keep its width while the other pane absorbs
 * every new pixel re-sets the ratio from its own resize handling; there is no weight
 * knob, because which pane absorbs a change is a per-layout decision rather than a
 * per-splitter one.
 *
 * <p>{@link #setMinimums} keeps a pane from being dragged away entirely; the default
 * floor is a hit target's worth on each side. Pass {@code 0} for a pane that is allowed
 * to collapse to nothing, such as a preview the user is meant to be able to dismiss.
 *
 * <p><b>The divider is thin to look at and thick to hit</b>: it paints a hairline that
 * thickens into the accent on hover, and catches a band a few points wider than the
 * gutter, overlapping both panes. Focus, hover and drag are the same mark in three
 * tints of the accent, each lighter than the one before.
 *
 * <p><b>The divider is not a tab stop unless asked</b>; see
 * {@link #setDividerFocusable}, which is what turns on the keyboard: arrows by a
 * visible step, by one point with Shift, Home and End to the minimum on either side.
 *
 * <p>Three panes are two splitters: nest one in the other.
 */
public final class SplitPane extends Widget<SplitPane> {

    /**
     * Which axis the two panes are arranged along.
     *
     * <p>A 1.x minor release may add constants to this enum: a {@code switch} over it needs a
     * {@code default} branch.
     */
    public enum Orientation {
        /** Side by side, divided by a vertical line. */
        HORIZONTAL,
        /** Stacked, divided by a horizontal line. */
        VERTICAL
    }

    /**
     * One arrow press, and one with Shift held. <b>Locked</b>, as a value-domain
     * increment: a splitter in a dense panel must not move the
     * boundary in coarser jumps than a roomy one, for the same reason a compact
     * {@link Slider} keeps its step.
     */
    private static final float KEY_STEP = 10;
    private static final float FINE_STEP = 1;

    /**
     * How far towards white the divider's accent is taken for hover, and again for a
     * drag. The base tone is {@link Theme#focusRing}, so focus, hover and drag are one
     * colour lightened twice rather than three unrelated ones, and the <em>order</em>
     * is what carries the state.
     *
     * <p>Both are wider apart than a palette's own hover step, deliberately: that step
     * separates two states and these have to separate three, on a 2&nbsp;pt line and
     * with nothing else to tell them apart. Moving one without the other, or crossing
     * them, silently makes two states read as one.
     */
    private static final float HOVER_LIGHTEN = 0.22f;
    private static final float DRAG_LIGHTEN = 0.45f;

    private final Orientation orientation;
    private final Pane firstPane;
    private final Pane secondPane;
    /**
     * Built in the constructor body, never as a field initializer: initializers run
     * <em>before</em> it, so a divider made here would ask an orientation that is
     * still null which way it lies and be told "not horizontal"; both kinds of
     * split then take the stacked cursor, and only one of them looks wrong.
     */
    private final Divider divider;

    private float ratio = 0.5f;
    private float firstMin = Strokes.MIN_HIT_TARGET;
    private float secondMin = Strokes.MIN_HIT_TARGET;
    private FloatConsumer onRatioChange;

    private SplitPane(Orientation orientation, Widget<?> first, Widget<?> second) {
        this.orientation = orientation;
        this.firstPane = new Pane(Objects.requireNonNull(first, "first"), true);
        this.secondPane = new Pane(Objects.requireNonNull(second, "second"), false);
        this.divider = new Divider(); // after `orientation`: it reads it for its cursor
        // Between the panes, where it is on screen, so Tab and a reader meet it there: added
        // last it came after the second pane's whole subtree, and in a split inside a split the
        // outer divider was the last stop, behind the inner one. The hit test and the paint
        // still put it on top; see onHitTest and paintChildren.
        add(firstPane);
        add(divider);
        add(secondPane);
    }

    /**
     * The divider first, so it wins where its grab band overlaps the panes, which is the whole
     * point of the band; everywhere else the panes as ever.
     */
    @Override
    protected @Nullable Widget<?> onHitTest(float localX, float localY) {
        Widget<?> onDivider = hitTestChild(divider, localX, localY);
        return onDivider != null ? onDivider : super.onHitTest(localX, localY);
    }

    /** The panes and then the divider, so its line is drawn over a ring that reaches the gutter. */
    @Override
    protected void paintChildren(Canvas canvas) {
        paintChild(canvas, firstPane);
        paintChild(canvas, secondPane);
        paintChild(canvas, divider);
    }

    private static void paintChild(Canvas canvas, Widget<?> child) {
        canvas.save();
        try {
            canvas.translate(child.x(), child.y());
            child.paintWidget(canvas);
        } finally {
            canvas.restore(); // for Widget#paintChildren's reason: a throw must not leak state
        }
    }

    /**
     * Two panes side by side, divided by a vertical line. The first takes the leading
     * edge, so the parameter names describe the default reading direction and not the
     * screen: in a right-to-left layout {@code left} is the pane on the right.
     */
    public static SplitPane horizontal(Widget<?> left, Widget<?> right) {
        return new SplitPane(Orientation.HORIZONTAL, left, right);
    }

    /** Two panes stacked, divided by a horizontal line. */
    public static SplitPane vertical(Widget<?> top, Widget<?> bottom) {
        return new SplitPane(Orientation.VERTICAL, top, bottom);
    }

    // ------------------------------------------------------------------- API

    /**
     * Sets the share of the space given to the first pane, {@code 0..1}. Clamped
     * by {@link #setMinimums} at layout, not here: the minimums are in points and
     * the space is not known until there is a box to divide. Programmatic, so it
     * does not fire {@link #onRatioChange}.
     */
    public SplitPane setRatio(float newRatio) {
        Ui.checkUiThread();
        applyRatio(newRatio, Change.Origin.CODE);
        return this;
    }

    /** @return the requested share of the first pane, before any minimum applies */
    public float ratio() {
        return ratio;
    }

    /**
     * Floors, in points, under which neither pane may be dragged. {@code 0} lets
     * that pane collapse entirely. When the box is too small for both floors the
     * first one wins and the second pane takes what is left: a split that cannot
     * honour both still has to lay out.
     *
     * <p>{@code first} is the leading pane's floor and {@code second} the trailing
     * one's, whichever way the layout reads; both are extents along the divided axis,
     * so neither swaps when the direction does.
     */
    public SplitPane setMinimums(float first, float second) {
        Ui.checkUiThread();
        this.firstMin = Math.max(0, first);
        this.secondMin = Math.max(0, second);
        markNeedsLayout();
        return this;
    }

    /**
     * The application's response to the user moving the divider: a drag, a key, an assistive
     * technology's step. Never for {@link #setRatio}; to hear every move whatever caused it,
     * {@linkplain #observeChanges watch} the split instead.
     *
     * @param listener the handler, or {@code null} to clear the slot
     * @return this split
     * @throws IllegalStateException if a handler is already registered
     */
    public SplitPane onRatioChange(@Nullable FloatConsumer listener) {
        Ui.checkUiThread();
        this.onRatioChange = Checks.handlerSlot(onRatioChange, listener, "SplitPane.onRatioChange");
        return this;
    }

    @Override
    protected void handleUserChange(Change.Aspect aspect) {
        if (aspect == Change.Aspect.VALUE) {
            if (onRatioChange != null) {
                onRatioChange.accept(ratio);
            }
            return;
        }
        super.handleUserChange(aspect);
    }

    /**
     * Makes the divider a tab stop, off by default. A split is reached with the
     * pointer, and a tab stop that only moves a boundary costs every keyboard user a
     * stop on the way to the panes' own controls, so the keyboard support is here to
     * be turned on by a layout that wants it, not to be paid for by one that does not.
     *
     * <p>On, the divider takes focus by Tab and by a click on its band, shows the
     * accent at its focus tint, and answers the arrows, Shift+arrow, Home and End.
     * Off, nothing else changes: dragging, the cursor, the hover tint and the grab
     * band are the pointer's, and none of them asks about focus.
     *
     * <p>The flag is the divider's rather than the split's, because the divider is
     * what focus would land on; the split itself is a container and never a tab stop.
     * UI thread only.
     */
    public SplitPane setDividerFocusable(boolean focusable) {
        Ui.checkUiThread();
        divider.setFocusable(focusable);
        return this;
    }

    /** @return whether the divider takes keyboard focus ({@code false} by default) */
    public boolean isDividerFocusable() {
        return divider.isFocusable();
    }

    /** Which axis the panes are arranged along. */
    public Orientation orientation() {
        return orientation;
    }

    /**
     * The divider. Package-private for the tests: it is the only part of a split
     * a user aims at, so reaching it by coordinates derived from the layout would
     * turn every assertion about dragging into an assertion about arithmetic the
     * widget itself owns.
     */
    Widget<?> divider() {
        return divider;
    }

    // -------------------------------------------------------------- geometry

    private boolean horizontal() {
        return orientation == Orientation.HORIZONTAL;
    }

    /**
     * Whether the divided axis runs right to left. The orientation is folded in because
     * only a side-by-side split has a reading axis: a stacked one divides top to bottom,
     * which the layout direction says nothing about, so this is {@code false} there and
     * every site below is one expression rather than a pair of nested conditions.
     *
     * <p>Resolved once per pass into a local by each caller, and never in a constructor:
     * a divider built before its parent is assigned would capture the process default and
     * stay wrong, and two resolutions that disagreed inside one pass would draw the line
     * where the drag would not put it.
     */
    private boolean mirrored() {
        return horizontal() && isRightToLeft();
    }

    /**
     * Space kept clear between the panes, from the resolved step. It is
     * {@code separatorBox} because that is exactly what it is (the box a centred
     * hairline lives in), and that row is odd at every step so the 1 pt line lands
     * on a whole device pixel (the parity rule {@link Separator} explains).
     */
    private static float gutter(SizeTokens t) {
        return t.separatorBox();
    }

    /**
     * The band that catches the pointer, centred on the gutter and overlapping
     * both panes. <b>Locked</b> at the accessibility floor (a hit
     * target is a human motor constant): a divider is no easier to hit in a dense
     * layout than in a roomy one, and it is the one thing here a user chases.
     */
    private static float grab() {
        return Strokes.MIN_HIT_TARGET;
    }

    /** The axis being divided; the other one both panes simply fill. */
    private float mainSize() {
        return horizontal() ? width() : height();
    }

    /** What is left to share once the gutter has taken its cut. */
    private float shareable(SizeTokens t) {
        return Math.max(0, mainSize() - gutter(t));
    }

    /**
     * The first pane's extent for a given shareable space, with the floors
     * applied. One function for paint, layout and the pointer, so a divider can
     * never be drawn somewhere the drag would not put it.
     */
    private float firstExtent(float total) {
        if (total <= 0) {
            return 0;
        }
        float low = Math.min(firstMin, total);
        float high = Math.max(low, total - secondMin);
        return Math.max(low, Math.min(high, ratio * total));
    }

    /**
     * The one seam every ratio change goes through: clamps, and announces {@code VALUE} with
     * {@code origin} only if it moved. The announcement follows the layout mark, so a watcher
     * reads the new ratio against the extents of the last pass; the pass that honours it is the
     * next one.
     */
    private void applyRatio(float raw, Change.Origin origin) {
        float clamped = Math.max(0f, Math.min(1f, raw));
        if (clamped == ratio) {
            return;
        }
        ratio = clamped;
        markNeedsLayout();
        notifyChange(Change.of(Change.Aspect.VALUE, origin));
    }

    /**
     * Puts the first pane at {@code extent} points, clamped, and announces it as the user's:
     * every caller is a gesture -- the drag, the arrow keys, Home and End, and an assistive
     * technology's three verbs.
     */
    private void dragTo(SizeTokens t, float extent) {
        float total = shareable(t);
        if (total <= 0) {
            return;
        }
        float low = Math.min(firstMin, total);
        float high = Math.max(low, total - secondMin);
        applyRatio(Math.max(low, Math.min(high, extent)) / total, Change.Origin.USER);
    }

    @Override
    protected Size onMeasure(Constraints constraints) {
        // Resolved once for the pass and threaded on, as everywhere in the
        // toolkit: two resolutions that disagreed inside one component would place
        // the divider where the pointer is not.
        SizeTokens t = Theme.of(this).tokensFor(this);
        Constraints loose = constraints.loosened();
        Size a = firstPane.measure(loose);
        Size b = secondPane.measure(loose);
        float main = gutter(t) + (horizontal()
                ? a.width() + b.width() : a.height() + b.height());
        float cross = horizontal()
                ? Math.max(a.height(), b.height()) : Math.max(a.width(), b.width());
        float naturalWidth = horizontal() ? main : cross;
        float naturalHeight = horizontal() ? cross : main;
        // Bounded, a split fills what it is given: it exists to divide a space,
        // so shrinking to its content would leave the space undivided.
        return constraints.constrain(
                constraints.hasBoundedWidth() ? constraints.maxWidth() : naturalWidth,
                constraints.hasBoundedHeight() ? constraints.maxHeight() : naturalHeight);
    }

    @Override
    protected void onLayout() {
        SizeTokens t = Theme.of(this).tokensFor(this);
        float gutter = gutter(t);
        float grab = grab();
        float total = shareable(t);
        float first = firstExtent(total);
        float second = Math.max(0, total - first);
        float dividerStart = first + gutter / 2 - grab / 2;
        if (horizontal()) {
            // Resolved once for the whole pass, like the step above it.
            boolean rtl = mirrored();
            // Three offsets along the divided axis, each reflected at the coordinate and
            // nowhere earlier: `first`, `second` and `dividerStart` stay the magnitudes the
            // pointer and the keyboard also work in, so the floors, the ratio and the grab
            // band's overlap all fall out unchanged. The second pane lands back on 0,
            // which is the reflection working rather than a special case.
            place(firstPane, rtl ? width() - first : 0, 0, first, height());
            place(secondPane, rtl ? 0 : first + gutter, 0, second, height());
            place(divider, rtl ? width() - dividerStart - grab : dividerStart,
                    0, grab, height());
        } else {
            place(firstPane, 0, 0, width(), first);
            place(secondPane, 0, first + gutter, width(), second);
            place(divider, 0, dividerStart, width(), grab);
        }
    }

    private static void place(Widget<?> widget, float x, float y, float w, float h) {
        widget.measure(Constraints.tight(w, h));
        widget.layoutBox(x, y, w, h);
    }

    /** A pane lets a focus ring hang past the split's outer edges; damage has to reach it. */
    @Override
    protected float paintOutset() {
        return Strokes.FOCUS_RING_OUTSET;
    }

    @Override
    protected void onAccessibility(Accessibility a) {
        // The role and nothing else, and the role is the whole of the reason: a split declares no
        // paint of its own, so a node saying nothing would be deleted as scaffolding with no
        // warning logged anywhere, and the tree would hold a splitter among two panes' hoisted
        // contents with nothing saying what it divides.
        //
        // No orientation bit here deliberately. The three platforms disagree about what a split
        // *group*'s orientation names -- one takes the panes' axis, another the divider's -- so a
        // bit on this node would force a bridge to invert it or to lie. The splitter carries an
        // unambiguous one, and a bridge that wants the container's reads it from there. The value
        // is on the splitter for the same reason it carries the verbs: one source, not two copies.
        a.role(Accessible.Role.SPLIT_PANE);
    }

    // ------------------------------------------------------------- the parts

    /**
     * One side of the split. Exists to clip: a pane is a region, and a child that
     * overflows its region has to stop at the gutter rather than paint into the
     * other pane, which is what "two panes" means to whoever is looking at it.
     *
     * <p><b>Only the side facing the other pane is cut at the box.</b> On its three other sides
     * the clip reaches {@link Strokes#FOCUS_RING_OUTSET} past it, so a control laid flush against
     * the split's outer edge (a page's tool row at the top of its pane) has its focus ring drawn
     * whole. Until it did, every page put in a pane needed a padding of the ring's reach at its
     * top, and a page that forgot it showed its buttons' rings cut. Nothing but what a widget
     * paints past its own box lands in that band: the content is laid out in the pane's box.
     */
    private final class Pane extends Widget<Pane> {

        private final boolean first;

        Pane(Widget<?> content, boolean first) {
            this.first = first;
            add(content);
        }

        private Widget<?> content() {
            return children().get(0);
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            Size size = content().measure(constraints);
            return constraints.constrain(size.width(), size.height());
        }

        @Override
        protected void onLayout() {
            content().layoutBox(0, 0, width(), height());
        }

        @Override
        protected boolean clipsChildren() {
            return true; // partial rendering clamps a pane's damage to the pane
        }

        /** Which physical side faces the other pane: 0 left, 1 top, 2 right, 3 bottom. */
        private int dividerSide() {
            if (orientation == Orientation.VERTICAL) {
                return first ? 3 : 1;
            }
            boolean towardRight = first != SplitPane.this.isRightToLeft();
            return towardRight ? 2 : 0;
        }

        @Override
        protected float clipX(Widget<?> child) {
            return dividerSide() == 0 ? 0 : -Strokes.FOCUS_RING_OUTSET;
        }

        @Override
        protected float clipY(Widget<?> child) {
            return dividerSide() == 1 ? 0 : -Strokes.FOCUS_RING_OUTSET;
        }

        @Override
        protected float clipWidth(Widget<?> child) {
            return width() - clipX(child) + (dividerSide() == 2 ? 0 : Strokes.FOCUS_RING_OUTSET);
        }

        @Override
        protected float clipHeight(Widget<?> child) {
            return height() - clipY(child) + (dividerSide() == 3 ? 0 : Strokes.FOCUS_RING_OUTSET);
        }

        /** The ring's reach past the three sides the clip lets it hang over. */
        @Override
        protected float paintOutset() {
            return Strokes.FOCUS_RING_OUTSET;
        }

        @Override
        protected void paintChildren(Canvas canvas) {
            // In a finally: the pane below is an arbitrary subtree and a throw in it unwinds
            // through here, leaving the clip pushed and the frame unbalanced.
            canvas.save();
            try {
                Widget<?> content = content();
                canvas.clipRect(clipX(content), clipY(content), clipWidth(content), clipHeight(content));
                super.paintChildren(canvas);
            } finally {
                canvas.restore();
            }
        }
    }

    /**
     * The band between the panes: a hairline at rest, the theme's accent when it is
     * focused, pointed at or being dragged, and the whole band grabbable.
     */
    private final class Divider extends Widget<Divider> {

        private final Transition hover =
                new Transition(this).duration(Theme.of(this).animHover)
                        .easing(Theme.of(this).animEasing);
        private final Transition dragFade =
                new Transition(this).duration(Theme.of(this).animHover)
                        .easing(Theme.of(this).animEasing);
        private final Transition focusFade =
                new Transition(this).duration(Theme.of(this).animFocus)
                        .easing(Theme.of(this).animEasing);

        private boolean dragging;
        private boolean pointerInside;
        /** Pointer minus divider centre at the press, so the divider does not jump. */
        private float grabOffset;

        Divider() {
            // The orientation and nothing else: a double-headed resize cursor is
            // symmetric, so there is no direction to ask about here -- which is as well,
            // because a constructor is the one place that must never ask. The parent is
            // assigned after this runs, so the answer would be the process default and
            // would stay that way.
            setCursor(horizontal() ? Cursor.RESIZE_EW : Cursor.RESIZE_NS);
        }

        /** The band the split lays out for it; it never asks for a size of its own. */
        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(
                    constraints.hasBoundedWidth() ? constraints.maxWidth() : grab(),
                    constraints.hasBoundedHeight() ? constraints.maxHeight() : grab());
        }

        @Override
        protected void onPaint(Canvas canvas) {
            Theme theme = Theme.of(this);
            float focus = focusFade.value();
            float hovered = hover.value();
            float dragged = dragFade.value();
            // Three fades applied in state order, so whichever is furthest along is
            // the tint that shows and the ones below it are what it fades back
            // through. A max() over the three would jump between tints instead: a
            // pointer leaving a focused divider has to land back on the focus tone,
            // and that is only continuous if hover was mixed on top of it.
            Color color = theme.controlBorder()
                    .lerp(theme.focusRing(), focus)
                    .lerp(theme.focusRing().lerp(Color.WHITE, HOVER_LIGHTEN), hovered)
                    .lerp(theme.focusRing().lerp(Color.WHITE, DRAG_LIGHTEN), dragged);
            float lit = Math.max(focus, Math.max(hovered, dragged));
            float w = width();
            float h = height();
            // ONE stroke that thickens continuously, HAIRLINE to FOCUS_RING, the way
            // every bordered control in the toolkit animates its focus: both ends are
            // locked weights, so the line reads identically at every step. Focus rides
            // this same stroke rather than a ring of its own: the divider is a line in
            // a band of empty space, so a ring drawn around the band frames nothing the
            // user can see, and sits beside a line already changing colour under it.
            float weight = Strokes.HAIRLINE + (Strokes.FOCUS_RING - Strokes.HAIRLINE) * lit;
            // Centred in the band, in the band's own coordinates, so it carries no
            // direction of its own: the band's placement is what moved, and the parity
            // arithmetic that lands the line on a whole device pixel is the same on
            // either side of the box. A direction branch here would move the line off
            // the band it is meant to be the middle of.
            if (horizontal()) {
                float cx = (int) (w / 2) + Strokes.HALF_PIXEL_INSET;
                canvas.drawLine(cx, 0, cx, h, weight, color);
            } else {
                float cy = (int) (h / 2) + Strokes.HALF_PIXEL_INSET;
                canvas.drawLine(0, cy, w, cy, weight, color);
            }
        }

        /**
         * The pointer's position on the divided axis, measured from the leading edge in
         * the split's own coordinates.
         *
         * <p>The one place the pointer enters that axis, so the one place the direction
         * is applied to it: everything downstream -- the grab offset taken at the press,
         * the extent computed on every drag -- is then a difference between two values
         * that already agree with the layout. Reflecting any of those again would double
         * back, and reflecting inside {@code dragTo} would catch the keyboard too, which
         * has no pointer at all.
         */
        private float pointerMain(MouseEvent event) {
            Vec2 local = SplitPane.this.sceneToLocal(event.x(), event.y());
            if (!horizontal()) {
                return local.y();
            }
            float x = local.x();
            return SplitPane.this.mirrored() ? SplitPane.this.width() - x : x;
        }

        @Override
        protected void onMouseEvent(MouseEvent event) {
            switch (event.type()) {
                case ENTER -> {
                    pointerInside = true;
                    hover.to(1);
                }
                case EXIT -> {
                    pointerInside = false;
                    if (!dragging) {
                        hover.to(0);
                    }
                }
                case PRESS -> {
                    if (event.button() == Keys.MOUSE_LEFT && isEnabled()) {
                        SizeTokens t = Theme.of(this).tokensFor(this);
                        dragging = true;
                        hover.to(1);
                        dragFade.to(1);
                        // The divider does not jump to the pointer: the grab band
                        // is wider than the line, so a press four points off it is
                        // still a press on the line the user was aiming at.
                        grabOffset = pointerMain(event)
                                - (firstExtent(shareable(t)) + gutter(t) / 2);
                        event.consume();
                    }
                }
                case DRAG -> {
                    if (dragging) {
                        SizeTokens t = Theme.of(this).tokensFor(this);
                        dragTo(t, pointerMain(event) - grabOffset - gutter(t) / 2);
                        event.consume();
                    }
                }
                case RELEASE -> {
                    if (dragging) {
                        dragging = false;
                        dragFade.to(0);
                        if (!pointerInside) {
                            hover.to(0);
                        }
                        event.consume();
                    }
                }
                default -> {
                }
            }
        }

        @Override
        protected void onKeyEvent(KeyEvent event) {
            if (!event.isPressed() || !isEnabled()) {
                return;
            }
            SizeTokens t = Theme.of(this).tokensFor(this);
            float step = (event.modifiers() & Keys.MOD_SHIFT) != 0 ? FINE_STEP : KEY_STEP;
            float total = shareable(t);
            float here = firstExtent(total);
            // Resolved once for this event: the arrows have to agree with the drag, and a
            // divider the mouse moves right while the Right arrow moves it left is worse
            // than either convention on its own.
            boolean rtl = SplitPane.this.mirrored();
            boolean handled = true;
            switch (event.key()) {
                // The sign flips for the whole arm rather than for one key of it, and it
                // is safe because matchesAxis has already turned Up and Down away by the
                // time a horizontal split gets here. A stacked split reaches these bodies
                // only through Up and Down, and `rtl` is false for it.
                case Keys.LEFT, Keys.UP -> {
                    if (matchesAxis(event.key())) {
                        dragTo(t, rtl ? here + step : here - step);
                    } else {
                        handled = false;
                    }
                }
                case Keys.RIGHT, Keys.DOWN -> {
                    if (matchesAxis(event.key())) {
                        dragTo(t, rtl ? here - step : here + step);
                    } else {
                        handled = false;
                    }
                }
                // Against one floor or the other: the two positions a keyboard
                // user would otherwise have to arrow all the way to. They name the
                // first pane's extent, which is a value and not a side, so they do not
                // turn around with the direction: Home collapses the first pane either
                // way, and reading right to left that moves the divider visually right.
                case Keys.HOME -> dragTo(t, 0);
                case Keys.END -> dragTo(t, total);
                default -> handled = false;
            }
            if (handled) {
                event.consume();
            }
        }

        /**
         * Whether a key moves the axis this split divides. The other axis is left
         * alone rather than treated as the same gesture: a vertical split inside a
         * scrolling panel would otherwise eat Left/Right from whatever wanted them.
         *
         * <p>An axis test and not a direction one. Left and Right are both horizontal
         * whichever way the layout reads, so this is unchanged by the direction -- and
         * it is what lets the two arrow arms above flip as a pair, because it has
         * already sent the off-axis key away.
         */
        private boolean matchesAxis(int key) {
            boolean horizontalKey = key == Keys.LEFT || key == Keys.RIGHT;
            return horizontalKey == horizontal();
        }

        @Override
        protected void onFocusGained() {
            focusFade.to(1);
        }

        @Override
        protected void onFocusLost() {
            focusFade.to(0);
        }

        @Override
        protected void onAccessibility(Accessibility a) {
            a.role(Accessible.Role.SPLITTER);
            // A constant this class holds and never a string built here: a hover runs a fade, so
            // the divider is damaged on every frame one lasts, and anything allocated in this
            // hook is allocated sixty times a second to conclude that nothing moved. The divider
            // has no text, no tooltip and no accessor an application could reach, so the toolkit
            // is the only thing that can name it; the provenance is the control's own name rather
            // than a description of it, which is the slot a tooltip would take.
            a.name(ComponentStrings.SPLIT_DIVIDER, Accessible.NameFrom.CONTENT);
            // The split's own orientation and not its inverse, because Accessible.State defines
            // the pair by the axis the node's VALUE runs along and not by the axis of any line
            // that gets drawn. The value published below is the first pane's extent along the
            // divided axis, so panes arranged side by side have a value that runs left to right
            // however vertical the line between them is painted. Every other node that could
            // carry the pair -- a slider, a scroll bar -- has its track and its value on one
            // axis and so cannot settle the question; the divider is the one place the two come
            // apart, and it follows the definition rather than the picture. A platform that
            // calls a side-by-side splitter vertical, as both ARIA and AX do, is describing the
            // line, and inverting the bit for it is that bridge's mapping to make.
            a.state(horizontal() ? Accessible.State.HORIZONTAL : Accessible.State.VERTICAL);
            // The first pane's extent in points, not the ratio. The ratio is the share that was
            // *asked for*, before any minimum applies, so wherever a floor binds it names a
            // position the divider is not at; and a ratio has no honest step, because KEY_STEP is
            // ten points and ten points is a different fraction after every resize. These are the
            // numbers firstExtent produced for this frame, read back off the boxes it laid out:
            // the publish step runs after layout, and resolving the step a second time inside one
            // component is what this file refuses everywhere else.
            float first = horizontal() ? firstPane.width() : firstPane.height();
            float second = horizontal() ? secondPane.width() : secondPane.height();
            float total = first + second;
            float low = Math.min(firstMin, total);
            float high = Math.max(low, total - secondMin);
            // The VALUE shape, written once (ADR 045 §3): the number, its bounds, its step and
            // the two step verbs; SET_VALUE is not offered, because a settable value is
            // advertised by the facet.
            ValueAccessibility.describe(a, first, low, high, KEY_STEP, false);
        }

        @Override
        protected boolean onAccessibilityAction(Accessible.Action action,
                                                Accessible.Argument arg) {
            return ValueAccessibility.perform(valueHost, action, arg);
        }

        /**
         * The divider's mechanisms as the value shape drives them. The widget keeps
         * its own guard, as the pointer and the keyboard arms do: the scene's gate has already
         * checked the ancestor chain, and dragTo has no guard of its own to fall back on. A step
         * reads firstExtent rather than the laid-out box, because an action can arrive between a
         * ratio change and the next layout, where the boxes are a frame stale and this is
         * current. INCREMENT does not mirror, and the arrows do: the arrows are screen
         * directions, so the whole arm flips in a right-to-left layout; these are defined on the
         * published value, which is the first pane's extent and is a magnitude, so INCREMENT
         * grows the first pane whichever way the layout reads -- the same reasoning Home and End
         * already take in this file.
         */
        private final class ValueHost implements ValueAccessibility.Host {
            @Override
            public boolean isEnabled() {
                return Divider.this.isEnabled();
            }

            @Override
            public void step(int direction) {
                SizeTokens t = Theme.current().tokensFor(Divider.this);
                dragTo(t, firstExtent(shareable(t)) + direction * KEY_STEP);
            }

            @Override
            public void set(double asked) {
                dragTo(Theme.current().tokensFor(Divider.this), (float) asked);
            }
        }

        private final ValueHost valueHost = new ValueHost();
    }
}
