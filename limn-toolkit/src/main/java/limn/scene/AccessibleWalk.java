package limn.scene;

import limn.accessibility.Accessibility;
import limn.accessibility.Accessible;
import limn.accessibility.AccessibleNode;
import limn.accessibility.AccessibleTree;

import java.lang.System.Logger.Level;
import java.util.List;
import java.util.Locale;
import java.util.WeakHashMap;
import limn.accessibility.internal.AccessibilityAccess;
import limn.backend.spi.WindowPeer;

/**
 * Walks one scene into the accessible tree, and remembers which widget each published node came
 * from so that an action can be sent back to it.
 *
 * <p>One instance per scene, reused every frame. Everything it keeps is grown once and then
 * reused, so a frame that damaged something and changed no accessible fact walks the tree,
 * compares every field, and allocates nothing at all.
 *
 * <p><b>Identity is minted over the widget tree and never over the published one.</b> That is the
 * rule the rest of this class is arranged around. A container stops being scaffolding the moment
 * an application names it, and under a key derived from the published parent that one property
 * change would re-key every node beneath it — which a screen reader experiences as every element
 * it is holding becoming invalid at once, in the middle of reading, because of something the user
 * never touched. So an ordinary widget's identifier is a serial in a weak map keyed by the widget
 * object itself, which depends on no ancestor whatsoever; a child whose parent claimed the right
 * to key it takes an identifier interned under the parent's own; and a synthetic child takes one
 * interned under its owner's.
 */
final class AccessibleWalk {

    private static final System.Logger LOG = System.getLogger(AccessibleWalk.class.getName());

    /**
     * A serial per widget, and the whole of rule three. Weak, so a widget that never meets an
     * assistive technology costs nothing and one that is detached and re-attached keeps the
     * identifier a client is holding, because it is the same object.
     */
    private final WeakHashMap<Widget<?>, Long> serials = new WeakHashMap<>();
    /**
     * For a widget that renewed its identity, what it was last published as: the identifier it
     * would have had, how many renewals it had counted, and the identifier it was given. Empty in
     * a scene where nothing ever renewed.
     */
    private final WeakHashMap<Widget<?>, long[]> renewed = new WeakHashMap<>();
    /** Whether the bridge this walk is published to takes a renewed identity as a new one. */
    private boolean renewalsHonoured;

    private final Accessibility builder = new Accessibility();

    /**
     * Held rather than written as a method reference at the call site: the resolution runs at the
     * end of every walk, and a method reference to an instance method is an object per evaluation,
     * so writing it inline would allocate once per damaged frame to conclude that nothing moved.
     */
    private final Accessibility.RelationResolver resolver = this::resolve;

    /**
     * The labels in flight down the walk: a caption bound to a composite that said a descendant
     * carries it, pushed when the composite is walked and popped when its subtree
     * ends, so the descendant finds its caption when the walk reaches it. Grown once, reused.
     */
    private Widget<?>[] redirectTargets = new Widget<?>[4];
    /** The composite each redirect came from, whose caption, describer and form states it carries. */
    private Widget<?>[] redirectSources = new Widget<?>[4];
    private int redirectCount;

    /**
     * The overrides in flight down the walk: a name or a description the application wrote on a
     * composite that said a descendant carries its label, pushed with the composite and popped
     * when its subtree ends, as the labels above are. Grown once, reused.
     */
    private Widget<?>[] carryTargets = new Widget<?>[4];
    private Widget<?>[] carrySources = new Widget<?>[4];
    private int carryCount;

    /** Per published node: the widget that owns it. Grown once, reused. */
    private Widget<?>[] owners = new Widget<?>[64];
    private long[] ids = new long[64];
    /**
     * The key a synthetic node's owner gave it, or the identity key a container gave a widget
     * child; {@code 0} for a widget node nobody keyed.
     */
    private long[] keys = new long[64];
    private boolean[] synthetic = new boolean[64];
    /** Scratch for {@link Widget#showingClip}: the owner's clip, in scene coordinates. */
    private final float[] clip = new float[4];
    /** Scratch for a widget's box in the scene, which every node of every walk publishes. */
    /** A caret's corners on their way from its widget's space to the window's. */
    private final float[] caretScratch = new float[4];
    private final float[] boundsScratch = new float[4];
    /**
     * Per widget node: the verbs its container claimed (a bit per {@code Action} ordinal) and
     * the container that claimed them, which is where the scene routes those verbs. Zero and
     * {@code null} on every other node.
     */
    private int[] delegated = new int[64];
    private Widget<?>[] delegates = new Widget<?>[64];
    private int count;

    /**
     * Classes already warned about, one set per warning, so a window painted every frame is named
     * once and not sixty times.
     *
     * <p>Two sets and not one keyed by a class name plus a suffix, because that key is built on
     * every frame <em>after</em> the first: both guards sit on paths a widget takes on every
     * damaged frame for as long as it is on screen, so the concatenation was a per-frame
     * allocation whose only purpose was to conclude that the warning had already been logged.
     * A class name is cached by the class itself, so keying on it directly costs nothing.
     */
    private static final java.util.Set<String> PAINT_WARNED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** The same, for a focusable widget that declared no role. */
    private static final java.util.Set<String> ROLE_WARNED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** The identifier of the node holding the focus, for the tree's header. */
    private long focusedId;

    /**
     * The window's own node, minted once per scene.
     *
     * <p>It is not the root widget's identifier, and the two must never be the same number: the
     * root widget usually hoists away into this node, but a root that declares something of its
     * own publishes a node beside it, and one identifier for two elements is a merged element on
     * every platform rather than a cosmetic clash.
     */
    private long windowNodeId;

    /** Pairs of (popup node index, opener widget), for the mirror half of a popup relation. */
    private int[] popupNodes = new int[8];
    private Widget<?>[] popupOpeners = new Widget<?>[8];
    private int popupCount;

    /** The scene this walk describes, held for the length of a walk so relations can cross it. */
    private Scene scene;

    /**
     * Popups in <em>other</em> windows whose root named one of this scene's widgets as its opener:
     * the mirror half of a cross-window relation, which by definition is published here and not
     * in the popup's own tree. Each entry is (the opener widget here, the popup's root widget
     * there, the scene the root lives in). Grown once, reused; a few entries at most, because a
     * window has one native popup open at a time and the entry leaves with the popup.
     *
     * <p>The opener is held weakly. An opener that left this scene while its popup stays open (a
     * page switched away under a dialog shown over a widget of it) keeps its entry, which simply
     * resolves nothing while it is away and names the popup again the moment it comes back, with
     * no walk of the popup needed; and the page that left is not kept alive by the entry.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private java.lang.ref.WeakReference<Widget<?>>[] foreignOpeners = new java.lang.ref.WeakReference[4];
    private Widget<?>[] foreignRoots = new Widget<?>[4];
    private Scene[] foreignScenes = new Scene[4];
    private int foreignCount;

    /**
     * The other scene holding this walk's own mirror, when this scene is a popup of another
     * window: what a close has to withdraw from, so the opener does not keep naming a window
     * that is gone.
     */
    private Scene mirrorHost;

    /** @return the builder every describe hook writes into */
    Accessibility builder() {
        return builder;
    }

    /**
     * Walks {@code scene} into the builder without publishing it.
     *
     * @param scene       the scene to describe
     * @param sceneWidth  its width in logical points
     * @param sceneHeight its height
     */
    void walk(Scene scene, float sceneWidth, float sceneHeight) {
        walk(scene, sceneWidth, sceneHeight, true);
    }

    /**
     * Walks the window's own node and nothing inside it: what a scene has to say about itself
     * before it has ever laid out.
     *
     * <p>For the one bridge that can be asked whether its window has accessibility at all before
     * the first frame runs ({@link limn.backend.AccessibilityBridge#needsRootBeforeTheFirstFrame}).
     * The widgets are left out precisely because they have no boxes yet, and a zero-size rectangle
     * at the origin is not a truth about a widget. The window node keeps {@link #windowNodeId}, so
     * the next walk describes the same element rather than retiring the one a client has already
     * subscribed to.
     *
     * <p><b>It is this instant's snapshot and not a forecast, and for a window bound before it is
     * used that matters.</b> Every popup, menu and dialog binds, then positions, then pushes
     * modality and shows, so a walk at the bind reads a window that is not on screen yet, not on
     * the modal stack yet, and still wherever the desktop first put it (2026-09-16 review, which
     * found this claiming otherwise). The first two are read rather than assumed — the state bits
     * from {@code isVisible()}, the modal bit from {@code isModal()} — the origin is stamped from
     * the window as it stands, and all three are re-read on the first frame, one turn of the pump
     * later, where the difference carries whatever moved. Publishing a tree early is only worth
     * anything while what it says is true when it is said.
     *
     * @param scene       the scene to describe
     * @param sceneWidth  the window's width in logical points, which layout has not yet confirmed
     * @param sceneHeight its height
     */
    void walkWindowOnly(Scene scene, float sceneWidth, float sceneHeight) {
        walk(scene, sceneWidth, sceneHeight, false);
    }

