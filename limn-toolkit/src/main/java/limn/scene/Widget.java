package limn.scene;

import limn.backend.CrashPhase;
import limn.backend.Cursor;
import limn.concurrent.internal.Listeners;
import limn.concurrent.Subscription;
import limn.concurrent.Ui;
import limn.graphics.Canvas;
import limn.graphics.Rect;
import limn.i18n.I18n;
import limn.internal.lang.Checks;
import limn.internal.lang.HandlerFailures;
import limn.math.Vec2;
import limn.scene.event.CharEvent;
import limn.scene.event.DragEvent;
import limn.scene.event.DragStartEvent;
import limn.scene.event.DropEvent;
import limn.scene.event.KeyEvent;
import limn.scene.event.MouseEvent;
import limn.scene.event.PreeditEvent;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Base of the widget tree. A widget has bounds in its <em>parent's</em>
 * coordinate space, visibility/enabled/focusable flags, children, and takes
 * part in the two-phase layout ({@link #measure} → {@link #layoutBox}),
 * per-frame painting and event bubbling.
 *
 * <p>Thread confinement is a hard rule: every tree/state mutation calls
 * {@link Ui#checkUiThread()} and throws off the UI thread.
 *
 * <p>Invalidation model: <b>nothing repaints on its own.</b>
 * {@link #invalidate()} asks for a frame and records this widget's bounds as
 * damage; a scene with {@linkplain Scene#setPartialRendering(boolean) partial
 * rendering} on (the default) then repaints only the damaged region, one without it
 * repaints the window, and either way the loop goes back to sleep once nothing
 * is asking. {@link #markNeedsLayout()} additionally re-runs measure/layout,
 * which repaints everything. A change that goes through neither is not drawn:
 * every setter here invalidates, but a field written directly (from a posted
 * task, a timer, a background result) does not, and neither does anything a
 * custom {@link #onPaint} reads from outside the tree.
 */
public abstract class Widget<W extends Widget<W>> {

    private static final System.Logger LOG = System.getLogger(Widget.class.getName());

    /**
     * This widget as its own type, which is what every setter here returns so that a chain of
     * them keeps the type it started with: {@code new Button("OK").setEnabled(false)} is a
     * {@code Button}. The one unchecked cast in the class: a widget declares itself as its own
     * type argument ({@code Button extends Widget<Button>}), so it is always true.
     *
     * @return this
     */
    @SuppressWarnings("unchecked")
    protected final W self() {
        return (W) this;
    }

    static {
        // Every widget is a painter an animated icon asks for its frame of the moment.
        limn.graphics.internal.IconPlayer.install(IconClocks::frameOf);
        // And the Opacity container, a layout in another package, reaches its group through here.
        limn.scene.internal.OpacityAccess.install(new limn.scene.internal.OpacityAccess.Hook() {
            @Override
            public void makeGroup(Widget<?> widget) {
                if (widget.opacityGroup == null) {
                    widget.opacityGroup = new OpacityGroup(widget);
                }
            }

            @Override
            public float opacity(Widget<?> widget) {
                return widget.groupOpacity();
            }

            @Override
            public void set(Widget<?> widget, float opacity) {
                group(widget).set(opacity);
            }

            @Override
            public void fadeTo(Widget<?> widget, float target, double seconds, @Nullable Runnable onArrive) {
                group(widget).fadeTo(target, seconds, onArrive);
            }

            private OpacityGroup group(Widget<?> widget) {
                OpacityGroup group = widget.opacityGroup;
                if (group == null) {
                    throw new IllegalStateException("not an opacity group: " + widget);
                }
                return group;
            }
        });
        // And a container that moves its child's picture sets the matrix it draws it through.
        limn.scene.internal.TransformAccess.install(new limn.scene.internal.TransformAccess.Hook() {
            @Override
            public void setChildMatrix(Widget<?> widget, limn.math.@Nullable Mat4 matrix) {
                widget.setChildMatrix(matrix);
            }

            @Override
            public void setBackfaceVisible(Widget<?> widget, boolean visible) {
                widget.setChildBackfaceVisible(visible);
            }

            @Override
            public limn.math.@Nullable Mat4 childMatrix(Widget<?> widget) {
                ChildTransform transform = widget.childTransform;
                if (transform == null) {
                    return null;
                }
                return transform.matrix != null ? transform.matrix : widget.transformGroup.snapshot();
            }

            @Override
            public limn.scene.internal.TransformAccess.Values makeContainer(Widget<?> widget) {
                if (widget.transformGroup == null) {
                    widget.transformGroup = new TransformGroup(widget);
                }
                return widget.transformGroup;
            }
        });
    }

    private Widget<?> parent;
    private final List<Widget<?>> children = new ArrayList<>();
    private final List<Widget<?>> childrenView = Collections.unmodifiableList(children);

    private float x;
    private float y;
    private float width;
    private float height;
    private boolean visible = true;
    /** Whether something outside the scene is showing this widget's content; see setPresentedElsewhere. */
    private boolean elsewhere;
    private boolean enabled = true;
    private boolean focusable;
    /** What Alt and a letter reach in this widget, set by the few that mark one; see SceneAccess. */
    limn.scene.internal.@Nullable AccessLetterOwner accessLetterOwner;
    /** Whether this widget draws access letters it does not own (a menu bar's, a menu's); see SceneAccess. */
    boolean drawsAccessLetters;
    /** Where a press does not take the keyboard, for the few widgets with such a spot; see SceneAccess. */
    limn.scene.internal.@Nullable PressFocus pressFocus;
    /** Where an overlay that draws its surface itself draws it; see SceneAccess#overlayCard. */
    limn.scene.internal.@Nullable OverlayCard overlayCard;
    /** The axis this widget, a scroll bar, scrolls its parent along under a drag; see SceneAccess. */
    limn.scene.internal.@Nullable DragScrollAxis dragScrollAxis;
    /**
     * Whether this subtree is passing out of reach: drawn and enabled as it is, but no pointer
     * lands in it and no focus moves into it. See {@link limn.scene.internal.SceneAccess#setInert}.
     */
    boolean inert;
    /**
     * Told when the hovered widget enters or leaves this subtree, or null for the widgets that do
     * not ask, which is nearly all of them. See {@link limn.scene.internal.SceneAccess#observeHoverWithin}.
     */
    limn.scene.internal.SceneAccess.@Nullable HoverWithin hoverWithin;

    /**
     * The matrix this widget draws its children through, or null while it draws them where layout
     * put them, which is every widget but a transform container away from rest. Set only through
     * {@link limn.scene.internal.TransformAccess}.
     */
    @Nullable ChildTransform childTransform;

    /**
     * The values and motions of a {@link limn.scene.layout.Transform} container, which compose
     * {@link #childTransform}; null for every other widget.
     */
    private @Nullable TransformGroup transformGroup;

    /** Sets {@link #childTransform}; the identity, like null, is none. UI thread only. */
    private void setChildMatrix(limn.math.@Nullable Mat4 matrix) {
        Ui.checkUiThread();
        install(matrix == null || ChildTransform.isIdentity(matrix) ? null : new ChildTransform(matrix));
    }

    /**
     * Loads a transform container's matrix into the one it draws its children through, in place,
     * or takes it away at rest: one object for the life of a motion, so that its frames allocate no
     * matrix. UI thread only.
     *
     * @param matrix the matrix, or null at rest
     */
    final void setChildMatrix(limn.math.@Nullable MutMat4 matrix) {
        if (matrix == null) {
            install(null);
            return;
        }
        ChildTransform held = childTransform;
        if (held == null || held.matrix != null) {
            held = new ChildTransform();
        }
        held.set(matrix);
        install(held);
    }

    /**
     * Whether the children are drawn and hit while the matrix turns their back to the viewer;
     * {@code true} unless a transform container hides back faces. Kept on the widget, and handed to
     * each matrix it installs, since a matrix set whole is replaced and the flag must outlive it.
     */
    private boolean childBackfaceVisible = true;

    /**
     * Sets whether the children are drawn and hit while their back is turned to the viewer. The
     * caller damages what changes, as for a matrix. UI thread only.
     *
     * @param visible whether a back face is drawn
     */
    final void setChildBackfaceVisible(boolean visible) {
        Ui.checkUiThread();
        childBackfaceVisible = visible;
        if (childTransform != null) {
            childTransform.setBackfaceVisible(visible);
        }
        noteChildrenDrawn();
        childrenDrawnElsewhere();
    }

    /** Makes {@code next} the matrix the children are drawn through, keeping the scene's list. */
    private void install(@Nullable ChildTransform next) {
        boolean was = childTransform != null;
        if (next != null) {
            next.setBackfaceVisible(childBackfaceVisible);
        }
        childTransform = next;
        if (scene != null && was != (next != null)) {
            if (next != null) {
                scene.addTransformed(this);
            } else {
                scene.removeTransformed(this);
            }
        }
        noteChildrenDrawn();
        childrenDrawnElsewhere();
    }

    /**
     * Whether the matrix this widget draws its children through draws nothing of them: collapsed
     * to a line or a point, seen edge-on, or showing a back face this widget hides. Such children
     * are out of reach as a hidden widget's are: not {@linkplain #isShowing() showing}, out of the
     * Tab order and the pointer's reach, and published hidden.
     */
    final boolean drawsNoChildren() {
        ChildTransform through = childTransform;
        return through != null && through.drawsNothing;
    }

    /** What {@link #drawsNoChildren()} answered when {@link #noteChildrenDrawn()} last looked. */
    private boolean childrenUndrawn;

    /**
     * After the matrix or the back face's flag changed: when the children stopped being drawn or
     * came back, the scene is told, which takes the focus, the hover and a press out of them as it
     * does for a hidden branch and has the accessible tree walked again.
     */
    private void noteChildrenDrawn() {
        boolean undrawn = drawsNoChildren();
        if (undrawn == childrenUndrawn) {
            return;
        }
        childrenUndrawn = undrawn;
        if (scene != null) {
            scene.childrenDrawnChanged(this, undrawn);
        }
    }

    /** @return whether this widget or an ancestor is {@linkplain #inert inert} */
    final boolean inertInTree() {
        for (Widget<?> w = this; w != null; w = w.parent) {
            if (w.inert) {
                return true;
            }
        }
        return false;
    }
    private Cursor cursor; // null = inherit from an ancestor (arrow at the root)
    private String id;
    /** The clocks of the animated icons this widget paints; null until it paints one. */
    private @Nullable IconClocks iconClocks;

    Scene scene; // set on the root by Scene, propagated on attach

    private Constraints lastConstraints;
    private Size lastSize = Size.ZERO;
    private boolean needsMeasure = true;

    // ------------------------------------------------------- control size axis
    // Read the resolution contract on ControlSize before touching any of this.

    /**
     * Global validity stamp for every widget's {@link #controlSize()} memo. UI-thread
     * confined (every writer either calls {@link Ui#checkUiThread()} itself or runs inside
     * a tree mutation that already did), so a plain {@code long} suffices: no volatile, no
     * atomics. Starts at 1 so a fresh widget's {@code resolvedEpoch == 0} is always stale.
     *
     * <p>Bumped by exactly five writers of a resolution input, each O(1):
     * {@link #setControlSize}, {@link #setInheritanceHost}, {@link #setSceneRecursively}
     * (the single funnel for {@code add}, {@code remove}, {@link Scene}'s constructor,
     * {@code pushOverlay} and {@code removeOverlay}), {@link Scene#setControlSize} and
     * {@link ControlSize#setProcessDefault}. Worst case is a degradation (reads fall back
     * to the parent walk), never a wrong answer, which is why a global counter is preferred
     * over precise subtree invalidation.
     */
    private static long controlSizeEpoch = 1;

    /**
     * The step this widget declares for itself and its subtree; {@code null} = inherit.
     * <b>Never resolved in a constructor</b> (see {@link ControlSize}), because
     * {@link #add} assigns the parent after the child is fully built and there is no
     * reparent hook to correct a captured value.
     */
    private ControlSize declaredControlSize;

    /**
     * Logical parent for an out-of-tree root (a {@link Scene} root, an overlay). Shared by every
     * inherited axis: a link means "this parentless panel belongs to that widget", which is not a
     * fact about size or about direction, and a second link that could name a different widget
     * would be a bug with no honest resolution.
     */
    private Widget<?> inheritanceHost;

    /** Memo; valid iff {@code resolvedEpoch == controlSizeEpoch}. */
    private ControlSize resolvedControlSize;
    private long resolvedEpoch;

    /**
     * The resolved axes {@link #lastSize} was measured under: one value, not a field per
     * axis, which is the move the direction axis's own doc reserved for the first time a
     * third axis wanted into {@link #measure}'s key. The locale is that third axis (a keyed
     * string resolves to different text, so a subtree in another language genuinely
     * measures differently); allocated only when a measure actually runs, compared
     * field-by-field so a cache hit allocates nothing.
     */
    private MeasuredAxes measuredAxes;

    /** See {@link #measuredAxes}. */
    private record MeasuredAxes(ControlSize size, LayoutDirection direction, Locale locale) {
    }

    /** Invalidates every memo in the process. O(1). Package-private: the five writers only. */
    static void bumpControlSizeEpoch() {
        controlSizeEpoch++;
    }

    // --------------------------------------------------- layout direction axis
    // The same shape as the size axis above, deliberately: read LayoutDirection's
    // resolution contract before touching any of this, and keep the two apart.

    /**
     * Global validity stamp for every widget's {@link #layoutDirection()} memo, and a
     * <b>separate counter</b> from {@link #controlSizeEpoch}.
     *
     * <p><b>The separation buys cost, not correctness</b>, and it is worth being exact about
     * that because it is easy to overclaim. Merging the two counters would still give every
     * right answer: a memo is a pure function of its inputs, so a spurious bump only forces a
     * re-resolution that arrives at the same value, and {@link #measure}'s key compares resolved
     * <em>values</em> rather than epochs, so an unchanged axis still hits its size cache. What
     * merging would cost is the re-resolution itself — every widget in the process walking one
     * link on the next read of an axis that did not move — and the ability to say which axis a
     * re-resolution was for. Two counters are two {@code long}s and one increment; that is a
     * cheap price for not paying the other one.
     *
     * <p>UI-thread confined and starting at 1, for the reasons given on the size epoch. Bumped
     * by exactly five writers of a resolution input, each O(1): {@link #setLayoutDirection},
     * {@link #setInheritanceHost}, {@link #setSceneRecursively}, {@link Scene#setLayoutDirection}
     * and {@link LayoutDirection#setProcessDefault}.
     */
    private static long layoutDirectionEpoch = 1;

    /**
     * The direction this widget declares for itself and its subtree; {@code null} = inherit.
     * <b>Never resolved in a constructor</b> (see {@link LayoutDirection}), for the reason a
     * declared step is not: {@link #add} assigns the parent after the child is fully built.
     */
    private LayoutDirection declaredLayoutDirection;

    /** Memo; valid iff {@code resolvedDirectionEpoch == layoutDirectionEpoch}. */
    private LayoutDirection resolvedLayoutDirection;
    private long resolvedDirectionEpoch;

    /** Invalidates every direction memo in the process. O(1). Package-private: the writers only. */
    static void bumpLayoutDirectionEpoch() {
        layoutDirectionEpoch++;
    }

    // ------------------------------------------------------------- locale axis
    // The third resolved axis, the same shape again on purpose: read the resolution
    // contract on Widget.locale() before touching any of this, and keep all three apart.

    /**
     * Global validity stamp for every widget's {@link #locale()} memo: its own counter,
     * for the cost reason the direction epoch is not the size epoch. Bumped by the four
     * tree-side writers of a resolution input, each O(1): {@link #setLocale},
     * {@link #setInheritanceHost}, {@link #setSceneRecursively} and
     * {@link Scene#setLocale}.
     *
     * <p>The chain's fifth input, the process locale, lives in {@link I18n} and cannot
     * bump a package-private counter here, so the memo is validated against <b>two</b>
     * stamps: this one and {@link I18n#epoch()}, which every process-locale switch
     * already moves. An i18n epoch bump that did not move the locale (a bundle
     * registration) forces a spurious re-resolution that arrives at the same value:
     * one link walked per widget per rare event, the price the direction axis's own
     * doc puts on a merged counter, paid here for not putting a cross-package hook on
     * the hot path of every {@code setLocale}.
     */
    private static long localeEpoch = 1;

    /**
     * The locale this widget declares for itself and its subtree; {@code null} = inherit.
     * <b>Never resolved in a constructor</b>, for the reason a declared step is not:
     * {@link #add} assigns the parent after the child is fully built.
     */
    private Locale declaredLocale;

    /** Memo; valid iff both stamps below are current. */
    private Locale resolvedLocale;
    private long resolvedLocaleEpoch;
    private long resolvedLocaleI18nEpoch;

    /** Invalidates every locale memo in the process. O(1). Package-private: the writers only. */
    static void bumpLocaleEpoch() {
        localeEpoch++;
    }

    // ------------------------------------------------------------------ tree

    /** The parent this widget was added to, or {@code null} while it is unattached. */
    public final @Nullable Widget<?> parent() {
        return parent;
    }

    /** The children, in paint and hit-test order: an unmodifiable view of live state. */
    public final List<Widget<?>> children() {
        return childrenView;
    }

    /**
     * Appends a child (UI thread only). Protected: a widget arranges children of its own, and only a
     * {@link limn.scene.layout.Container} takes them from outside.
     *
     * <p>A widget that is a scene's root, or an overlay on a scene's stack, is refused before
     * anything moves, here and on every path a widget takes a child through (a container's add, a
     * component's setter of its content): the scene that holds it would go on naming it as its own.
     * That scene lets go of it when it is taken off the stack ({@link Scene#removeOverlay}), when the
     * scene is given another root ({@link Scene#setRoot}), or when its window closes.
     *
     * @param child the child to append; never {@code null}
     * @throws NullPointerException     if {@code child} is {@code null}
     * @throws IllegalArgumentException if {@code child} already has a parent, or is an ancestor of
     *                                  this widget, a scene's root, or an overlay on a scene's stack
     */
    protected void add(Widget<?> child) {
        Ui.checkUiThread();
        insert(children.size(), child);
    }

    /**
     * Inserts a child at a position in {@link #children()} (UI thread only).
     *
     * <p>{@link #add(Widget)} appends, which is right for every container that builds its children
     * once and in the order they are meant to be read. It is wrong for one that mounts them on
     * demand from both ends: a virtualized list scrolling back up realizes the rows above its
     * anchor in descending order, and appending each would leave {@code children()} — which is
     * reading order and Tab order both — holding the order the rows happened to be realized in
     * rather than the order the data is in. Re-adding a child to move it is not the alternative:
     * {@link #remove} detaches the subtree, which revokes the focus, hover and press inside it.
     *
     * @param index where the child goes, in {@code [0, children().size()]}
     * @param child the child to insert; never {@code null}
     * @throws IndexOutOfBoundsException if {@code index} is outside that range
     * @throws NullPointerException      if {@code child} is {@code null}
     * @throws IllegalArgumentException  if {@code child} already has a parent, or is an ancestor of
     *                                   this widget, a scene's root, or an overlay on a scene's
     *                                   stack, as {@link #add(Widget)} says
     */
    protected void add(int index, Widget<?> child) {
        Ui.checkUiThread();
        Objects.checkIndex(index, children.size() + 1);
        insert(index, child);
    }

    /**
     * Moves a child to another position in {@link #children()} without taking it out of the tree
     * (UI thread only): what {@link #remove} and {@link #add(int, Widget)} would do in two steps,
     * without the detaching between them, so the focus, the hover and the press inside it stay
     * where they are. A tab dragged along its bar keeps the press that drags it.
     *
     * @param child a child of this widget
     * @param index where it goes, in {@code [0, children().size())}
     * @throws IllegalArgumentException  if {@code child} is not a child of this widget
     * @throws IndexOutOfBoundsException if {@code index} is outside that range
     */
    protected void moveChild(Widget<?> child, int index) {
        moveChild(child, index, Change.Origin.CODE);
    }

    /**
     * {@link #moveChild(Widget, int)}, announcing the move with who asked for it: a container
     * whose user moved a child says so in the one {@code CHILDREN} change the move makes, which
     * then reaches its handler as a user's change does.
     *
     * @param child  a child of this widget
     * @param index  where it goes, in {@code [0, children().size())}
     * @param origin who asked for the move
     * @throws IllegalArgumentException  if {@code child} is not a child of this widget
     * @throws IndexOutOfBoundsException if {@code index} is outside that range
     */
    protected void moveChild(Widget<?> child, int index, Change.Origin origin) {
        Ui.checkUiThread();
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(child, "child");
        if (child.parent != this) {
            throw new IllegalArgumentException("not a child of this widget");
        }
        Objects.checkIndex(index, children.size());
        int from = children.indexOf(child);
        if (from == index) {
            return;
        }
        children.remove(from);
        children.add(index, child);
        // The children trade places inside a box that keeps its size: a widget that clips them
        // lays out alone, and the scene falls back to a full pass by itself if the size moved.
        if (clipsChildren()) {
            markNeedsContainedLayout();
        } else {
            markNeedsLayout();
        }
        notifyChange(Change.of(Change.Aspect.CHILDREN, origin));
    }

    /** The one place a child joins the tree; both {@code add} overloads end here. */
    private void insert(int index, Widget<?> child) {
        Objects.requireNonNull(child, "child");
        Scene.refuseParented(child, "a child in a container"); // as a push and a new scene refuse it
        Scene.refuseAnotherScenesLayer(child, null, "a child in a container"); // before anything moves
        for (Widget<?> ancestor = this; ancestor != null; ancestor = ancestor.parent) {
            if (ancestor == child) {
                throw new IllegalArgumentException("cycle: child is an ancestor of this widget");
            }
        }
        children.add(index, child);
        child.parent = this;
        List<Runnable> settled = new ArrayList<>(0); // no array until a leaving settles something
        Throwable failed = null;
        try {
            // A popup hung in a child coming from another scene (one a popup's handler moved while
            // that scene removed it) closes as it leaves that one, and what its handler throws
            // waits for the join to be complete and announced.
            child.setSceneRecursively(scene, settled);
        } catch (RuntimeException | Error error) {
            failed = HandlerFailures.add(null, error);
        }
        try {
            childrenChanged();
            // Structure is announced on the parent, from the one funnel every child joins
            // through, so a watcher of a tree hears a mount as it happens rather than by
            // diffing child lists.
            notifyChange(Change.of(Change.Aspect.CHILDREN, Change.Origin.CODE));
        } catch (RuntimeException | Error error) {
            failed = HandlerFailures.add(failed, error);
        }
        runSettled(settled); // a watcher that throws must not drop what the leaving settled
        HandlerFailures.rethrow(failed);
    }

    /**
     * Takes {@code child} out of this widget's children and leaves it in its scene, telling
     * nothing: for a child about to be adopted by a container outside any scene, whose add then
     * walks it out of this one as it walks out a scene's root, the scene's focus record left for
     * the move to carry. Only {@link Scene#letGoOfRoot(Widget)} calls it.
     */
    final void releaseMovingChild(Widget<?> child) {
        if (children.remove(child)) {
            child.parent = null;
            childrenChanged();
        }
    }

    /** Removes a child (UI thread only); protected for the reason {@link #add(Widget)} is. */
    protected void remove(Widget<?> child) {
        remove(child, Change.Origin.CODE);
    }

    /**
     * {@link #remove(Widget)}, announcing the removal with who asked for it: a container whose
     * user closed a child says so in the one {@code CHILDREN} change the removal makes.
     *
     * @param child  the child to take out; nothing happens for one that is not a child
     * @param origin who asked for it
     */
    protected void remove(Widget<?> child, Change.Origin origin) {
        Ui.checkUiThread();
        Objects.requireNonNull(origin, "origin");
        if (children.remove(child)) {
            child.parent = null;
            List<Runnable> settled = new ArrayList<>(0); // no array until a leaving settles something
            Throwable failed = null;
            try {
                child.setSceneRecursively(null, settled);
            } catch (RuntimeException | Error error) {
                failed = HandlerFailures.add(null, error); // a popup's handler: the removal still completes
            }
            // Each step in a try of its own: a throw from the focus handlers must not keep the
            // parent from being laid out again or the removal from being announced.
            try {
                // Not for a child a popup's handler put back into this scene meanwhile: the focus
                // it gave a button in it, and the pointer over it, are where it left them. Put back
                // means in a parent again: a child whose own onDetached threw keeps its scene too.
                if (scene != null && (child.parent == null || child.scene() != scene)) {
                    scene.onWidgetDetached(child); // runs the application's focus and pointer handlers
                }
            } catch (RuntimeException | Error error) {
                failed = HandlerFailures.add(failed, error); // rides along, and never hides the first
            }
            try {
                childrenChanged();
                notifyChange(Change.of(Change.Aspect.CHILDREN, origin));
            } catch (RuntimeException | Error error) {
                failed = HandlerFailures.add(failed, error);
            }
            runSettled(settled); // a handler that throws must not drop what the leaving settled
            HandlerFailures.rethrow(failed);
        }
    }

    /**
     * A child joined or left: the layout this asks for. A widget that clips its children lays out
     * alone, as {@link #moveChild(Widget, int, Change.Origin)} does, and the scene falls back to a
     * full pass by itself when the widget's size came out different; a list whose filter unmounts
     * every row and shows its empty content then repaints the list and not the window.
     */
    private void childrenChanged() {
        if (clipsChildren()) {
            markNeedsContainedLayout();
        } else {
            markNeedsLayout();
        }
    }

    /**
     * The single funnel through which a subtree's scene is written: {@link #add},
     * {@link #remove}, {@link Scene}'s constructor, {@code Scene.pushOverlay} and
     * {@code Scene.removeOverlay}. Bumps every inherited axis's epoch once, up front:
     * {@code pushOverlay}/{@code removeOverlay} move a whole <b>parentless</b> subtree
     * between scenes without touching any parent field, so a widget that resolved and
     * memoized before being pushed into a scene with a different default would otherwise
     * keep a stale answer forever. Bumping here rather than in {@code add}/{@code remove}
     * is what makes the memo provably exact rather than hopefully exact.
     *
     * <p>A fade or a motion of a container that leaves its scene settles during the walk, while
     * {@link #scene()} still answers the scene being left, and what it runs at its end, its
     * {@code onArrive} and a flip's swap, is handed back to the caller, which runs it with
     * {@link #runSettled} once its own work is done: the focus given back, the parent laid out
     * again, the change announced. Run in the middle of the walk, a fade asked for there found the
     * old scene and was stepped by its frames; run before the caller's work, a throw cut that work
     * short, and a callback that put the container back and focused it lost the focus to it.
     *
     * <p>A popup hung from a widget of the subtree closes before the walk, and what its handlers
     * throw is thrown once the walk is complete, with what the walk threw added to it: the caller
     * holds it, finishes its own work and runs {@code settled}, so a throwing {@code onClose} drops
     * no fade's arrival, and rethrows it after. A {@link VirtualMachineError} is not held: it
     * leaves the caller at once, and nothing of {@code settled} runs after it. A handler that
     * moved the subtree again meanwhile (put back into a column it is being removed from, taken
     * out of the one adopting it, pushed as another window's overlay or made a new scene's root) is
     * followed: once the walk is over, the subtree joins or leaves again so that its scene is the
     * one its place in the tree says, and a move the handler already walked into a third scene is
     * not walked over.
     *
     * <p>A subtree that goes straight from one scene into another (one a popup's handler moves
     * while the first scene removes it; a scene's root or overlay is refused by every funnel
     * before it gets here) leaves the first, every {@link #onDetached()} told while
     * {@link #scene()} still answers it, and then joins the second, as a removal and an add would
     * tell it.
     *
     * @param newScene the scene the subtree joins, or null when it leaves every scene
     * @param settled  where what the leavings settled is added, for {@link #runSettled}
     */
    final void setSceneRecursively(@Nullable Scene newScene, List<Runnable> settled) {
        Scene leaving = scene;
        Throwable failed = null;
        int closed = 0;
        if (leaving != null && leaving != newScene) {
            // A popup hung from a widget in this subtree goes first, while the subtree still
            // answers the scene it is leaving: a popover's panel would otherwise stay over the
            // window hanging from nothing, holding its keyboard and every press. What its handlers
            // throw waits for the move to be complete.
            closed = leaving.popupsClosed();
            failed = leaving.anchorsLeaving(this);
            closed = leaving.popupsClosed() - closed;
        }
        bumpControlSizeEpoch();
        bumpLayoutDirectionEpoch();
        bumpLocaleEpoch();
        if (newScene != null) {
            newScene.joinStarted(); // a focus asked for from an onAttached waits for the join's end
        }
        boolean whole = false;
        try {
            failed = walkAndFollow(leaving, newScene, closed, failed, settled);
            whole = true;
        } finally {
            if (newScene != null && !whole) {
                newScene.joinEnded(false, null);
            }
        }
        if (newScene != null) {
            failed = newScene.joinEnded(true, failed);
        }
        HandlerFailures.rethrow(failed);
    }

    /**
     * The walk of {@link #setSceneRecursively}, and the join or leave again that follows a handler
     * that moved the subtree meanwhile.
     *
     * @return {@code failed}, with what the walk and the second walk threw added to it
     */
    private @Nullable Throwable walkAndFollow(@Nullable Scene leaving, @Nullable Scene newScene, int closed,
                                              @Nullable Throwable failed, List<Runnable> settled) {
        Scene from = scene;
        if (closed > 0 && from != leaving) {
            // A handler of those popups has already moved the subtree through a funnel of its own,
            // pushed it as another window's overlay or made it a new scene's root, say: the scene
            // the caller passed in is stale, and walking to it would undo that move, leaving the
            // widget that scene's overlay or root with no scene. Only the check below runs.
        } else if (from != null && newScene != null && from != newScene) {
            // Straight from one scene into another (a window's root adopted by another window, an
            // overlay pushed into a second one): a leave, then a join, as a removal and an add are.
            // Walked in one pass, no widget was told either, and what one registered in the first
            // scene, or a GPU resource of the first window's, stayed there.
            try {
                setSceneRecursivelyInternal(null, settled);
            } catch (RuntimeException | Error walk) {
                failed = HandlerFailures.add(failed, walk);
            }
        }
        if (closed == 0 || from == leaving) {
            try {
                setSceneRecursivelyInternal(newScene, settled);
            } catch (RuntimeException | Error walk) {
                failed = HandlerFailures.add(failed, walk); // what was settled before it stays in the list
            }
        }
        if (closed > 0) {
            // A handler of those popups ran after the caller had already moved the subtree, and may
            // have moved it again (put a card being removed back into a column, or taken one being
            // adopted out again), while the walk went on with the scene the caller passed in. The
            // subtree follows where it now is: left in a column with no scene, it took clicks but
            // no popup ever opened from it again, and nothing it registered as it joined was.
            Scene home = homeScene(leaving, newScene);
            if (home != scene) {
                try {
                    setSceneRecursively(home, settled);
                } catch (RuntimeException | Error again) {
                    failed = HandlerFailures.add(failed, again);
                }
            }
        }
        return failed;
    }

    /**
     * The scene this subtree belongs in by its place in the tree: its parent's, or, parentless,
     * the scene it is the root or an overlay of, among the one a handler moved it into and the two
     * the move went between.
     */
    private @Nullable Scene homeScene(Scene leaving, @Nullable Scene joining) {
        if (parent != null) {
            return parent.scene;
        }
        if (scene != null && (scene.root() == this || scene.holdsAsLayer(this))) {
            return scene;
        }
        if (joining != null && (joining.root() == this || joining.holdsAsLayer(this))) {
            return joining;
        }
        return leaving.holdsAsLayer(this) ? leaving : null;
    }

    /**
     * Runs what a walk's leavings settled, each once and in order, at the end of the change that
     * walked: a callback that throws is logged and reported as a ticker's throw is, and neither
     * stops the others nor reaches the caller of the change, which has already happened. A
     * {@link VirtualMachineError} is not contained: it leaves at once, and the rest of the list
     * does not run.
     *
     * @param settled what {@link #setSceneRecursively} collected; nothing for null or empty
     */
    static void runSettled(@Nullable List<Runnable> settled) {
        if (settled == null) {
            return;
        }
        for (int i = 0; i < settled.size(); i++) {
            try {
                settled.get(i).run();
            } catch (VirtualMachineError fatal) {
                throw fatal; // not contained: no more of the list runs
            } catch (Throwable error) {
                LOG.log(System.Logger.Level.ERROR, "what a fade or a motion runs at its end threw as its "
                        + "container left its scene; the change went on", error);
                limn.backend.Crashes.report(CrashPhase.TICKER, error);
            }
        }
    }

    private void setSceneRecursivelyInternal(Scene newScene, List<Runnable> settled) {
        Scene old = this.scene;
        // Attach fires top-down (this before children) so a parent's onAttached
        // sees itself in a scene; detach fires bottom-up (children before this).
        boolean attaching = old == null && newScene != null;
        boolean detaching = old != null && newScene == null;
        if (old != null && newScene != old && opacityGroup != null) {
            // While scene() still answers the one it is leaving; what it runs, after the walk.
            opacityGroup.settleOnLeaving(settled);
        }
        if (old != null && newScene != old && transformGroup != null) {
            transformGroup.settleOnLeaving(settled); // likewise; its matrix may come to rest here
        }
        if (childTransform != null && newScene != old) {
            // The scene keeps the widgets that draw their children moved, for the hit test's
            // rule on letting the pointer through an ancestor's box to them.
            if (old != null) {
                old.removeTransformed(this);
            }
            if (newScene != null) {
                newScene.addTransformed(this);
            }
        }
        if (!detaching) {
            this.scene = newScene;
        }
        if (attaching) {
            if (paintsFromBackdrop()) {
                newScene.addBackdropDependant(this);
            }
            onAttached();
        }
        // Indexed and growth- AND shrink-tolerant: a lifecycle hook may legally
        // add or remove siblings (lazy adorners, self-removing children); an
        // iterator would throw ConcurrentModification, and a plain i++ after a
        // removal at or before i would skip the sibling that shifted into slot i.
        for (int i = 0; i < children.size(); ) {
            Widget<?> child = children.get(i);
            child.setSceneRecursivelyInternal(newScene, settled);
            if (i < children.size() && children.get(i) == child) {
                i++;
            }
        }
        if (detaching) {
            // The field is cleared AFTER the hook, so a widget being removed can
            // still answer "which scene am I leaving?" (the one thing it needs in
            // order to hand a GPU resource to Scene.disposeLater, or to retire a
            // ticker). Clearing first (which this used to do) forced every such
            // widget to mirror the scene into a field of its own during onAttached
            // and remember to null it again; two widgets in this repo alone had
            // grown that field, which is a design saying it got the order wrong.
            onDetached();
            if (iconClocks != null) {
                iconClocks.stop();
            }
            if (paintsFromBackdrop() && old != null) {
                old.removeBackdropDependant(this);
            }
            this.scene = null;
            // The funnel's epoch bump ran BEFORE the hook, so a memo resolved inside
            // onDetached — legal there, and answered from the scene being left — is
            // stamped current and nothing later says otherwise: the widget would keep
            // the left scene's answer for as long as no global input moved. Zero is
            // the stamp that is never current, on any axis, by the fields' own
            // contract.
            resolvedEpoch = 0;
            resolvedDirectionEpoch = 0;
            resolvedLocaleEpoch = 0;
        }
    }

    /**
     * Called when this widget enters a scene (attached to the tree). {@link #scene()}
     * is the scene it just joined. Fires top-down, so a parent runs before its
     * children. Default no-op.
     */
    protected void onAttached() {
    }

    /**
     * Called when this widget leaves the scene: detached from the tree, moved into another scene
     * (told this before the {@link #onAttached} of the scene it joins), or still in it when the
     * scene's window closes, which detaches every widget the scene has. What was taken in
     * {@link #onAttached} from something that outlives the window (a listener's place in a list
     * of the process's, a resource of the system's) is given back here.
     *
     * <p>{@link #scene()} still answers <b>the scene being left</b>, and becomes
     * {@code null} once this returns, so releasing something the scene owns needs
     * no field of your own to remember it by. Fires bottom-up, so children run
     * before their parent, and every one of them can still reach the scene.
     *
     * <p>Release resources here, but GPU resources must be handed to
     * {@link Scene#disposeLater} (disposal needs the owning GL context, which is
     * only current inside a frame). Not called on {@link #setVisible(boolean)}.
     * Default no-op.
     */
    protected void onDetached() {
    }

    /** The scene this widget belongs to, or {@code null} until it is added to one. */
    public final @Nullable Scene scene() {
        return scene;
    }

    /**
     * The nanosecond clock this widget's scene animates on, or the wall clock while it belongs to
     * no scene.
     *
     * <p>For a widget that keeps a timer of its own -- a hold before a fade, a delay before a
     * reveal -- and would otherwise read {@code System.nanoTime()} directly. A scene's clock is
     * injectable precisely so a test can move time by decree instead of waiting for it, and a
     * timer read off the wall clock is the one part of such a widget that injection would not
     * reach: it expires on its own schedule, in the middle of whatever a test was measuring.
     *
     * @return nanoseconds on the scene's clock, comparable only with other readings of it
     */
    protected final long sceneNanos() {
        return scene != null ? scene.nanoTime() : System.nanoTime();
    }

    // ---------------------------------------------------------------- bounds

    /**
     * Where layout put this widget's left edge, in its parent's space: the layout position, before
     * anything an ancestor draws its children through. For where the widget is in the scene, ask
     * {@link #localToScene(float, float)} or {@link #localToSceneBounds}.
     *
     * @return x in parent coordinates
     */
    public final float x() {
        return x;
    }

    /**
     * Where layout put this widget's top edge, in its parent's space; see {@link #x()}.
     *
     * @return y in parent coordinates
     */
    public final float y() {
        return y;
    }

    /** Laid-out width in logical points; {@code 0} until the first layout pass. */
    public final float width() {
        return width;
    }

    /** Laid-out height in logical points; {@code 0} until the first layout pass. */
    public final float height() {
        return height;
    }

    // The conversions take and give whole points, never one axis: once an ancestor may draw its
    // children turned, a local x depends on the scene's x and y both, and a per-axis signature
    // could not answer it whatever its body did (ADR 072 §3.3). The public forms allocate the
    // record they return (sceneToLocal and localToSceneBounds a small array besides, which the
    // walk from the root and the clipped bounds need); the scene's own paths use the
    // package-private forms below, which write into the caller's array, because an idle window
    // must not allocate.

    /**
     * Where a point of this widget's space lies in the scene: the widget's own offsets and each
     * ancestor's, summed to the scene's root, through anything an ancestor draws its children
     * through on the way.
     *
     * <p>The middle of a widget, where a click on it lands, is
     * {@code widget.localToScene(widget.width() / 2, widget.height() / 2)}. A point that cannot be
     * seen because it lies behind the eye answers {@code (NaN, NaN)}.
     *
     * @param x a point's x in this widget's space
     * @param y a point's y in this widget's space
     * @return the point in the scene's space
     */
    public final Vec2 localToScene(float x, float y) {
        // The walk of the array form below, kept in two locals so that the record is the one
        // allocation: a widget's paint asks this to put a mark on the pixel grid.
        float px = x;
        float py = y;
        for (Widget<?> w = this; w != null; w = w.parent) {
            px += w.x;
            py += w.y;
            Widget<?> parent = w.parent;
            if (parent != null && parent.childTransform != null) {
                float mx = parent.childTransform.mapX(px, py);
                py = parent.childTransform.mapY(px, py);
                px = mx;
            }
        }
        return new Vec2(px, py);
    }

    /**
     * Where a point of the scene lies in this widget's space: what a widget does with a pointer
     * event's position, which is the scene's, to know where in itself the pointer is.
     *
     * <p>Answers {@code (NaN, NaN)} for a scene point that falls on no point of this widget's
     * plane: one an ancestor draws the widget turned edge-on at, or collapsed, or one that would
     * lie behind the eye. {@code NaN} fails every comparison, so the usual test
     * {@code p.x() >= 0 && p.x() < width()} already counts such a point outside the widget.
     * The point of a {@code DRAG} or a {@code RELEASE} the widget receives while it holds the
     * pointer is not one of these: the scene withholds a drag that has left the widget's plane
     * and releases it at the last point it had there, so a drag handler computes with finite
     * numbers and needs no guard of its own, but for a release on a widget of which nothing can be
     * seen, its plane exactly edge-on or its whole box behind the eye, which has no point to give
     * (see {@link limn.scene.event.MouseEvent}).
     *
     * @param sceneX a point's x in the scene
     * @param sceneY a point's y in the scene
     * @return the point in this widget's space, or {@code (NaN, NaN)}
     */
    public final Vec2 sceneToLocal(float sceneX, float sceneY) {
        float[] out = new float[2];
        sceneToLocal(sceneX, sceneY, out);
        return new Vec2(out[0], out[1]);
    }

    /**
     * The rectangle, in the scene, that a rectangle of this widget's space covers: its bounds
     * there, as an axis-aligned box, which is the rectangle itself moved when nothing above turns
     * it. What a popup is anchored to, what a drag image starts from and what the accessible tree
     * publishes; the widget's own box in the scene is
     * {@code widget.localToSceneBounds(0, 0, widget.width(), widget.height())}.
     *
     * <p>The part of the rectangle that would lie behind the eye is cut away before the bounds
     * are taken; a rectangle wholly behind it answers a rectangle of no size at {@code NaN}.
     *
     * @param x      the rectangle's left, in this widget's space
     * @param y      its top
     * @param width  its width
     * @param height its height
     * @return its bounds in the scene
     */
    public final Rect localToSceneBounds(float x, float y, float width, float height) {
        float[] out = new float[4];
        localToSceneBounds(x, y, x + width, y + height, out);
        if (Float.isNaN(out[0])) {
            return new Rect(Float.NaN, Float.NaN, 0, 0);
        }
        return new Rect(out[0], out[1], out[2] - out[0], out[3] - out[1]);
    }

    /**
     * {@link #localToScene(float, float)} into {@code out[0..1]}, allocating nothing.
     *
     * @param x   a point's x in this widget's space
     * @param y   a point's y in this widget's space
     * @param out two floats to fill with the point in the scene
     */
    final void localToScene(float x, float y, float[] out) {
        out[0] = x;
        out[1] = y;
        for (Widget<?> w = this; w != null; w = w.parent) {
            out[0] += w.x;
            out[1] += w.y;
            // Into the parent's drawing: through the matrix it draws its children with, if any.
            Widget<?> parent = w.parent;
            if (parent != null && parent.childTransform != null) {
                parent.childTransform.map(out[0], out[1], out);
            }
        }
    }

    /**
     * {@link #sceneToLocal(float, float)} into {@code out[0..1]}, allocating nothing.
     *
     * <p>From the root down, since a parent's matrix is undone on a point in its own space: the
     * walk recurses to the root first, which is as deep as the tree and allocates nothing.
     *
     * @param sceneX a point's x in the scene
     * @param sceneY a point's y in the scene
     * @param out    two floats to fill with the point in this widget's space
     */
    final void sceneToLocal(float sceneX, float sceneY, float[] out) {
        Widget<?> parent = this.parent;
        if (parent == null) {
            out[0] = sceneX;
            out[1] = sceneY;
        } else {
            parent.sceneToLocal(sceneX, sceneY, out);
            if (parent.childTransform != null) {
                parent.childTransform.unmap(out[0], out[1], out);
            }
        }
        out[0] -= x;
        out[1] -= y;
    }

    /**
     * The bounds in the scene of the rectangle {@code (x0, y0)} to {@code (x1, y1)} of this
     * widget's space, into {@code out} as {@code x0, y0, x1, y1}, allocating nothing; all four
     * {@code NaN} when no part of it is in front of the eye.
     *
     * <p>Under a matrix the bounds of the projected rectangle are taken at each level, so a
     * rectangle under two rotations is answered by the bounds of its bounds: never smaller than
     * what is drawn, which is what a popup's anchor, a damage or a cull needs.
     *
     * @param x0  the rectangle's left, in this widget's space
     * @param y0  its top
     * @param x1  its right
     * @param y1  its bottom
     * @param out four floats to fill
     */
    final void localToSceneBounds(float x0, float y0, float x1, float y1, float[] out) {
        out[0] = Math.min(x0, x1);
        out[1] = Math.min(y0, y1);
        out[2] = Math.max(x0, x1);
        out[3] = Math.max(y0, y1);
        for (Widget<?> w = this; w != null; w = w.parent) {
            out[0] += w.x;
            out[1] += w.y;
            out[2] += w.x;
            out[3] += w.y;
            Widget<?> parent = w.parent;
            if (parent != null && parent.childTransform != null) {
                parent.childTransform.bounds(out[0], out[1], out[2], out[3], out);
                if (Float.isNaN(out[0])) {
                    return; // nothing of it in front of the eye, at any level above either
                }
            }
        }
    }

    /**
     * Asks every {@link Scrollable} ancestor, innermost first, to scroll this
     * widget's bounds into view (each is handed the bounds in its own local
     * coordinates, re-read after inner scrolls so nested scrollables compose).
     * A no-op when everything is already visible. The {@link Scene} calls this
     * on focus changes, so keyboard traversal reveals the focused widget.
     *
     * <p><b>The bounds are grown by {@link #paintOutset()} first</b>, because the
     * bounds are not what has to be visible. A focus ring is drawn outside the box
     * it belongs to — {@code Strokes.FOCUS_RING_OUTSET} is 3 points for a Button,
     * and the ring is the whole reason the widget is being revealed. Revealing the
     * bare bounds parks the widget flush against the viewport's clip, which is
     * exactly where the ring is chopped: the reveal reported success and the reader
     * could not see what was focused.
     *
     * <p>Nothing opts in and nothing is configured. Every widget already declares
     * how far it paints, for partial rendering, and a widget that paints nothing
     * outside its box returns 0 and reveals exactly as it did before. A viewport
     * too small to hold bounds-plus-outset aligns the near edge, the same rule
     * {@link Scrollable#revealRect} already applies to any oversize rectangle.
     */
    public final void revealInView() {
        // A container that only draws its child, faded or moved, is revealed as the child would be.
        float outset = opacityGroup != null || transformGroup != null ? paintReach() : declaredOutset();
        revealInView(-outset, -outset, width + 2 * outset, height + 2 * outset);
    }

    /**
     * Reveals one rectangle of this widget's own content, in this widget's coordinates, through
     * every scrolling ancestor — what {@link #revealInView()} does for the whole widget.
     *
     * <p>For a widget whose parts are not widgets: a calendar's day cell, a table's row, a chart's
     * point. Such a part has no box of its own to reveal and no {@code paintOutset()} of its own to
     * grow by, so <b>the rectangle is taken as given</b>, and a caller that draws outside it passes
     * the larger rectangle rather than relying on an inflation this method cannot know the size of.
     * Added on 2026-09-17, when a reader's {@code SCROLL_INTO_VIEW} on a day cell had to move the
     * scroll view the calendar sits in and the whole-widget reveal would have scrolled the
     * calendar's own edge into view instead.
     *
     * @param rectX      the rectangle's left, in this widget's coordinates
     * @param rectY      the rectangle's top, in this widget's coordinates
     * @param rectWidth  its width
     * @param rectHeight its height
     */
    public final void revealInView(float rectX, float rectY, float rectWidth, float rectHeight) {
        for (Widget<?> ancestor = parent; ancestor != null; ancestor = ancestor.parent) {
            if (ancestor instanceof Scrollable scrollable) {
                // Where the ancestor draws the rectangle, through any matrix on the way: a field in
                // a scaled card is revealed at the size and the place it is drawn.
                float[] r = REVEAL_SCRATCH;
                r[0] = rectX;
                r[1] = rectY;
                r[2] = rectX + rectWidth;
                r[3] = rectY + rectHeight;
                for (Widget<?> w = this; w != ancestor; w = w.parent) {
                    r[0] += w.x;
                    r[1] += w.y;
                    r[2] += w.x;
                    r[3] += w.y;
                    ChildTransform through = w.parent.childTransform;
                    if (through != null) {
                        through.bounds(r[0], r[1], r[2], r[3], r);
                    }
                }
                if (Float.isNaN(r[0])) {
                    continue; // nothing of it in front of the eye: nothing to scroll to
                }
                scrollable.revealRect(r[0], r[1], r[2] - r[0], r[3] - r[1]);
            }
        }
    }

    /** The rectangle {@link #revealInView(float, float, float, float)} carries up; the UI thread's. */
    private static final float[] REVEAL_SCRATCH = new float[4];

    // ----------------------------------------------------------------- flags

    /**
     * Whether this widget is drawn in its scene: in one, visible with every ancestor, and not drawn
     * as nothing by a transform above it ({@link #drawsNoChildren()}). {@link #isShowing()} without
     * its clipping, for a popup deciding whether it can hang from a widget scrolled out of view or
     * not laid out yet, and for a list deciding whether its load is seen.
     */
    final boolean isDrawnInScene() {
        for (Widget<?> w = this; w != null; w = w.parent) {
            if (!w.visible || w.elsewhere || (w.parent != null && w.parent.drawsNoChildren())) {
                return false;
            }
        }
        return scene != null;
    }

    /** This widget's own visibility flag; see {@link #isShowing()} for whether it is on screen. */
    public final boolean isVisible() {
        return visible && !elsewhere;
    }

    /**
     * Whether this widget is drawn by every container above it, as well as visible through them.
     *
     * <p>A {@link limn.scene.layout.Transform} that draws its child as nothing, a back face
     * turned to the viewer while it hides back faces, a scale of 0 on either axis, a plane seen
     * exactly edge-on, leaves everything inside not showing, and out of reach as a hidden
     * container leaves it: out of the Tab order, an access letter's and the pointer's reach, the
     * focus, the hover and a press taken out of it as the change is made, and published to
     * assistive technologies as hidden. Nothing of it is changed: it is showing again, and in reach,
     * as soon as the face turns back or the scale returns; the focus it lost is not given back.
     *
     * @return whether this widget is actually on screen: attached to a scene,
     *         visible together with every ancestor (unlike {@link #isVisible()},
     *         which reflects only this widget's own flag), drawn by every
     *         transform above it, and not scrolled fully out of an ancestor
     *         that {@linkplain #clipsChildren() clips} (a scroll viewport), nor
     *         drawn wholly behind the eye or outside such an ancestor by a
     *         transform. Animations use this to pause while their
     *         widget is inside a hidden container (an unselected tab) or
     *         clipped out of view; without it, a progress bar scrolled away
     *         would keep ticking the frame loop at full rate while painting
     *         nothing. The repaint that reveals the widget re-arms them (the
     *         established re-arm-on-paint pattern).
     */
    public final boolean isShowing() {
        for (Widget<?> w = this; w != null; w = w.parent) {
            if (!w.visible || w.elsewhere) {
                return false;
            }
        }
        if (scene == null) {
            return false;
        }
        // Clip walk: intersect these bounds with every clipping ancestor's clip rectangle, which
        // is its box unless it says otherwise for the child the walk came up through.
        float x0 = 0;
        float y0 = 0;
        float x1 = width;
        float y1 = height;
        Widget<?> below = null;
        for (Widget<?> node = this; node != null; below = node, node = node.parent) {
            if (node != this && node.clipsChildren()) {
                float cx = node.clipX(below);
                float cy = node.clipY(below);
                x0 = Math.max(x0, cx);
                y0 = Math.max(y0, cy);
                x1 = Math.min(x1, cx + node.clipWidth(below));
                y1 = Math.min(y1, cy + node.clipHeight(below));
                if (x1 <= x0 || y1 <= y0) {
                    return false; // fully clipped away
                }
            }
            x0 += node.x;
            y0 += node.y;
            x1 += node.x;
            y1 += node.y;
            // And where the parent draws it: through the matrix it draws its children with.
            ChildTransform through = node.parent != null ? node.parent.childTransform : null;
            if (through != null) {
                if (through.drawsNothing) {
                    return false; // drawn as a line or a point: nothing of it shows
                }
                float[] b = SHOWING_SCRATCH;
                through.bounds(x0, y0, x1, y1, b);
                if (Float.isNaN(b[0])) {
                    return false; // behind the eye
                }
                x0 = b[0];
                y0 = b[1];
                x1 = b[2];
                y1 = b[3];
            }
        }
        return true;
    }

    /** The rectangle {@link #isShowing()} and {@link #showingClip} carry through a matrix. */
    private static final float[] SHOWING_SCRATCH = new float[4];

    /**
     * The rectangle, in scene coordinates, that this widget's
     * {@linkplain #clipsChildren() clipping} ancestors leave of it: the intersection of every
     * clipping ancestor's clip rectangle for the child the walk came up through, which is exactly
     * what {@link #isShowing()} tests this widget's own box against. The accessible walk narrows a
     * synthetic child by it: a row a calendar draws below the fold of the scroll pane it sits in is
     * no more on screen than a widget child there would be, and until this the walk published every
     * synthetic child with its owner's showing bit, so the rows and cells beyond the pane said
     * {@code SHOWING} and the four invariants refused them.
     *
     * <p>Fills {@code out} with {@code x0, y0, x1, y1} and answers true only when some ancestor
     * clips; with no clipping ancestor nothing narrows and {@code out} is left alone, so a
     * synthetic child a widget places outside its own box (a popup's row, a chart's overflow) is
     * not touched by this and keeps the bit its owner gives it. Allocates nothing, because the
     * walk runs it once per widget of every accessible walk.
     *
     * @param out four floats to fill, in scene coordinates
     * @return whether an ancestor clips this widget at all
     */
    final boolean showingClip(float[] out) {
        boolean clipped = false;
        float x0 = Float.NEGATIVE_INFINITY;
        float y0 = Float.NEGATIVE_INFINITY;
        float x1 = Float.POSITIVE_INFINITY;
        float y1 = Float.POSITIVE_INFINITY;
        Widget<?> below = null;
        for (Widget<?> node = this; node != null; below = node, node = node.parent) {
            if (node != this && node.clipsChildren()) {
                float cx = node.clipX(below);
                float cy = node.clipY(below);
                x0 = Math.max(x0, cx);
                y0 = Math.max(y0, cy);
                x1 = Math.min(x1, cx + node.clipWidth(below));
                y1 = Math.min(y1, cy + node.clipHeight(below));
                clipped = true;
            }
            // Into the parent's coordinates, as isShowing does; the rectangle so far is in
            // node's own, and after this line in its parent's.
            x0 += node.x;
            y0 += node.y;
            x1 += node.x;
            y1 += node.y;
            ChildTransform through = node.parent != null ? node.parent.childTransform : null;
            if (through != null && clipped) {
                // Through the parent's matrix, as isShowing does; a rectangle no ancestor has cut
                // yet is the whole plane, and stays so.
                float[] b = SHOWING_SCRATCH;
                through.bounds(x0, y0, x1, y1, b);
                x0 = b[0];
                y0 = b[1];
                x1 = b[2];
                y1 = b[3];
            }
        }
        if (clipped) {
            out[0] = x0;
            out[1] = y0;
            out[2] = x1;
            out[3] = y1;
        }
        return clipped;
    }

    /**
     * Shows or hides this widget and its subtree, re-running layout so siblings take
     * the space back. Hiding revokes focus, hover and any press inside the subtree.
     * UI thread only.
     *
     * <p>Announces {@code VISIBLE}/{@code CODE}, and <b>after</b> the revocation's
     * {@code FOCUS}/{@code ADJUSTMENT} when hiding took the focus away: the settling order of
     * this record in the smallest case there is, with the call's own aspect last.
     *
     * <p>{@code final}, like the three setters beside it, because an override that forgot
     * {@code super} would silently reopen the hole this closes -- a widget whose visibility
     * changed and told nobody -- and because a subclass wanting to react to its own visibility
     * has {@link #observeChanges}.
     */
    public final W setVisible(boolean visible) {
        Ui.checkUiThread();
        if (this.visible != visible) {
            boolean shown = isVisible();
            if (shown && !visible && scene != null) {
                scene.damageLeaving(this); // while the branch is still drawn
            }
            this.visible = visible;
            Throwable failed = null;
            try {
                if (shown != isVisible()) {
                    presenceChanged();
                }
            } catch (RuntimeException | Error error) {
                failed = HandlerFailures.add(null, error); // a popup's handler: the change still completes
            }
            try {
                notifyChange(Change.of(Change.Aspect.VISIBLE, Change.Origin.CODE));
            } catch (RuntimeException | Error error) {
                failed = HandlerFailures.add(failed, error);
            }
            HandlerFailures.rethrow(failed);
        }
        return self();
    }

    /**
     * Takes this widget out of the scene's layout, painting and reading, or puts it back, for a
     * widget whose content something outside the scene is showing: a menu bar the system holds
     * in its own bar. While it is so, the widget is laid out as an invisible one is, with no box
     * and no gap beside it, and {@link #isVisible()} answers {@code false};
     * {@link #isVisibleByItsOwnFlag()} still says what {@link #setVisible} was told.
     *
     * <p>Not a change of the widget's own visibility, and announced as none. UI thread only.
     */
    protected final void setPresentedElsewhere(boolean value) {
        Ui.checkUiThread();
        if (elsewhere != value) {
            boolean shown = isVisible();
            if (shown && value && scene != null) {
                scene.damageLeaving(this);
            }
            elsewhere = value;
            if (shown != isVisible()) {
                presenceChanged();
            }
        }
    }

    /** Whether something outside the scene is showing this widget; read by the accessible walk. */
    final boolean isPresentedElsewhere() {
        return elsewhere;
    }

    /** @return what {@link #setVisible} was last told, whatever {@link #setPresentedElsewhere} says */
    protected final boolean isVisibleByItsOwnFlag() {
        return visible;
    }

    /** {@link #isVisible()} changed: the subtree leaves or rejoins the layout around it. */
    private void presenceChanged() {
        Throwable failed = null;
        if (!isVisible() && scene != null) {
            // A popup hung from a widget in this subtree goes with it, as when it leaves: hidden,
            // or on a page a tab strip put out of sight, it has nowhere to hang from and nowhere
            // to give the keyboard back to.
            failed = scene.anchorsLeaving(this);
            scene.onWidgetDetached(this); // revoke focus/hover/press in this subtree
        }
        // Every measure on the way up is stale, exactly as for markNeedsLayout(): whichever
        // pass lays this out -- the scene's narrow one or a full one it escalates to -- has
        // to re-measure from here. What differs is only what the scene is told.
        for (Widget<?> w = this; w != null; w = w.parent) {
            w.needsMeasure = true;
        }
        if (scene != null && parent != null) {
            // Not a full layout: a visibility change can move nothing outside the nearest
            // ancestor whose size survives it, and the scene lays out and damages only that.
            // ADR 043 §9.4.4. A full layout here repainted the whole window to hide one button.
            scene.markVisibilityChanged(this);
        } else if (scene != null) {
            scene.markLayoutDirty(this); // a root has no parent to absorb it
        }
        HandlerFailures.rethrow(failed); // a popup's handler threw as it closed: the change above is complete
    }

    /**
     * Whether this widget accepts input: it and every ancestor are enabled. A disabled widget
     * still occupies its box.
     *
     * <p>The effective state, as {@link #isShowing()} is to {@link #isVisible()}, and not the flag
     * {@link #setEnabled} sets, which {@link #isSelfEnabled()} reads: disabling a form disables
     * every control in it, so each of them paints its disabled look, refuses the focus and is
     * published to assistive technologies as not enabled, from this one reading. When it answered
     * with the widget's own flag alone, a button inside a disabled section looked enabled, took the
     * focus from code or from a dialog closing, and ran its action on Enter, while the pointer and
     * Tab already passed it by.
     *
     * @return whether this widget and all its ancestors are enabled
     */
    public final boolean isEnabled() {
        for (Widget<?> w = this; w != null; w = w.parent) {
            if (!w.enabled) {
                return false;
            }
        }
        return true;
    }

    /**
     * The flag {@link #setEnabled} sets on this widget, whatever its ancestors say: the widget's
     * own half of {@link #isEnabled()}, which answers for the whole ancestry.
     *
     * <p>The pair is {@link #isVisible()} and {@link #isShowing()} the other way round: there the
     * short name is the widget's own flag and the longer one the effective state, here
     * {@code isEnabled()} is the effective state, because that is what nearly every caller asks
     * (may this control take input now?), and this is the flag. Read it to change the flag
     * relative to itself: {@code w.setEnabled(!w.isSelfEnabled())} toggles the control inside a
     * disabled form as it does outside one, where {@code w.setEnabled(!w.isEnabled())} would
     * write {@code true} over a control the application had disabled, and the control would come
     * back enabled with the form.
     *
     * @return what {@link #setEnabled} was last told; {@code true} until it is told otherwise
     */
    public final boolean isSelfEnabled() {
        return enabled;
    }

    /**
     * Whether the keyboard and an access letter can reach this widget: it and every ancestor
     * visible by their own flags and enabled, nothing on the way inert, and no transform above
     * drawing it as nothing ({@link #drawsNoChildren()}). Unlike
     * {@link #isShowing()} it does not ask about clips, because a control scrolled out of its
     * viewport is still one the focus can be moved to, and arriving there reveals it.
     */
    final boolean inReach() {
        for (Widget<?> w = this; w != null; w = w.parent) {
            if (!w.visible || w.elsewhere || !w.enabled || w.inert) {
                return false;
            }
            if (w != this && w.drawsNoChildren()) {
                return false; // a transform above draws it as a line, a point or a hidden back
            }
        }
        return true;
    }

    /**
     * Enables or disables input for this widget and its subtree: while it is disabled,
     * {@link #isEnabled()} answers {@code false} here and on every descendant, whatever their
     * own flags say, and each takes its own flag back when this one is enabled again. The flag
     * itself is {@link #isSelfEnabled()}. Repaints without re-laying-out, since the box does not
     * change; disabling revokes focus, hover and any press inside the subtree. UI thread only.
     *
     * <p>Announces {@code ENABLED}/{@code CODE} on this widget whenever its flag changes, then on
     * every descendant whose {@code isEnabled()} changed with it, in tree order (a parent before
     * its children, siblings first to last): not on one disabled by its own flag or under another
     * disabled container, whose state did not move, and on none at all when an ancestor of this
     * widget is disabled. Each descendant is checked again on its turn, so one a watcher has
     * since moved out of the subtree, or whose state a watcher undid, is not told of a state it
     * does not have. All of it after the revocation's {@code FOCUS} when disabling took the focus
     * away. Moving a widget to another parent announces no {@code ENABLED}, though its
     * {@code isEnabled()} may change with the move. {@code final} for the reason
     * {@link #setVisible} is.
     */
    public final W setEnabled(boolean enabled) {
        Ui.checkUiThread();
        if (this.enabled != enabled) {
            // The subtree's effective state moves with this flag only where every ancestor is
            // enabled; it is taken before the flag changes, since a watcher may change the tree.
            List<Widget<?>> moved = parent == null || parent.isEnabled() ? statesMovedBelow() : List.of();
            if (scene != null) {
                invalidate(); // as far as it and all under it painted with the state they had
            }
            this.enabled = enabled;
            if (scene != null) {
                settlePaintReach(); // and an outset that follows isEnabled() is another from here
            }
            if (!enabled && scene != null) {
                scene.onWidgetDetached(this); // revoke focus/hover/press in this subtree
            }
            invalidate();
            notifyChange(Change.of(Change.Aspect.ENABLED, Change.Origin.CODE));
            for (Widget<?> descendant : moved) {
                // A watcher may have undone this flag, disabled another container on the way or
                // moved the descendant out: only a state it still has from this call is announced.
                if (descendant.isEnabled() == enabled && descendant.isInside(this)) {
                    descendant.notifyChange(Change.of(Change.Aspect.ENABLED, Change.Origin.CODE));
                }
            }
        }
        return self();
    }

    /**
     * The descendants whose {@link #isEnabled()} follows this widget's flag, in tree order: every
     * one reached through enabled flags alone. A descendant disabled by its own flag is not among
     * them, nor is anything under it, since it stays disabled either way.
     */
    private List<Widget<?>> statesMovedBelow() {
        if (children.isEmpty()) {
            return List.of();
        }
        List<Widget<?>> moved = new ArrayList<>();
        collectEnabledBelow(this, moved);
        return moved;
    }

    /** Whether {@code ancestor} is this widget or one of its ancestors. */
    private boolean isInside(Widget<?> ancestor) {
        for (Widget<?> w = this; w != null; w = w.parent) {
            if (w == ancestor) {
                return true;
            }
        }
        return false;
    }

    private static void collectEnabledBelow(Widget<?> from, List<Widget<?>> into) {
        for (Widget<?> child : from.children) {
            if (child.enabled) {
                into.add(child);
                collectEnabledBelow(child, into);
            }
        }
    }

    // --------------------------------------------------------------- opacity

    /**
     * The opacity this widget's paint draws it and its subtree with as one picture, and the fade
     * that moves it, when this widget is a {@link limn.scene.layout.Opacity} container; null for
     * every other widget, which is drawn as it always was. On the container and not on every
     * widget, so that the cost of the feature, its state, its fade and its layer, is only where it
     * is asked for.
     */
    private @Nullable OpacityGroup opacityGroup;

    /** What a group's paint and painted bounds read: its opacity, and 1 for a widget that is none. */
    private float groupOpacity() {
        OpacityGroup group = opacityGroup;
        return group == null ? 1f : group.value;
    }

    /** Whether keyboard focus can land here: false for containers and static chrome. */
    public final boolean isFocusable() {
        return focusable;
    }

    /**
     * Declares whether this widget can take keyboard focus. Does not move focus away
     * if it currently holds it. UI thread only.
     *
     * <p>It neither repaints nor re-lays-out, because being focusable changes nothing on screen
     * until the focus actually arrives. It does {@linkplain #invalidateAccessible() tell the
     * accessible tree}, and this is the sharper of the two entry points that reach nothing else:
     * being focusable is both a published state and the thing that keeps a widget in the tree at
     * all, so making a scaffold widget focusable changes what the tree <em>contains</em> — and
     * would otherwise do so silently, on the next unrelated repaint.
     *
     * <p>It announces {@code FOCUSABLE}/{@code CODE}, which is the only way this change is
     * observable at all: it produces no frame, so nothing sampling the tree could ever see it.
     * The guard in front is what keeps that honest where a roving-focus reassignment writes
     * {@code false} over every non-holder in a group on every selection change.
     */
    public final W setFocusable(boolean focusable) {
        Ui.checkUiThread();
        if (this.focusable == focusable) {
            return self();
        }
        this.focusable = focusable;
        invalidateAccessible();
        notifyChange(Change.of(Change.Aspect.FOCUSABLE, Change.Origin.CODE));
        return self();
    }

    /**
     * @return the mouse cursor this widget requests while hovered, or
     *         {@code null} to inherit from an ancestor (the scene falls back to
     *         {@link Cursor#DEFAULT} at the root). Non-final so a component can
     *         override it with a state-dependent shape.
     */
    public @Nullable Cursor cursor() {
        return cursor;
    }

    /**
     * Sets the mouse cursor shown while the pointer is over this widget (and any
     * descendant that does not set its own, since cursor inherits down the tree).
     * {@code null} restores inheritance. UI thread only.
     *
     * @return this widget
     */
    public final W setCursor(@Nullable Cursor cursor) {
        Ui.checkUiThread();
        this.cursor = cursor;
        // If we're the widget currently under the pointer (or an ancestor of it),
        // reflect the change immediately rather than waiting for the next hover.
        if (scene != null) {
            scene.cursorChanged(this);
        }
        return self();
    }

    private limn.backend.ImageCursor imageCursor;

    /**
     * @return the custom image cursor this widget requests while hovered, or
     *         {@code null} to inherit. Resolved like {@link #cursor()}, with
     *         an image cursor winning over a shape on the same widget.
     */
    public limn.backend.@Nullable ImageCursor imageCursor() {
        return imageCursor;
    }

    /**
     * Sets a custom {@link limn.backend.ImageCursor} shown while the pointer is
     * over this widget (inherits down the tree like {@link #setCursor}).
     * {@code null} restores inheritance/shape resolution. UI thread only.
     *
     * @return this widget
     */
    public final W setImageCursor(limn.backend.@Nullable ImageCursor cursor) {
        Ui.checkUiThread();
        this.imageCursor = cursor;
        if (scene != null) {
            scene.cursorChanged(this);
        }
        return self();
    }

    private limn.i18n.I18nString tooltip;

    /**
     * @return the hover tooltip text for this widget, or {@code null}/empty for
     *         none. The scene shows it after a short dwell, near the pointer.
     *         Resolved by walking up from the hovered leaf (like {@link #cursor}),
     *         under this widget's own {@linkplain #locale() locale}: a tooltip
     *         belongs to the subtree it annotates, and the scene painting it is
     *         outside any pass that would put that locale in scope.
     */
    public @Nullable String tooltip() {
        if (tooltip == null) {
            return null;
        }
        Locale enclosing = I18n.pushScope(locale());
        try {
            return tooltip.get();
        } finally {
            I18n.popScope(enclosing);
        }
    }

    /**
     * @return the localizable string behind {@link #tooltip()}, or {@code null} for none. The
     *         "is it set here" reader, matching the {@code text()}/{@code textSource()} pairs the
     *         components expose: a tooltip is the natural description of an icon-only control and
     *         the natural name when it has no other, and neither can be re-resolved when the
     *         translation epoch moves unless the string itself is reachable.
     */
    public limn.i18n.@Nullable I18nString tooltipSource() {
        return tooltip;
    }

    /** Sets the hover tooltip text ({@code null} clears it). UI thread only. */
    public final W setTooltip(@Nullable String text) {
        setTooltip(text == null ? null : limn.i18n.I18nString.literal(text));
        return self();
    }

    /**
     * Sets a tooltip that follows the UI language ({@code null} clears it). UI thread only.
     *
     * <p>It repaints nothing, because a tooltip is painted only while it is showing and the
     * scene re-reads it then. It does {@linkplain #invalidateAccessible() tell the accessible
     * tree}, because a tooltip is a description there and often a name, and a change that paints
     * nothing would otherwise reach a screen reader on the next unrelated repaint, or never.
     * There it names a widget nothing else named, and describes one that has a name unless it
     * says what that name says: a button named "More" with the tooltip "More" is read once.
     *
     * <p>Announces {@code DESCRIPTION}/{@code CODE}, which is the other change here that produces
     * no frame. <b>The guard in front of it compares by value and not by reference</b>, and that
     * is load-bearing rather than a nicety: the {@code String} overload wraps its argument in a
     * fresh {@link limn.i18n.I18nString} on every call, so a {@code !=} guard would never hold
     * and every repeated {@code setTooltip("Play")} would announce a description that did not
     * change. {@code I18nString} answers this already, over its key and its English.
     */
    public final W setTooltip(limn.i18n.@Nullable I18nString text) {
        Ui.checkUiThread();
        if (Objects.equals(this.tooltip, text)) {
            return self();
        }
        this.tooltip = text;
        invalidateAccessible();
        notifyChange(Change.of(Change.Aspect.DESCRIPTION, Change.Origin.CODE));
        return self();
    }

    /** Whether this widget currently holds its scene's keyboard focus. */
    public final boolean isFocused() {
        return scene != null && scene.focusedWidget() == this;
    }

    /**
     * Asks the scene to move keyboard focus here (UI thread only).
     *
     * <p>This is the method an application calls, so the focus move it makes is {@code CODE}.
     */
    public final void requestFocus() {
        Ui.checkUiThread();
        requestFocus(Change.Origin.CODE);
    }

    /**
     * The same, for a component moving focus as part of a gesture it is handling: a tab strip's
     * arrow key, a radio group's. Announces {@code FOCUS} with {@code origin} on the widget
     * losing focus and on the widget gaining it.
     *
     * <p>{@code protected} and not package-private, because the two components that need it are
     * in {@code limn.components} and this is {@code limn.scene}. That places it where a component
     * author can reach it and an application cannot -- which is the right side of the line, since
     * labelling the origin is a component author's obligation and an application asserting that
     * it is the user would be a claim the toolkit cannot check. A component reaches it on
     * <em>another</em> widget through a package-private one-liner on that widget's own class, the
     * way a radio group already drives its members.
     *
     * @param origin what moved the focus
     */
    protected final void requestFocus(Change.Origin origin) {
        Ui.checkUiThread();
        if (scene != null) {
            scene.requestFocus(this, origin);
        }
    }

    // ------------------------------------------------------- control size axis

    /**
     * @return the step this widget declares for itself <em>and its subtree</em>, or
     *         {@code null} when it inherits. This is the "is it set here" reader; use
     *         {@link #controlSize()} for the effective value (cf. {@link #isVisible()}
     *         vs {@link #isShowing()}).
     */
    public final @Nullable ControlSize declaredControlSize() {
        return declaredControlSize;
    }

    /**
     * @return the effective size step, never {@code null}: this widget's declared value,
     *         else the nearest declaring ancestor's, else its {@linkplain Scene#controlSize()
     *         scene default}, else its {@linkplain #setInheritanceHost host}'s, else
     *         {@link ControlSize#processDefault()}.
     *
     * <p><b>Read this inside {@link #onMeasure}, {@link #onPaint} or an event handler.</b>
     * Never in a constructor or a field initializer: a widget has no parent while it is
     * being constructed, so the answer there is the process default no matter what the
     * eventual parent declares, and a captured value can never be corrected.
     *
     * <p>Steady-state cost is one {@code long} compare and one field read. On the first
     * resolution after an epoch bump this recurses <em>one</em> step and delegates, so a
     * top-down measure or paint pass re-memoizes the whole tree in O(n) links total.
     *
     * <p>{@code final} by contract: {@link #measure} keys its cache on the resolved step, so
     * a subclass that computed a step on the fly would produce sizes the invalidation system
     * cannot see. A composite that owns widgets outside its own subtree links them with
     * {@link #setInheritanceHost} instead of overriding anything.
     */
    public final ControlSize controlSize() {
        if (resolvedEpoch == controlSizeEpoch) {
            return resolvedControlSize;
        }
        ControlSize resolved = resolveControlSize();
        resolvedControlSize = resolved;
        resolvedEpoch = controlSizeEpoch;
        return resolved;
    }

    /**
     * One link of the resolution chain. Recursion, not a loop, on purpose: the parent
     * memoizes its own answer on the way, and both the measure and the paint pass walk
     * top-down, so the chain is walked once per epoch per path rather than once per read.
     *
     * <p>The scene default is consulted <b>before</b> the host link, and the order is
     * load-bearing: every hosted root (a combo popup panel, a menu surface, a dialog panel)
     * has a host link, so consulting the host first would make {@link Scene#setControlSize}
     * unreachable for every popup, menu and dialog scene in the process. A {@code null}
     * scene default is exactly what lets a popup fall through to its host.
     *
     * <p>A host link on a widget that <em>does</em> have a parent is ignored: the tree wins.
     * The link exists for the two shapes the tree cannot express: a {@link Scene} root and
     * an overlay pushed with {@code pushOverlay}, both parentless.
     */
    private ControlSize resolveControlSize() {
        if (declaredControlSize != null) {
            return declaredControlSize;
        }
        if (parent != null) {
            return parent.controlSize();
        }
        if (scene != null) {
            ControlSize sceneDefault = scene.controlSize();
            if (sceneDefault != null) {
                return sceneDefault;
            }
        }
        if (inheritanceHost != null) {
            return inheritanceHost.controlSize();
        }
        return ControlSize.processDefault();
    }

    /**
     * Sets the step for this widget and every descendant that does not declare its own;
     * it inherits down the tree like {@link #setCursor}. {@code null} restores inheritance.
     * Re-measures whatever actually changed and repaints; a descendant that declares its own
     * step keeps its measure cache. No-op when unchanged. UI thread only.
     */
    public final W setControlSize(@Nullable ControlSize size) {
        Ui.checkUiThread();
        if (declaredControlSize == size) {
            return self();
        }
        declaredControlSize = size;
        bumpControlSizeEpoch();
        markNeedsLayout();
        return self();
    }

    /**
     * @return the widget this one's inherited axes resolve through when the tree cannot say, or
     *         {@code null} when there is none. Every popup, menu and dialog root writes this
     *         link, and it is the only path from such a root back to the control that opened it:
     *         the accessible tree publishes that link as a relation in both directions, so a
     *         client walking either way finds the other.
     * @see #setInheritanceHost(Widget)
     */
    public final @Nullable Widget<?> inheritanceHost() {
        return inheritanceHost;
    }

    /**
     * Links this widget's <b>inherited axes</b> — its {@link ControlSize}, its
     * {@link LayoutDirection} and its {@linkplain #locale() locale} alike — to {@code host},
     * for the case the tree cannot express: a widget that is the root of its own {@link Scene}
     * (a popup or dialog window) or a {@linkplain Scene#pushOverlay overlay}, both of which
     * have no parent. One link carries them all, because it says "this parentless panel
     * belongs to that widget", which is a fact about no single axis; a second link that could
     * name a different widget per axis would be a bug with no honest resolution.
     *
     * <p>The chain then continues from {@code host}, <b>live</b>, so a later change on the host
     * reaches the popup while it is open, which explicit forwarding could not do (and which
     * would additionally convert an inherited value into a declared one, pinning the popup if a
     * process default changed underneath it). {@code null} unlinks. UI thread only.
     *
     * <p>Consulted <em>after</em> this widget's own scene default, so a popup scene that
     * declares a step or a direction keeps it and one that declares nothing falls through to
     * its host.
     *
     * <p><b>Install it before anything sizes the surface.</b> A native popup or dialog
     * measures its content to size its window <em>before</em> binding a scene; installing
     * the host after that sizes the window at the process defaults and then re-measures the
     * content at the owner's step inside a wrongly-sized window.
     *
     * <p><b>Live resolution is not live repaint.</b> A hosted root in its own scene resolves
     * the new value on its next pass, but nothing marks that scene dirty when the owner's axis
     * changes, so a component holding an open popup has to ask for the pass itself.
     *
     * @param host the widget to resolve through, or {@code null} to unlink
     * @throws IllegalArgumentException if {@code host} resolves through this widget
     */
    public final W setInheritanceHost(@Nullable Widget<?> host) {
        Ui.checkUiThread();
        // Walk the chain host would resolve through, exactly as resolveControlSize does.
        // Terminates: add() forbids tree cycles, and every previously installed host link
        // was validated the same way, so by induction the chain is finite.
        for (Widget<?> w = host; w != null; w = w.parent != null ? w.parent : w.inheritanceHost) {
            if (w == this) {
                throw new IllegalArgumentException("cycle: host resolves through this widget");
            }
        }
        if (this.inheritanceHost == host) {
            return self();
        }
        this.inheritanceHost = host;
        bumpControlSizeEpoch();
        bumpLayoutDirectionEpoch();
        bumpLocaleEpoch();
        markNeedsLayout();
        return self();
    }

    // --------------------------------------------------- layout direction axis

    /**
     * @return the direction this widget declares for itself <em>and its subtree</em>, or
     *         {@code null} when it inherits. The "is it set here" reader; use
     *         {@link #layoutDirection()} for the effective value.
     */
    public final @Nullable LayoutDirection declaredLayoutDirection() {
        return declaredLayoutDirection;
    }

    /**
     * @return the effective layout direction, never {@code null}: this widget's declared value,
     *         else the nearest declaring ancestor's, else its
     *         {@linkplain Scene#layoutDirection() scene default}, else its
     *         {@linkplain #setInheritanceHost host}'s, else
     *         {@link LayoutDirection#processDefault()}.
     *
     * <p><b>Read this inside {@link #onMeasure}, {@link #onPaint}, {@link #onLayout} or an event
     * handler</b>, and resolve it <b>once per pass</b> into a local. Never in a constructor or a
     * field initializer: a widget has no parent while it is being constructed, so the answer
     * there is the process default no matter what the eventual parent declares, and a captured
     * value can never be corrected. Two resolutions that disagree inside one {@code onPaint} put
     * the caret on one side and the selection band on the other.
     *
     * <p>Steady-state cost is one {@code long} compare and one field read, and the epoch is its
     * own: a control-size change does not invalidate this memo, and this does not invalidate
     * that one. On the first resolution after a bump this recurses <em>one</em> step and
     * delegates, so a top-down pass re-memoizes the whole tree in O(n) links total.
     *
     * <p>{@code final} by contract, for {@link #controlSize()}'s reason: {@link #measure} keys
     * its cache on the resolved direction, so a subclass computing one on the fly would produce
     * sizes the invalidation system cannot see.
     */
    public final LayoutDirection layoutDirection() {
        if (resolvedDirectionEpoch == layoutDirectionEpoch) {
            return resolvedLayoutDirection;
        }
        LayoutDirection resolved = resolveLayoutDirection();
        resolvedLayoutDirection = resolved;
        resolvedDirectionEpoch = layoutDirectionEpoch;
        return resolved;
    }

    /**
     * Whether this widget reads right to left: {@link #layoutDirection()} is {@code RTL}. The
     * test every mirrored pass makes, here once rather than as a private method in each widget.
     * Read it where {@code layoutDirection()} may be read: in a pass or an event handler, never
     * in a constructor.
     *
     * @return whether the resolved direction is right to left
     */
    public final boolean isRightToLeft() {
        return layoutDirection().isRightToLeft();
    }

    /**
     * One link of the resolution chain, and {@link #resolveControlSize()}'s chain exactly: the
     * same order, for the same reason. The scene default is consulted <b>before</b> the host
     * link because every hosted root (a combo popup panel, a menu surface, a dialog panel) has a
     * host link, so consulting the host first would make {@link Scene#setLayoutDirection}
     * unreachable for every popup, menu and dialog scene in the process.
     *
     * <p>A host link on a widget that <em>does</em> have a parent is ignored: the tree wins.
     */
    private LayoutDirection resolveLayoutDirection() {
        if (declaredLayoutDirection != null) {
            return declaredLayoutDirection;
        }
        if (parent != null) {
            return parent.layoutDirection();
        }
        if (scene != null) {
            LayoutDirection sceneDefault = scene.layoutDirection();
            if (sceneDefault != null) {
                return sceneDefault;
            }
        }
        if (inheritanceHost != null) {
            return inheritanceHost.layoutDirection();
        }
        return LayoutDirection.processDefault();
    }

    /**
     * Sets the layout direction for this widget and every descendant that does not declare its
     * own; it inherits down the tree like {@link #setControlSize}. {@code null} restores
     * inheritance. Re-measures whatever actually changed and repaints; a descendant that declares
     * its own direction keeps its measure cache. No-op when unchanged. UI thread only.
     */
    public final W setLayoutDirection(@Nullable LayoutDirection direction) {
        Ui.checkUiThread();
        if (declaredLayoutDirection == direction) {
            return self();
        }
        declaredLayoutDirection = direction;
        bumpLayoutDirectionEpoch();
        markNeedsLayout();
        return self();
    }

    // ------------------------------------------------------------- locale axis

    /**
     * @return the locale this widget declares for itself <em>and its subtree</em>, or
     *         {@code null} when it inherits. The "is it set here" reader; use
     *         {@link #locale()} for the effective value.
     */
    public final @Nullable Locale declaredLocale() {
        return declaredLocale;
    }

    /**
     * @return the effective locale, never {@code null}: this widget's declared value, else
     *         the nearest declaring ancestor's, else its {@linkplain Scene#locale() scene
     *         default}, else its {@linkplain #setInheritanceHost host}'s, else the
     *         {@linkplain I18n#processLocale() process locale}. The language this subtree's
     *         strings resolve in, its numbers take their digits from, and its text breaks
     *         lines under; it is <b>not</b> a direction &mdash; a Hebrew-locale
     *         subtree still lays out by its {@link #layoutDirection()}, and the two axes are
     *         declared separately because they genuinely vary separately.
     *
     * <p><b>Widgets rarely need to read this.</b> While the toolkit is inside this widget's
     * measure, layout, paint or an event handler, {@link I18n#locale()} already answers it
     * (the pass holds it {@linkplain I18n#pushScope in scope}), so {@code I18nString.get()},
     * {@code I18n.localizeDigits} and every other locale reader is correct unchanged. Read
     * it explicitly to hand the answer somewhere the scope cannot follow: a posted task, a
     * native window's title.
     *
     * <p><b>Never read it in a constructor or a field initializer</b>, for the reason the
     * other axes forbid it: a widget has no parent while it is being constructed, so the
     * answer there is the process locale no matter what the eventual parent declares.
     *
     * <p>Steady-state cost is two {@code long} compares and a field read. The memo is
     * validated against its own epoch <em>and</em> {@link I18n#epoch()}, because the chain
     * bottoms out in the process locale and {@link I18n#setLocale} cannot reach a counter in
     * this package; a bundle registration therefore re-resolves this memo spuriously, one
     * link per widget, which is the recorded price of keeping the axes' writers apart.
     *
     * <p>{@code final} by contract, for {@link #controlSize()}'s reason: {@link #measure}
     * keys its cache on the resolved locale.
     */
    public final Locale locale() {
        if (resolvedLocaleEpoch == localeEpoch && resolvedLocaleI18nEpoch == I18n.epoch()) {
            return resolvedLocale;
        }
        Locale resolved = resolveLocale();
        resolvedLocale = resolved;
        resolvedLocaleEpoch = localeEpoch;
        resolvedLocaleI18nEpoch = I18n.epoch();
        return resolved;
    }

    /**
     * One link of the resolution chain, and {@link #resolveControlSize()}'s chain exactly:
     * the same order, for the same reasons, the scene default before the host link so
     * {@link Scene#setLocale} stays reachable for every popup, menu and dialog scene. The
     * bottom is {@link I18n#processLocale()} and deliberately not {@link I18n#locale()}:
     * during a pass the latter answers the <em>enclosing</em> widget's scope, and a chain
     * that consulted it would hand a parentless popup root whatever subtree happened to be
     * mid-paint.
     */
    private Locale resolveLocale() {
        if (declaredLocale != null) {
            return declaredLocale;
        }
        if (parent != null) {
            return parent.locale();
        }
        if (scene != null) {
            Locale sceneDefault = scene.locale();
            if (sceneDefault != null) {
                return sceneDefault;
            }
        }
        if (inheritanceHost != null) {
            return inheritanceHost.locale();
        }
        return I18n.processLocale();
    }

    /**
     * Sets the locale for this widget and every descendant that does not declare its own; it
     * inherits down the tree like {@link #setControlSize}. {@code null} restores inheritance. This
     * is the escape hatch from one process-wide locale: the recorded case is a Hebrew interface
     * holding a left-to-right, English-locale code pane, where reading everything off the process
     * locale is the shortcut that breaks it.
     *
     * <p>The declared locale is {@linkplain I18n#retainLocale retained} while the
     * declaration stands, so every bundle keeps a prepared table for it; clearing or
     * replacing the declaration releases it. A widget discarded while still declaring one
     * keeps that retain &mdash; clear the declaration (or accept a resident table per
     * language the process ever declared, which is usually one) when a locale-declaring
     * subtree is dropped for good.
     *
     * <p>Re-measures whatever actually changed and repaints; a descendant that declares its
     * own locale keeps its measure cache. No-op when unchanged. UI thread only.
     */
    public final W setLocale(@Nullable Locale locale) {
        Ui.checkUiThread();
        declareLocale(locale, false);
        return self();
    }

    /**
     * {@link #setLocale}, with the layout it asks for: a full pass, or, {@code inPlace}, the one a
     * label's new text asks for (see {@code SceneAccess.setLocaleInPlace}).
     */
    final void declareLocale(@Nullable Locale locale, boolean inPlace) {
        Ui.checkUiThread();
        if (Objects.equals(declaredLocale, locale)) {
            return;
        }
        Locale previous = declaredLocale;
        declaredLocale = locale;
        if (locale != null) {
            I18n.retainLocale(locale);
        }
        if (previous != null) {
            I18n.releaseLocale(previous);
        }
        bumpLocaleEpoch();
        if (inPlace) {
            markNeedsLayoutInPlace();
        } else {
            markNeedsLayout();
        }
    }

    /**
     * Distance from this widget's top edge to its first text baseline, in logical points:
     * the alignment reference for {@link limn.scene.layout.Flex.CrossAlignment#BASELINE}.
     * Default {@code height()}: align on the bottom edge, the correct fallback for a widget
     * with no text. Text-bearing components override with the expression they already paint
     * with; a single-line control's is
     * {@link limn.graphics.TextRuler#centredBaseline textRuler().centredBaseline(font, height())},
     * which stands the line's capitals in the middle of the box.
     *
     * <p>Valid only once this widget has been given a box. {@code Flex} guarantees that: it
     * lays every child of a BASELINE line out at cross position 0 first, reads the baselines,
     * then repositions with {@link #moveChild}, which moves without re-running layout.
     */
    protected float baselineOffset() {
        return height();
    }

    /**
     * Reads {@code child}'s {@link #baselineOffset()}. For container authors, the same
     * {@code protected static} bridge shape as {@link #moveChild}, and necessary for the
     * same reason: {@code baselineOffset()} is {@code protected}, so a {@code Flex} in
     * {@code limn.scene.layout} cannot invoke it on another instance (JLS 6.6.2.1), but a
     * {@code protected static} member carries no qualifying-type restriction.
     */
    protected static float baselineOffsetOf(Widget<?> child) {
        return child.baselineOffset();
    }

    // ---------------------------------------------------------------- size bounds

    private float minWidth;
    private float minHeight;
    private float maxWidth = Constraints.UNBOUNDED_LIMIT;
    private float maxHeight = Constraints.UNBOUNDED_LIMIT;

    /**
     * Keeps this widget at least {@code width} points wide wherever its parent lets it choose its
     * width. {@code 0}, the default, is no minimum.
     *
     * <p><b>The parent wins.</b> A bound narrows what the parent allows and never overrides it: a
     * widget whose parent fixes its width (the scene's root, which is the window's size; a
     * {@code STRETCH} column; a flexible child along its row or column, whose share
     * {@code Expanded.atLeast} and {@code atMost} bound instead) takes that width whatever its
     * bounds say. Where the parent leaves the choice open, as a column does across and a row does
     * for a child that is not flexible, the widget's natural size is brought within its bounds.
     * UI thread only.
     *
     * @param width the narrowest, in logical points
     * @return this widget
     * @throws IllegalArgumentException when negative, {@code NaN} or infinite, or above
     *                                  {@link #maxWidth()}
     */
    public final W setMinWidth(float width) {
        Ui.checkUiThread();
        return setBounds(Checks.notNegative(width, "minimum width"), maxWidth, minHeight, maxHeight);
    }

    /**
     * Keeps this widget at most {@code width} points wide wherever its parent lets it choose its
     * width, the bound a paragraph or a form needs so that it does not run the width of a wide
     * window; see {@link #setMinWidth} for where a bound takes effect. {@link
     * Constraints#UNBOUNDED_LIMIT}, the default, is no maximum. UI thread only.
     *
     * @param width the widest, in logical points
     * @return this widget
     * @throws IllegalArgumentException when negative or {@code NaN}, or below {@link #minWidth()}
     */
    public final W setMaxWidth(float width) {
        Ui.checkUiThread();
        return setBounds(minWidth, maximum(width, "maximum width"), minHeight, maxHeight);
    }

    /**
     * Keeps this widget at least {@code height} points tall wherever its parent lets it choose its
     * height; see {@link #setMinWidth}. {@code 0}, the default, is no minimum. UI thread only.
     *
     * @param height the shortest, in logical points
     * @return this widget
     * @throws IllegalArgumentException when negative, {@code NaN} or infinite, or above
     *                                  {@link #maxHeight()}
     */
    public final W setMinHeight(float height) {
        Ui.checkUiThread();
        return setBounds(minWidth, maxWidth, Checks.notNegative(height, "minimum height"), maxHeight);
    }

    /**
     * Keeps this widget at most {@code height} points tall wherever its parent lets it choose its
     * height; see {@link #setMinWidth}. {@link Constraints#UNBOUNDED_LIMIT}, the default, is no
     * maximum. UI thread only.
     *
     * @param height the tallest, in logical points
     * @return this widget
     * @throws IllegalArgumentException when negative or {@code NaN}, or below {@link #minHeight()}
     */
    public final W setMaxHeight(float height) {
        Ui.checkUiThread();
        return setBounds(minWidth, maxWidth, minHeight, maximum(height, "maximum height"));
    }

    /** @return the minimum width {@link #setMinWidth} set, {@code 0} for none */
    public final float minWidth() {
        return minWidth;
    }

    /** @return the maximum width {@link #setMaxWidth} set, {@link Constraints#UNBOUNDED_LIMIT} for none */
    public final float maxWidth() {
        return maxWidth;
    }

    /** @return the minimum height {@link #setMinHeight} set, {@code 0} for none */
    public final float minHeight() {
        return minHeight;
    }

    /** @return the maximum height {@link #setMaxHeight} set, {@link Constraints#UNBOUNDED_LIMIT} for none */
    public final float maxHeight() {
        return maxHeight;
    }

    private static float maximum(float value, String name) {
        if (!(value >= 0)) {
            throw new IllegalArgumentException(name + " must not be negative or NaN, got " + value);
        }
        return value;
    }

    private W setBounds(float newMinWidth, float newMaxWidth, float newMinHeight, float newMaxHeight) {
        if (newMaxWidth < newMinWidth) {
            throw new IllegalArgumentException("maximum width " + newMaxWidth + " is below the minimum "
                    + newMinWidth);
        }
        if (newMaxHeight < newMinHeight) {
            throw new IllegalArgumentException("maximum height " + newMaxHeight
                    + " is below the minimum " + newMinHeight);
        }
        if (newMinWidth != minWidth || newMaxWidth != maxWidth || newMinHeight != minHeight
                || newMaxHeight != maxHeight) {
            minWidth = newMinWidth;
            maxWidth = newMaxWidth;
            minHeight = newMinHeight;
            maxHeight = newMaxHeight;
            markNeedsLayout();
        }
        return self();
    }

    /** Whether any bound is set, which is the only case the measure funnel has anything to do. */
    private boolean hasBounds() {
        return minWidth > 0 || minHeight > 0 || maxWidth != Constraints.UNBOUNDED_LIMIT
                || maxHeight != Constraints.UNBOUNDED_LIMIT;
    }

    /**
     * The parent's constraints narrowed by this widget's bounds, each bound first brought within
     * the parent's range so that the parent wins where the two disagree.
     */
    private Constraints boundedBy(Constraints parent) {
        float minW = within(Math.max(parent.minWidth(), minWidth), parent.minWidth(), parent.maxWidth());
        float maxW = within(Math.min(parent.maxWidth(), maxWidth), minW, parent.maxWidth());
        float minH = within(Math.max(parent.minHeight(), minHeight), parent.minHeight(), parent.maxHeight());
        float maxH = within(Math.min(parent.maxHeight(), maxHeight), minH, parent.maxHeight());
        return new Constraints(minW, maxW, minH, maxH);
    }

    private static float within(float value, float lo, float hi) {
        return Math.max(lo, Math.min(value, hi));
    }

    // ---------------------------------------------------------------- layout

    /**
     * Measures the preferred size under {@code constraints}. Results are cached until
     * {@link #markNeedsLayout()}, and the cache key includes the <b>resolved axes</b> — the
     * control size, the layout direction and the locale, as one {@code MeasuredAxes} value —
     * so a container's change on any axis re-measures exactly the descendants whose resolved
     * value actually changed and leaves overriding subtrees on their caches. That is why no
     * deep-invalidation API is needed for any axis. Subclasses implement {@link #onMeasure}.
     *
     * <p>The direction belongs in the key because a line of mixed content genuinely measures a
     * fraction of a point differently in the two directions: the paragraph direction decides
     * which bidi level a boundary neutral takes, which decides which run it extends, which
     * decides which face measures it. The locale belongs there because a keyed string resolves
     * to different <em>text</em> under a different language, and a number to different digits.
     * A cache that cannot see an axis returns a stale size.
     *
     * <p>The widget's effective locale is held {@linkplain I18n#pushScope in scope} while
     * {@link #onMeasure} runs, so everything the measure resolves or formats — an
     * {@code I18nString}, a chart tick, a line break — answers in this subtree's language
     * without the subclass doing anything.
     *
     * <p>Correctness is a property of the key: the only way this can return a stale size is
     * if the resolved axes <em>and</em> the constraints <em>and</em> {@code needsMeasure} all
     * say nothing changed, in which case nothing did.
     */
    public final Size measure(Constraints constraints) {
        ControlSize step = controlSize();
        LayoutDirection direction = layoutDirection();
        Locale locale = locale();
        MeasuredAxes measured = measuredAxes;
        if (!needsMeasure
                && measured != null
                && measured.size() == step
                && measured.direction() == direction
                && measured.locale().equals(locale)
                && constraints.equals(lastConstraints)) {
            return lastSize;
        }
        // Bounds narrow what the parent allows and never widen it; a widget with none is measured
        // exactly as before, its answer untouched.
        boolean bounded = hasBounds();
        Constraints within = bounded ? boundedBy(constraints) : constraints;
        Locale enclosing = I18n.pushScope(locale);
        try {
            Size answer = Objects.requireNonNull(onMeasure(within), "onMeasure returned null");
            lastSize = bounded ? within.constrain(answer.width(), answer.height()) : answer;
        } finally {
            I18n.popScope(enclosing);
        }
        lastConstraints = constraints;
        measuredAxes = new MeasuredAxes(step, direction, locale);
        needsMeasure = false;
        return lastSize;
    }

    /**
     * Reports the size this widget wants within {@code constraints}. Called once per
     * layout pass, and the result is cached against the constraints and the resolved
     * axes (size step, layout direction, locale), so it must be a pure function of them
     * and of this widget's own state.
     *
     * <p>Resolve the {@link ControlSize} and the {@link LayoutDirection} once each here and
     * thread them down; never read either in a constructor. The locale needs no threading:
     * it is in scope, and {@link I18n#locale()} answers it wherever text is resolved.
     */
    protected abstract Size onMeasure(Constraints constraints);

    /** Parent assigns final bounds (parent coords); then {@link #onLayout()} places children. */
    public final void layoutBox(float x, float y, float width, float height) {
        float reached = pastParent();
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        Locale enclosing = I18n.pushScope(locale());
        boolean outer = placingChildren;
        placingChildren = true;
        try {
            onLayout();
        } finally {
            placingChildren = outer;
            I18n.popScope(enclosing);
        }
        childReach = reachOfChildren();
        carryReachUp(reached);
    }

    // ---------------------------------------------------------- paint reach

    /** The farthest an outset counts for: past any window, and small enough to add boxes to. */
    private static final float FARTHEST_REACH = 1e6f;

    /**
     * How far the children, with everything under them, may paint past this widget's box: worked
     * out as each layout ends, from the direct children alone, whose own answers are already
     * complete, and through the matrix this widget draws them with. Between layouts
     * {@link #carryReachUp()} raises it at once and lowers it once the frame is drawn
     * ({@link #settleReachUpwards()}), so what a frame repaints still covers where a child was.
     * Held rather than worked out when asked, because a repaint pass asks it of every widget it
     * considers.
     */
    private float childReach;

    /** While {@link #onLayout()} runs: this widget works its children's reach out when it ends. */
    private boolean placingChildren;

    /**
     * How far anything under this widget, itself included, may paint past its box: what it declares
     * ({@link #paintOutset()}) or what its children reach, whichever is farther. What partial
     * rendering skips a subtree by and grows its damage by. O(1) and allocation-free.
     */
    final float paintReach() {
        float declared = declaredOutset();
        return childReach > declared ? childReach : declared;
    }

    /**
     * {@link #paintOutset()} as a number a rectangle can be grown by: an infinite one reaches past
     * any window and one that is no number counts for nothing. Added to a box as they are, either
     * makes a rectangle that meets no other, and neither the widget nor its ancestors repainted.
     */
    final float declaredOutset() {
        float declared = paintOutset();
        if (declared > FARTHEST_REACH) {
            return FARTHEST_REACH;
        }
        return declared >= -FARTHEST_REACH ? declared : 0;
    }

    /** {@link #childReach} from the children as they stand; nothing where this widget clips them. */
    private float reachOfChildren() {
        int n = children.size();
        if (n == 0 || clipsChildren()) {
            return 0;
        }
        float farthest = 0;
        for (int i = 0; i < n; i++) {
            farthest = Math.max(farthest, reachPastThis(children.get(i)));
        }
        return farthest;
    }

    /**
     * How far past this box {@code child} paints on the side it reaches farthest, where layout put
     * it and through the matrix this widget draws its children with: 0 when it paints nothing.
     */
    private float reachPastThis(Widget<?> child) {
        ChildTransform through = childTransform;
        if (!child.isVisible() || (through != null && through.drawsNothing)) {
            return 0;
        }
        float reach = child.paintReach();
        float x0 = child.x - reach;
        float y0 = child.y - reach;
        float x1 = child.x + child.width + reach;
        float y1 = child.y + child.height + reach;
        if (through != null) {
            float[] b = MOVED_BOUNDS;
            through.bounds(x0, y0, x1, y1, b);
            if (Float.isNaN(b[0])) {
                return 0; // behind the eye
            }
            x0 = b[0];
            y0 = b[1];
            x1 = b[2];
            y1 = b[3];
        }
        return Math.max(Math.max(-x0, -y0), Math.max(x1 - width, y1 - height));
    }

    /**
     * Works {@link #childReach} out again for this whole subtree, from the leaves up. Not for a
     * branch that is hidden, which paints nothing and is laid out as it is shown.
     */
    final void settlePaintReach() {
        if (!isVisible()) {
            return;
        }
        int n = children.size();
        for (int i = 0; i < n; i++) {
            children.get(i).settlePaintReach();
        }
        childReach = reachOfChildren();
    }

    /**
     * How far this widget reaches past its parent now, to hand to {@link #carryReachUp(float)} once
     * it has moved; no number where the parent holds nothing of it, because it clips its children,
     * or is laying them out and works its own out as it ends.
     */
    private float pastParent() {
        Widget<?> up = parent;
        return up == null || up.placingChildren || up.clipsChildren() ? Float.NaN : up.reachPastThis(this);
    }

    /**
     * Tells the ancestors how far this widget reaches now, when something other than their own
     * layout changed it: a repaint asked for with a larger outset, a child moved or laid out by
     * itself. Stops at the first that already reaches as far, which is the parent in the usual
     * case, at one that clips its children, and at one in the middle of its layout, which works
     * its own out as it ends.
     */
    final void carryReachUp() {
        carryReachUp(Float.NaN);
    }

    /**
     * {@link #carryReachUp()} for a widget that moved, which may reach less far than it did.
     *
     * @param before what {@link #pastParent()} answered before it moved. Where that was the
     *               farthest its parent held, the parent works its own out again after the next
     *               frame: until then a repaint of the parent must still cover where the child was
     */
    private void carryReachUp(float before) {
        Widget<?> child = this;
        for (Widget<?> up = parent; up != null && !up.placingChildren && !up.clipsChildren(); up = up.parent) {
            float past = up.reachPastThis(child);
            if (!(past > up.childReach)) {
                if (scene != null && before > 0 && before >= up.childReach && past < before) {
                    scene.settleReachAfterTheFrame(up);
                }
                return;
            }
            up.childReach = past;
            before = Float.NaN; // one that reaches farther makes nothing above it reach less
            child = up;
        }
    }

    /**
     * Works {@link #childReach} out again, and that of each ancestor it was the farthest in: what a
     * frame does once it is drawn, for a widget one of whose children came closer.
     */
    final void settleReachUpwards() {
        for (Widget<?> w = this; w != null; w = w.parent) {
            float reached = w.pastParent();
            float held = w.childReach;
            w.childReach = w.reachOfChildren();
            if (w.childReach == held || w.parent == null || !(reached >= w.parent.childReach)) {
                return;
            }
        }
    }

    /**
     * This widget draws its children through another matrix: how far they reach past it is worked
     * out again and carried up. Nothing while it is being laid out, which does so as it ends.
     */
    private void childrenDrawnElsewhere() {
        if (!placingChildren) {
            float reached = pastParent();
            childReach = reachOfChildren(); // at once: the caller damages both places itself
            carryReachUp(reached);
        }
    }

    /** Containers position children here (measure + {@link #layoutBox} per child). */
    protected void onLayout() {
    }

    /**
     * Moves a child without re-running layout: the scroll fast path (size is
     * unchanged; only the offset moves). For container authors.
     */
    protected static void moveChild(Widget<?> child, float x, float y) {
        float reached = child.pastParent();
        child.x = x;
        child.y = y;
        child.carryReachUp(reached);
    }

    /** Marks this widget's measure dirty and schedules a scene layout pass. */
    public final void markNeedsLayout() {
        Ui.checkUiThread();
        for (Widget<?> w = this; w != null; w = w.parent) {
            w.needsMeasure = true;
        }
        if (scene != null) {
            scene.markLayoutDirty(this);
        }
    }

    /**
     * Marks this widget's measure dirty and asks for a layout that repaints only what it moves:
     * the form for a widget whose size may change for a reason of its own, such as a label whose
     * text changed width.
     *
     * <p>It is the pass {@link #setVisible} uses. The scene climbs from the parent re-running each
     * ancestor's own measure against the constraints it last had, stops at the first whose size
     * did not change, lays that one out in place, and repaints the children that moved, where
     * they were and where they went, plus this widget. Because each ancestor's own layout code
     * runs, a parent that measures a child twice (loose to learn what it wants, then tight) sees
     * the new size as a full pass would; whatever the scene cannot compare, it lays out in full.
     * {@link #markNeedsLayout()} remains the form that makes no such claim.
     */
    protected final void markNeedsLayoutInPlace() {
        Ui.checkUiThread();
        for (Widget<?> w = this; w != null; w = w.parent) {
            w.needsMeasure = true;
        }
        if (scene != null && parent != null) {
            scene.markVisibilityChanged(this);
        } else if (scene != null) {
            scene.markLayoutDirty(this); // a root has no parent to absorb it
        }
    }

    /**
     * Asks for this widget's own subtree to be laid out again, <b>without</b> declaring that the
     * frame is a full repaint: the form for a container whose insides move while its box does
     * not, such as a virtualised list mounting and recycling rows as it scrolls.
     *
     * <p>A scene treats an ordinary {@link #markNeedsLayout()} as full damage, because a layout
     * pass may move any widget without that widget invalidating where it used to be. This is the
     * narrow case where that cannot happen, and it is narrow on purpose:
     *
     * <ul>
     *   <li>the widget must {@linkplain #clipsChildren() clip its children}, so nothing inside it
     *       can paint outside the rectangle that gets damaged;</li>
     *   <li>its own measured size must come out unchanged. The scene re-measures against the
     *       constraints its parent last gave it and compares: <b>if the size moved, the parent's
     *       layout is stale and the scene falls back to a full pass</b>, so getting this wrong
     *       costs a frame rather than correctness.</li>
     * </ul>
     *
     * <p>Damage is this widget's bounds. A widget that paints outside them still has its
     * {@link #paintOutset()} honoured, because the scene damages through the same path
     * {@link #invalidate()} uses.
     *
     * <p><b>Adding or removing children from inside the pass is expected and does not
     * escalate.</b> That is what a list does when it recycles a row. The same call from
     * anywhere else, or for a widget outside the subtree being laid out, escalates the way it
     * always did.
     */
    public final void markNeedsContainedLayout() {
        Ui.checkUiThread();
        needsMeasure = true;
        if (scene != null) {
            scene.markContainedLayout(this);
        }
    }

    /** The constraints this widget last measured against, or {@code null} before its first. */
    final Constraints lastConstraints() {
        return lastConstraints;
    }

    /** The size {@link #measure} last answered, or {@code null} before its first. */
    final Size lastSize() {
        return lastSize;
    }

    /**
     * Invalidates this whole subtree's measure caches. Used when a global input
     * to measurement changes (e.g. the UI font family is switched at runtime), so
     * every widget re-measures against the new metrics, not just the path to root.
     */
    final void markMeasureDirtyDeep() {
        needsMeasure = true;
        for (int i = 0; i < children.size(); i++) {
            children.get(i).markMeasureDirtyDeep();
        }
    }

    /**
     * Requests a repaint (event-driven: the loop wakes and redraws once). Also
     * records this widget's bounds as damage so a scene with
     * {@linkplain Scene#setPartialRendering(boolean) partial rendering} on, which is the
     * default, repaints only the changed region. The region is the bounds grown by
     * {@link #paintOutset()}: a widget whose painting extends beyond its bounds by a fixed
     * reach (a shadow, a focus ring) answers that reach there, and this covers it, with what
     * anything under this widget paints past it in the same way.
     * {@link Scene#damage(Rect)} is for painting somewhere else in the scene, outside any
     * such reach.
     */
    public final void invalidate() {
        if (scene != null) {
            carryReachUp();
            scene.damageWidget(this);
        }
    }

    /**
     * Requests a repaint of a region in this widget's <em>local</em>
     * coordinates: the fine-grained {@link #invalidate()} for widgets that
     * know exactly which pixels changed (a blinking caret, one cell of a
     * grid). Under partial rendering only that region is repainted; regions
     * may extend beyond this widget's bounds.
     */
    public final void invalidate(float x, float y, float width, float height) {
        if (scene != null) {
            carryReachUp();
            scene.damageWidgetRegion(this, x, y, width, height);
        }
    }

    /** Text measurer for layout-time metrics (never null; NONE when detached). */
    protected final limn.graphics.TextRuler textRuler() {
        return scene != null ? scene.textRuler() : limn.graphics.TextRuler.NONE;
    }

    /**
     * What a run of text with no strong character of its own falls back to: this widget's
     * resolved direction, as the shaper's neutral base. A caption that is a bare number, a
     * clock face or a punctuation mark reads the way the interface around it reads, and the
     * first-strong rule cannot know that; the widget can. It is a fallback and not an
     * imposition &mdash; a Latin caption in a right-to-left tree still reads left to right,
     * because a strong character already decided it.
     *
     * <p>Read it where {@link #layoutDirection()} may be read: in a pass or an event handler,
     * never in a constructor or a field initializer.
     */
    protected final limn.graphics.ShapedText.Direction neutralBase() {
        return layoutDirection().neutralBase();
    }

    /**
     * Shapes one line of {@code text} the way this widget reads: the first-strong rule decides
     * for any string that can decide for itself, and {@link #neutralBase()} decides for the
     * rest. This is <b>the</b> way for a widget to get a line. Hold the result (see
     * {@code ShapedText.matches} for the idiom), take the natural width from the line's own
     * metrics, and hand the line itself to the canvas.
     *
     * <p>A chart is the widget this matters most to, and the reason is worth keeping in view:
     * its chrome is application data that is very often entirely neutral &mdash; a series named
     * {@code 2024}, a tooltip row reading {@code 3.5}, a category called {@code Q1}. Not one of
     * those has a strong character, so the first-strong rule has nothing to decide with and the
     * fallback decides all of it, and the fallback is the direction of the interface, which only
     * the widget knows. A series named {@code Vendas} is unaffected, because its V already decided.
     *
     * <p>The alternatives quietly drop the direction: {@code Canvas.drawText(String, …)} and
     * {@code TextRuler.measure} carry no base, so they resolve every all-neutral string &mdash;
     * a count, a year, a price &mdash; with a hard-coded left-to-right fallback, which is right
     * almost always and silent when it is not. Neither signature can gain a direction (the
     * ruler is a {@code @FunctionalInterface} every test fake satisfies with a lambda), so the
     * seam is here, on the widget, which is the one place that knows the answer.
     */
    protected final limn.graphics.ShapedText shapeText(String text, limn.graphics.Font font) {
        return textRuler().shape(text, font,
                limn.graphics.ShapedText.Direction.of(text, neutralBase()));
    }

    /** System clipboard (never null; a local no-op when detached). */
    protected final limn.backend.Clipboard clipboard() {
        return scene != null ? scene.clipboard() : limn.backend.Clipboard.NONE;
    }

    // --------------------------------------------------------------- payload

    /**
     * Paints this widget and its children ({@code canvas} origin = this widget).
     *
     * <p><b>It leaves the canvas at the depth it found it.</b> A widget's paint may push clips and
     * transforms, down its own branch and through code the toolkit does not own (an application's
     * icon, an adapter's row, a 3D render callback), and it may stop halfway by throwing. Either a
     * forgotten {@code restore()} or a throw would otherwise leak a {@code save()} into every
     * ancestor still unwinding, and the frame would end unbalanced with the warning naming nobody,
     * because whatever caused it left the stack long before.
     *
     * <p>So the depth is taken before and trimmed back after, in a {@code finally}. Individual
     * containers still guard their own clips, which is more precise; this is the net under them,
     * not a licence to stop.
     *
     * <p>An imbalance on a NORMAL return is a plain bug in the widget rather than fallout from
     * something else, so it is reported once per class. On an exceptional return nothing is
     * reported: the throw is already being handled, and a second message about its side effect
     * would only bury it.
     *
     * <p><b>An {@link limn.scene.layout.Opacity} container below 1 draws its subtree as one
     * picture</b>: the canvas's {@link Canvas#saveLayer layer} is opened around the three paints
     * over what the subtree paints as partial rendering reckons it, each widget's box grown by a
     * pixel and its {@link #paintOutset()}, a child's past this one's edge included
     * ({@link #paintedBounds()}), and the trim that closes every save closes it too. At 0 nothing
     * is painted, as for a widget that misses the clip; at 1 no layer is opened, unless an
     * ancestor's paint left a {@link limn.graphics.BlendMode} other than normal in force, under
     * which the container's subtree is one picture blended once at every opacity, as
     * {@link Canvas#saveLayer} draws it. Every other widget opens nothing here.
     */
    public final void paintWidget(Canvas canvas) {
        if (!isVisible()) {
            return;
        }
        float alpha = groupOpacity();
        if (alpha <= 0f) {
            return; // fully transparent: nothing to draw, though it is there for everything else
        }
        if (scene != null && scene.culledFromPaint(this)) {
            return; // partial rendering: this subtree misses the repaint pass
        }
        if (missesClip(canvas)) {
            return; // every pixel of this subtree is clipped away: scrolled out of a viewport
        }
        if (scene != null) {
            scene.metrics().countPaintedWidget();
        }
        int depth = canvas.saveCount();
        boolean completed = false;
        // The paint runs with this widget's locale in scope, so text resolved on the way
        // down answers in this subtree's language; a child's own paintWidget nests its own.
        Locale enclosing = I18n.pushScope(locale());
        // And as the icons' painter: an animated icon this widget paints plays on its clocks.
        if (iconClocks != null) {
            iconClocks.newPass();
        }
        Object enclosingPainter = limn.graphics.internal.IconPlayer.enter(this);
        int inside = depth;
        try {
            if (opacityGroup != null
                    && (alpha < 1f || canvas.blendMode() != limn.graphics.BlendMode.NORMAL)) {
                // A group's picture at 1 too where an ancestor's paint left a blend mode in force:
                // the picture is blended once at every opacity, and a fade arriving at 1 does not
                // jump to each of its draws blending on its own. A group's only: a widget nobody
                // fades draws under that mode as it always did, each draw blending on its own.
                // The layer keeps what the subtree may paint, as far as partial rendering believes
                // it does: each widget's box and outset, a child laid out past an unclipped
                // parent's edge included. A widget that paints past its own outset was already
                // leaving stale pixels, and inside a group it is cut at the layer's edge too.
                float[] b = paintedBounds();
                canvas.saveLayer(b[0], b[1], b[2] - b[0], b[3] - b[1], alpha);
                inside = canvas.saveCount();
            }
            onPaint(canvas);
            ChildTransform through = childTransform;
            if (through == null) {
                paintChildren(canvas);
            } else {
                paintChildrenThrough(canvas, through);
            }
            onPaintOverlay(canvas);
            completed = true;
        } finally {
            limn.graphics.internal.IconPlayer.leave(enclosingPainter);
            I18n.popScope(enclosing);
            int leaked = canvas.saveCount() - inside;
            if (leaked != 0 && completed) {
                reportUnbalancedPaint(leaked);
            }
            if (canvas.saveCount() != depth) {
                canvas.restoreToCount(depth); // and the layer's restore composites it
            }
        }
    }

    /**
     * Paints the children through the matrix a transform container draws them with, which the hit
     * test, the conversions, the damage and the culling all read too, so that the pointer finds a
     * child where it is drawn. A translation and a scale, a flip seen flat among them, are drawn
     * straight: the canvas is moved and scaled about the widget's origin, every clip inside stays
     * an exact rectangle and the glyphs keep their grid, so the frame costs only the pixels the
     * move repaints. A child collapsed to a line or a point is not drawn at all.
     *
     * <p>Any other matrix, a rotation, a skew or a turn, draws the children upright into a picture
     * of their own, in this widget's space, which the canvas lays through the matrix
     * ({@link Canvas#saveLayer(float, float, float, float, float, limn.math.Mat4)}): every clip
     * inside is an exact rectangle again and {@link Canvas#clipBounds()} answers, so what scrolled
     * out of a view inside is skipped as it is upright. The picture keeps what the children paint,
     * each widget's box grown by a pixel and its outset, before the matrix; the canvas cuts it to
     * what the clip lets be seen.
     */
    private void paintChildrenThrough(Canvas canvas, ChildTransform through) {
        if (through.drawsNothing) {
            return;
        }
        if (!through.axisAligned) {
            float[] b = PAINTED_BOUNDS;
            paintedRect(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
                    Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, false, b);
            if (!(b[2] > b[0] && b[3] > b[1])) {
                return; // no child paints anything
            }
            canvas.saveLayer(b[0], b[1], b[2] - b[0], b[3] - b[1], 1f, through.asMat4());
            try {
                paintChildren(canvas);
            } finally {
                canvas.restore();
            }
            return;
        }
        canvas.save();
        try {
            canvas.translate(through.paintX, through.paintY);
            canvas.scale(through.paintScaleX, through.paintScaleY);
            paintChildren(canvas);
        } finally {
            canvas.restore();
        }
    }

    /**
     * Whether a change anywhere among the children is seen past where it is drawn: the picture they
     * are drawn into is minified past two to one somewhere, and the canvas then lays it through a
     * mipmap chain, whose coarser levels average each texel with its neighbours across the picture,
     * in every direction, however little the picture is minified in that one. A pixel changed in
     * the picture moves the levels around it, and what the composite shows several pixels away; a
     * pass cut to the change's own bounds would leave those pixels as the frame before drew them.
     * Taken over what the children paint upright, the picture's own rectangle, at its corners, as
     * the canvas takes the minification over the part it can see, which is no larger: so this
     * answers yes wherever the canvas makes a chain, and the damage of {@link #invalidate()} under
     * it is the whole picture.
     */
    final boolean spreadsChildChanges() {
        ChildTransform through = childTransform;
        if (through == null || through.axisAligned || through.drawsNothing) {
            return false;
        }
        float[] b = PAINTED_BOUNDS;
        paintedRect(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, false, b);
        return b[2] > b[0] && b[3] > b[1] && through.minification(b[0], b[1], b[2], b[3]) > 2;
    }

    /** The rectangle {@link #paintedBounds()} answers in; one, since the paint runs on the UI thread. */
    private static final float[] PAINTED_BOUNDS = new float[4];

    /**
     * What this widget and its subtree may paint, in this widget's coordinates, as partial
     * rendering reckons each widget's paint: its box grown by the pixel the antialiasing reaches
     * and its {@link #paintOutset()}, for this widget and every visible descendant, each cut where
     * an ancestor below this one clips its children, and none for a descendant {@link
     * limn.scene.layout.Opacity} container at 0. The picture a fade draws into, and what a change
     * of an opacity repaints: the widget's own
     * box and outset left out a child laid out past the edge of a parent that does not clip, a
     * badge or a focus ring flush with the edge, which the layer cut while the parent faded and
     * which a partial frame did not repaint.
     *
     * <p>Into a buffer of the class's, read before anything else asks: {@code x0, y0, x1, y1}.
     * A walk of the subtree, on frames that fade it, which the paint walks too; it allocates
     * nothing.
     *
     * @return the bounds, {@code x0, y0, x1, y1}; valid until the next call
     */
    final float[] paintedBounds() {
        float[] b = PAINTED_BOUNDS;
        paintedRect(b);
        return b;
    }

    /**
     * What this widget and its subtree paint, into {@code out} as {@code x0, y0, x1, y1} in this
     * widget's own space: its box grown by a pixel and its outset, and each visible child's own
     * answer moved to where this widget draws it, through the matrix it draws its children with,
     * and cut where it clips them, the antialiased pixel past the clip kept, as the damage clamp
     * keeps it. Children first, into the same array, so the walk holds four floats a level on the
     * stack and allocates nothing.
     *
     * <p>From the children up, because a matrix at any level moves everything under it: the walk
     * that carried offsets down could not carry a scale. A transform container away from rest and
     * an opacity container paint nothing of their own, so what each paints is exactly what its
     * child paints where it draws it, and not its box grown by its outset, the reach partial
     * rendering reads, which is one number for every side and, round a moved child, its overhang:
     * an {@code Opacity} container round a drawer slid to the end would otherwise make a layer as
     * much wider toward the start.
     */
    private void paintedRect(float[] out) {
        if (opacityGroup != null || (transformGroup != null && childTransform != null)) {
            paintedRect(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
                    Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, true, out);
            if (out[2] > out[0] && out[3] > out[1]) {
                return;
            }
        }
        float outset = 1 + declaredOutset();
        paintedRect(-outset, -outset, width + outset, height + outset, true, out);
    }

    /**
     * Where this widget's children are drawn, each with what it paints, through the matrix it draws
     * them with, in its own space: what a change of that matrix damages, before and after. All four
     * {@code NaN} when no child paints anything.
     *
     * @return the bounds, {@code x0, y0, x1, y1}; valid until the next call
     */
    final float[] childrenPaintedBounds() {
        float[] b = PAINTED_BOUNDS;
        paintedRect(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, true, b);
        if (!(b[2] > b[0] && b[3] > b[1])) {
            b[0] = Float.NaN;
            b[1] = Float.NaN;
            b[2] = Float.NaN;
            b[3] = Float.NaN;
        }
        return b;
    }

    /**
     * {@link #paintedRect(float[])} from a rectangle of this widget's own, {@code (x0, y0)} to
     * {@code (x1, y1)}, which may be empty: the union with every visible child's painted rectangle,
     * moved and cut as this widget draws it, through the matrix it draws its children with when
     * {@code throughMatrix} holds, and upright otherwise, as they are drawn into the picture the
     * matrix lays.
     */
    private void paintedRect(float x0, float y0, float x1, float y1, boolean throughMatrix, float[] out) {
        boolean clips = clipsChildren();
        ChildTransform through = throughMatrix ? childTransform : null;
        if (through == null || !through.drawsNothing) {
            for (int i = 0; i < children.size(); i++) {
                Widget<?> child = children.get(i);
                if (!child.isVisible() || child.groupOpacity() <= 0f) {
                    continue; // paints nothing, and nothing under it either
                }
                child.paintedRect(out);
                float cx0 = out[0] + child.x;
                float cy0 = out[1] + child.y;
                float cx1 = out[2] + child.x;
                float cy1 = out[3] + child.y;
                if (through != null) {
                    through.bounds(cx0, cy0, cx1, cy1, out);
                    if (Float.isNaN(out[0])) {
                        continue; // behind the eye
                    }
                    cx0 = out[0];
                    cy0 = out[1];
                    cx1 = out[2];
                    cy1 = out[3];
                }
                if (clips) {
                    cx0 = Math.max(cx0, clipX(child) - 1);
                    cy0 = Math.max(cy0, clipY(child) - 1);
                    cx1 = Math.min(cx1, clipX(child) + clipWidth(child) + 1);
                    cy1 = Math.min(cy1, clipY(child) + clipHeight(child) + 1);
                }
                if (cx1 > cx0 && cy1 > cy0) {
                    x0 = Math.min(x0, cx0);
                    y0 = Math.min(y0, cy0);
                    x1 = Math.max(x1, cx1);
                    y1 = Math.max(y1, cy1);
                }
            }
        }
        out[0] = x0;
        out[1] = y0;
        out[2] = x1;
        out[3] = y1;
    }

    /** The clocks of the animated icons this widget paints, made at the first. */
    final IconClocks iconClocks() {
        IconClocks clocks = iconClocks;
        if (clocks == null) {
            clocks = new IconClocks(this);
            iconClocks = clocks;
        }
        return clocks;
    }

    /**
     * Whether this widget's box, grown by {@link #paintReach()} and the pixel analytic
     * antialiasing feathers, lies wholly outside the canvas's current clip. The same test partial
     * rendering makes against its pass rect ({@code Scene.culledFromPaint}), made against the
     * clip instead, so that a ScrollView over a long column walks and emits only the rows that
     * can show: without it every scrolled-out row still ran its paint and put its quads in the
     * batch for the GPU to discard. A canvas that cannot report its clip answers null, and then
     * nothing is skipped.
     */
    private boolean missesClip(Canvas canvas) {
        Rect clip = canvas.clipBounds();
        if (clip == null) {
            return false;
        }
        float outset = 1 + paintReach();
        boolean misses = width + outset <= clip.x() || -outset >= clip.x() + clip.width()
                || height + outset <= clip.y() || -outset >= clip.y() + clip.height();
        // Unless something under it is drawn moved into the clip: a drawer slid past this box is
        // painted from here whatever the box says.
        return misses && !drawsMovedChildIn(clip.x(), clip.y(), clip.x() + clip.width(), clip.y() + clip.height());
    }

    /**
     * Whether a widget at or under this one draws its children moved into the rectangle
     * {@code (x0, y0)} to {@code (x1, y1)} of this widget's space: where they are drawn, the pixel
     * the antialiasing reaches and their outsets included. What lets a repaint through this
     * widget's box to a child a transform moved past it, which a pass that culled by the box alone
     * would skip and leave stale. With no matrix in the scene, the usual case, one test of an
     * empty list.
     */
    final boolean drawsMovedChildIn(float x0, float y0, float x1, float y1) {
        if (scene == null) {
            return false;
        }
        List<Widget<?>> moved = scene.transformed();
        for (int i = 0; i < moved.size(); i++) {
            Widget<?> mover = moved.get(i);
            if (mover.isAtOrUnder(this)) {
                float[] b = MOVED_BOUNDS;
                mover.drawnChildrenBounds(this, true, b);
                if (b[2] > x0 && b[0] < x1 && b[3] > y0 && b[1] < y1) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * {@link #drawsMovedChildIn} for a rectangle of the scene, which is what a repaint pass culls
     * by: each moved widget's drawn children taken all the way up through every matrix.
     */
    final boolean drawsMovedChildInScene(float x0, float y0, float x1, float y1) {
        if (scene == null) {
            return false;
        }
        List<Widget<?>> moved = scene.transformed();
        for (int i = 0; i < moved.size(); i++) {
            Widget<?> mover = moved.get(i);
            if (mover.isAtOrUnder(this)) {
                float[] b = MOVED_BOUNDS;
                mover.drawnChildrenBounds(mover, true, b);
                if (!Float.isNaN(b[0])) {
                    mover.localToSceneBounds(b[0], b[1], b[2], b[3], b);
                }
                if (b[2] > x0 && b[0] < x1 && b[3] > y0 && b[1] < y1) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Class names already reported, so a widget painted every frame is named once and not 60 times. */
    private static final java.util.Set<String> UNBALANCED_REPORTED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private void reportUnbalancedPaint(int leaked) {
        String name = getClass().getName();
        if (UNBALANCED_REPORTED.add(name)) {
            System.getLogger(Widget.class.getName()).log(System.Logger.Level.WARNING,
                    "{0} returned from paint with {1} unbalanced save(s); the canvas was trimmed "
                            + "back, but the widget should restore what it saves",
                    name, leaked);
        }
    }

    /**
     * How far beyond this widget's bounds its own painting may reach, in logical
     * points: a drop shadow, a glow, a focus ring. Partial rendering uses it both
     * ways: {@link #invalidate()} damage grows by it, and a repaint pass skips this
     * subtree only when bounds + outset miss the pass region; painting farther than
     * declared leaves stale pixels.
     *
     * <p><b>Each widget declares what it paints itself, and that is enough.</b> {@code Label}
     * declares its icon's overhang, {@code Button}, {@code Checkbox} and {@code RadioButton} the
     * focus ring they draw outside their box. What is around a widget learns it from there: as
     * each layout ends, every widget that does not {@linkplain #clipsChildren() clip its children}
     * works out how far they, with everything under them, paint past its own box, and both uses
     * above take that when it is the larger. So a shadow is repainted through any number of rows
     * and columns, none of which declares it. A widget whose answer grows between layouts says so
     * with the {@link #invalidate()} it owes anyway; a change nobody announces, a palette with
     * larger shadows, is found at the whole repaint it brings, and one that follows
     * {@link #isEnabled()} as the flag changes. One that follows something else of an ancestor's
     * is that ancestor's to announce, with a {@link #markNeedsLayout()}.
     *
     * <p>The layouts the toolkit ships answer something here all the same, for a child that draws
     * a focus ring and does not declare it: the reach the theme gives a ring, or the number given
     * to their public {@code paintOverflow}. A layout an application writes inherits that by
     * extending {@code limn.scene.layout.Container}.
     *
     * <p>Asked of every widget a repaint pass considers, and on every {@code invalidate()},
     * so an override answers in constant time without allocating: a number held or looked
     * up, never a walk over the children. An infinite one repaints the window each time. Default
     * {@code 0}: everything stays inside the bounds, which is true for most leaves.
     */
    protected float paintOutset() {
        return 0;
    }

    /** Widget's own background/content, in local coordinates. */
    protected void onPaint(Canvas canvas) {
    }

    /**
     * Whether {@link #paintChildren} clips its children to this widget's
     * bounds (scroll views, list viewports, tab strips). Partial rendering
     * uses it to clamp a descendant's {@link #invalidate()} damage to the
     * visible region; a widget scrolled out of view damages nothing. Any
     * override that clips in {@code paintChildren} should also override this, and one whose clip
     * is smaller than its box for some child should override the four clip accessors below too.
     * One whose answer changes asks for a {@link #markNeedsLayout()} as it does: what its children
     * paint past it is worked out as it is laid out, and counts for nothing while it clips them.
     */
    protected boolean clipsChildren() {
        return false;
    }

    /**
     * The left edge, in this widget's own coordinates, of the rectangle {@link #clipsChildren()}
     * clips {@code child} to.
     *
     * <p>The whole box by default. A widget that paints one child inside an inset -- a scroll pane
     * whose reserved gutters hold its bars, clipping the content to the viewport and the bars to
     * the box -- answers per child, so that {@link #isShowing()} and the damage clamp agree with
     * what it paints: until it did, a descendant lying wholly inside the gutter was published on
     * screen in the very rectangle the bar occupies. Consulted only while {@code clipsChildren()}
     * is true, and it must not allocate, because the showing test runs for every node of every
     * accessible walk.
     *
     * @param child the direct child the clipped descendant is under
     * @return the clip rectangle's left edge
     */
    protected float clipX(Widget<?> child) {
        return 0;
    }

    /**
     * The top edge of the rectangle this widget clips {@code child} to; see {@link #clipX(Widget)}.
     *
     * @param child the direct child the clipped descendant is under
     * @return the clip rectangle's top edge
     */
    protected float clipY(Widget<?> child) {
        return 0;
    }

    /**
     * The width of the rectangle this widget clips {@code child} to; see {@link #clipX(Widget)}.
     *
     * @param child the direct child the clipped descendant is under
     * @return the clip rectangle's width
     */
    protected float clipWidth(Widget<?> child) {
        return width;
    }

    /**
     * The height of the rectangle this widget clips {@code child} to; see {@link #clipX(Widget)}.
     *
     * @param child the direct child the clipped descendant is under
     * @return the clip rectangle's height
     */
    protected float clipHeight(Widget<?> child) {
        return height;
    }

    /**
     * Children pass; override to clip (e.g. scroll views).
     *
     * <p>Indexed rather than an enhanced {@code for}, for the reason {@code Scene}'s own overlay
     * loop already carries: an iterator here is an allocation per widget per frame, and an idle
     * window is the one place in this toolkit that is not allowed to allocate at all. A subtree of
     * two hundred widgets was paying two hundred short-lived objects a frame to walk a list it can
     * index.
     */
    protected void paintChildren(Canvas canvas) {
        for (int i = 0; i < children.size(); i++) {
            Widget<?> child = children.get(i);
            canvas.save();
            try {
                canvas.translate(child.x, child.y);
                child.paintWidget(canvas);
            } finally {
                // In a finally so a widget that throws mid-paint cannot leak
                // canvas state: the frame is contained higher up (see Crashes),
                // but every ancestor in the unwind would otherwise leave a
                // save() behind and the "unbalanced save()/restore()" warning
                // would fire for a bug that has nothing to do with balance,
                // masking the real ones.
                canvas.restore();
            }
        }
    }

    /** Painted after children (scrollbars, focus rings…). */
    protected void onPaintOverlay(Canvas canvas) {
    }

    // ---------------------------------------------------------------- events

    // One entry for every hit test, with one preamble, and a hook for what a widget decides
    // itself (ADR 072 §3.2, seam A). Until 2026-10-18 hitTest was the overridable method, and
    // ListView, Tree and Table each copied the visible, enabled and bounds checks word for word,
    // and every container that answered for its children mapped a point into them by
    // subtracting child.x() itself: a mapping no ancestor could ever change, nor a check it
    // forgot. The scene also filtered inert subtrees after the walk for that reason.

    /**
     * The deepest widget under a point, this one, or {@code null}: what a press at the point
     * lands on. The point is in this widget's space; {@link #sceneToLocal(float, float)} turns a
     * scene point into it.
     *
     * <p>{@code null} for a widget that is not {@linkplain #isVisible() visible} or not
     * {@linkplain #isEnabled() enabled}, for one whose subtree is passing out of reach, and for a
     * point outside its box, a point of {@code NaN} included; otherwise what {@link #onHitTest}
     * answers. One exception to the box: a widget that does not {@linkplain #clipsChildren() clip}
     * its children lets a point outside it through to a descendant drawn moved there, and answers
     * that descendant or {@code null}, never itself. Final, so that these hold for every widget and
     * no container's own answer can skip them: a widget decides only where, inside itself, a point
     * that reached it lands.
     *
     * @param localX the point's x in this widget's space
     * @param localY the point's y in this widget's space
     * @return the widget the point lands on, or {@code null} to let it through to what is beneath
     */
    public final @Nullable Widget<?> hitTest(float localX, float localY) {
        if (!isVisible() || !enabled || inert) {
            return null;
        }
        // Asked as "inside" rather than as "outside", so that NaN, a point no plane of this
        // widget holds, fails every comparison and counts as outside.
        boolean inside = localX >= 0 && localY >= 0 && localX < width && localY < height;
        if (!inside && !drawsMovedChildAt(localX, localY)) {
            return null;
        }
        Widget<?> hit = onHitTest(localX, localY);
        // Outside its box a widget only lets the point through to what it draws there; it is
        // not hit there itself.
        return inside || hit != this ? hit : null;
    }

    /**
     * Whether this widget draws, at a point outside its own box, a child that a widget at or
     * under it moves there with its matrix: a drawer slid past its parent's edge is drawn there by
     * every parent that does not clip it, and must be hit there too. A widget that clips its
     * children draws nothing outside, and with no matrix in the scene, which is the usual case,
     * this costs one test of an empty list.
     *
     * <p>The test is against the bounds of what each moved widget draws, its children's boxes
     * through its matrix and up to here; the exact answer, a point on the drawn child or beside
     * it, is the child's own hit test, reached through the inverse matrix.
     */
    private boolean drawsMovedChildAt(float localX, float localY) {
        if (scene == null || clipsChildren() || Float.isNaN(localX) || Float.isNaN(localY)) {
            return false;
        }
        List<Widget<?>> moved = scene.transformed();
        for (int i = 0; i < moved.size(); i++) {
            Widget<?> mover = moved.get(i);
            if (mover.isAtOrUnder(this) && mover.drawsChildrenAt(this, localX, localY)) {
                return true;
            }
        }
        return false;
    }

    /** @return whether this widget is {@code ancestor} or lies under it */
    private boolean isAtOrUnder(Widget<?> ancestor) {
        for (Widget<?> w = this; w != null; w = w.parent) {
            if (w == ancestor) {
                return true;
            }
        }
        return false;
    }

    /** The rectangle {@link #drawnChildrenBounds} works in; one, since hit tests and paints run on the UI thread. */
    private static final float[] MOVED_BOUNDS = new float[4];

    /**
     * Whether the bounds of where this widget draws its visible children, carried up to
     * {@code ancestor}'s space, hold the point given in it.
     */
    private boolean drawsChildrenAt(Widget<?> ancestor, float x, float y) {
        float[] b = MOVED_BOUNDS;
        drawnChildrenBounds(ancestor, false, b);
        return x >= b[0] && x < b[2] && y >= b[1] && y < b[3];
    }

    /**
     * The bounds of where this widget draws its visible children through its matrix, carried up to
     * {@code ancestor}'s space, into {@code out} as {@code x0, y0, x1, y1}: their boxes for the
     * pointer, which hits a box, and for a paint grown by the pixel the antialiasing reaches and
     * each child's own outset. All four {@code NaN} when nothing is drawn: no matrix, no visible
     * child, a collapsed one, or all of it behind the eye.
     */
    private void drawnChildrenBounds(Widget<?> ancestor, boolean painted, float[] out) {
        ChildTransform transform = childTransform;
        float x0 = Float.POSITIVE_INFINITY;
        float y0 = Float.POSITIVE_INFINITY;
        float x1 = Float.NEGATIVE_INFINITY;
        float y1 = Float.NEGATIVE_INFINITY;
        if (transform != null && !transform.drawsNothing) {
            for (int i = 0; i < children.size(); i++) {
                Widget<?> child = children.get(i);
                if (child.isVisible()) {
                    float grow = painted ? 1 + child.paintReach() : 0;
                    x0 = Math.min(x0, child.x - grow);
                    y0 = Math.min(y0, child.y - grow);
                    x1 = Math.max(x1, child.x + child.width + grow);
                    y1 = Math.max(y1, child.y + child.height + grow);
                }
            }
        }
        if (!(x1 > x0 && y1 > y0)) {
            out[0] = Float.NaN;
            out[1] = Float.NaN;
            out[2] = Float.NaN;
            out[3] = Float.NaN;
            return;
        }
        transform.bounds(x0, y0, x1, y1, out);
        for (Widget<?> w = this; w != ancestor && !Float.isNaN(out[0]); w = w.parent) {
            out[0] += w.x;
            out[1] += w.y;
            out[2] += w.x;
            out[3] += w.y;
            ChildTransform above = w.parent.childTransform;
            if (above != null) {
                above.bounds(out[0], out[1], out[2], out[3], out);
            }
        }
    }

    /**
     * What this widget answers for a point that reached it: one of its children's answers,
     * itself, or {@code null} to let the point through to what is beneath it. Called by
     * {@link #hitTest} only for a widget that is visible, enabled and in reach, with the point
     * inside its box or where it draws a descendant moved past it, so an override checks none of
     * that again.
     *
     * <p>The default asks each child through {@link #hitTestChild}, the last first because it is
     * painted on top, and answers the first that is hit, or this widget when none is. A widget
     * overrides it to ask one child before the others (a scroll bar over the content it scrolls),
     * to keep a part of itself from its children, or to be transparent to the pointer.
     *
     * @param localX the point's x in this widget's space
     * @param localY the point's y in this widget's space
     * @return the widget the point lands on, or {@code null}
     */
    protected @Nullable Widget<?> onHitTest(float localX, float localY) {
        for (int i = children.size() - 1; i >= 0; i--) {
            Widget<?> hit = hitTestChild(children.get(i), localX, localY);
            if (hit != null) {
                return hit;
            }
        }
        return this;
    }

    /**
     * Asks one child what a point lands on: maps the point from this widget's space into the
     * child's and calls the child's {@link #hitTest}. The only way a widget reaches a child's
     * hit test, so that where this widget draws the child, and not only where layout put it, is
     * where the pointer finds it: {@code null} where this widget {@linkplain #clipsChildren()
     * clips} the child away, its {@linkplain #clipX(Widget) clip rectangle} for that child.
     *
     * @param child  a child of this widget
     * @param localX the point's x in this widget's space
     * @param localY the point's y in this widget's space
     * @return what the child answers
     * @throws IllegalArgumentException if {@code child} is not a child of this widget
     */
    protected final @Nullable Widget<?> hitTestChild(Widget<?> child, float localX, float localY) {
        if (child.parent != this) {
            throw new IllegalArgumentException("not a child of this widget: " + child);
        }
        if (clipsChildren()) {
            // Where this widget cuts the child away the child is not drawn, so it is not hit
            // there either: until 2026-10-18 content lying under a scroll pane's reserved gutter
            // took the press meant for the gutter, and the tree and the table each checked their
            // viewport by hand. The clip is in this widget's own space, before any matrix it
            // draws the child through, as the paint applies it.
            float cx = clipX(child);
            float cy = clipY(child);
            if (!(localX >= cx && localY >= cy
                    && localX < cx + clipWidth(child) && localY < cy + clipHeight(child))) {
                return null;
            }
        }
        float x = localX;
        float y = localY;
        ChildTransform transform = childTransform;
        if (transform != null) {
            // Back through the matrix the child is drawn with: NaN where no point of its plane
            // is drawn here, which the child's entry counts as outside.
            x = transform.unmapX(localX, localY);
            y = transform.unmapY(localX, localY);
        }
        return child.hitTest(x - child.x, y - child.y);
    }

    /**
     * When this widget is the active modal overlay, whether a pointer hit at the
     * given <b>scene</b> point should fall through to the content beneath it
     * instead of being captured. Default {@code false}: an overlay owns all
     * pointer input. The in-scene menu overrides this so the menu bar behind the
     * fullscreen fallback keeps hover-switching and its cursor, exactly as it does
     * when the menu is a separate native window.
     */
    protected boolean overlayPassesPointer(float sceneX, float sceneY) {
        return false;
    }

    /** Mouse events (bubbling); call {@code event.consume()} when handled. */
    protected void onMouseEvent(MouseEvent event) {
    }

    /** Key events (focused widget first, then ancestors). */
    protected void onKeyEvent(KeyEvent event) {
    }

    /**
     * Whether this widget can do an editing command now: copy with something selected, paste
     * with something to paste, undo with something to take back. {@link Scene#canEdit} asks the
     * widget that has the keyboard and then each of its ancestors, and a menu's item of an
     * editing role is enabled by the answer.
     *
     * <p>A widget answers for the commands it takes from the keyboard, and does for the command
     * what it does for the key.
     *
     * @return {@code false} here: a widget edits nothing until it says so
     */
    protected boolean onCanEdit(EditCommand command) {
        return false;
    }

    /**
     * Does an editing command, as the user's own act. Called on the first widget, from the one
     * with the keyboard upward, whose {@link #onCanEdit} answered {@code true}.
     *
     * @return whether it was done
     */
    protected boolean onEdit(EditCommand command) {
        return false;
    }

    /** Committed text input (focused widget first, then ancestors). */
    protected void onCharTyped(CharEvent event) {
    }

    /**
     * In-progress IME composition ("preedit") for this widget while it is
     * focused: the still-composing text, shown inline but not yet committed
     * (the commit later arrives as {@link #onCharTyped}). Only widgets that
     * {@linkplain #acceptsTextInput() accept text input} receive it. Default:
     * ignored.
     */
    protected void onPreedit(PreeditEvent event) {
    }

    /**
     * Whether this widget edits text and should drive the platform input method
     * (IME): the scene enables the IME while such a widget holds focus and
     * disables it otherwise, so composition never intercepts keys meant for
     * non-text UI. Text widgets override this to {@code true}. Default:
     * {@code false}.
     */
    protected boolean acceptsTextInput() {
        return false;
    }

    /**
     * The caret rectangle in <em>scene</em> coordinates (logical points) used to
     * place the IME candidate window; {@code null} when there is no caret to
     * anchor (or the widget is not laid out yet). Consulted by the scene only
     * while this widget is focused and {@link #acceptsTextInput()} is true.
     */
    protected limn.graphics.@Nullable Rect caretRect() {
        return null;
    }

    /**
     * Asked when a drag may begin on this widget: the pointer was pressed here and has moved a few
     * points, or the drag key was pressed while this widget had the focus. The question bubbles
     * from the widget under the pointer, and the first {@code Drag} answered starts the drag; the
     * press is then over for the widget that had it. Default: {@code null}, which leaves the
     * gesture to the {@code DRAG} events it has always been.
     *
     * @param event where the press began, and whether the keyboard asked
     * @return what to drag, or null
     */
    protected limn.transfer.@Nullable Drag onDragStart(DragStartEvent event) {
        return null;
    }

    /**
     * A drag is over this widget, or has moved on it. A widget that would take what is offered
     * calls {@code event.accept()} and marks where the drop would land; one that says nothing
     * passes the question to its parent, and may show that it refuses. The question goes to the
     * widget under the pointer and then to each enabled ancestor in turn, up to the first that
     * accepts. It is asked again on every move, so that the answer can depend on the place, and
     * again when the content under a still pointer scrolls: a pointer drag resting near an edge
     * of a scrolling view it is over, or past one, scrolls that view. In a keyboard drag only the
     * widget the drag key, Tab or an arrow brings the drag to is asked. Files dragged in from the
     * system arrive the same way, their offer holding {@code DataFormat.FILES}. Whatever this
     * draws, accepting or not, {@link #onDragExit} takes away. Default: says nothing.
     *
     * @param event what is offered and where
     */
    protected void onDragOver(DragEvent event) {
    }

    /**
     * The drag this widget was last asked about in {@link #onDragOver} is no longer over it,
     * whether it accepted or not: whatever it drew for the drag goes, the mark of the drop's
     * place or the sign that it refuses. It comes once, at the first of these: a move whose
     * question no longer reaches this widget (the pointer left it, or a widget under the pointer
     * accepted before it was asked); the drag called off, by Escape, another button, the window
     * losing the focus or the source leaving; the drag leaving the window; the drop, on another
     * widget or over this one with no widget taking it; this widget taken out of the scene,
     * hidden or disabled while the drag is over it. In a keyboard drag a widget that does not
     * accept hears it at once, the drag going on to the next, and the target when the drag moves
     * on or ends. A drag from another window or program is told the same. Never after
     * {@link #onDrop}: the widget handed the drop hears no exit. Default: nothing.
     *
     * @param event the drag as it leaves
     */
    protected void onDragExit(DragEvent event) {
    }

    /**
     * What was dragged is dropped here: on the widget that accepted it last. Read what is wanted
     * from {@code event.offer()} and carry out {@code event.action()}; whatever marked the place
     * goes now, since no {@link #onDragExit} follows. Default: nothing.
     *
     * @param event what was dropped and where
     */
    protected void onDrop(DropEvent event) {
    }

    // ------------------------------------------------------------- the change channel

    /**
     * The watchers of this widget alone, null until the first one arrives: four bytes on a widget
     * nobody watches, which is most widgets most of the time. Swapped rather than mutated, so a
     * dispatch in flight keeps walking the array it started with.
     */
    private ChangeObserver[] watchers;

    private static final ChangeObserver[] NO_WATCHERS = new ChangeObserver[0];

    /**
     * How deep the UI thread is inside a paint. Read by every announcement, so the rule that
     * <b>nothing announces from inside a paint</b> is enforced rather than promised.
     *
     * <p>On the thread and not on a {@link Scene}, because a widget mutated during a paint need
     * not belong to the scene being painted, or to any scene at all; a counter and not a boolean,
     * because nesting must not clear it early. There is exactly one UI thread in a process and
     * both the paint and every announcement are confined to it, so this is a plain field that one
     * thread writes and reads.
     *
     * <p>A widget may draw another scene from its own paint, and that scene's frame ticks and lays
     * out before it paints, which is no paint: the scene {@linkplain #suspendPaint sets the count
     * aside} for it. What the outer paint protects is then held by its scene
     * ({@link Scene#isPainting}), which {@link #checkNotPainting} asks as well.
     */
    private static int paintDepth;

    /** Raised by {@link Scene} around a paint pass. */
    static void beginPaint() {
        paintDepth++;
    }

    /** Lowered by {@link Scene}, in a {@code finally}. */
    static void endPaint() {
        paintDepth--;
    }

    /**
     * Sets the count aside for a frame or a layout of a scene that a paint of another may be
     * drawing.
     *
     * @return what {@link #resumePaint} must be given back, in a {@code finally}
     */
    static int suspendPaint() {
        int depth = paintDepth;
        paintDepth = 0;
        return depth;
    }

    /** Puts back what {@link #suspendPaint} set aside. */
    static void resumePaint(int depth) {
        paintDepth = depth;
    }

    /**
     * Watches every change to this widget, from every origin, without touching whatever handler
     * the application registered.
     *
     * <p>A watcher hears what a handler does not: a value a caller wrote, a selection the widget
     * adjusted by itself, a focus move, a label's new text. It is the channel a two-way binding,
     * an inspector, a test and anything describing this tree to something outside it uses, and
     * any number of parties may use it at once without being able to disturb each other or the
     * application.
     *
     * <p>The subscription belongs to the widget: it survives detach and re-attach, costs nothing
     * to keep across the mount and unmount a recycled list cell performs on every frame of a
     * scroll, and dies with the widget, so there are no weak references here and none are needed.
     * <b>A late subscriber is owed nothing</b> -- there is no replay and no priming call, because
     * nothing can enumerate every aspect of an arbitrary widget and a synthetic change is
     * indistinguishable from a real one to a listener that pushes an undo entry or plays a sound.
     * What a late subscriber does instead is read the widget: subscribe, then read.
     *
     * @param observer told about every change to this widget; never null
     * @return a handle that unregisters; cancelling it twice is a no-op. UI thread
     */
    public final Subscription observeChanges(ChangeObserver observer) {
        Ui.checkUiThread();
        Objects.requireNonNull(observer, "observer");
        watchers = Listeners.added(watchers, observer, NO_WATCHERS);
        return new WatcherHandle(observer);
    }

    /** One registration, dropped once: a second cancel has nothing left to take off the array. */
    private final class WatcherHandle implements Subscription {

        private ChangeObserver observer;

        WatcherHandle(ChangeObserver observer) {
            this.observer = observer;
        }

        @Override
        public void cancel() {
            Ui.checkUiThread();
            ChangeObserver taken = observer;
            if (taken == null) {
                return;
            }
            observer = null;
            watchers = Listeners.removed(watchers, taken);
        }
    }

    /**
     * Announces a change that has already settled, and then runs the handler if the origin is
     * {@code USER}: the last statement of an ordinary mutator, after the state, the layout marks,
     * the focus move and the reveal.
     *
     * <p>Exactly {@link #announceChange} followed by {@link #runHandler} -- the two halves in one
     * call, which is what every seam but a compound's wants. The order it delivers in is the
     * guarantee:
     *
     * <ol>
     * <li>this widget's watchers, in registration order;</li>
     * <li>the watchers of the scene this widget is in, if it is in one;</li>
     * <li>this widget's handler, if the origin is {@code USER}.</li>
     * </ol>
     *
     * <p>The handler runs <b>last</b>, and that is load-bearing rather than arbitrary: a handler
     * may mutate other widgets and each of those mutations announces itself as it happens, so a
     * handler that ran first would have every consequence of a change announced before the change
     * itself, and a watcher would see a label's new text before the checkbox that caused it.
     *
     * <p>Announce only what moved: a mutator handed the state it already holds calls nothing.
     * Where a call moved other aspects on its way to its own, those are announced in the order
     * they settled and the call's own aspect last, which is the signal that the call is finished.
     *
     * @param change what changed on this widget, and what moved it
     * @throws IllegalStateException if called from inside a paint. UI thread
     */
    protected final void notifyChange(Change change) {
        announceChange(change);
        runHandler(change);
    }

    /**
     * The announcing half alone: this widget's watchers, then its scene's watchers, and no
     * handler at any origin.
     *
     * <p>For a compound whose members must all be announced before any handler runs -- a radio
     * group's leaver and enterer -- which is its only caller in this repository. <b>A seam that
     * calls this owes a matching {@link #runHandler} for the same change</b>, or it has silently
     * disabled the application's handler.
     *
     * @param change what changed on this widget, and what moved it
     * @throws IllegalStateException if called from inside a paint. UI thread
     */
    protected final void announceChange(Change change) {
        checkNotPainting(change.aspect());
        announce(change);
    }

    /**
     * The handler half alone: runs this widget's handler for a change this widget has already
     * announced, and nothing at any origin but {@code USER}.
     *
     * <p>It takes the whole change rather than its aspect, because the origin is what decides
     * whether the handler runs at all -- which is what lets a compound seam hand it every member's
     * change without branching once per member.
     *
     * @param change the change this widget has just announced
     */
    protected final void runHandler(Change change) {
        if (change.origin() == Change.Origin.USER) {
            handleUserChange(change.aspect());
        }
    }

    /**
     * The same as {@link #notifyChange}, for a text edit, taking the edit's shape rather than a
     * built value so that a keystroke on a tree nobody watches constructs nothing. The three
     * numbers come from the editing model, which is the only thing that has them.
     *
     * <p>There is no announce-only sibling: no compound in this repository spans a text edit.
     *
     * <p>It reaches the handler exactly as {@code notifyChange} does, and without a
     * {@code Change} to hand to {@link #runHandler}: the handler half needs only the aspect and
     * the origin, and both are already here. So after every watcher has run it calls
     * {@code handleUserChange(TEXT)} when {@code origin} is {@code USER}, and nothing when it is
     * not -- a user keystroke on a widget nobody watches still reaches the application's handler
     * and still allocates nothing on this path.
     *
     * @param origin what moved the edit
     * @param offset where the damaged range begins, in chars
     * @param removed how many chars it replaced
     * @param inserted how many chars it inserted
     * @throws IllegalStateException if called from inside a paint. UI thread
     */
    protected final void notifyTextEdit(Change.Origin origin, int offset, int removed, int inserted) {
        checkNotPainting(Change.Aspect.TEXT);
        if (watchers != null || (scene != null && scene.hasChangeWatchers())) {
            announce(Change.edit(origin, offset, removed, inserted));
        }
        if (origin == Change.Origin.USER) {
            handleUserChange(Change.Aspect.TEXT);
        }
    }

    /** This widget's watchers and then its scene's, each inside its own try. */
    private void announce(Change change) {
        ChangeObserver[] mine = watchers;
        if (mine != null) {
            for (ChangeObserver observer : mine) {
                try {
                    observer.changed(this, change);
                } catch (Throwable error) {
                    Listeners.failed(CrashPhase.OBSERVER, error);
                }
            }
        }
        if (scene != null) {
            scene.announceChange(this, change);
        }
    }

    /**
     * Runs this widget's application handler for a change it has just announced. Called by
     * {@link #runHandler}, and so by {@link #notifyChange}, only for a {@code USER} origin and
     * after every watcher has run.
     *
     * <p>A component overrides it once and switches on the aspect, reading its own accessors for
     * the payload: a slider passes {@code value()}, a combo box {@code selectedIndex()}, a text
     * field {@code text()}. A component with no handler does not override it.
     *
     * <p><b>An override that does not recognise the aspect must call {@code super}</b>, because a
     * subclass of a component that has a handler inherits that component's dispatch through this
     * method: a {@code SearchField} that overrode this for its own aspect and did not chain would
     * silently delete {@code TextField}'s. The ordering lives in the base class, this is the one
     * link in it a subclass can break, and the contract test drives every subclass through its
     * parent's gestures to catch one that does.
     *
     * @param aspect what changed; the origin is {@code USER} or this is not called
     */
    protected void handleUserChange(Change.Aspect aspect) {
    }

    /**
     * The paint rule, enforced at the announcing site: a paint paints, and announces nothing.
     *
     * <p>Three reasons, and containment is not among them -- a watcher's throw never escapes the
     * frame, because each is invoked inside its own try. A paint is re-run when nothing changed (a
     * resize, an occlusion redraw, a swap-chain re-present), so a notification from one would
     * report a change nobody made. A watcher may legally mutate, and a mutation during a paint
     * lands on a frame that has already laid out. And a mutator must settle its layout marks and
     * then announce, which a mutator running after the pass cannot do: its announcement would be
     * truthful about the state and false about everything the state implies.
     *
     * <p><b>The check sits before the nobody-is-watching early return, deliberately.</b> After it
     * is cheaper and is the wrong place, because it makes the enforcement absent in exactly the
     * state the mistake is made in: a component author writes the offending {@code onPaint} with
     * no watcher anywhere, since a watcher is something a bridge or an inspector attaches later,
     * so the check that would have named the mistake never runs, the habit sets, and the first
     * thing to trip it is a screen reader attaching to a shipped application. What it costs the
     * quiet path is two field reads and their branches.
     *
     * <p>Two questions, because a paint may draw another scene. Inside the innermost paint nothing
     * announces, whatever it belongs to. In the part of a nested frame that is not yet its paint,
     * the widgets of every scene still being painted further out announce nothing either.
     */
    final void checkNotPainting(Change.Aspect aspect) {
        if (paintDepth > 0 || (scene != null && scene.isPainting())) {
            throw new IllegalStateException(
                    "a paint may not announce a change (" + aspect + "): move the mutation out of onPaint");
        }
    }

    // --------------------------------------------------------- accessibility

    /**
     * Says what this widget is, for an assistive technology.
     *
     * <p>Called on the UI thread inside the publish step, with this widget's own locale in scope,
     * and never from a paint. A widget that overrides nothing still gets a node with its bounds,
     * its enabled, focusable, visible and showing states, its language, its children in tree
     * order, the focus and scroll-into-view verbs when it is focusable, and its tooltip as a name
     * when nothing else supplied one. What it does <em>not</em> get is a role: a widget that
     * declares no role, no name, no description, no state, no verb and no facet is scaffolding,
     * and the tree removes it and hoists its children in its place, so that a screen reader hears
     * the controls rather than the boxes.
     *
     * <p><b>Nothing here may allocate.</b> The builder's setters take a facet's fields rather than
     * a facet, and a name is handed over as the localizable string this widget holds rather than
     * as a resolved one, so that a frame which damaged this widget and changed nothing about it
     * costs a comparison and no memory at all. {@link limn.accessibility.Accessibility} states
     * the two rules and what
     * breaks when they are ignored.
     *
     * @param a the node being described; write into it, and never keep it
     */
    protected void onAccessibility(limn.accessibility.Accessibility a) {
    }

    /**
     * Says who one of this widget's children <em>is</em>, before that child describes itself: the
     * {@linkplain limn.accessibility.Accessibility#key(long) identity key} a container that pools
     * its children owns and nothing else can, and, for a container that draws its rows, the
     * {@linkplain limn.accessibility.Accessibility#under(long) synthetic row} the child hangs
     * under.
     *
     * <p>Called on the UI thread before the child's node exists, so the only two things that may
     * be written here are the two above; a fact about the child &mdash; its role, its position,
     * a state &mdash; goes in {@link #onAccessibilityChild}, which runs after the child's own
     * hook. The split is what makes identity right: the child's node is begun
     * under the identifier the key decides, so its name is carried over from the last frame
     * under that identifier, and every node it declares inside itself &mdash; a synthetic child,
     * a widget it holds &mdash; is scoped under it and follows the row when the child is recycled.
     *
     * @param child the child about to be described
     * @param a     the builder, open only for the two identity calls
     */
    protected void onAccessibilityChildIdentity(Widget<?> child, limn.accessibility.Accessibility a) {
    }

    /**
     * Adds what only this widget knows about one of its children: the role a mounted list cell
     * takes, its position in the data, its selected state.
     *
     * <p>Called on the UI thread with the <em>child's</em> node current and this widget's locale
     * in scope, after the child has described itself, so what is written here wins. The child's
     * identity is not decided here but in {@link #onAccessibilityChildIdentity}, which runs
     * first; {@link limn.accessibility.Accessibility#key(long)} refuses to be called from here.
     *
     * <p><b>This is the only place {@link limn.accessibility.Accessibility#delegate} may be
     * called</b>: a verb this widget claims on the child — a list's {@code SELECT} on a row — is
     * published on the child's node and routed to {@link #onAccessibilityChildAction}. The builder
     * refuses a delegation from anywhere else, and refuses one here for a verb the child declared
     * for itself, for a verb that takes an argument, and for {@code FOCUS} or
     * {@code SCROLL_INTO_VIEW} on a focusable child, which the walk performs on its own. A verb
     * <em>written</em> here with {@link limn.accessibility.Accessibility#action} would be
     * dispatched to the child's own {@link #onAccessibilityAction}, which is why a child hook
     * writes facts and delegates verbs.
     *
     * @param child the child being described
     * @param a     the child's node
     */
    protected void onAccessibilityChild(Widget<?> child, limn.accessibility.Accessibility a) {
    }

    /**
     * Performs an action an assistive technology asked of this widget, as the user.
     *
     * <p>Called on the UI thread from a posted task, after the scene has re-checked that this
     * widget is still attached, still enabled with every ancestor, still showing and still
     * reachable. <b>The widget performs its own action</b>: it reaches its own private
     * from-the-user path with its own guards, so an assistive technology's toggle notifies the
     * application exactly as a click does and no component has to grow a public method that
     * re-derives a guard it already has.
     *
     * <p><b>The platform is not told the answer.</b> It was answered from the published snapshot
     * before this ran: the bridge accepts a verb the node publishes and refuses one it does not,
     * synchronously, and the post that reaches here carries no reply back. So {@code false} here is
     * honest bookkeeping and nothing more &mdash; a refused {@code PRESS} raises no {@code INVOKED}
     * &mdash; and the one contract a reader can see is the published one: a node accepts exactly
     * the parameterless verbs in its action facet plus the setters its writable facets imply. A
     * widget that would answer {@code true} for a verb it did not publish is a defect the gallery
     * ratchet in {@code limn-demo} reports; a widget that accepts a synonym publishes it.
     *
     * @param action what was asked; one of the seventeen, including the four that carry an
     *               argument
     * @param arg    the argument, or {@link limn.accessibility.Accessible.Argument#NONE}
     * @return whether this widget did it. {@code false} is the honest answer for a verb it does
     *         not offer.
     */
    protected boolean onAccessibilityAction(limn.accessibility.Accessible.Action action,
                                            limn.accessibility.Accessible.Argument arg) {
        return false;
    }

    /**
     * Performs a verb this widget {@linkplain limn.accessibility.Accessibility#delegate claimed}
     * on one of its widget children: a list's {@code SELECT} on a row that is the application's
     * own cell, published on the row where a reader addresses it and performed by the list,
     * which is the only thing that knows what selecting that row means.
     *
     * <p>Called on the UI thread from a posted task, after the scene re-checked the child the way
     * it re-checks any node an action lands on, and that this widget is still its parent — with one
     * difference: the child need only be visible, and it is this widget that must be showing,
     * because this widget performs the verb and a cursor row kept outside its viewport is not
     * showing. The child is named twice on purpose: by the key this widget gave it in
     * {@link #onAccessibilityChildIdentity}, which is how a pooling container thinks of a row, and
     * by the widget itself, for a container that keys nothing. Every verb the child declared for
     * itself still reaches the child's own {@link #onAccessibilityAction}; only the verbs this
     * widget delegated arrive here.
     *
     * @param child  the child the verb was addressed to
     * @param key    the identity key this widget gave that child, or {@code 0} when it gave none
     * @param action what was asked
     * @param arg    the argument, or {@link limn.accessibility.Accessible.Argument#NONE}
     * @return whether this widget did it
     */
    protected boolean onAccessibilityChildAction(Widget<?> child, long key,
                                                 limn.accessibility.Accessible.Action action,
                                                 limn.accessibility.Accessible.Argument arg) {
        return false;
    }

    /**
     * Performs an action addressed to one of this widget's synthetic children: a menu row, a combo
     * option, a chart series — something this widget draws and never instantiated as a widget.
     *
     * <p>Separate from {@link #onAccessibilityAction} deliberately, and not distinguished by a
     * sentinel key: a model index of zero is a legitimate key, so the two cannot share one hook
     * without the widget having to guess which of them it is in.
     *
     * @param key    the key this widget gave that child when it declared it
     * @param action what was asked
     * @param arg    the argument, or {@link limn.accessibility.Accessible.Argument#NONE}
     * @return whether this widget did it
     */
    protected boolean onSyntheticAction(long key, limn.accessibility.Accessible.Action action,
                                        limn.accessibility.Accessible.Argument arg) {
        return false;
    }

    /**
     * Whether this widget's picture is made partly of the pixels <b>behind</b> it: a wash, a
     * frost, a refraction. Default {@code false}.
     *
     * <p>It exists for one mode and is inert outside it. With partial rendering on, a frame
     * repaints only what was invalidated, and a widget like this can be stale without having
     * changed at all: nothing about it moved, but what it is made of did. That was the mode's known
     * limit, and this is its fix. A widget that answers {@code true} is registered with its scene,
     * and its rectangle joins the damage of any frame whose damage reaches it.
     *
     * <p><b>Reaching it is over-approximated on purpose.</b> What actually stales the picture is a
     * change <em>behind</em> it, and the test here is any intersection, front or back. Deciding
     * front from back means knowing paint order, which the damage list does not carry; the
     * over-approximation costs a repaint of something already being painted over and can never
     * miss one. That is the right way round for a correctness rule.
     *
     * <p>Answer it from the class rather than from state: it is read when the widget joins a
     * scene, not on every frame. A widget whose answer could change with a setter would have to
     * re-register, and nothing in this toolkit needs that &mdash; a backdrop panel is built with
     * an effect and never loses it.
     *
     * @return whether the pixels behind this widget are part of what it draws
     */
    protected boolean paintsFromBackdrop() {
        return false;
    }

    /**
     * How far outside its box a widget that {@linkplain #paintsFromBackdrop() paints from its
     * backdrop} reads the pixels behind it, in points: a blur's radius, a refracting rim's depth.
     * Default 0. Consulted on every frame, so it may follow the widget's state.
     *
     * <p>The scene widens the rectangle it adds to a frame's damage by this much, for two reasons
     * that are the same reason. A change that far from the widget changes its picture, so it has to
     * repaint. And it has to be repainted together with that margin: outside the frame's passes the
     * margin holds the last frame <em>finished</em>, with whatever was painted over it, where a whole
     * frame lets the widget read it before anything later is drawn. A scroll bar laid over the end
     * of a bar of frosted glass came out blurred into the glass on every partial repaint, and only
     * there.
     *
     * @return the reach, 0 or more
     */
    protected float backdropReach() {
        return 0;
    }

    /**
     * Whether what {@link #onPaint} draws is material rather than meaning: a wash, a blur, a
     * shadow, a rule. Default {@code false}.
     *
     * <p>A widget that draws its own content and declares nothing is removed from the accessible
     * tree by the transparency rule, and the toolkit says so once per class — because the usual
     * cause is a gauge or a sparkline nobody named, and the interface it drew is then simply
     * absent with nothing said. That guard asks "does this class draw?", which reflection can
     * answer; it cannot ask whether the drawing means anything, and this widget is the only thing
     * that can. Overriding this to {@code true} is that answer, and the removal then happens in
     * silence.
     *
     * <p><b>It is not {@link #setAccessibleIgnored}, and the difference is the subtree.</b> Ignored
     * takes this widget's children out of the tree with it, which on a panel whose whole purpose
     * is to sit behind controls hides every control it wraps. Saying the painting is decoration
     * changes nothing about the tree at all: the node is removed exactly as it would have been,
     * the children hoist into its place, and only the warning goes away.
     *
     * <p>Answer it {@code true} only for a class whose drawing a reader loses nothing by never
     * hearing about. A widget that paints information is named or given a role instead; there is
     * no third answer that leaves the picture out and keeps the user informed.
     *
     * @return whether this widget's own drawing carries no information
     */
    protected boolean paintsDecoration() {
        return false;
    }

    /**
     * What an application declared about this widget for an assistive technology. {@code null}
     * until it declares something, which is the whole per-widget memory cost of the accessible
     * tree: one reference, never read on a widget nobody named.
     */
    private AccessibleOverrides accessibleOverrides;

    /** The application-set overrides, in one object so an unnamed widget carries one field. */
    private static final class AccessibleOverrides {
        Widget<?> labelledBy;
        Widget<?> describedBy;
        limn.i18n.I18nString name;
        limn.i18n.I18nString description;
        limn.accessibility.Accessible.Role role;
        boolean ignored;
        /** What a field around this widget says of it, {@code FIELD_*} bits; see SceneAccess. */
        int field;
    }

    /** A field holds this widget: a node of its own, a group where it declares no role. */
    static final int FIELD_CONTROL = 1;
    /** The field around this widget is required. */
    static final int FIELD_REQUIRED = 1 << 1;
    /** The field around this widget holds an error. */
    static final int FIELD_INVALID = 1 << 2;

    private AccessibleOverrides overrides() {
        if (accessibleOverrides == null) {
            accessibleOverrides = new AccessibleOverrides();
        }
        return accessibleOverrides;
    }

    /**
     * Names this widget from another widget's text, the way a form's caption names the field it
     * sits beside. UI thread only.
     *
     * <p><b>One at a time, and declared rather than inferred.</b> A caption that merely sits near
     * a field does not name it: proximity is a layout accident, and a tree built from it says
     * confident wrong things. So the link is written, it replaces any previous one, and passing
     * {@code null} removes it. The named node carries a {@link
     * limn.accessibility.Accessible.Relation#LABELLED_BY} relation to the label, so a client that
     * would rather read the label's own node than a copied string can walk to it.
     *
     * <p>The text is read from the label on every publish rather than copied here, so a caption
     * that changes its string, or is re-resolved into another language, renames what it labels
     * with nothing to keep in step. A widget that has no text to offer names nothing, and the
     * relation still stands.
     *
     * <p>An explicit {@link #setAccessibleName(limn.i18n.I18nString)} still wins over this, and
     * this wins over whatever the widget would have derived for itself.
     *
     * @param label the widget whose text names this one, or {@code null} to remove the link
     * @see limn.components.Label#setLabelFor(Widget)
     */
    public final W setAccessibleLabelledBy(@Nullable Widget<?> label) {
        Ui.checkUiThread();
        overrides().labelledBy = label;
        invalidateAccessible();
        return self();
    }

    /**
     * The text this widget offers when it is named as another's label, or {@code null} when it is
     * not the kind of widget that captions anything.
     *
     * <p>Overridden by the widgets that are captions in their own right; everything else declines,
     * which is why a link to one names nothing rather than inventing a string from its children.
     *
     * @return the caption text, or {@code null}
     */
    protected limn.i18n.@Nullable I18nString accessibleLabelText() {
        return null;
    }

    /**
     * The chord of the access letter this widget, a caption, gives the widget it labels, or
     * {@code null}: what a reader is told reaches the field. Default none.
     *
     * @return the access key's display form, or {@code null}
     */
    protected @Nullable String accessibleLabelAccessKey() {
        return null;
    }

    /** Read by the publish step: the access key a bound caption hands its control. */
    final @Nullable String labelAccessKey() {
        return accessibleLabelAccessKey();
    }

    /** The widget whose text names this one, or {@code null}. Read by the publish step. */
    final Widget<?> accessibleLabelledBy() {
        return accessibleOverrides == null ? null : accessibleOverrides.labelledBy;
    }

    /**
     * The widget a label bound to this one names: this widget, unless it is a composite whose
     * keyboard lands on an inner control, in which case that control.
     *
     * <p>A form's caption is bound to the widget the application holds &mdash; a date picker
     * &mdash; and what a reader arrives at is the field inside it. Naming the group would put the
     * caption on a node the keyboard never lands on and leave the focused field nameless. So a
     * composite answers the child that should carry the caption, and the publish step names that
     * child from the label with {@code NameFrom.LABEL}, gives it the {@code LABELLED_BY} relation,
     * resolves the label's own {@code LABEL_FOR} to it, and leaves this widget's node without
     * either &mdash; a group that declares nothing else is then transparent. The answer may
     * redirect again (a composite inside a composite) and it must be a descendant of this widget:
     * anything else is refused by the walk, loudly, because a caption that lands on a stranger is
     * exactly the confidently wrong name the toolkit refuses to infer.
     *
     * <p>A name and a description written on this widget with
     * {@link #setAccessibleName(limn.i18n.I18nString)} and
     * {@link #setAccessibleDescription(limn.i18n.I18nString)} go to the same widget, for the same
     * reason: they are meant for the node a reader reaches. What that widget was given itself
     * wins over them, as its own caption wins over one sent down to it.
     *
     * <p>Called on the UI thread by the publish step, while a label is bound to this widget or a
     * name or a description is written on it. A widget that answers {@code null} keeps them
     * itself.
     *
     * @return the widget that carries a label bound to this one; {@code this} by default
     * @see limn.components.Label#setLabelFor(Widget)
     */
    protected Widget<?> accessibleLabelTarget() {
        return this;
    }

    /**
     * Describes this widget from another widget's text, the way the message beneath a field says
     * why the field is invalid. UI thread only.
     *
     * <p>The same rule as {@link #setAccessibleLabelledBy}: declared and never inferred, one at a
     * time, {@code null} removes it, and the text is read from the source on every publish so a
     * message that changes its string describes with nothing to keep in step. The described node
     * carries a {@link limn.accessibility.Accessible.Relation#DESCRIBED_BY} relation to the
     * source, so a client may read either.
     *
     * <p>A bound description beats the tooltip the walk would otherwise fall back on, and an
     * explicit {@link #setAccessibleDescription(limn.i18n.I18nString)} beats both.
     *
     * @param source the widget whose text describes this one, or {@code null} to remove the link
     * @see limn.components.Label#setDescriptionFor(Widget)
     */
    public final W setAccessibleDescribedBy(@Nullable Widget<?> source) {
        Ui.checkUiThread();
        overrides().describedBy = source;
        invalidateAccessible();
        return self();
    }

    /** The widget whose text describes this one, or {@code null}. Read by the publish step. */
    final Widget<?> accessibleDescribedBy() {
        return accessibleOverrides == null ? null : accessibleOverrides.describedBy;
    }

    /** What a field around this widget says of it, {@code FIELD_*} bits. Read by the publish step. */
    final int accessibleFieldBits() {
        return accessibleOverrides == null ? 0 : accessibleOverrides.field;
    }

    /** Sets what a field around this widget says of it; see {@link limn.scene.internal.SceneAccess#fieldControl}. */
    final void setAccessibleFieldBits(int bits) {
        Ui.checkUiThread();
        if (accessibleFieldBits() == bits) {
            return;
        }
        overrides().field = bits;
        invalidateAccessible();
    }

    /**
     * Names this widget for the code that looks it up: {@link Scene#find(String)}, a test's
     * driver clicking it by id, and a tool that drives the running application from outside,
     * which finds it by the same id through the system's accessibility: UI Automation's
     * automation id on Windows, the accessibility identifier on macOS, the accessible id on
     * Linux. Nobody sees an id and no screen reader speaks one; that is
     * {@link #setAccessibleName}. An id need not be unique: a lookup answers the first match.
     * A widget given none is published under a number that holds while it stays in the scene.
     * UI thread only.
     *
     * @param id the id, or {@code null} for none (the default)
     * @return this widget
     */
    public final W setId(@Nullable String id) {
        Ui.checkUiThread();
        if (!java.util.Objects.equals(this.id, id)) {
            this.id = id;
            invalidateAccessible();
        }
        return self();
    }

    /** @return the id {@link #setId} gave, or {@code null} */
    public final @Nullable String id() {
        return id;
    }

    /**
     * Names this widget for an assistive technology, overriding whatever it would have derived for
     * itself. UI thread only.
     *
     * <p>An application-set name always wins, so renaming a component never requires subclassing
     * it. It is resolved under this widget's own locale, like every other name in the tree. On a
     * composite whose keyboard lands on a part inside it, it names that part; see
     * {@link #accessibleLabelTarget()}.
     *
     * @param name the name, or {@code null} to let the widget name itself again
     */
    public final W setAccessibleName(limn.i18n.@Nullable I18nString name) {
        Ui.checkUiThread();
        if (java.util.Objects.equals(overrides().name, name)) {
            return self();
        }
        overrides().name = name;
        invalidateAccessible();
        // Said to a watcher like every other name change: a caption that mirrors a widget's name,
        // or a test of what a reader hears, otherwise never learns it moved.
        notifyChange(Change.of(Change.Aspect.NAME, Change.Origin.CODE));
        return self();
    }

    /**
     * Names this widget with a fixed string. UI thread only.
     *
     * @param name the name, or {@code null} to let the widget name itself again
     */
    public final W setAccessibleName(@Nullable String name) {
        setAccessibleName(name == null ? null : limn.i18n.I18nString.literal(name));
        return self();
    }

    /**
     * Describes this widget at more length than its name does, for an assistive technology.
     * UI thread only. On a composite whose keyboard lands on a part inside it, it describes that
     * part, as {@link #setAccessibleName(limn.i18n.I18nString)} names it.
     *
     * @param text the description, or {@code null} to let the widget describe itself again
     */
    public final W setAccessibleDescription(limn.i18n.@Nullable I18nString text) {
        Ui.checkUiThread();
        overrides().description = text;
        invalidateAccessible();
        return self();
    }

    /**
     * Describes this widget with a fixed string. UI thread only.
     *
     * @param text the description, or {@code null} to let the widget describe itself again
     */
    public final W setAccessibleDescription(@Nullable String text) {
        setAccessibleDescription(text == null ? null : limn.i18n.I18nString.literal(text));
        return self();
    }

    /**
     * Says what this widget is, overriding whatever role it would have declared. UI thread only.
     *
     * <p>This is also how a custom widget that paints its own content joins the tree at all: a
     * widget that declares no role is scaffolding and is removed, and the toolkit warns once per
     * class when the class it removes paints something.
     *
     * @param role the role, or {@code null} to let the widget declare its own
     */
    public final W setAccessibleRole(limn.accessibility.Accessible.@Nullable Role role) {
        Ui.checkUiThread();
        overrides().role = role;
        invalidateAccessible();
        return self();
    }

    /**
     * Removes this widget and its subtree from the accessible tree: a spacer, a decorative rule,
     * an image that repeats what the text beside it already says. UI thread only.
     *
     * <p>Not for a control that can be operated. Marking one of those decorative is not a
     * deferral, it is hiding it from the one user who cannot see it.
     *
     * @param ignored whether to leave this widget out of the tree entirely
     */
    public final W setAccessibleIgnored(boolean ignored) {
        Ui.checkUiThread();
        overrides().ignored = ignored;
        invalidateAccessible();
        return self();
    }

    /**
     * Says that something about this widget an assistive technology would care about has changed,
     * when nothing repainted and nothing moved.
     *
     * <p>Almost nothing needs this. The accessible tree is rebuilt from the funnel every repaint
     * goes through, so a value, a state, a caret and a selection all reach it already. What does
     * not is a change that paints nothing at all — an application writing a field behind a
     * setter's back, or setting one of the four accessibility overrides above, all of which call
     * this themselves.
     *
     * <p>It sets the flag whether or not anything is listening, so switching a bridge on
     * mid-session needs no audit of what was missed, and that costs one store. It buys the frame
     * that reads the flag only while something <em>is</em> listening, because a flag set with no
     * frame coming is a no-op with a comforting name.
     */
    public final void invalidateAccessible() {
        if (scene != null) {
            scene.invalidateAccessible();
        }
    }

    /**
     * Says that what this widget publishes from now on is <b>another object</b>, not the one it
     * published so far changed. UI thread only.
     *
     * <p><b>Almost nothing needs this.</b> An identifier that stays is what lets an assistive
     * technology follow a node while its name, its value and its children change, and a widget
     * whose content changes keeps it. This is for the rare widget that swaps one structure for
     * another of a different shape in the same place: a calendar whose month of days, six rows
     * by seven, gives way to a year of months, three by four. A client that has remembered what
     * the object was &mdash; a screen reader keeps the row and column count of a table it has
     * read, and Orca 51 says the count it kept before it handles the events that would make it
     * ask again &mdash; then goes on describing the structure that is gone. A new object has
     * nothing remembered about it.
     *
     * <p><b>What happens is the platform's to decide</b>
     * ({@link limn.backend.AccessibilityBridge#honoursIdentityRenewal()}). Where its readers keep
     * what they read of an object, which is Linux, the next accessible tree carries this widget's
     * node and every node beneath it under identifiers no client has seen; the nodes published
     * until now leave as a removed widget's do, and focus, if this widget or something in it
     * holds it, is announced as arriving on the new node. On macOS and Windows nothing changes,
     * because there a new object was heard to cost speech and to buy none.
     *
     * <p>Where it is honoured it costs what replacing the widget would: a reader that had
     * described the object describes the new one from the top. So it is called when the structure
     * is swapped, and never for a page of the same structure &mdash; the next month is the same
     * grid.
     *
     * <p>A widget its parent {@linkplain limn.accessibility.Accessibility#key(long) keys}, a
     * pooled row, is renewed too, for as long as it stands for that key; mounted for another key
     * it is that key's node again, as if it had never been renewed.
     */
    protected final void renewAccessibleIdentity() {
        Ui.checkUiThread();
        accessibleRenewals++;
        invalidateAccessible();
    }

    /**
     * How many times {@link #renewAccessibleIdentity()} was called, and {@code 0} for nearly every
     * widget there is: the publish step reads it to tell the node it published for this widget
     * last from the one it owes it now.
     */
    final int accessibleRenewals() {
        return accessibleRenewals;
    }

    private int accessibleRenewals;

    /** The application's name override, or {@code null}. Read by the publish step. */
    final limn.i18n.I18nString accessibleName() {
        return accessibleOverrides == null ? null : accessibleOverrides.name;
    }

    /** The application's description override, or {@code null}. Read by the publish step. */
    final limn.i18n.I18nString accessibleDescription() {
        return accessibleOverrides == null ? null : accessibleOverrides.description;
    }

    /** The application's role override, or {@code null}. Read by the publish step. */
    final limn.accessibility.Accessible.Role accessibleRole() {
        return accessibleOverrides == null ? null : accessibleOverrides.role;
    }

    /** Whether the application struck this widget out of the tree. Read by the publish step. */
    final boolean isAccessibleIgnored() {
        return accessibleOverrides != null && accessibleOverrides.ignored;
    }

    /** Called when this widget takes keyboard focus. Default: nothing. */
    protected void onFocusGained() {
    }

    /**
     * How the focus this widget is being given arrived: {@code true} for Tab or Shift+Tab,
     * {@code false} for a click, a {@link #requestFocus()} from code, or focus restored when an
     * overlay closed.
     *
     * <p>The distinction exists because several desktop conventions apply to one and not the
     * other: a single-line field selects its contents when tabbed into, so the next keystroke
     * replaces them, and must not when clicked into, where the click placed a caret the user
     * chose.
     *
     * <p><b>Only meaningful inside {@link #onFocusGained()}.</b> Asked at any other time it
     * answers {@code false}, because the flag is set for exactly the duration of the traversal
     * that raised it. A widget that stored the answer to consult later would be reading the last
     * traversal in the scene, not its own.
     *
     * @return whether Tab brought the focus here
     */
    protected final boolean focusArrivedByTraversal() {
        return scene != null && scene.focusCameFromTraversal();
    }

    /**
     * Whether the focus this widget is being given arrived by Shift+Tab, walking backward: a
     * widget with more than one stop of its own (a table's header and its rows) enters at its
     * last stop then, and at its first otherwise, so that the two directions mirror. {@code false}
     * for a forward Tab and for every arrival that is not a traversal. Only meaningful inside
     * {@link #onFocusGained()}, as {@link #focusArrivedByTraversal()} is.
     *
     * @return whether Shift+Tab brought the focus here
     */
    protected final boolean focusArrivedBackward() {
        return scene != null && scene.focusTraversalWentBackward();
    }

    /** Called when this widget loses keyboard focus. Default: nothing. */
    protected void onFocusLost() {
    }

    // Package-private dispatch bridges for Scene. Each holds this widget's locale in
    // scope while the handler runs, so a handler that formats or resolves text (a
    // spinner committing a typed value, a menu built on right-click) answers in this
    // subtree's language, exactly as the measure and paint that will draw it do.
    final void dispatchMouse(MouseEvent event) {
        Locale enclosing = I18n.pushScope(locale());
        try {
            onMouseEvent(event);
        } finally {
            I18n.popScope(enclosing);
        }
    }

    final void dispatchKey(KeyEvent event) {
        Locale enclosing = I18n.pushScope(locale());
        try {
            onKeyEvent(event);
        } finally {
            I18n.popScope(enclosing);
        }
    }

    final void dispatchChar(CharEvent event) {
        Locale enclosing = I18n.pushScope(locale());
        try {
            onCharTyped(event);
        } finally {
            I18n.popScope(enclosing);
        }
    }

    final void dispatchPreedit(PreeditEvent event) {
        Locale enclosing = I18n.pushScope(locale());
        try {
            onPreedit(event);
        } finally {
            I18n.popScope(enclosing);
        }
    }

    // Package bridges so Scene (same package) reads these without widening them.
    final boolean acceptsTextInputInternal() {
        return acceptsTextInput();
    }

    final Rect caretRectInternal() {
        return caretRect();
    }

    final limn.transfer.@Nullable Drag dispatchDragStart(DragStartEvent event) {
        Locale enclosing = I18n.pushScope(locale());
        try {
            return onDragStart(event);
        } finally {
            I18n.popScope(enclosing);
        }
    }

    final void dispatchDragOver(DragEvent event) {
        Locale enclosing = I18n.pushScope(locale());
        try {
            onDragOver(event);
        } finally {
            I18n.popScope(enclosing);
        }
    }

    final void dispatchDragExit(DragEvent event) {
        Locale enclosing = I18n.pushScope(locale());
        try {
            onDragExit(event);
        } finally {
            I18n.popScope(enclosing);
        }
    }

    final void dispatchDrop(DropEvent event) {
        Locale enclosing = I18n.pushScope(locale());
        try {
            onDrop(event);
        } finally {
            I18n.popScope(enclosing);
        }
    }

    // The accessibility hooks reach application code exactly as the input ones do, with this
    // widget's locale in scope: a name resolved here answers in this subtree's language, and the
    // publish step runs outside any pass that would have put it there.
    final void describeAccessible(limn.accessibility.Accessibility a) {
        Locale enclosing = I18n.pushScope(locale());
        try {
            onAccessibility(a);
        } finally {
            I18n.popScope(enclosing);
        }
    }

    final void describeAccessibleChildIdentity(Widget<?> child, limn.accessibility.Accessibility a) {
        // Nothing here resolves a string, so no language is pushed: the hook answers a key and a
        // row, which are numbers, and the child's own describe pass has not begun.
        onAccessibilityChildIdentity(child, a);
    }

    final void describeAccessibleChild(Widget<?> child, limn.accessibility.Accessibility a) {
        // The CHILD's language and not this widget's, because everything the hook writes lands in
        // the child's slot and the builder stamps every name it resolves with that slot's locale.
        // Pushing the parent's resolved a name in one language and published it as being in
        // another, and the two never met again: a name is carried over from the last frame while
        // its slot's locale and the translation epoch both hold, so the mismatched node kept a
        // caption its own declared language says it is not in, until something unrelated moved
        // the epoch. This is the only hook that writes into a slot it does not own.
        Locale enclosing = I18n.pushScope(child.locale());
        try {
            onAccessibilityChild(child, a);
        } finally {
            I18n.popScope(enclosing);
        }
    }

    final boolean performAccessibleAction(limn.accessibility.Accessible.Action action,
                                          limn.accessibility.Accessible.Argument arg) {
        Locale enclosing = I18n.pushScope(locale());
        try {
            return onAccessibilityAction(action, arg);
        } finally {
            I18n.popScope(enclosing);
        }
    }

    final boolean performSyntheticAction(long key, limn.accessibility.Accessible.Action action,
                                         limn.accessibility.Accessible.Argument arg) {
        Locale enclosing = I18n.pushScope(locale());
        try {
            return onSyntheticAction(key, action, arg);
        } finally {
            I18n.popScope(enclosing);
        }
    }

    final boolean performChildAction(Widget<?> child, long key,
                                     limn.accessibility.Accessible.Action action,
                                     limn.accessibility.Accessible.Argument arg) {
        Locale enclosing = I18n.pushScope(locale());
        try {
            return onAccessibilityChildAction(child, key, action, arg);
        } finally {
            I18n.popScope(enclosing);
        }
    }

    /** Whether this class or any between it and {@link Widget} declares {@link #onPaint}. */
    final boolean paintsItself() {
        return PAINTS.get(getClass());
    }

    /**
     * Whether a class draws its own content, computed once per class.
     *
     * <p>Only the transparency verdict asks, and only on the path where it is about to delete a
     * node. A widget that paints something and declares nothing is a picture with nothing said
     * about it, which is worth a warning and is not worth a node: only the application has a name
     * for it.
     */
    private static final ClassValue<Boolean> PAINTS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> at = type; at != null && at != Widget.class; at = at.getSuperclass()) {
                try {
                    at.getDeclaredMethod("onPaint", Canvas.class);
                    return Boolean.TRUE;
                } catch (NoSuchMethodException absent) {
                    // Not this class's; keep walking up to Widget, which declares the empty one.
                }
            }
            return Boolean.FALSE;
        }
    };

    /**
     * The scene's focus funnel telling this widget it gained or lost focus: the subclass hook
     * first, with this widget's locale in scope, and then the announcement, so a watcher reads a
     * widget whose own reaction has already run.
     */
    final void notifyFocus(boolean gained, Change.Origin origin) {
        Locale enclosing = I18n.pushScope(locale());
        try {
            if (gained) {
                onFocusGained();
            } else {
                onFocusLost();
            }
        } finally {
            I18n.popScope(enclosing);
        }
        notifyChange(Change.of(Change.Aspect.FOCUS, origin));
    }
}