    /**
     * @param contents whether to walk what is inside the window, or only the window itself
     */
    private void walk(Scene scene, float sceneWidth, float sceneHeight, boolean contents) {
        int nodes = count;
        int popups = popupCount;
        int redirects = redirectCount;
        int carries = carryCount;
        try {
            walkOnce(scene, sceneWidth, sceneHeight, contents);
        } finally {
            // A walk writes over the places it uses and leaves the rest as the one before had
            // them: the widgets of a tree that has since shrunk, kept from being collected by a
            // list of who answers for which node.
            forget(owners, count, nodes);
            forget(delegates, count, nodes);
            forget(popupOpeners, popupCount, popups);
            forget(redirectTargets, redirectCount, redirects);
            forget(redirectSources, redirectCount, redirects);
            forget(carryTargets, carryCount, carries);
            forget(carrySources, carryCount, carries);
        }
    }

    private static void forget(Widget<?>[] widgets, int from, int to) {
        if (from < to) {
            java.util.Arrays.fill(widgets, from, Math.min(to, widgets.length), null);
        }
    }

    /**
     * Lets go of every widget that has left the scene since the walk that listed it. For the scene
     * nobody is reading, whose tree is walked once and not again until somebody asks: without
     * this the widgets of that one walk stayed for the life of the window, removed or not.
     */
    void forgetDetached() {
        for (int i = 0; i < count; i++) {
            if (owners[i] != null && owners[i].scene() != scene) {
                owners[i] = null;
            }
            if (delegates[i] != null && delegates[i].scene() != scene) {
                delegates[i] = null;
            }
        }
        // A popup's opener may live in another window's scene, so only one in no scene at all has
        // left; read by the next walk alone, which lists them again.
        for (int i = 0; i < popupCount; i++) {
            if (popupOpeners[i] != null && popupOpeners[i].scene() == null) {
                popupOpeners[i] = null;
            }
        }
    }

    private void walkOnce(Scene scene, float sceneWidth, float sceneHeight, boolean contents) {
        this.scene = scene;
        renewalsHonoured = scene.identityRenewalHonoured();
        Locale sceneLocale = scene.locale() != null ? scene.locale() : limn.i18n.I18n.processLocale();
        AccessibilityAccess.beginWalk(builder, sceneWidth, sceneHeight, sceneLocale);
        count = 0;
        popupCount = 0;
        focusedId = 0;
        redirectCount = 0;
        carryCount = 0;

        Widget<?> root = scene.root();
        if (windowNodeId == 0) {
            windowNodeId = AccessibilityAccess.mint(builder);
        }
        AccessibilityAccess.begin(builder, windowNodeId, AccessibleNode.NONE, sceneLocale, 0, 0, sceneWidth, sceneHeight);
        record(null, windowNodeId, 0, false);
        builder.role(Accessible.Role.WINDOW);
        limn.backend.NativeWindow window = scene.window();
        if (window != null) {
            builder.name(window.title(), 0, Accessible.NameFrom.EXPLICIT);
            // The window's own bit -- whether it blocks what it owns -- and not isModalBlocked(),
            // which is its owner's. Filled from the latter, a native dialog published itself
            // non-modal and the window it had frozen as the modal one.
            builder.window(WindowPeer.of(window).isModal(), true, true,
                    limn.accessibility.WindowFacet.State.NORMAL);
        }
        if (scene.isWindowFocused()) {
            // ACTIVE on the window is how every platform answers "which window is the user in",
            // and without it a client that finds a perfect tree still has nothing to read from:
            // Orca says so in as many words -- "[frame] lacks active state", then "unable to find
            // active window" -- and then suppresses every announcement for the application,
            // events and all. The tree was right and the reader was silent, which is the failure
            // this record exists to prevent and the one nothing headless can see.
            builder.state(Accessible.State.ACTIVE);
        }
        // §1.13, for the native case: a window whose backend says a modal is open over it has no
        // layer that owns input at all, so nothing in it is reachable and nothing in it -- the
        // window node included, which is what a Win32 owner disabled by its dialog reports and
        // what a GTK modal grab does to a frame -- is published ENABLED or FOCUSABLE, or with a
        // verb (2026-09-15), and so none of it accepts a setter: a facet implies one only on an
        // ENABLED node (fix round 2e). The in-scene rule below clears the same for what lies
        // outside the top overlay; without this
        // one the owner of a native dialog offered a reader a whole interface of operable
        // controls and §1.9's gate refused every invocation with no way to say why. The nodes
        // stay, VISIBLE and SHOWING, because they are on screen. The scrim that the block fades
        // in and out is what re-walks the tree when the bit moves.
        // The layer is the scene's answer and the action gate asks the same method (§1.9 and
        // §1.13, amended 2026-09-15), so what is published operable and what is performed cannot
        // be two readings of the overlay stack.
        Widget<?> layer = scene.accessibleInputLayer();
        // The layer the keyboard is in, when a popup leaves it beneath (an editable combo's list
        // drawn in scene): operable as the input layer is, and its focused field the tree's focus.
        Widget<?> keyboardLayer = scene.accessibleKeyboardLayer();
        // VISIBLE and SHOWING are unconditional for a walk of the contents, because a frame is what
        // triggers one and a window that is drawing a frame is on screen. A window-only walk runs
        // at the bind instead, and every popup, menu and dialog is created hidden and bound before
        // it is shown -- so there the bit is read from the window rather than assumed.
        boolean onScreen = contents || window == null || window.isVisible();
        AccessibilityAccess.inherited(builder, layer != null, onScreen, onScreen, false, false);

        if (!contents) {
            // The window alone. The tail still runs -- it closes the node, counts it, and resolves
            // relations there are none of -- and what leaves the builder in the state the next
            // walk's comparison reads is publish()'s own swap, exactly as on the frame path.
            builder.end();
            count = builder.nodeCount();
            AccessibilityAccess.resolveRelations(builder, resolver);
            AccessibilityAccess.foreignActiveDescendant(builder, 0);
            return;
        }
        keyboardScene = scene;
        beneathOnlyPopups = layer != null && layer != root && keyboardLayer != root
                && scene.onlyPopupsAbove(-1);
        walkWidget(scene, root, null, 0, -1, 0, 0, true, true, layer == root || keyboardLayer == root);
        List<Widget<?>> overlays = scene.overlays();
        for (int i = 0; i < overlays.size(); i++) {
            Widget<?> overlay = overlays.get(i);
            // An overlay's enabled axis is its own subtree's, exactly as the input path reads it:
            // the keyboard's traversal and the pointer start at the layer that owns input and read
            // the flags of that subtree from there down, and never climb an overlay's inheritance
            // host, so a dialog shown from a control disabled since is still answered by Tab,
            // Return and a click. Until 2026-09-15 (fix round 2d's review) the walk climbed the
            // host parent-then-host and published that dialog's buttons neither ENABLED nor
            // FOCUSABLE and, with §1.5's rule, with no verb, and the scene's gate climbed the same
            // chain to refuse them: a reader shut out of a dialog the keyboard was working. A
            // popup that must go inert with its opener says so itself (a combo narrows its
            // options while it is disabled) or closes; the inheritance host stays what it is for
            // the other axes, and the relation.
            if (scene.isClosingOverlay(overlay)) {
                // It gave the keyboard back and is fading out: pixels on their way off the glass,
                // and nothing a reader can be on. It leaves the tree in the frame the focus comes
                // back in, structure and focus told together, and its removal at the fade's end
                // changes nothing here. Left published until then, its destruction came a sixth of
                // a second after the focus, and a screen reader already on the field took the
                // late change of the window for a reason to start again from the title bar.
                continue;
            }
            beneathOnlyPopups = layer != null && overlay != layer && overlay != keyboardLayer
                    && scene.onlyPopupsAbove(i);
            if (scene.leavesKeyboardBelow(overlay)) {
                keyboardPopupSlot = builder.nodeCount(); // its cursor is where the keyboard is
            }
            walkWidget(scene, overlay, null, 0, -1, 0, 0, true, true,
                    overlay == layer || overlay == keyboardLayer);
        }
        builder.end();
        count = builder.nodeCount();

        for (int i = 0; i < popupCount; i++) {
            AccessibilityAccess.relationAt(builder, popupNodes[i], Accessible.Relation.POPUP_FOR, popupOpeners[i]);
            int opener = indexOfWidget(popupOpeners[i]);
            if (opener >= 0) {
                AccessibilityAccess.relationAt(builder, opener, Accessible.Relation.CONTROLLER_FOR,
                        owners[popupNodes[i]]);
                continue;
            }
            // The opener is not in this walk. When it lives in another window's scene -- a
            // native popup's root names the field that opened it, ADR 039 §1.11 -- the mirror
            // belongs in that scene's tree, so that scene is told to expect it and to walk again.
            // An opener this scene holds but did not publish (a transparent anchor) keeps today's
            // answer: the relation resolves up through the deletions, and no mirror is emitted.
            Scene home = popupOpeners[i].scene();
            if (home != null && home != scene) {
                // Told to walk again only when the entry is new or moved scene: a popup walks
                // on every arrow key while it is open, and the mirror it asks for is the same
                // one each time, so a host walk per popup walk would be a host walk per key.
                if (home.accessibleWalk().expectMirror(popupOpeners[i], owners[popupNodes[i]],
                        scene)) {
                    home.invalidateAccessible();
                }
                mirrorHost = home;
            }
        }
        int kept = 0;
        for (int i = 0; i < foreignCount; i++) {
            // An entry outlives its popup only until the next walk here: the popup's walk answers
            // no identifier for a root it no longer publishes, and a closed popup withdrew itself.
            // Nor its opener, once that has been collected. An opener that has only left this
            // scene keeps its entry, held weakly, and resolves nothing while it is away: a page
            // switched away and back under a dialog shown over one of its widgets names the
            // dialog again on the walk its return makes, which the popup would not have made.
            Widget<?> openerWidget = foreignOpeners[i].get();
            if (openerWidget == null || foreignScenes[i].accessibleIdOf(foreignRoots[i]) == 0) {
                continue;
            }
            int opener = openerWidget.scene() == scene ? indexOfWidget(openerWidget) : -1;
            if (opener >= 0) {
                AccessibilityAccess.relationAt(builder, opener, Accessible.Relation.CONTROLLER_FOR, foreignRoots[i]);
            }
            foreignOpeners[kept] = foreignOpeners[i];
            foreignRoots[kept] = foreignRoots[i];
            foreignScenes[kept] = foreignScenes[i];
            kept++;
        }
        for (int i = kept; i < foreignCount; i++) {
            foreignOpeners[i] = null;
            foreignRoots[i] = null;
            foreignScenes[i] = null;
        }
        foreignCount = kept;
        // Last, because a target's identifier is only knowable once every node it could name has
        // been walked, and before anything compares this walk with the last one: the comparison
        // reads what this fills in.
        AccessibilityAccess.resolveRelations(builder, resolver);
        AccessibilityAccess.foreignActiveDescendant(builder, popupCursorOfFocused());
        AccessibilityAccess.keyboardPopupAt(builder, keyboardPopupSlot);
        keyboardPopupSlot = -1;
    }

    /**
     * The cursor inside a popup window the focused node opened, read off that window's own
     * published tree: what the tree's active descendant falls back to when the focused node's
     * subtree holds no {@code ACTIVE} node. The focused node, or an ancestor of it, is the
     * controller of the popup's root, and identifiers are process-wide, so the number this answers
     * names a node in the other window and the bridge tells the two trees apart by it. Allocates
     * nothing: the popup's tree is the value its scene last published and the search is over its
     * node array.
     *
     * @return the popup cursor's identifier, or {@code 0} when the focused node opened no popup
     *         window, or the popup has published nothing yet, or its tree has no cursor
     */
    private long popupCursorOfFocused() {
        if (focusedId == 0 || foreignCount == 0) {
            return 0;
        }
        long target = AccessibilityAccess.foreignControllerTargetFrom(builder, focusedId);
        if (target == 0) {
            return 0;
        }
        for (int i = 0; i < foreignCount; i++) {
            if (foreignScenes[i].accessibleIdOf(foreignRoots[i]) != target) {
                continue;
            }
            AccessibleTree popup = foreignScenes[i].publishedTree();
            int root = popup.indexOf(target);
            return root == AccessibleNode.NONE ? 0 : popup.firstActiveBelow(root);
        }
        return 0;
    }

    /**
     * Records that a popup in another window named one of this scene's widgets as its opener, so
     * that the next walk here publishes the {@code CONTROLLER_FOR} mirror on that widget's node.
     *
     * @param opener the widget here that opened the popup
     * @param root   the popup's root widget, in the other scene
     * @param home   the scene that root lives in
     * @return whether this changed anything: the entry is new, or the root moved to another
     *         scene; {@code false} when the same mirror was already expected, which is the
     *         answer on every walk of the popup after its first
     */
    boolean expectMirror(Widget<?> opener, Widget<?> root, Scene home) {
        for (int i = 0; i < foreignCount; i++) {
            if (foreignRoots[i] == root) {
                // One opener per popup root: a root that names another opener now (a dialog the
                // scene re-pointed to the page that replaced its host) replaces the entry, so the
                // page that left names nothing should it come back.
                if (foreignOpeners[i].get() == opener && foreignScenes[i] == home) {
                    return false;
                }
                foreignOpeners[i] = new java.lang.ref.WeakReference<>(opener);
                foreignScenes[i] = home;
                return true;
            }
        }
        if (foreignCount == foreignOpeners.length) {
            foreignOpeners = java.util.Arrays.copyOf(foreignOpeners, foreignCount * 2);
            foreignRoots = java.util.Arrays.copyOf(foreignRoots, foreignCount * 2);
            foreignScenes = java.util.Arrays.copyOf(foreignScenes, foreignCount * 2);
        }
        foreignOpeners[foreignCount] = new java.lang.ref.WeakReference<>(opener);
        foreignRoots[foreignCount] = root;
        foreignScenes[foreignCount] = home;
        foreignCount++;
        return true;
    }

    /**
     * Withdraws every mirror a popup scene asked for, because that scene's window is closing.
     *
     * @param home the popup scene going away
     */
    private void dropMirrors(Scene home) {
        int kept = 0;
        for (int i = 0; i < foreignCount; i++) {
            if (foreignScenes[i] == home) {
                continue;
            }
            foreignOpeners[kept] = foreignOpeners[i];
            foreignRoots[kept] = foreignRoots[i];
            foreignScenes[kept] = foreignScenes[i];
            kept++;
        }
        for (int i = kept; i < foreignCount; i++) {
            foreignOpeners[i] = null;
            foreignRoots[i] = null;
            foreignScenes[i] = null;
        }
        foreignCount = kept;
    }

    /**
     * What a closing window does to its walk: nothing it published is answered any more, and the
     * scene holding this window's mirror is told to drop it and walk again, so the opener stops
     * naming a window that is gone on the host's next publish rather than on its next unrelated
     * change.
     */
    void close() {
        forget(owners, 0, count);
        forget(delegates, 0, count);
        forget(popupOpeners, 0, popupCount);
        forget(redirectTargets, 0, redirectCount);
        forget(redirectSources, 0, redirectCount);
        forget(carryTargets, 0, carryCount);
        forget(carrySources, 0, carryCount);
        popupCount = 0;
        redirectCount = 0;
        carryCount = 0;
        count = 0;
        if (mirrorHost != null) {
            Scene host = mirrorHost;
            mirrorHost = null;
            host.accessibleWalk().dropMirrors(scene);
            host.invalidateAccessible();
        }
    }

    /**
     * The identifier this walk last published for a widget of its scene, for a relation in
     * another window's walk that names it.
     *
     * @param widget a widget of this scene
     * @return its node's identifier, or {@code 0} when the last walk published no node for it
     */
    long idOfWidget(Widget<?> widget) {
        int index = indexOfWidget(widget);
        return index < 0 ? 0 : ids[index];
    }

    /**
     * Describes one widget and its subtree.
     *
     * @param scene      the scene being walked
     * @param widget     the widget to describe
     * @param parent     the widget that will be asked to add what only it knows, or {@code null}
     * @param into       the index of the node this one hangs under
     * @param parentSlot the parent's own published node index, or {@code -1} when the parent
     *                   published none (it is transparent, or there is none)
     * @param parentId   the parent's identifier, whether or not it published, or {@code 0}
     * @param scope      the identifier of the nearest ancestor a container keyed, under which
     *                   this widget's own serial is scoped, or {@code 0} outside any keyed subtree
     * @param enabled    whether every ancestor is enabled and nothing modal shadows this subtree
     * @param visible    whether every ancestor is visible
     * @param reachable  whether this subtree is inside the layer that currently owns input
     */
    private void walkWidget(Scene scene, Widget<?> widget, Widget<?> parent, int into, int parentSlot,
                            long parentId, long scope,
                            boolean enabled, boolean visible, boolean reachable) {
        if (widget.isAccessibleIgnored() || widget.isPresentedElsewhere()) {
            // A widget something outside the scene is showing is read there: a menu bar in the
            // system's bar is the system's to publish, and a second one in the window, with no
            // box, was a bar a screen reader found and could not open.
            return;
        }
        // §1.13, amended 2026-09-23: outside the layer that owns input nothing is operable, and
        // it is published not ENABLED only when a modal layer is what shadows it. Beneath popups
        // alone -- a combo's list, a menu, a calendar opened from a field -- it keeps its ENABLED
        // bit and loses its verbs, as a native drop-down list leaves its field enabled while a
        // native modal disables the window behind it. Published not enabled, the field under its
        // own list was announced "unavailable" by NVDA on every opening.
        boolean ownEnabled = enabled && widget.isEnabled() && (reachable || beneathOnlyPopups);
        // An inert subtree -- a section's content sliding shut (ADR 067 §3, amended 2026-10-16) --
        // stays published, ENABLED as the application left it, and offers no verb, as the options
        // of a combo's list fading out do (ADR 068): the scene's gate refuses every verb there, and
        // a published verb the scene refuses is a promise every platform breaks.
        boolean inert = insideInert || widget.inert;
        boolean operable = ownEnabled && reachable && !inert;
        boolean ownVisible = visible && widget.isVisible();

        // Identity first, before either describe hook runs (ADR 039 §1.3, rule 1, amended
        // 2026-09-14). The parent says whether it keys this child and whether the child hangs
        // under one of the parent's synthetic children; the node is then begun under its final
        // identifier, so a name the child hands over is found under the identifier it was
        // published with last frame, and everything the child declares inside itself is scoped
        // under that identifier and follows the row when the child is recycled.
        long id = identify(widget);
        int host = -1;
        boolean keyed = false;
        long childKey = 0;
        if (parent != null) {
            AccessibilityAccess.beginChildIdentity(builder);
            try {
                parent.describeAccessibleChildIdentity(widget, builder);
                if (AccessibilityAccess.hasPendingHost(builder)) {
                    if (parentSlot < 0) {
                        throw new IllegalStateException(parent.getClass().getName()
                                + " hangs a child under a synthetic node but published none");
                    }
                    host = AccessibilityAccess.pendingHostIndex(builder, parentSlot);
                    if (enabled && !AccessibilityAccess.isEnabledAt(builder, host)) {
                        // A synthetic node the parent narrowed with disabled() publishes no verb,
                        // while a widget under it takes its enabled bit from the widget tree, as
                        // the scene's gate does, and would publish ENABLED and its verbs beneath a
                        // node that is not: a tree that contradicts itself. No widget combines the
                        // two, so the combination is refused rather than half-supported; one that
                        // needs it owes the walk and the gate the same narrowing (the 2d review,
                        // 2026-09-15). The host's bit is settled: the parent's synthetic children
                        // were published before its widget children are walked.
                        throw new IllegalStateException(parent.getClass().getName()
                                + " hangs a widget under a synthetic node it narrowed with "
                                + "disabled(): the widget would publish verbs the node beneath "
                                + "it withdrew");
                    }
                }
                long owner = host >= 0 ? AccessibilityAccess.idAt(builder, host) : parentId;
                if (AccessibilityAccess.hasPendingKey(builder)) {
                    childKey = AccessibilityAccess.pendingKey(builder);
                    id = AccessibilityAccess.identify(builder, owner, childKey);
                    keyed = true;
                } else if (host >= 0) {
                    id = AccessibilityAccess.identify(builder, owner, id);
                    keyed = true;
                } else if (scope != 0) {
                    id = AccessibilityAccess.identify(builder, scope, id);
                }
            } finally {
                AccessibilityAccess.endChildIdentity(builder);
            }
        }
        boolean renewedOnce = widget.accessibleRenewals() != 0 && renewalsHonoured;
        if (renewedOnce) {
            id = renewedIdentity(widget, id);
        }
        // A renewed widget scopes what it holds as a keyed one does: the rows it draws and the
        // widgets inside it are identified under the node it is now, and are new when it is.
        long ownScope = keyed || renewedOnce ? id : scope;
        int under = host >= 0 ? host : into;
        float[] box = boundsScratch;
        widget.localToSceneBounds(0, 0, widget.width(), widget.height(), box);
        int slot = AccessibilityAccess.begin(builder, id, under, widget.locale(), box[0] + graftDx, box[1] + graftDy,
                box[2] - box[0], box[3] - box[1]);
        if (host >= 0) {
            AccessibilityAccess.markHosted(builder);
        }

        widget.describeAccessible(builder);
        // A caret is declared in the widget's own space; a bridge places it in the window's, as
        // it places the box, which a transform above the widget would otherwise leave it out of.
        if (AccessibilityAccess.hasCaretAt(builder, slot)) {
            float[] caret = caretScratch;
            AccessibilityAccess.caretAt(builder, slot, caret);
            widget.localToSceneBounds(caret[0], caret[1], caret[2], caret[3], caret);
            AccessibilityAccess.caretInScene(builder, slot, caret[0] + graftDx, caret[1] + graftDy,
                    caret[2] - caret[0], caret[3] - caret[1]);
        }
        if (parent != null) {
            // After the child's own hook, so a verb the container delegates meets the verbs the
            // child claimed for itself and the builder can refuse the one both claim.
            AccessibilityAccess.beginChildDescription(builder);
            try {
                parent.describeAccessibleChild(widget, builder);
            } finally {
                AccessibilityAccess.endChildDescription(builder);
            }
        }
        // Which caption names this node, if any (decision 55): the label bound to this widget,
        // unless the widget is a composite that says a descendant carries it, in which case the
        // caption is sent down the walk and found when that descendant is reached; a widget with
        // a binding of its own keeps its own over one an ancestor sent. Pushed before the
        // subtree is walked and popped at every exit below.
        //
        // The bound describer and the states a field around the widget says of it travel the same
        // way (ADR 074 section 2.6): a message bound to a date picker describes the field a reader
        // is on, where it used to describe a group that publishes no node, and a required picker
        // is required on that field. Each of the three is the widget's own where it has one, and
        // what the composite above it sent where it has none.
        Widget<?> label = widget.accessibleLabelledBy();
        Widget<?> describer = widget.accessibleDescribedBy();
        int field = widget.accessibleFieldBits();
        boolean redirected = false;
        if (label != null || describer != null || field != 0) {
            Widget<?> carrier = labelTargetOf(widget);
            if (carrier != widget) {
                pushRedirect(carrier, widget);
                redirected = true;
                label = null;
                describer = null;
                field = 0;
            }
        }
        if (!redirected) {
            Widget<?> source = redirectedSourceFor(widget);
            if (source != null) {
                if (label == null) {
                    label = source.accessibleLabelledBy();
                }
                if (describer == null) {
                    describer = source.accessibleDescribedBy();
                }
                field |= source.accessibleFieldBits();
            }
        }
        // A name, a description or a tooltip the application wrote on a composite goes where its
        // caption would (ADR 073 §2.7): to the descendant the keyboard lands on, the node a reader
        // reaches. Left on a composite that publishes nothing else, it would name a node the
        // composite does not want and the focus never visits.
        boolean carried = false;
        if (widget.accessibleName() != null || widget.accessibleDescription() != null
                || widget.tooltipSource() != null) {
            Widget<?> carrier = labelTargetOf(widget);
            if (carrier != widget) {
                pushCarry(carrier, widget);
                carried = true;
            }
        }
        if (label == null && widget.parent() == null && widget.inheritanceHost() != null
                && (scene.isPopup(widget) || scene.isGraftedPopupRoot(widget))) {
            // A popup is named by the caption that names the field it opened from (2026-09-23): a
            // reader entering a combo's list heard "Options, group", where Windows' own drop-down
            // list says "Cordilheiras, list". The relation it gets is the truth too: the caption
            // labels this layer as much as the field. A popup whose field has no caption keeps
            // the name its own hook gave it.
            label = captionOf(widget.inheritanceHost());
        }
        // Under the widget's own language, as the two hooks above were: the node records that
        // language and the model re-resolves a name when it moves, so a string the walk hands
        // over on the widget's behalf -- the application's override, a bound label's caption,
        // the tooltip default -- has to be resolved under it too, or a tooltip-named icon button
        // in a subtree declaring another language records that language and speaks the process's.
        Locale enclosing = limn.i18n.I18n.pushScope(widget.locale());
        try {
            applyOverrides(widget, label, describer, field, carried);
            limn.i18n.I18nString tooltip = carried ? null : widget.tooltipSource();
            if (tooltip == null) {
                Widget<?> composite = carriedOverridesFor(widget);
                tooltip = composite == null ? null : composite.tooltipSource();
            }
            if (!builder.hasName() && tooltip != null) {
                builder.name(tooltip, Accessible.NameFrom.TOOLTIP);
            } else if (!AccessibilityAccess.hasDescription(builder) && tooltip != null) {
                // Not when it only repeats the name: a "More" button with the tooltip "More".
                AccessibilityAccess.descriptionFromTooltip(builder, tooltip);
            }
        } finally {
            limn.i18n.I18n.popScope(enclosing);
        }
        if (widget.parent() == null && scene.isTopOverlay(widget)) {
            // The layer that owns input carries the fact, so that a reader hears "dialog" rather
            // than discovering it by having everything underneath refuse to be operated.
            builder.state(Accessible.State.MODAL);
        }

        if (AccessibilityAccess.isIgnored(builder)) {
            builder.drop();
            if (redirected) {
                popRedirect();
            }
            if (carried) {
                popCarry();
            }
            return;              // ignored: no node, and no children either
        }
        // A grafted popup's window never takes the keyboard (Scene#graftPopup): the field that
        // opened it keeps the focus, and one focused node per tree is the rule a reader relies on.
        // A popup that holds a focus of its own, which this window's keys drive (a popover of
        // controls), is the one exception, and then it is its focused widget that is published
        // focused and not this scene's: still one, and the one the keys land on. Followed down,
        // for a popup of that kind opened from inside another (2026-10-19).
        Scene focusScene = this.scene;
        for (Scene inner = focusScene.focusPopup(); inner != null; inner = inner.focusPopup()) {
            focusScene = inner;
        }
        boolean focused = scene == focusScene && scene.focusedWidget() == widget;
        // Operable and not merely enabled: what is published focusable is what the keyboard can
        // reach, and beneath a popup it reaches nothing.
        boolean focusable = widget.isFocusable() && operable && ownVisible
                // The root of a grafted popup the keyboard drives is focusable in its own scene,
                // where the keys are handed to it, and nowhere a reader can put the focus: the
                // keyboard is this window's, and the popup's rows are reached as its cursor. Unless
                // that root is the node published focused, a popover's panel holding the keyboard
                // with nothing inside to take it: a node focused and not focusable is one a client
                // that sorts focus events by focusability drops.
                && (widget != keyboardPopupRoot || focused);
        if (AccessibilityAccess.declaresNothing(builder) && !focusable && !AccessibilityAccess.hasChildren(builder)) {
            warnIfItPaints(widget);
            builder.drop();
            // Hoisted under whatever this one hangs under; a keyed transparent container still
            // scopes what is inside it, because its identifier is what its key decided.
            walkChildren(scene, widget, under, -1, id, ownScope, ownEnabled, ownVisible, reachable);
            walkGraftsOf(scene, widget, under, -1, id, ownScope);
            if (redirected) {
                popRedirect();
            }
            if (carried) {
                popCarry();
            }
            return;              // transparent: no node, children hoisted in its place
        }

        record(widget, id, slot, false);
        // What the container claimed on this child, and the key it addresses the child by: the
        // routing table the scene reads when a delegated verb arrives (ADR 039 §1.5, amended
        // 2026-09-14). Recorded on every walk, published or not, like the owner itself -- and so
        // read before the rule below withdraws the claims from publication: a verb a reader took
        // off an older snapshot and sends once the overlay has closed, before the next walk, is
        // the container's still, and a cleared table would hand it to the child (2026-09-15).
        keys[slot] = childKey;
        delegated[slot] = AccessibilityAccess.delegatedVerbsAt(builder, slot);
        delegates[slot] = delegated[slot] == 0 ? null : parent;
        if (!operable || !ownVisible) {
            // A node that is not ENABLED is one the scene refuses every verb on (§1.9), so nothing
            // there is published operable (semantics 5; §1.5 and §1.13, amended 2026-09-15): no
            // verb the widget or its container declared. Its setters need no withdrawal and get
            // none: a writable facet implies one only on an ENABLED and VISIBLE node, so the value
            // keeps its writability and the text its true READ_ONLY (§1.2, fix round 2e), and a
            // bridge reads the missing bit. One flag for both of the reasons it is clear -- the
            // widget or an ancestor is disabled, or it lies outside the layer that owns input --
            // because it is the flag the ENABLED bit is published from. After the transparency
            // test above, so a node that offered only verbs keeps its place in the tree while it
            // is refused; the gate refuses a routed verb while it is.
            //
            // The showing axis joins the other two here (decision 66, 2026-09-15; §1.9 and §1.13's
            // amendment of that day), and it is the VISIBLE flag and not the SHOWING one. A node
            // nobody can reach -- the contents of a tab that is not selected, a collapsed panel,
            // anything under a widget whose own visible flag is false -- publishes no verb and no
            // setter, because the scene refuses every verb there and a published verb the scene
            // refuses is a promise every platform breaks. A node that IS visible and merely
            // clipped out of a scroll viewport keeps everything: the scene reveals it and performs,
            // the way the two free verbs have always worked, so a reader may press "Chapter 20"
            // below the fold instead of being told about a button that does nothing.
            AccessibilityAccess.inoperableAt(builder, slot);
        }
        boolean showing = widget.isShowing();
        // The rectangle the owner's clipping ancestors leave of it, once per widget, so that a
        // synthetic child scrolled beyond the pane its owner sits in is narrowed as a widget
        // child there is (decision 100, 2026-09-22). Only when some ancestor clips: a child a
        // widget places outside its own box keeps its owner's bit otherwise.
        boolean clipped = showing && builder.nodeCount() > slot + 1 && widget.showingClip(clip);
        // Where a transform above the owner draws it, its synthetic children are drawn too, moved
        // and scaled with it: the owner's corner, which the builder adds to each child's box,
        // carries a translation and nothing else.
        boolean moved = builder.nodeCount() > slot + 1 && drawnMoved(scene, widget);
        for (int i = slot + 1; i < builder.nodeCount(); i++) {
            if (moved && AccessibilityAccess.isSyntheticAt(builder, i)) {
                AccessibilityAccess.syntheticBoxAt(builder, i, box);
                widget.localToSceneBounds(box[0], box[1], box[2], box[3], box);
                if (!Float.isNaN(box[0])) {
                    AccessibilityAccess.placeSyntheticAt(builder, i, box[0] + graftDx, box[1] + graftDy,
                            box[2] - box[0], box[3] - box[1]);
                }
            }
            record(widget, AccessibilityAccess.idAt(builder, i), i, AccessibilityAccess.isSyntheticAt(builder, i));
            keys[i] = AccessibilityAccess.syntheticKeyAt(builder, i);
            // The owner's bits, on every node the owner drew. They cannot ride on the call below:
            // that one writes to the node the walk has open, and these were closed the moment the
            // describe hook finished with them. Focusable and focused are not passed on, because a
            // thing a widget paints is not a tab stop and never holds the keyboard.
            AccessibilityAccess.inheritedAt(builder, i, ownEnabled, ownVisible, showing);
            if (clipped) {
                AccessibilityAccess.clipShowingAt(builder, i, clip[0] + graftDx, clip[1] + graftDy,
                        clip[2] + graftDx, clip[3] + graftDy);
            }
            if (!AccessibilityAccess.isEnabledAt(builder, i) || !ownVisible || !reachable || inert) {
                // The same rule, read off the bit just published: a synthetic child is refused
                // with its owner, and so is one its owner narrowed (a refused day, decision 30)
                // or one under such a child. Visibility is read from the owner rather than from
                // the child's published bit, because it is the owner's whole and undivided: a
                // synthetic child may narrow enabled (disabled()) and showing (offScreen()) and
                // there is no narrowing of visible, so inheritedAt writes the owner's flag onto
                // every one of them (decision 66).
                AccessibilityAccess.inoperableAt(builder, i);
            }
        }
        if (focused) {
            focusedId = id;
        }
        AccessibilityAccess.inherited(builder, ownEnabled, ownVisible, showing, focusable, focused);
        if (focusable) {
            AccessibilityAccess.freeVerbs(builder);
        }
        warnIfUnnamedRole(widget, focusable);
        if (widget.parent() == null && widget.inheritanceHost() != null) {
            addPopup(slot, widget.inheritanceHost());
        }

        walkChildren(scene, widget, slot, slot, id, ownScope, ownEnabled, ownVisible, reachable);
        walkGraftsOf(scene, widget, slot, slot, id, ownScope);
        builder.end();
        if (redirected) {
            popRedirect();
        }
        if (carried) {
            popCarry();
        }
    }

    /**
     * Whether a transform container above {@code widget} draws it moved or scaled: never while its
     * scene holds none away from rest, which is almost always, so the walk pays one emptiness test
     * per widget that declares synthetic children.
     */
    private static boolean drawnMoved(Scene scene, Widget<?> widget) {
        Scene own = widget.scene();
        if ((own != null ? own : scene).transformed().isEmpty()) {
            return false;
        }
        for (Widget<?> at = widget.parent(); at != null; at = at.parent()) {
            if (at.childTransform != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Ends the redirect the subtree just walked pushed, and lets go of its two widgets: popped by
     * the count alone, the slots kept the last carrier and caption after every walk, and through
     * the caption's parent a form removed from the window for as long as the window lived, since
     * the forgetting after a walk and at close covers the slots in use and these were not.
     */
    private void popRedirect() {
        redirectCount--;
        redirectTargets[redirectCount] = null;
        redirectSources[redirectCount] = null;
    }

    /**
     * The popups grafted into {@code scene}, the scene {@code opener} is a widget of, whose opener
     * is {@code opener}, each walked as a last child of the opener's node, in this walk's scene's
     * coordinates (Scene#graftPopup), from the moment its scene is bound until its window closes:
     * what its own tree published over the same span when it had one.
     *
     * <p>{@code scene} is this walk's own scene or a popup grafted into it, and a popup grafted
     * into a popup is walked the same way, under its opener inside the outer one, to any depth: a
     * combo box's list opened from inside a popover in a window of its own is grafted into the
     * popover's scene, whose window publishes nothing, so a walk that read this scene's grafts
     * alone left it, and its cursor, out of every tree (2026-10-19).
     */
    private void walkGraftsOf(Scene scene, Widget<?> opener, int into, int ownSlot, long ownId,
            long scope) {
        List<Scene> grafts = scene.graftedPopups();
        if (grafts.isEmpty()) {
            return;
        }
        limn.backend.NativeWindow home = this.scene.window();
        for (int i = 0; i < grafts.size(); i++) {
            Scene popup = grafts.get(i);
            Widget<?> root = popup.root();
            limn.backend.NativeWindow window = popup.window();
            if (root.inheritanceHost() != opener || window == null || home == null) {
                continue;
            }
            float factor = home.logicalToScreenFactor();
            float dx = graftDx;
            float dy = graftDy;
            boolean beneath = beneathOnlyPopups;
            graftDx = (window.screenX() - home.screenX()) / factor;
            graftDy = (window.screenY() - home.screenY()) / factor;
            beneathOnlyPopups = false;
            // The keys reach a popup grafted into a popup only through that one: its cursor is
            // where the keyboard is when the scene it is grafted into is itself driven by this
            // window's keys, and the deepest such popup, walked last, is the one that holds it.
            boolean drivesKeys = scene == keyboardScene && popup == scene.keyboardPopup();
            Widget<?> outerRoot = keyboardPopupRoot;
            Scene outerKeys = keyboardScene;
            if (drivesKeys) {
                keyboardPopupSlot = builder.nodeCount(); // the slot its root is about to take
                keyboardPopupRoot = root;
                keyboardScene = popup;
            }
            try {
                // Its own layer, in a window of its own: enabled, visible and reachable by its own
                // widgets' flags, as an overlay is, and never shadowed by this scene's layers.
                walkLayersOf(popup, root, into, ownSlot, ownId, scope);
            } finally {
                keyboardPopupRoot = outerRoot;
                keyboardScene = outerKeys;
                graftDx = dx;
                graftDy = dy;
                beneathOnlyPopups = beneath;
            }
        }
    }

    /**
     * A grafted popup's root, then the overlays of its own scene, each under the opener as
     * {@link #walk} hangs a scene's overlays beside its root under the window: a combo box's
     * list drawn in the popover's scene ({@code setDisplayMode(IN_SCENE)}) or a dialog kept in
     * it. The popup's own layers decide what is operable inside it, as a window's decide in
     * {@link #walk}: beneath a modal layer nothing is, beneath popups alone the controls stay
     * enabled and lose their verbs, and a popup that leaves the keyboard beneath it holds the
     * cursor when the keys reach this popup. With no overlay the root is its own layer, as it
     * always was; so is it while the popup's window reports a native modal over it, which a
     * popup window leaves to the window that publishes it.
     *
     * <p>Until 2026-10-19 the root alone was walked, and a list or a dialog pushed as an overlay
     * of a popover in a window of its own was in no tree: the combo said {@code EXPANDED} over
     * nothing.
     */
    private void walkLayersOf(Scene popup, Widget<?> root, int into, int ownSlot, long ownId,
            long scope) {
        List<Widget<?>> overlays = popup.overlays();
        Widget<?> layer = root;
        Widget<?> keyboardLayer = root;
        if (!overlays.isEmpty()) {
            Widget<?> input = popup.accessibleInputLayer();
            Widget<?> keys = popup.accessibleKeyboardLayer();
            if (input != null && keys != null) {
                layer = input;
                keyboardLayer = keys;
            }
        }
        beneathOnlyPopups = layer != root && keyboardLayer != root && popup.onlyPopupsAbove(-1);
        walkWidget(popup, root, null, into, ownSlot, ownId, scope, true, true,
                layer == root || keyboardLayer == root);
        for (int i = 0; i < overlays.size(); i++) {
            Widget<?> overlay = overlays.get(i);
            if (popup.isClosingOverlay(overlay)) {
                continue; // as in walk(): pixels on their way out, nothing a reader can be on
            }
            beneathOnlyPopups = overlay != layer && overlay != keyboardLayer
                    && popup.onlyPopupsAbove(i);
            if (keyboardScene == popup && popup.leavesKeyboardBelow(overlay)) {
                keyboardPopupSlot = builder.nodeCount(); // its cursor is where the keyboard is
            }
            walkWidget(popup, overlay, null, into, ownSlot, ownId, scope, true, true,
                    overlay == layer || overlay == keyboardLayer);
        }
        beneathOnlyPopups = false;
    }

    /**
     * The widget that carries a label bound to {@code widget}: the widget itself, or the
     * descendant its {@code accessibleLabelTarget()} names, followed through a composite inside
     * a composite. Refused loudly when a widget names something outside its own
     * subtree, or the chain never ends, because a caption landing on a stranger is the
     * confidently wrong name the toolkit refuses to infer, and a walk that throws keeps the
     * previous tree published (the scene dispatches it as an accessibility crash).
     */
    private static Widget<?> labelTargetOf(Widget<?> widget) {
        Widget<?> at = widget;
        for (int hops = 0; hops < 64; hops++) {
            Widget<?> next = at.accessibleLabelTarget();
            if (next == null || next == at) {
                return at;
            }
            if (!isStrictlyBelow(next, at)) {
                throw new IllegalStateException(at.getClass().getName()
                        + " says a widget outside its own subtree carries its label ("
                        + next.getClass().getName() + "): a label is redirected to a descendant "
                        + "and to nothing else");
            }
            at = next;
        }
        throw new IllegalStateException(widget.getClass().getName()
                + " redirects its label through a chain that never ends");
    }

    private static boolean isStrictlyBelow(Widget<?> widget, Widget<?> ancestor) {
        for (Widget<?> at = widget.parent(); at != null; at = at.parent()) {
            if (at == ancestor) {
                return true;
            }
        }
        return false;
    }

    private void pushCarry(Widget<?> carrier, Widget<?> source) {
        if (carryCount == carryTargets.length) {
            int grown = carryTargets.length * 2;
            carryTargets = java.util.Arrays.copyOf(carryTargets, grown);
            carrySources = java.util.Arrays.copyOf(carrySources, grown);
        }
        carryTargets[carryCount] = carrier;
        carrySources[carryCount] = source;
        carryCount++;
    }

    /** Ends the carry the subtree just walked pushed, and lets go of its two widgets. */
    private void popCarry() {
        carryCount--;
        carryTargets[carryCount] = null;
        carrySources[carryCount] = null;
    }

    /** The composite whose name and description land on {@code widget}, or {@code null}; nearest wins. */
    private Widget<?> carriedOverridesFor(Widget<?> widget) {
        for (int i = carryCount - 1; i >= 0; i--) {
            if (carryTargets[i] == widget) {
                return carrySources[i];
            }
        }
        return null;
    }

    private void pushRedirect(Widget<?> carrier, Widget<?> source) {
        if (redirectCount == redirectTargets.length) {
            int grown = redirectTargets.length * 2;
            redirectTargets = java.util.Arrays.copyOf(redirectTargets, grown);
            redirectSources = java.util.Arrays.copyOf(redirectSources, grown);
        }
        redirectTargets[redirectCount] = carrier;
        redirectSources[redirectCount] = source;
        redirectCount++;
    }

    /**
     * The caption that names {@code widget}: its own binding, or one a composite above it redirects
     * to it (a date picker's caption names the field inside it), read off the widget tree and not
     * off the walk's redirect stack, which a popup walked after the tree no longer holds.
     *
     * @param widget the field a popup opened from
     * @return its caption, or {@code null} when nothing names it
     */
    private static Widget<?> captionOf(Widget<?> widget) {
        Widget<?> own = widget.accessibleLabelledBy();
        if (own != null) {
            return own;
        }
        for (Widget<?> at = widget.parent(); at != null; at = at.parent()) {
            Widget<?> label = at.accessibleLabelledBy();
            if (label != null && labelTargetOf(at) == widget) {
                return label;
            }
        }
        return null;
    }

    private Widget<?> redirectedSourceFor(Widget<?> widget) {
        for (int i = redirectCount - 1; i >= 0; i--) {
            if (redirectTargets[i] == widget) {
                return redirectSources[i];
            }
        }
        return null;
    }

    /**
     * Whether the subtree being walked lies beneath popups alone (§1.13, amended 2026-09-23): set
     * before each root of the walk, the tree and every overlay, and read by every widget under it.
     */
    private boolean beneathOnlyPopups;

    /**
     * Where a grafted popup's scene lies in this one's, in this scene's points: added to every box
     * the popup's widgets report in their own scene's coordinates while its subtree is walked, and
     * zero everywhere else.
     */
    private float graftDx;
    private float graftDy;
    /** The slot the grafted popup the keyboard drives was published at in this walk, or -1. */
    private int keyboardPopupSlot = -1;
    /**
     * The scene whose keyboard popup is driven by this window's keys, for the graft being walked:
     * this walk's own scene, or the grafted popup the keys reach through it.
     */
    private Scene keyboardScene;
    /** That popup's root widget, while it is being walked. */
    private Widget<?> keyboardPopupRoot;

    /**
     * Whether the widget being walked is inside an {@linkplain Widget#inert inert} subtree: set
     * while that subtree's children are walked, and put back after.
     */
    private boolean insideInert;

    private void walkChildren(Scene scene, Widget<?> widget, int into, int ownSlot, long ownId,
                              long scope, boolean enabled, boolean visible, boolean reachable) {
        boolean wasInert = insideInert;
        insideInert = wasInert || widget.inert;
        // Children a transform draws as nothing, a hidden back face, a scale of 0, a plane edge-on,
        // are published as a hidden branch's are: not visible, not showing, not focusable, no verb.
        boolean childrenVisible = visible && !widget.drawsNoChildren();
        try {
            List<Widget<?>> children = widget.children();
            for (int i = 0; i < children.size(); i++) {
                walkWidget(scene, children.get(i), widget, into, ownSlot, ownId, scope,
                        enabled, childrenVisible, reachable);
            }
        } finally {
            insideInert = wasInert;
        }
    }

    /**
     * @param widget    the widget whose node is open
     * @param label     the caption that names it, or {@code null}: its own binding, or one a
     *                  composite above it redirected here, decided by the caller
     * @param describer the widget whose text describes it, or {@code null}, decided the same way
     * @param field     what a field around it says of it, {@code Widget.FIELD_*} bits, decided the
     *                  same way
     * @param carried   whether the name and description written on {@code widget} were sent down
     *                  to the descendant that carries its label, and so are not this node's
     */
    private void applyOverrides(Widget<?> widget, Widget<?> label, Widget<?> describer, int field,
            boolean carried) {
        limn.accessibility.Accessible.Role role = widget.accessibleRole();
        if (role != null) {
            builder.role(role);
        }
        // Before the explicit name and after the widget's own, which is the whole of the
        // precedence: a caption the application bound wins over what the widget derived, and a
        // name the application wrote wins over the caption. The text is read here rather than
        // copied when the link was made, so a label that changes its string renames what it
        // labels with nothing to keep in step. The relation stands even when the label offers no
        // text: it is still the truth about the tree, and a client that resolves the label's own
        // node does not need the copy.
        if (label != null) {
            limn.i18n.I18nString caption = label.accessibleLabelText();
            if (caption != null) {
                builder.name(caption, Accessible.NameFrom.LABEL);
            }
            builder.relation(Accessible.Relation.LABELLED_BY, label);
            String access = label.labelAccessKey();
            if (access != null && !AccessibilityAccess.hasAccessKey(builder)) {
                builder.accessKey(access); // Alt and the caption's letter reach the control
            }
        }
        // The same shape for the description: a bound message's text, read at publish, then the
        // explicit description below if the application wrote one, and the tooltip default after
        // this method only when neither said anything.
        if (describer != null) {
            limn.i18n.I18nString message = describer.accessibleLabelText();
            if (message != null) {
                builder.description(message);
            }
            builder.relation(Accessible.Relation.DESCRIBED_BY, describer);
        }
        if (field != 0) {
            // A control a field holds is a node: one that says nothing of itself -- a row of an
            // amount and its currency, a column of radio buttons -- becomes a group, so the caption,
            // the line and the states land on a node, as a section's content does under its header.
            // The two states are a form's: REQUIRED while the field says so, which no widget of the
            // toolkit publishes on its own, and INVALID while its state is an error, added to what a
            // text field already publishes and never taken from it.
            if (!builder.hasRole()) {
                builder.role(Accessible.Role.GROUP);
            }
            if ((field & Widget.FIELD_REQUIRED) != 0) {
                builder.state(Accessible.State.REQUIRED);
            }
            if ((field & Widget.FIELD_INVALID) != 0) {
                builder.state(Accessible.State.INVALID);
            }
        }
        // What a composite above wrote and sent here, then what was written on this widget, which
        // wins: the same order as a caption bound to the composite and one bound here.
        Widget<?> composite = carriedOverridesFor(widget);
        if (composite != null) {
            if (composite.accessibleName() != null) {
                builder.name(composite.accessibleName(), Accessible.NameFrom.EXPLICIT);
            }
            if (composite.accessibleDescription() != null) {
                builder.description(composite.accessibleDescription());
            }
        }
        limn.i18n.I18nString name = carried ? null : widget.accessibleName();
        if (name != null) {
            builder.name(name, Accessible.NameFrom.EXPLICIT);
        }
        AccessibilityAccess.identifier(builder, widget.id());
        limn.i18n.I18nString description = carried ? null : widget.accessibleDescription();
        if (description != null) {
            builder.description(description);
        }
    }

    /**
     * A widget that draws its own content and declared nothing is about to be deleted, and the
     * interface it drew would simply be absent from the tree with nothing said. Only the
     * application has a name for such a thing, so this says so once per class rather than
     * publishing a nameless box.
     *
     * <p>Unless the class says the drawing is decoration, which is the one answer reflection
     * cannot supply: {@code paintsItself} asks which method a class overrode, and a wash painted
     * behind somebody else's controls overrides the same one a gauge does. The widget is asked
     * before the set is touched, so a decorative class never takes a slot in it and the warning it
     * is exempt from stays available to the class that needs it.
     */
    private static void warnIfItPaints(Widget<?> widget) {
        if (!widget.paintsItself() || widget.paintsDecoration()) {
            return;
        }
        if (!PAINT_WARNED.add(widget.getClass().getName())) {
            return;
        }
        LOG.log(Level.WARNING,
                "{0} paints its own content and says nothing about itself, so it is absent from "
                        + "the accessible tree. One line fixes it: setAccessibleName, "
                        + "setAccessibleRole, or setAccessibleIgnored(true) if the drawing really "
                        + "is decorative.",
                widget.getClass().getName());
    }

    private void warnIfUnnamedRole(Widget<?> widget, boolean focusable) {
        if (!focusable || builder.hasRole()) {
            return;
        }
        builder.role(Accessible.Role.UNKNOWN);
        if (ROLE_WARNED.add(widget.getClass().getName())) {
            LOG.log(Level.WARNING,
                    "{0} is focusable and declares no accessible role, so it is published as "
                            + "UNKNOWN. Give it a role in onAccessibility, or call "
                            + "setAccessibleRole.",
                    widget.getClass().getName());
        }
    }

    private void addPopup(int slot, Widget<?> opener) {
        if (popupCount == popupNodes.length) {
            popupNodes = java.util.Arrays.copyOf(popupNodes, popupCount * 2);
            popupOpeners = java.util.Arrays.copyOf(popupOpeners, popupCount * 2);
        }
        popupNodes[popupCount] = slot;
        popupOpeners[popupCount] = opener;
        popupCount++;
    }

    /** The serial a widget keeps for as long as it exists. */
    private long identify(Widget<?> widget) {
        Long known = serials.get(widget);
        if (known != null) {
            return known;
        }
        long minted = AccessibilityAccess.mint(builder);
        serials.put(widget, minted);
        return minted;
    }

    /**
     * The identifier of a widget that called {@link Widget#renewAccessibleIdentity()} at least
     * once, given the one it would have without.
     *
     * <p>A renewal is of the node the widget was publishing, so it is remembered with the
     * identifier that node would have had: a fresh one is minted when the count moved while that
     * identifier stayed, and kept until it moves again. When the identifier itself is another
     * &mdash; a pooled cell mounted for another row, whose key decides it &mdash; the widget is
     * standing for something else, which nobody renewed: it gets that identifier, and its count
     * is taken as read.
     */
    private long renewedIdentity(Widget<?> widget, long base) {
        int renewals = widget.accessibleRenewals();
        long[] last = renewed.get(widget);
        if (last == null) {
            last = new long[] {base, renewals, AccessibilityAccess.mint(builder)};
            renewed.put(widget, last);
        } else if (last[0] != base) {
            last[0] = base;
            last[1] = renewals;
            last[2] = base;
        } else if (last[1] != renewals) {
            last[1] = renewals;
            last[2] = AccessibilityAccess.mint(builder);
        }
        return last[2];
    }

    private void record(Widget<?> owner, long id, int slot, boolean isSynthetic) {
        if (slot >= owners.length) {
            int grown = Math.max(slot + 1, owners.length * 2);
            owners = java.util.Arrays.copyOf(owners, grown);
            ids = java.util.Arrays.copyOf(ids, grown);
            keys = java.util.Arrays.copyOf(keys, grown);
            synthetic = java.util.Arrays.copyOf(synthetic, grown);
            delegated = java.util.Arrays.copyOf(delegated, grown);
            delegates = java.util.Arrays.copyOf(delegates, grown);
        }
        owners[slot] = owner;
        ids[slot] = id;
        keys[slot] = 0;
        synthetic[slot] = isSynthetic;
        delegated[slot] = 0;
        delegates[slot] = null;
        if (slot >= count) {
            count = slot + 1;
        }
    }

    private int indexOfWidget(Widget<?> widget) {
        for (int i = 0; i < count; i++) {
            if (owners[i] == widget && !synthetic[i]) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Turns the walk into a tree. The relations were resolved when the walk ended, so that the
     * difference could see them.
     *
     * @param screenX     the window's content origin in native screen coordinates
     * @param screenY     the same, vertically
     * @param factor      the multiplier from logical points to native screen coordinates
     * @param positioning whether the platform lets this window know where it is
     * @return the tree
     */
    AccessibleTree publish(int screenX, int screenY, float factor, boolean positioning) {
        AccessibleTree tree = builder.publish(focusedId, screenX, screenY, factor, positioning);
        if (mirrorHost != null) {
            // This window is a popup of another, whose focused node reads its cursor off this
            // tree (decision 5). A cursor that moved here is a cursor that moved there, and
            // nothing in the host's own scene would walk it again, so the host is told -- only
            // when the cursor moved, because a popup publishes for other reasons too and a host
            // walk per popup publish is a host walk per hover.
            long cursor = tree.nodeCount() == 0 ? 0 : tree.firstActiveBelow(0);
            if (cursor != lastPublishedCursor) {
                lastPublishedCursor = cursor;
                mirrorHost.invalidateAccessible();
            }
        }
        return tree;
    }

    /** The cursor this popup window last published, for the host to be told when it moves. */
    private long lastPublishedCursor;

    /**
     * A relation's target, as an identifier.
     *
     * <p>The inheritance host is an axis-resolution host and not an accessible parent, and the two
     * disagree exactly where it matters: a menu's host is the item that opened it, which is often a
     * row inside a container the transparency rule deleted. So the walk climbs from the target
     * through those deletions to the first node it actually published. Landing on the window's own
     * root is the same as landing on nothing: that node is already the popup's accessible ancestor,
     * so the relation would say what the tree's own shape says, and it is dropped.
     */
    private long resolve(Accessible.Relation kind, Object target) {
        if (!(target instanceof Widget<?> widget)) {
            return 0;
        }
        if (kind == Accessible.Relation.LABEL_FOR) {
            // The caption's half of decision 55: a label bound to a composite names the child
            // the composite says carries it, so the label's own link lands where the name did.
            widget = labelTargetOf(widget);
        }
        for (Widget<?> at = widget; at != null;
                at = at.parent() != null ? at.parent() : at.inheritanceHost()) {
            // A step of the climb that lands in another window's scene -- a native popup's root
            // climbing through its inheritance host into the window that opened it, or the
            // opener naming the popup's root back -- is answered by that scene's own last walk.
            // Identifiers are process-wide (Accessibility#mint), so the answer names the node
            // wherever it is published, and the bridge tells the two trees apart by the number.
            Scene home = at.scene();
            if (home != null && home != scene && !scene.isGraftedPopup(home)) {
                long id = home.accessibleIdOf(at);
                if (id != 0) {
                    return id;
                }
                continue;
            }
            int index = indexOfWidget(at);
            if (index >= 0) {
                return ids[index];
            }
        }
        return 0;
    }

    /**
     * The widget that owns a published node, for an action that has arrived.
     *
     * @param nodeId the node's identifier
     * @return its owner, or {@code null} when the identifier names nothing this walk published
     */
    Widget<?> ownerOf(long nodeId) {
        int index = indexOfNode(nodeId);
        return index < 0 ? null : owners[index];
    }

    /**
     * Whether a published node is a synthetic child rather than a widget's own.
     *
     * @param nodeId the node's identifier
     * @return whether an action for it goes to the synthetic hook
     */
    boolean isSynthetic(long nodeId) {
        int index = indexOfNode(nodeId);
        return index >= 0 && synthetic[index];
    }

    /**
     * The key a synthetic node's owner gave it, or the identity key a container gave a widget
     * child: what the owner's synthetic hook, or the container's child-action hook, is handed
     * to say which child a verb is for.
     *
     * @param nodeId the node's identifier
     * @return the key, or {@code 0}
     */
    long keyOf(long nodeId) {
        int index = indexOfNode(nodeId);
        return index < 0 ? 0 : keys[index];
    }

    /**
     * Whether a verb on a published widget node is one its container claimed, so that the scene
     * routes it to the container's child-action hook rather than to the child's own.
     *
     * @param nodeId the node's identifier
     * @param action the verb asked for
     * @return whether the container performs it
     */
    boolean isDelegated(long nodeId, Accessible.Action action) {
        int index = indexOfNode(nodeId);
        return index >= 0 && (delegated[index] & (1 << action.ordinal())) != 0;
    }

    /**
     * The container that claimed verbs on a published widget node.
     *
     * @param nodeId the node's identifier
     * @return the container, or {@code null} when nothing was delegated on that node
     */
    Widget<?> delegateOf(long nodeId) {
        int index = indexOfNode(nodeId);
        return index < 0 ? null : delegates[index];
    }

    /** The published position of a node, or {@code -1} when the identifier names nothing here. */
    private int indexOfNode(long nodeId) {
        for (int i = 0; i < count; i++) {
            if (ids[i] == nodeId) {
                return i;
            }
        }
        return -1;
    }
}
