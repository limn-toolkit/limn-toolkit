package limn.backend.lwjgl.a11y.macos;

import limn.accessibility.Accessible;
import limn.accessibility.AccessibleNode;
import limn.accessibility.RoleNames;
import limn.backend.lwjgl.internal.ObjC;
import limn.backend.lwjgl.a11y.ClosureArgs;
import org.lwjgl.system.APIUtil;
import org.lwjgl.system.Callback;
import org.lwjgl.system.CallbackI;
import org.lwjgl.system.JNI;
import org.lwjgl.system.Struct;
import org.lwjgl.system.libffi.LibFFI;
import org.lwjgl.system.macosx.ObjCRuntime;

import java.lang.invoke.MethodHandles;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memGetByte;
import static org.lwjgl.system.MemoryUtil.memGetDouble;
import static org.lwjgl.system.MemoryUtil.memPutLong;

/**
 * The runtime subclass of {@code NSAccessibilityElement} every node is vended as, and the
 * implementations installed on it.
 *
 * <p><b>One class for the whole process, and {@code self} is what identifies the node.</b> The
 * instance carries no state of ours: an implementation recovers the node by asking the source what
 * this pointer stands for — the same recovery the Windows spike used to get a Java object back from
 * a COM interface pointer. That is what keeps the answers coming from the published snapshot rather
 * than from something stored on an object and left to go stale.
 *
 * <p><b>Nothing is installed on a class GLFW owns.</b> Measurement settled it: pushing the root's
 * children onto the content view is sufficient to place our elements under the window a reader
 * walks, so the three {@code class_addMethod} calls an earlier design made on GLFW's content view
 * are gone. Every implementation here is on our own class.
 *
 * <p><b>Every encoding is read out of the running AppKit</b> and handed straight to
 * {@code class_addMethod}. A table of encodings in a source file is a copy of an answer, and a copy
 * is what goes stale.
 */
final class AxElementClass {

    /** What an implementation needs in order to answer: the snapshot, and the two element maps. */
    interface Source {

        /**
         * @param element the {@code self} an implementation was entered with
         * @return the node it stands for, or {@code null} when the registry has forgotten it —
         *         which happens legitimately, for a message that arrives after a destruction
         */
        AccessibleNode nodeFor(long element);

        /**
         * @param node a node in the published tree
         * @return the elements for its children, minting any that do not exist yet
         */
        long[] childElementsOf(AccessibleNode node);

        /**
         * @param nodeId a node in the published tree, not the elided window root
         * @return its element, minting it if it does not exist yet
         */
        long elementFor(long nodeId);

        /**
         * @param node a node in the published tree
         * @return the element for its parent — or the content view, for a child of the elided
         *         window root, because that is what AppKit was handed and what it expects back
         */
        long parentElementOf(AccessibleNode node);

        /**
         * @param table  a node carrying a table facet
         * @param column one of its shown columns, from zero
         * @return the element standing for that column, minting it if it does not exist yet
         */
        long columnElementFor(AccessibleNode table, int column);

        /**
         * @param element an element
         * @return {@code {tableId, column}} when it is a column element this source minted, or
         *         {@code null}
         */
        long[] columnKeyOf(long element);

        /**
         * @param node a node in the published tree
         * @return the elements at the other end of every relation the node declares, minting any
         *         that do not exist yet, and skipping a target that is the elided window root or
         *         has left the tree; empty when the node declares none
         */
        long[] linkedElementsOf(AccessibleNode node);

        /**
         * @param node a node in the published tree
         * @return the role of its published parent, or {@code null} for the root
         */
        Accessible.@org.jspecify.annotations.Nullable Role parentRoleOf(AccessibleNode node);

        /**
         * @return the element for where the user is — the tree's effective focus, which is the cursor
         *         item under the focused widget when there is one, and may be a node of another
         *         window's tree — or zero when nothing is
         */
        long focusedElement();

        /**
         * @param node a node in the published tree
         * @return whether it is where the user is, agreeing with {@link #focusedElement()}
         */
        boolean isFocused(AccessibleNode node);

        /**
         * Performs one verb on one node, through the scene.
         *
         * <p>It resolves nothing and waits for nothing: the identifier is checked against the
         * published tree, the verb is posted, and the answer is whether it was <b>accepted</b> —
         * never whether it is done. On this platform the calling thread is the user-interface
         * thread, so a wait here would be an instant self-deadlock.
         *
         * @param nodeId the node the message was sent to
         * @param action the verb
         * @return whether the scene took it
         */
        boolean perform(long nodeId, limn.accessibility.Accessible.Action action);

        /**
         * Performs one parameterised verb on one node, through the scene, as {@link #perform(long,
         * Accessible.Action)} does: checked, posted, never waited for.
         *
         * @param nodeId   the node the message was sent to
         * @param action   the verb
         * @param argument what it carries
         * @return whether the scene took it
         */
        boolean perform(long nodeId, Accessible.Action action, Accessible.Argument argument);

        /** @return the published tree every answer is read from; never {@code null} */
        limn.accessibility.AccessibleTree tree();

        /**
         * Called on entry to every implementation below. The honest listening gate on this platform
         * is "someone has asked", and this is the ask: there is no {@code UiaClientsAreListening}
         * here and no registry to consult.
         */
        void entered();

        /**
         * A client wrote through one of the setters, before whatever verb it means is posted: the
         * selector and what it wrote, for the write trace. Two setters can post the same verb on
         * the same row -- {@code setAccessibilitySelected:} on it, and
         * {@code setAccessibilitySelectedRows:} with it alone on its container -- and a finding
         * about a reader's writes is only as good as knowing which it sent (2026-09-23).
         *
         * @param selector the setter's selector
         * @param nodeId   the node written to
         * @param written  what was written, as the trace spells it
         */
        default void wrote(String selector, long nodeId, String written) {
        }
    }

    private final AxObjC objc;
    private final Source source;
    private final long elementClass;
    /** The runtime subclass a table's column elements are vended as. */
    private final long columnClass;
    /** {@code NSAccessibilityElement}: what a released element is pointed back at. */
    private final long superclass;
    private final List<Callback> callbacks = new ArrayList<>();
    /** The table, row and cell lookups the closures below wrap. */
    private final AxGrid grid;
    /**
     * {@code AXDisclosing} and the five other attribute names a client asks settability about, each
     * read off the running AppKit ({@link AxSetters#ATTRIBUTE_SYMBOLS}) and mapped to the setter a
     * write to it would send; filled by {@link #installSettable()} and read on every ask.
     */
    private final java.util.Map<String, String> settableAttributes = new java.util.HashMap<>();
    /**
     * Whether {@code NSAccessibilityElement} itself lacked a legacy entry point, so AXElementBusy was
     * not installed; named in the constructor's warning.
     */
    private boolean skippedForBusy;
    /** Every listed selector's encoding, read from the running AppKit before anything is installed. */
    private final AxSelectors.Resolution selectors;
    /** The retained {@code NSString} {@link #BUSY_ATTRIBUTE}; zero until installed and after free. */
    private long busyAttribute;

    /**
     * {@code kAXElementBusyAttribute}, a {@code CFSTR} macro in HIServices'
     * {@code AXAttributeConstants.h} with no AppKit global behind it, so {@code dlsym} has nothing to
     * find; read off this build's SDK on 2026-09-13, like its notification in
     * {@link AxNotifications#BUSY_CHANGED}.
     */
    static final String BUSY_ATTRIBUTE = "AXElementBusy";
    /** The one view whose isa was re-pointed, and the class it had before; zero until then. */
    private long swizzledView;
    private long viewClassBefore;
    /** The subclass made for that view, the runtime's until {@link #free()} gives it back. */
    private long viewSubclass;
    private boolean freed;

    /**
     * Numbers the classes of a process, one number to a bridge. A name is the runtime's for as long
     * as its class is registered, and a name made from the view's address was taken again by the
     * next window whose view landed where a closed one's had been.
     */
    private static final java.util.concurrent.atomic.AtomicLong NAMES = new java.util.concurrent.atomic.AtomicLong();

    /** @return a suffix no other class of this process has */
    static String nextName() {
        return Long.toString(NAMES.incrementAndGet());
    }

    AxElementClass(AxObjC objc, Source source, String className) {
        this.objc = objc;
        this.source = source;
        this.grid = new AxGrid(source);
        this.selectors = AxSelectors.resolve(objc::encodingOrNull);
        this.superclass = ObjC.cls("NSAccessibilityElement");
        if (superclass == NULL) {
            throw new IllegalStateException("no NSAccessibilityElement: this is not AppKit");
        }
        long created = ObjCRuntime.objc_allocateClassPair(superclass, className, 0);
        if (created == NULL) {
            throw new IllegalStateException("objc_allocateClassPair(NSAccessibilityElement, "
                    + className + ") failed; the name is already taken in this process");
        }
        this.elementClass = created;
        install();
        ObjCRuntime.objc_registerClassPair(created);
        long columns = ObjCRuntime.objc_allocateClassPair(superclass, className + "_Column", 0);
        if (columns == NULL) {
            throw new IllegalStateException("objc_allocateClassPair(NSAccessibilityElement, "
                    + className + "_Column) failed; the name is already taken in this process");
        }
        this.columnClass = columns;
        installColumn();
        ObjCRuntime.objc_registerClassPair(columns);
        String warning = selectors.warning();
        if (warning != null) LOG.log(System.Logger.Level.WARNING, warning);
        if (skippedForBusy) {
            LOG.log(System.Logger.Level.WARNING, "NSAccessibilityElement answers no legacy attribute "
                    + "entry point on this macOS, so AXElementBusy is not served (ADR 044 §2)");
        }
    }

    private static final System.Logger LOG = System.getLogger(AxElementClass.class.getName());

    /** @return a new, retained instance; the caller owns it until it releases it. */
    long newInstance() {
        return ObjC.msg(ObjC.msg(elementClass, "alloc"), "init");
    }

    /** @return a new, retained column element; the caller owns it until it releases it. */
    long newColumnInstance() {
        return ObjC.msg(ObjC.msg(columnClass, "alloc"), "init");
    }

    /**
     * Points one of this class's instances back at {@code NSAccessibilityElement}, so that whatever
     * still holds it after we let go gets AppKit's own empty answers and never a closure of ours.
     *
     * <p>This is what makes {@link #free()} safe, and the window-close run with VoiceOver attached
     * is why it exists: an element the bridge has released is not an element nobody will ever
     * message again. The class adds no instance variables, so the layout is the superclass's and
     * the re-point is exact.
     *
     * @param element an instance this class minted
     */
    void demote(long element) {
        ObjCRuntime.object_setClass(element, superclass);
    }

    /**
     * Gives the content view its own class back, undoing {@link #installOnView}.
     *
     * <p>Without this, the view keeps answering {@code accessibilityFocusedUIElement} through a
     * closure {@link #free()} is about to release — and VoiceOver asks that question while the
     * window is being destroyed, which {@code glfwDestroyWindow} pumps the run loop for. Measured
     * on the guest: a SIGSEGV inside liblwjgl at the end of the first scroll run, from
     * {@code _NSAccessibilityEntryPointValueForAttribute} under {@code glfwDestroyWindow}.
     */
    void restoreView() {
        if (swizzledView == NULL) return;
        ObjCRuntime.object_setClass(swizzledView, viewClassBefore);
        swizzledView = NULL;
    }

    /**
     * Frees every libffi closure.
     *
     * <p>Only after every instance was {@link #demote(long) demoted} and the view
     * {@link #restoreView() restored}: a closure is an IMP on a class, and freeing it while any
     * object still dispatches to that class is a crash the next time a client asks — which on this
     * platform is the moment the window goes away, not never.
     */
    void free() {
        callbacks.forEach(Callback::free);
        callbacks.clear();
        if (busyAttribute != NULL) {
            ObjC.msgVoid(busyAttribute, "release");
            busyAttribute = NULL;
        }
        if (!freed) {
            freed = true;
            // The classes go back to the runtime with their closures: no object is of any of them
            // by now, and a window that left its three registered left them for the process's life.
            if (viewSubclass != NULL && swizzledView == NULL) {
                ObjCRuntime.objc_disposeClassPair(viewSubclass);
                viewSubclass = NULL;
            }
            ObjCRuntime.objc_disposeClassPair(columnClass);
            ObjCRuntime.objc_disposeClassPair(elementClass);
        }
    }

    /**
     * The one place a method is added to a class: every install goes through here, so that nothing
     * reaches {@code class_addMethod} unlisted or with an encoding that was not read.
     *
     * <p>A selector {@link AxSelectors} does not list is a mistake in this file and refuses to build
     * the class, and so does a closure whose shape is not the one listed for the selector
     * ({@link AxSelectors.Kind}); {@code AxSelectorsTest} catches both off a Mac, where this cannot
     * run. A listed
     * selector the running AppKit declares nothing for is skipped and its closure freed, and so is
     * one installed only together with a selector that was skipped (the actions with the gate); the
     * constructor's warning names every one.
     *
     * @return whether it was installed
     */
    private <C extends Callback & Shaped> boolean addMethod(long target, String selector, C body) {
        String refusal = AxSelectors.refusal(selector, body.kind());
        if (refusal != null) {
            body.free();
            throw new IllegalStateException(refusal);
        }
        String encoding = selectors.encodingOf(selector);
        if (encoding == null) {
            body.free();
            return false;
        }
        callbacks.add(body);
        ObjCRuntime.class_addMethod(target, ObjC.sel(selector), body.address(), encoding);
        return true;
    }

    /**
     * Whether a node is a menu's separator, which answers here as AppKit's own does: an
     * {@code AXMenuItem} with no title that is not enabled (read off an {@code NSMenu} on the guest
     * with axmenu, 2026-09-30). VoiceOver counts neither in "menu, 4 itens"; it counted this one as an
     * item while it answered {@code AXGroup}. A separator anywhere else stays the divider AxRoles
     * maps it to.
     */
    private boolean menuSeparator(AccessibleNode node) {
        return AxRoles.isMenuSeparator(node.role(), source.parentRoleOf(node));
    }

    private void addId(String selector, IdGetter body) {
        addMethod(elementClass, selector, body);
    }

    private void addBool(String selector, BoolGetter body) {
        addMethod(elementClass, selector, body);
    }

    private void install() {
        addId("accessibilityRole", get(node -> {
            if (menuSeparator(node)) {
                return objc.constant("NSAccessibilityMenuItemRole");
            }
            AxRoles.Mapping mapping = AxRoles.of(node.role());
            return objc.constant(mapping == null ? "NSAccessibilityUnknownRole" : mapping.roleSymbol());
        }));
        addId("accessibilitySubrole", get(node -> {
            AxRoles.Mapping mapping = AxRoles.of(node.role());
            String subrole = mapping == null ? null : mapping.subroleSymbol();
            return subrole == null ? NULL : objc.constant(subrole);
        }));

        // Finding 5, and never both: a name that is the control's own text is a title, and anything
        // else is a description. Setting both makes VoiceOver say the name twice.
        addId("accessibilityTitle", get(node ->
                AxNames.attributeFor(node.nameFrom()) == AxNames.Attribute.TITLE
                        ? objc.string(node.name()) : NULL));
        addId("accessibilityLabel", get(node ->
                AxNames.attributeFor(node.nameFrom()) == AxNames.Attribute.LABEL
                        ? objc.string(node.name()) : NULL));
        addId("accessibilityHelp", get(node ->
                node.description().isEmpty() ? NULL : objc.string(node.description())));

        // Every role, not only the ones AppKit has no word for. NSAccessibilityRoleDescription()
        // localizes against the CALLING process's bundle and a JVM has none, so deferring to AppKit
        // means English on every non-English desktop -- measured on a wholly pt-BR guest, where
        // VoiceOver said "checkbox" and "slider" in English inside its own Portuguese sentences.
        addId("accessibilityRoleDescription", get(node ->
                objc.string(RoleNames.of(menuSeparator(node) ? Accessible.Role.MENU_ITEM : node.role(),
                        node.locale()))));

        // Written through setAccessibilityValue: (installSetters), which posts nothing to a node
        // AccessibleNode#accepts refuses, a node without ENABLED included (semantics 5, amended
        // 2026-09-15); the value itself is the facet's, never a read-only flag the node lacks.
        addId("accessibilityValue", get(this::valueOf));
        addId("accessibilityIdentifier", get(node -> objc.string(node.identifier())));

        addId("accessibilityChildren", get(node -> {
            long[] children = source.childElementsOf(node);
            // A table's columns follow its nodes among its children, as a native NSTableView lists
            // its AXColumn elements among its own (read on the guest, 2026-09-15, table-probe.swift).
            long[] columns = node.table() == null ? null : grid.columns(node);
            if (children.length == 0 && (columns == null || columns.length == 0)) return NULL;
            long array = objc.mutableArray();
            for (long child : children) objc.addObject(array, child);
            if (columns != null) for (long column : columns) objc.addObject(array, column);
            return array;
        }));
        addId("accessibilityParent", get(source::parentElementOf));
        // The one relation attribute this platform has for an element that is neither a parent
        // nor a child, and the one whose encoding the dump records: every relation the node
        // declares -- the caption that names it, the message that describes it, the control a
        // popup opened for -- is a linked element. The text of a description travels separately,
        // as accessibilityHelp above; AppKit has no attribute that names the describing element as
        // such, so the link is what a client that wants the element itself follows.
        addId("accessibilityLinkedUIElements", get(node -> {
            long[] linked = source.linkedElementsOf(node);
            if (linked.length == 0) return NULL;
            long array = objc.mutableArray();
            for (long element : linked) objc.addObject(array, element);
            return array;
        }));

        // Transparent and ignored widgets never become nodes, so everything vended here is an
        // element (§1.6). Answering false would make AppKit hoist a node's children over it.
        addBool("isAccessibilityElement", is(node -> true));
        addBool("isAccessibilityEnabled", is(node -> node.has(Accessible.State.ENABLED)
                && !menuSeparator(node)));
        // Where the user is, not which widget holds the keyboard around it (semantics 4): the cursor
        // cell of a focused table answers true and the table does not, as the focused element does.
        addBool("isAccessibilityFocused", is(source::isFocused));
        // A field that must be filled in, as a field around a control publishes it; offered on the
        // nodes that are, by the gate (AxGate). Invalid has no attribute of AppKit's own and is not
        // answered: the message that says what is wrong is the node's help, above.
        addBool("isAccessibilityRequired", is(node -> node.has(Accessible.State.REQUIRED)));

        installHitTest();
        installFocusedElement();
        installActions();
        installSetters();
        installSettable();
        installTable();
        installBusy();
    }

    /**
     * What a client is told before it writes: {@code accessibilityIsAttributeSettable:}, answered from
     * the very gate that decides whether the write is delivered ({@link AxGate#settable}).
     *
     * <p><b>Without this the telling cannot be made to match.</b>
     * {@code AXUIElementIsAttributeSettable} asks {@code isAccessibilitySelectorAllowed:} and
     * <b>discards a NO whenever the class itself implements the setter</b> — which is all six of
     * ours — so every element answered settable for every one of them, a leaf row and an actionless
     * static text included. What AppKit does after that NO is fall back to this legacy selector
     * when the element answers it, and a client then reads its BOOL: settable unless both refuse.
     * Read on the macOS 26.6.2 guest (25G83) 2026-09-16,
     * {@code readings/macos-settable-mechanism-serve.txt} and
     * {@code macos-settable-mechanism-read.txt}: the element whose gate refused nothing was asked
     * here for no setter attribute at all, and the one whose gate refused two was asked for exactly
     * those two and answered no to both.
     *
     * <p><b>One class still, and this is why the shapes did not have to multiply.</b> The same
     * reading carried two instances of a single class differing only in their nodes' answers, and
     * they reported {@code AXDisclosing} differently — no on the leaf, YES on the branch — which is
     * what a native {@code NSOutlineView} does with one row class
     * ({@code readings/macos-outline-probe.txt}).
     *
     * <p>The names are read off the running AppKit and turned into text once, here, rather than
     * per ask: the attribute arrives as an {@code NSString} and a comparison against six retained
     * constants would be six message sends on a path AppKit walks for every attribute it cannot
     * answer itself. An attribute not among them is not settable — measured, not defaulted: the same
     * log shows this selector asked for {@code AXPosition} and {@code AXElementBusy} on every element,
     * and the control with no hook reported both {@code no}.
     */
    private void installSettable() {
        for (java.util.Map.Entry<String, String> attribute : AxSetters.ATTRIBUTE_SYMBOLS.entrySet()) {
            settableAttributes.put(objc.javaString(objc.constant(attribute.getKey())), attribute.getValue());
        }
        AttributeGate settableGate = new AttributeGate() {
            @Override public boolean invoke(long self, long cmd, long attribute) {
                source.entered();
                AccessibleNode node = source.nodeFor(self);
                if (node == null || attribute == NULL) return false;
                return AxGate.settable(grid, node, settableAttributes.get(objc.javaString(attribute)));
            }
        };
        addMethod(elementClass, "accessibilityIsAttributeSettable:", settableGate);
    }

    /**
     * {@code AXElementBusy}, the one attribute this bridge serves that AppKit's NSAccessibility
     * protocol has no property for: a row of a tree whose children are on their way.
     *
     * <p><b>So it goes through the legacy entry points</b>, {@code accessibilityAttributeValue:} and
     * {@code accessibilityAttributeNames}, which every other attribute here leaves to AppKit. Both
     * overrides answer the busy attribute themselves and hand everything else to the
     * implementation {@code NSAccessibilityElement} already has, which is what maps an attribute
     * name onto the protocol getters above. The inherited implementations are taken from the
     * superclass before these are added to our class, so a forward reaches AppKit's and can never
     * come back into this one. A superclass with no such method would make that forward
     * {@code _objc_msgForward}, which is a crash rather than a missing attribute, so neither is
     * installed then and the constructor warns: the busy attribute goes unserved and the rest of the
     * element is built.
     */
    private void installBusy() {
        long valueSelector = ObjC.sel("accessibilityAttributeValue:");
        long namesSelector = ObjC.sel("accessibilityAttributeNames");
        if (ObjCRuntime.class_getInstanceMethod(superclass, valueSelector) == NULL
                || ObjCRuntime.class_getInstanceMethod(superclass, namesSelector) == NULL) {
            // Refused, and not thrown: a forward to a method the superclass lacks would be
            // _objc_msgForward, a crash rather than a missing attribute, but a thrown constructor
            // would take every other attribute of the window with it.
            skippedForBusy = true;
            return;
        }
        long inheritedValue = ObjCRuntime.class_getMethodImplementation(superclass, valueSelector);
        long inheritedNames = ObjCRuntime.class_getMethodImplementation(superclass, namesSelector);
        busyAttribute = ObjC.msg(objc.string(BUSY_ATTRIBUTE), "retain");

        AttributeGetter value = new AttributeGetter() {
            @Override public long invoke(long self, long cmd, long attribute) {
                if (attribute != NULL
                        && (ObjC.msg(attribute, "isEqualToString:", busyAttribute) & 0xFF) != 0) {
                    source.entered();
                    AccessibleNode node = source.nodeFor(self);
                    return node == null ? NULL : ObjC.msg(ObjC.cls("NSNumber"), "numberWithBool:",
                            node.has(Accessible.State.BUSY) ? 1 : 0);
                }
                return JNI.invokePPPP(self, cmd, attribute, inheritedValue);
            }
        };
        addMethod(elementClass, "accessibilityAttributeValue:", value);

        addId("accessibilityAttributeNames", new IdGetter() {
            @Override public long invoke(long self, long cmd) {
                long inherited = JNI.invokePPP(self, cmd, inheritedNames);
                return inherited == NULL
                        ? ObjC.msg(ObjC.cls("NSArray"), "arrayWithObject:", busyAttribute)
                        : ObjC.msg(inherited, "arrayByAddingObject:", busyAttribute);
            }
        });
    }

    /**
     * What NSAccessibilityTable, NSAccessibilityRow and NSAccessibilityCell ask: {@link AxGrid}'s
     * answers, wrapped for AppKit. Every lookup is there, where it can be tested without AppKit;
     * what is here is only the conversion of an element list into an {@code NSArray} and of a
     * number into the closure's return.
     */
    private void installTable() {
        addId("accessibilityRows", get(node -> nsArray(grid.rows(node))));
        addId("accessibilityVisibleRows", get(node -> nsArray(grid.visibleRows(node))));
        addId("accessibilitySelectedRows", get(node -> nsArray(grid.selectedRows(node))));
        // The selection of a container whose members are not rows (semantics 1): its
        // selected children, or a grid's selected cells. Each is offered only where it is the
        // container's shape (AxGate), as a native outline offers AXSelectedRows and no
        // AXSelectedChildren.
        addId("accessibilitySelectedChildren", get(node -> nsArray(grid.selectedMembers(node))));
        addId("accessibilitySelectedCells", get(node -> nsArray(grid.selectedMembers(node))));
        addId("accessibilityColumns", get(node -> nsArray(grid.columns(node))));
        addId("accessibilityVisibleColumns", get(node -> nsArray(grid.visibleColumns(node))));
        addId("accessibilitySelectedColumns", get(node -> nsArray(grid.selectedColumns(node))));
        addId("accessibilityHeader", get(grid::header));
        addId("accessibilityColumnHeaderUIElements",
                get(node -> nsArray(grid.columnHeaderElements(node))));
        addLong("accessibilityRowCount", grid::rowCount);
        addLong("accessibilityColumnCount", grid::columnCount);
        addLong("accessibilityIndex", grid::index);
        addLong("accessibilitySortDirection", grid::sortDirection);
        addRange("accessibilityRowIndexRange", grid::rowIndexRange);
        addRange("accessibilityColumnIndexRange", grid::columnIndexRange);
        CellAt cellAt = new CellAt() {
            @Override public long invoke(long self, long cmd, long column, long row) {
                source.entered();
                AccessibleNode node = source.nodeFor(self);
                return node == null ? NULL : grid.cellAt(node, column, row);
            }
        };
        addMethod(elementClass, "accessibilityCellForColumn:row:", cellAt);
        addBool("isAccessibilitySelected", is(node -> node.has(Accessible.State.SELECTED)));
        installDisclosure();
    }

    /**
     * An outline row's disclosure, answered as a native NSOutlineView's rows answer it — read on
     * the macOS 26.6.2 guest, 2026-09-15 — and whether anything else that opens is open. Every one
     * of these is offered only where it has an answer ({@link AxGate}): a native row answers
     * AXDisclosing and no AXExpanded, so an outline row answers the first and never the second, and
     * everything else with an expand facet the second.
     */
    private void installDisclosure() {
        addBool("isAccessibilityDisclosed", is(grid::disclosed));
        addLong("accessibilityDisclosureLevel", grid::disclosureLevel);
        addId("accessibilityDisclosedByRow", get(grid::disclosedByRow));
        addId("accessibilityDisclosedRows", get(node -> nsArray(grid.disclosedRows(node))));
        addBool("isAccessibilityExpanded", is(node -> node.expand() != null && node.expand().expanded()));
    }

    /**
     * What a table's column element answers, installed on {@link #columnClass}: the attributes a
     * native NSTableView's {@code AXColumn} answered on the macOS 26.6.2 guest (2026-09-15,
     * {@code scripts/a11y/macos/table-probe.swift}) — its role, its index, its header (the header
     * button), its cells under {@code AXRows} and the showing ones under {@code AXVisibleRows}, its
     * parent the table — and no children, as the native one answers none. The frame is pushed, as
     * every node's is. The role description is AppKit's own for the role: no toolkit role stands
     * for a column, so none of the toolkit's phrases names one. The gate refuses every stored
     * setter, as the element class's does, and a header where the column has none.
     */
    private void installColumn() {
        IdGetter columnRole = new IdGetter() {
            @Override public long invoke(long self, long cmd) {
                source.entered();
                return grid.tableOfColumn(self) == null ? NULL : objc.constant(AxRoles.COLUMN_ROLE_SYMBOL);
            }
        };
        addMethod(columnClass, "accessibilityRole", columnRole);
        LongGetter columnIndex = new LongGetter() {
            @Override public long invoke(long self, long cmd) {
                source.entered();
                return grid.tableOfColumn(self) == null ? AxGrid.NOT_FOUND[0] : grid.columnOf(self);
            }
        };
        addMethod(columnClass, "accessibilityIndex", columnIndex);
        IdGetter columnCells = new IdGetter() {
            @Override public long invoke(long self, long cmd) {
                source.entered();
                AccessibleNode table = grid.tableOfColumn(self);
                return table == null ? NULL : nsArray(grid.columnCells(table, grid.columnOf(self), false));
            }
        };
        addMethod(columnClass, "accessibilityRows", columnCells);
        IdGetter columnVisibleCells = new IdGetter() {
            @Override public long invoke(long self, long cmd) {
                source.entered();
                AccessibleNode table = grid.tableOfColumn(self);
                return table == null ? NULL : nsArray(grid.columnCells(table, grid.columnOf(self), true));
            }
        };
        addMethod(columnClass, "accessibilityVisibleRows", columnVisibleCells);
        IdGetter columnHeader = new IdGetter() {
            @Override public long invoke(long self, long cmd) {
                source.entered();
                AccessibleNode table = grid.tableOfColumn(self);
                return table == null ? NULL : grid.columnHeader(table, grid.columnOf(self));
            }
        };
        addMethod(columnClass, "accessibilityHeader", columnHeader);
        IdGetter columnParent = new IdGetter() {
            @Override public long invoke(long self, long cmd) {
                source.entered();
                AccessibleNode table = grid.tableOfColumn(self);
                return table == null ? NULL : source.elementFor(table.id());
            }
        };
        addMethod(columnClass, "accessibilityParent", columnParent);
        SelectorGate columnGate = new SelectorGate() {
            @Override public boolean invoke(long self, long cmd, long selector) {
                source.entered();
                AccessibleNode table = grid.tableOfColumn(self);
                return table != null && AxGate.allowsOnColumn(grid, table, grid.columnOf(self),
                        ObjCRuntime.sel_getName(selector));
            }
        };
        addMethod(columnClass, "isAccessibilitySelectorAllowed:", columnGate);
        // No actions, as a native column lists none; without this a client's action list read
        // kAXErrorFailure off an element with no action entry point (the guest smoke run, 2026-09-15).
        IdGetter columnActions = new IdGetter() {
            @Override public long invoke(long self, long cmd) {
                source.entered();
                return objc.mutableArray();
            }
        };
        addMethod(columnClass, "accessibilityActionNames", columnActions);
    }

    /** An autoreleased {@code NSArray} of these elements, or nil for {@code null}. */
    private long nsArray(long[] elements) {
        if (elements == null) return NULL;
        long array = objc.mutableArray();
        for (long element : elements) objc.addObject(array, element);
        return array;
    }

    private void addLong(String selector, NodeToLong body) {
        LongGetter getter = new LongGetter() {
            @Override public long invoke(long self, long cmd) {
                source.entered();
                AccessibleNode node = source.nodeFor(self);
                return node == null ? 0 : body.apply(node);
            }
        };
        addMethod(elementClass, selector, getter);
    }

    private void addRange(String selector, NodeToRange body) {
        RangeGetter getter = new RangeGetter() {
            @Override long[] range(long self, long cmd) {
                source.entered();
                AccessibleNode node = source.nodeFor(self);
                return node == null ? AxGrid.NOT_FOUND : body.apply(node);
            }
        };
        addMethod(elementClass, selector, getter);
    }

    private interface NodeToLong {
        long apply(AccessibleNode node);
    }

    private interface NodeToRange {
        long[] apply(AccessibleNode node);
    }

    /**
     * The action selectors, and the gate that decides which of them each element offers.
     *
     * <p>The gate is not decoration. Every implementation here goes on one class, so every element
     * responds to all of them, and AppKit builds the action list a client is shown out of what an
     * object responds to — a button would advertise "increment" and a slider "show menu". So
     * {@code isAccessibilitySelectorAllowed:} answers from the node's own {@code ActionFacet}, and
     * the list becomes per node instead of per class. The same gate refuses a row or table getter on
     * a node that has no answer for it ({@link AxGate}), because AppKit honours a refused getter too.
     *
     * <p>Which is why the two are installed as one unit: an AppKit that declared no gate would leave
     * every action here advertised on every element, so {@link AxSelectors#REQUIRES} withholds the
     * actions with it and the constructor's warning names both.
     */
    private void installActions() {
        for (String selector : AxActions.selectors()) {
            addBool(selector, new BoolGetter() {
                @Override public boolean invoke(long self, long cmd) {
                    source.entered();
                    AccessibleNode node = source.nodeFor(self);
                    if (node == null) return false;
                    Accessible.Action verb = AxActions.verbFor(node, selector);
                    // False is "this element does not do that", which is the truth for a selector
                    // the node never advertised -- and a client that got here anyway asked for
                    // something the gate below already refused.
                    return verb != null && source.perform(node.id(), verb);
                }
            });
        }

        SelectorGate gate = new SelectorGate() {
            @Override public boolean invoke(long self, long cmd, long selector) {
                source.entered();
                AccessibleNode node = source.nodeFor(self);
                if (node == null) return false;
                return AxGate.allows(grid, node, ObjCRuntime.sel_getName(selector));
            }
        };
        addMethod(elementClass, "isAccessibilitySelectorAllowed:", gate);
        installNamedActions();
    }

    /**
     * The legacy action pair, for the one action with no selector: {@code AXScrollToVisible}
     * ({@link AxActions#SCROLL_TO_VISIBLE_SYMBOL} says what the guest showed). Answering
     * {@code accessibilityActionNames} replaces the list AppKit would derive, so it lists every action
     * the node offers; {@code accessibilityPerformAction:} posts the verb a listed name means, where the
     * node accepts it, and nothing otherwise. A name this AppKit exports no global for is neither listed
     * nor performed.
     */
    private void installNamedActions() {
        addId("accessibilityActionNames", get(node -> {
            long array = objc.mutableArray();
            for (String symbol : AxActions.actionSymbolsFor(node)) {
                long name = objc.constantOrNull(symbol);
                if (name != NULL) objc.addObject(array, name);
            }
            return array;
        }));
        IdSetter performNamed = new IdSetter() {
            @Override public void invoke(long self, long cmd, long named) {
                source.entered();
                AccessibleNode node = source.nodeFor(self);
                if (node == null || named == NULL) return;
                for (String symbol : AxActions.actionSymbols()) {
                    long name = objc.constantOrNull(symbol);
                    if (name == NULL || (ObjC.msg(named, "isEqualToString:", name) & 0xFF) == 0) continue;
                    Accessible.Action verb = AxActions.verbForActionSymbol(node, symbol);
                    if (verb != null) source.perform(node.id(), verb);
                    return;
                }
            }
        };
        addMethod(elementClass, "accessibilityPerformAction:", performNamed);
    }

    /**
     * The setter half: a reader's write to AXFocused, AXSelected, AXDisclosing,
     * AXExpanded, AXValue or AXSelectedRows, posted as the verb it means where the node accepts that verb, and
     * nothing anywhere else. Whether each is settable is the gate's answer for the setter selector,
     * which is {@link AxSetters#offers}; the write checks again, because a client need not ask first.
     * Each installed only with the gate ({@link AxSelectors#REQUIRES}), or every element would report
     * every one of them settable.
     */
    private void installSetters() {
        for (String selector : AxSetters.BOOL_SETTERS) {
            addMethod(elementClass, selector, new BoolSetter() {
                @Override public void invoke(long self, long cmd, boolean on) {
                    source.entered();
                    AccessibleNode node = source.nodeFor(self);
                    if (node == null) return;
                    source.wrote(selector, node.id(), on ? "YES" : "NO");
                    AxSetters.Setting setting = AxSetters.forBool(grid, node, selector, on);
                    if (setting != null) source.perform(node.id(), setting.action(), setting.argument());
                }
            });
        }
        IdSetter valueSetter = new IdSetter() {
            @Override public void invoke(long self, long cmd, long written) {
                source.entered();
                AccessibleNode node = source.nodeFor(self);
                if (node == null || written == NULL) return;
                String text = isKindOf(written, "NSString") ? objc.javaString(written) : null;
                Double number = null;
                if (text == null && isKindOf(written, "NSNumber")) {
                    // -stringValue, @16@0:8 as read (isKindOf says where); the decimal text
                    // Double.valueOf reads back, which a fraction keeps and a boolean answers as "1".
                    try {
                        number = Double.valueOf(objc.javaString(ObjC.msg(written, "stringValue")));
                    } catch (NumberFormatException | NullPointerException unreadable) {
                        return;
                    }
                }
                AxSetters.Setting setting = AxSetters.forValue(node, text, number);
                if (setting != null) source.perform(node.id(), setting.action(), setting.argument());
            }
        };
        addMethod(elementClass, "setAccessibilityValue:", valueSetter);

        // A table's, an outline's or a list's selection written as an array of its row elements:
        // -count Q16@0:8 and -objectAtIndex: @24@0:8Q16, read with the other
        // Foundation messages (isKindOf). An element that stands for no node of ours refuses the write.
        IdSetter selectedRowsSetter = new IdSetter() {
            @Override public void invoke(long self, long cmd, long written) {
                source.entered();
                AccessibleNode node = source.nodeFor(self);
                if (node == null || written == NULL || !isKindOf(written, "NSArray")) return;
                long count = ObjC.msg(written, "count");
                List<AccessibleNode> rows = new ArrayList<>();
                StringBuilder spelled = new StringBuilder("[");
                for (long i = 0; i < count; i++) {
                    AccessibleNode row = source.nodeFor(ObjC.msg(written, "objectAtIndex:", i));
                    rows.add(row);
                    spelled.append(i == 0 ? "" : ", ").append(row == null ? "?" : Long.toString(row.id()));
                }
                source.wrote("setAccessibilitySelectedRows:", node.id(), spelled.append(']').toString());
                List<AxSetters.RowSetting> settings = AxSetters.forSelectedRows(grid, node, rows);
                if (settings == null) return;
                for (AxSetters.RowSetting setting : settings) source.perform(setting.nodeId(), setting.action());
            }
        };
        addMethod(elementClass, "setAccessibilitySelectedRows:", selectedRowsSetter);
    }

    /**
     * {@code -[NSObject isKindOfClass:]}, sent through the plain {@code objc_msgSend} whose return is a
     * whole register: {@code B24@0:8#16}, a {@code BOOL} that is one byte, hence the mask. The encoding,
     * and that a client's string arrives as a kind of {@code NSString} and its integer, fraction and
     * boolean as kinds of {@code NSNumber}, were read on the macOS 26.6.2 guest (25G83), 2026-09-15,
     * {@code scripts/a11y/macos/foundation-messages-probe.swift}; so were the other Foundation messages
     * the closures send: {@code -[NSNumber stringValue]} {@code @16@0:8} ("55", "55.5", and "1" for
     * {@code kCFBooleanTrue}), {@code -[NSString isEqualToString:]} {@code B24@0:8@16}, and the two an
     * array write needs, {@code -[NSArray count]} {@code Q16@0:8} and {@code -[NSArray objectAtIndex:]}
     * {@code @24@0:8Q16}.
     */
    private static boolean isKindOf(long object, String className) {
        return (ObjC.msg(object, "isKindOfClass:", ObjC.cls(className)) & 0xFF) != 0;
    }

    /**
     * The focus experiment, and the selector this design could not reason its way to.
     *
     * <p>{@code NSAccessibilityElement} does not declare it at all — {@code NSView} does — so our
     * elements are not obviously the thing AppKit asks. The spike never moved focus, and posting
     * {@code AXFocusedUIElementChanged} is proven to be <em>delivered</em>; being able to answer
     * "where am I" afterwards is not, and a reader that is told the focus moved and cannot find out
     * where it went does nothing at all, which is what the first VoiceOver run of this bridge
     * showed: it landed on the first element and stayed there through every move.
     *
     * <p>It is installed here first because here is where it costs nothing. Whether AppKit ever
     * enters it is the measurement; {@link #focusedElementAsks()} is the answer.
     */
    private void installFocusedElement() {
        addId("accessibilityFocusedUIElement", new IdGetter() {
            @Override public long invoke(long self, long cmd) {
                source.entered();
                focusedElementAsks++;
                return source.focusedElement();
            }
        });
    }

    private int focusedElementAsks;
    private int focusedElementAsksOnView;

    /** @return how many times AppKit has asked one of our elements where the focus is. */
    int focusedElementAsks() {
        return focusedElementAsks;
    }

    /** @return how many times AppKit has asked the CONTENT VIEW where the focus is. */
    int focusedElementAsksOnView() {
        return focusedElementAsksOnView;
    }

    /**
     * Answers {@code accessibilityFocusedUIElement} on the content view, by pointing that one
     * instance at a subclass of its own class that implements it.
     *
     * <p><b>This is installing on the content view reopened for exactly one selector, as the focus
     * experiment said it would be.</b> The measurement that reopened it: with the selector on our
     * element class alone, AppKit entered it <b>zero</b> times, and VoiceOver landed on the first
     * element and stayed there through every focus move — told each time that the focus had
     * changed, and with no way to ask where it went. Our elements are not responders, so the
     * question never reaches them; it goes to the view.
     *
     * <p><b>Nothing is added to a class GLFW owns.</b> {@code class_addMethod} on
     * {@code GLFWContentView} would change every window in the process, including windows this
     * bridge knows nothing about. This allocates a subclass <em>of</em> that class and re-points
     * one instance's {@code isa} at it — the technique the spike proved — so the effect is exactly
     * one view wide, and GLFW's own class is left as it was found.
     *
     * <p><b>And for what the view's role is called, since 2026-12-23.</b> The view is the parent
     * AppKit reports for every element pushed onto it, and GLFW's view answers {@code AXUnknown} with
     * the description "unknown" — in English whatever the scene's language, as AppKit answers inside
     * a JVM. VoiceOver read it out in its hint on every list and table: "Você está em um item do tipo
     * lista, dentro de um item do tipo unknown" (macOS 27.2). The subclass answers an empty
     * description, and the hint becomes "Você está atualmente em lista": the view is no element a
     * reader can reach, so it has no kind to be told. Three other answers were heard over the same
     * scripts, three runs each. The role answered as a group gave the same hint and cost two
     * phrases, every run: an empty table was not said when the keyboard came back to it, nor "Nenhuma
     * linha selecionada" when a table's selection emptied. The word for a group as the description
     * kept every phrase and said "dentro de um item do tipo grupo", a container nobody can enter.
     * {@code isAccessibilityElement} NO changed nothing.
     *
     * @param contentView the window's content view
     * @param subclassName a name unique in this process
     */
    void installOnView(long contentView, String subclassName) {
        long viewClass = ObjCRuntime.object_getClass(contentView);
        long subclass = ObjCRuntime.objc_allocateClassPair(viewClass, subclassName, 0);
        if (subclass == NULL) {
            throw new IllegalStateException("objc_allocateClassPair(" + subclassName + ") failed");
        }
        IdGetter body = new IdGetter() {
            @Override public long invoke(long self, long cmd) {
                source.entered();
                focusedElementAsksOnView++;
                long focused = source.focusedElement();
                // Zero would be nil, and nil from the view means "nothing here has the keyboard",
                // which is the truthful answer while no node of ours is focused. Answering the view
                // itself instead would put the reader on a thing with no name.
                return focused;
            }
        };
        addMethod(subclass, "accessibilityFocusedUIElement", body);
        IdGetter viewRoleDescription = new IdGetter() {
            @Override public long invoke(long self, long cmd) {
                return objc.string("");
            }
        };
        addMethod(subclass, "accessibilityRoleDescription", viewRoleDescription);
        ObjCRuntime.objc_registerClassPair(subclass);
        this.swizzledView = contentView;
        this.viewSubclass = subclass;
        this.viewClassBefore = viewClass;
        ObjCRuntime.object_setClass(contentView, subclass);
    }

    /**
     * The selector the phase 7 probe run proved is not optional.
     *
     * <p>AppKit's own hit test resolves a point to the top level of the array pushed onto the
     * content view and stops there: three points inside three different grandchildren all came back
     * as the grandchild's grandparent, and pushing the children at every level as well changed
     * nothing. It then sends this selector <b>once</b>, to the element it resolved — so this
     * implementation walks the whole subtree rather than descending one level and waiting to be
     * asked again.
     *
     * <p>The point arrives in screen space with a bottom-left origin, which is the space
     * {@code accessibilityFrame} answers in, so nothing here flips anything: the flip is AppKit's.
     */
    private void installHitTest() {
        HitTest hitTest = new HitTest() {
            @Override public long invoke(long self, long cmd, double x, double y) {
                source.entered();
                AccessibleNode node = source.nodeFor(self);
                return node == null ? self : descend(self, node, x, y);
            }
        };
        addMethod(elementClass, "accessibilityHitTest:", hitTest);
    }

    private long descend(long element, AccessibleNode node, double x, double y) {
        long[] children = source.childElementsOf(node);
        int i = AxHitTest.childAt(children.length, k -> source.nodeFor(children[k]),
                k -> objc.msgGetRect(children[k], "accessibilityFrame"), x, y);
        if (i < 0) {
            return element;
        }
        long child = children[i];
        AccessibleNode childNode = source.nodeFor(child);
        return childNode == null ? child : descend(child, childNode, x, y);
    }

    /**
     * The value, without the hole a platform that must answer a number has here: {@link AxValues}
     * decides between a string, a number and nothing (an empty value answers its word, never its
     * minimum), and this wraps the answer for AppKit.
     */
    private long valueOf(AccessibleNode node) {
        String text = AxValues.textOf(node);
        if (text != null) return objc.string(text);
        return AxValues.hasNumber(node) ? objc.number(AxValues.numberOf(node)) : NULL;
    }

    // ---- the two shapes of implementation, and the libffi closures under them -------------------

    /** A closure that says which {@link AxSelectors.Kind} it is, so that the install can check it. */
    private interface Shaped {
        AxSelectors.Kind kind();
    }

    private interface NodeToId {
        long apply(AccessibleNode node);
    }

    private interface NodeToBool {
        boolean test(AccessibleNode node);
    }

    private IdGetter get(NodeToId body) {
        return new IdGetter() {
            @Override public long invoke(long self, long cmd) {
                source.entered();
                AccessibleNode node = source.nodeFor(self);
                // A message to an element whose node is gone is not an error: it is a client using
                // a reference it held across a destruction, and nil is the honest answer.
                return node == null ? NULL : body.apply(node);
            }
        };
    }

    private BoolGetter is(NodeToBool body) {
        return new BoolGetter() {
            @Override public boolean invoke(long self, long cmd) {
                source.entered();
                AccessibleNode node = source.nodeFor(self);
                return node != null && body.test(node);
            }
        };
    }

    /** {@code (id self, SEL _cmd) -> id}, encoding {@code @16@0:8}. */
    @FunctionalInterface
    private interface IdGetterI extends CallbackI {
        Callback.Descriptor DESCRIPTOR = new Callback.Descriptor(IdGetterI.class, MethodHandles.lookup(),
                APIUtil.apiCreateCIF(LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer));
        @Override default Callback.Descriptor getDescriptor() { return DESCRIPTOR; }
        @Override default void callback(long ret, long args) {
            APIUtil.apiClosureRetP(ret, invoke(ClosureArgs.pointer(args, 0),
                    ClosureArgs.pointer(args, 1)));
        }
        long invoke(long self, long cmd);
    }

    private abstract static class IdGetter extends Callback implements IdGetterI, Shaped {
        protected IdGetter() { super(IdGetterI.DESCRIPTOR); }
        @Override public final AxSelectors.Kind kind() { return AxSelectors.Kind.ID; }
    }

    /** {@code (id self, SEL _cmd, id) -> id}, encoding {@code @24@0:8@16}. */
    @FunctionalInterface
    private interface AttributeGetterI extends CallbackI {
        Callback.Descriptor DESCRIPTOR = new Callback.Descriptor(AttributeGetterI.class,
                MethodHandles.lookup(), APIUtil.apiCreateCIF(LibFFI.ffi_type_pointer,
                        LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer));
        @Override default Callback.Descriptor getDescriptor() { return DESCRIPTOR; }
        @Override default void callback(long ret, long args) {
            APIUtil.apiClosureRetP(ret, invoke(ClosureArgs.pointer(args, 0),
                    ClosureArgs.pointer(args, 1),
                    ClosureArgs.pointer(args, 2)));
        }
        long invoke(long self, long cmd, long attribute);
    }

    private abstract static class AttributeGetter extends Callback implements AttributeGetterI, Shaped {
        protected AttributeGetter() { super(AttributeGetterI.DESCRIPTOR); }
        @Override public final AxSelectors.Kind kind() { return AxSelectors.Kind.ID_OF_ID; }
    }

    /** {@code (id self, SEL _cmd) -> BOOL}, encoding {@code B16@0:8}. */
    @FunctionalInterface
    private interface BoolGetterI extends CallbackI {
        Callback.Descriptor DESCRIPTOR = new Callback.Descriptor(BoolGetterI.class, MethodHandles.lookup(),
                APIUtil.apiCreateCIF(LibFFI.ffi_type_uint8, LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer));
        @Override default Callback.Descriptor getDescriptor() { return DESCRIPTOR; }
        @Override default void callback(long ret, long args) {
            // apiClosureRet widens the BOOL to an ffi_arg correctly; writing a byte would leave the
            // rest of the register as whatever was there.
            APIUtil.apiClosureRet(ret, invoke(ClosureArgs.pointer(args, 0),
                    ClosureArgs.pointer(args, 1)));
        }
        boolean invoke(long self, long cmd);
    }

    private abstract static class BoolGetter extends Callback implements BoolGetterI, Shaped {
        protected BoolGetter() { super(BoolGetterI.DESCRIPTOR); }
        @Override public final AxSelectors.Kind kind() { return AxSelectors.Kind.BOOL; }
    }

    /** {@code (id self, SEL _cmd, BOOL) -> void}, encoding {@code v20@0:8B16}. */
    @FunctionalInterface
    private interface BoolSetterI extends CallbackI {
        Callback.Descriptor DESCRIPTOR = new Callback.Descriptor(BoolSetterI.class, MethodHandles.lookup(),
                APIUtil.apiCreateCIF(LibFFI.ffi_type_void, LibFFI.ffi_type_pointer,
                        LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint8));
        @Override default Callback.Descriptor getDescriptor() { return DESCRIPTOR; }
        @Override default void callback(long ret, long args) {
            // The BOOL is one byte in its slot; the rest of the slot is not the caller's to promise.
            invoke(ClosureArgs.pointer(args, 0), ClosureArgs.pointer(args, 1),
                    memGetByte(ClosureArgs.slot(args, 2)) != 0);
        }
        void invoke(long self, long cmd, boolean on);
    }

    private abstract static class BoolSetter extends Callback implements BoolSetterI, Shaped {
        protected BoolSetter() { super(BoolSetterI.DESCRIPTOR); }
        @Override public final AxSelectors.Kind kind() { return AxSelectors.Kind.VOID_OF_BOOL; }
    }

    /** {@code (id self, SEL _cmd, id) -> void}, encoding {@code v24@0:8@16}. */
    @FunctionalInterface
    private interface IdSetterI extends CallbackI {
        Callback.Descriptor DESCRIPTOR = new Callback.Descriptor(IdSetterI.class, MethodHandles.lookup(),
                APIUtil.apiCreateCIF(LibFFI.ffi_type_void, LibFFI.ffi_type_pointer,
                        LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer));
        @Override default Callback.Descriptor getDescriptor() { return DESCRIPTOR; }
        @Override default void callback(long ret, long args) {
            invoke(ClosureArgs.pointer(args, 0), ClosureArgs.pointer(args, 1), ClosureArgs.pointer(args, 2));
        }
        void invoke(long self, long cmd, long written);
    }

    private abstract static class IdSetter extends Callback implements IdSetterI, Shaped {
        protected IdSetter() { super(IdSetterI.DESCRIPTOR); }
        @Override public final AxSelectors.Kind kind() { return AxSelectors.Kind.VOID_OF_ID; }
    }

    /** {@code (id self, SEL _cmd, SEL) -> BOOL}, encoding {@code B24@0:8:16}. */
    @FunctionalInterface
    private interface SelectorGateI extends CallbackI {
        Callback.Descriptor DESCRIPTOR = new Callback.Descriptor(SelectorGateI.class, MethodHandles.lookup(),
                APIUtil.apiCreateCIF(LibFFI.ffi_type_uint8, LibFFI.ffi_type_pointer,
                        LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer));
        @Override default Callback.Descriptor getDescriptor() { return DESCRIPTOR; }
        @Override default void callback(long ret, long args) {
            APIUtil.apiClosureRet(ret, invoke(ClosureArgs.pointer(args, 0),
                    ClosureArgs.pointer(args, 1),
                    ClosureArgs.pointer(args, 2)));
        }
        boolean invoke(long self, long cmd, long selector);
    }

    private abstract static class SelectorGate extends Callback implements SelectorGateI, Shaped {
        protected SelectorGate() { super(SelectorGateI.DESCRIPTOR); }
        @Override public final AxSelectors.Kind kind() { return AxSelectors.Kind.BOOL_OF_SELECTOR; }
    }

    /**
     * {@code (id self, SEL _cmd, id) -> BOOL}, encoding {@code B24@0:8@16}: the same register shape as
     * {@link SelectorGateI}, and a different one all the same, because the argument is an
     * {@code NSString} attribute name and not a selector. Kept apart so the install cannot put one
     * closure under the other's encoding.
     */
    @FunctionalInterface
    private interface AttributeGateI extends CallbackI {
        Callback.Descriptor DESCRIPTOR = new Callback.Descriptor(AttributeGateI.class, MethodHandles.lookup(),
                APIUtil.apiCreateCIF(LibFFI.ffi_type_uint8, LibFFI.ffi_type_pointer,
                        LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer));
        @Override default Callback.Descriptor getDescriptor() { return DESCRIPTOR; }
        @Override default void callback(long ret, long args) {
            APIUtil.apiClosureRet(ret, invoke(ClosureArgs.pointer(args, 0),
                    ClosureArgs.pointer(args, 1),
                    ClosureArgs.pointer(args, 2)));
        }
        boolean invoke(long self, long cmd, long attribute);
    }

    private abstract static class AttributeGate extends Callback implements AttributeGateI, Shaped {
        protected AttributeGate() { super(AttributeGateI.DESCRIPTOR); }
        @Override public final AxSelectors.Kind kind() { return AxSelectors.Kind.BOOL_OF_ID; }
    }

    /** {@code (id self, SEL _cmd) -> NSInteger}, encoding {@code q16@0:8}. */
    @FunctionalInterface
    private interface LongGetterI extends CallbackI {
        Callback.Descriptor DESCRIPTOR = new Callback.Descriptor(LongGetterI.class, MethodHandles.lookup(),
                APIUtil.apiCreateCIF(LibFFI.ffi_type_sint64, LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer));
        @Override default Callback.Descriptor getDescriptor() { return DESCRIPTOR; }
        @Override default void callback(long ret, long args) {
            memPutLong(ret, invoke(ClosureArgs.pointer(args, 0), ClosureArgs.pointer(args, 1)));
        }
        long invoke(long self, long cmd);
    }

    private abstract static class LongGetter extends Callback implements LongGetterI, Shaped {
        protected LongGetter() { super(LongGetterI.DESCRIPTOR); }
        @Override public final AxSelectors.Kind kind() { return AxSelectors.Kind.INTEGER; }
    }

    /**
     * {@code (id self, SEL _cmd) -> NSRange}, encoding {@code {_NSRange=QQ}16@0:8}. Two unsigned
     * 64-bit fields, which arm64 returns in x0 and x1 and libffi writes to the return block.
     *
     * <p>The range is written into an {@link NSRange} handed in last, the one form of a structure
     * returned by value that LWJGL's callbacks take on Java 25 as well as through libffi: a method
     * returning an array was refused there ("Unsupported type").
     */
    @FunctionalInterface
    private interface RangeGetterI extends CallbackI {
        Callback.Descriptor DESCRIPTOR = new Callback.Descriptor(RangeGetterI.class, MethodHandles.lookup(),
                APIUtil.apiCreateCIF(AxObjC.uint64s(2), LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer));
        @Override default Callback.Descriptor getDescriptor() { return DESCRIPTOR; }
        @Override default void callback(long ret, long args) {
            invoke(ClosureArgs.pointer(args, 0), ClosureArgs.pointer(args, 1), NSRange.create(ret));
        }
        void invoke(long self, long cmd, NSRange result);
    }

    private abstract static class RangeGetter extends Callback implements RangeGetterI, Shaped {
        protected RangeGetter() { super(RangeGetterI.DESCRIPTOR); }
        @Override public final AxSelectors.Kind kind() { return AxSelectors.Kind.RANGE; }

        /** The range, location and length, as the getter answers it. */
        abstract long[] range(long self, long cmd);

        @Override public final void invoke(long self, long cmd, NSRange result) {
            long[] range = range(self, cmd);
            memPutLong(result.address(), range[0]);
            memPutLong(result.address() + 8, range[1]);
        }
    }

    /** {@code NSRange}: where a range getter's answer is written, two 64-bit fields. */
    static final class NSRange extends Struct<NSRange> {
        static final int SIZEOF = 16;

        private NSRange(long address) {
            super(address, null);
        }

        /** Over memory of at least {@link #SIZEOF} bytes; called by LWJGL on Java 25. */
        public static NSRange create(long address) {
            return new NSRange(address);
        }

        @Override
        protected NSRange create(long address, @org.jspecify.annotations.Nullable ByteBuffer container) {
            return new NSRange(address);
        }

        @Override
        public int sizeof() {
            return SIZEOF;
        }
    }

    /** {@code (id self, SEL _cmd, NSInteger column, NSInteger row) -> id}, encoding {@code @32@0:8q16q24}. */
    @FunctionalInterface
    private interface CellAtI extends CallbackI {
        Callback.Descriptor DESCRIPTOR = new Callback.Descriptor(CellAtI.class, MethodHandles.lookup(),
                APIUtil.apiCreateCIF(LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer,
                        LibFFI.ffi_type_pointer, LibFFI.ffi_type_sint64, LibFFI.ffi_type_sint64));
        @Override default Callback.Descriptor getDescriptor() { return DESCRIPTOR; }
        @Override default void callback(long ret, long args) {
            APIUtil.apiClosureRetP(ret, invoke(ClosureArgs.pointer(args, 0),
                    ClosureArgs.pointer(args, 1),
                    ClosureArgs.int64(args, 2), ClosureArgs.int64(args, 3)));
        }
        long invoke(long self, long cmd, long column, long row);
    }

    private abstract static class CellAt extends Callback implements CellAtI, Shaped {
        protected CellAt() { super(CellAtI.DESCRIPTOR); }
        @Override public final AxSelectors.Kind kind() { return AxSelectors.Kind.ID_OF_TWO_INTEGERS; }
    }

    /** {@code (id self, SEL _cmd, CGPoint) -> id}, encoding {@code @32@0:8{CGPoint=dd}16}. */
    @FunctionalInterface
    private interface HitTestI extends CallbackI {
        Callback.Descriptor DESCRIPTOR = new Callback.Descriptor(HitTestI.class, MethodHandles.lookup(),
                APIUtil.apiCreateCIF(LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer,
                        LibFFI.ffi_type_pointer, AxObjC.doubles(2)));
        @Override default Callback.Descriptor getDescriptor() { return DESCRIPTOR; }
        @Override default void callback(long ret, long args) {
            long point = ClosureArgs.slot(args, 2);   // a pointer to the struct
            APIUtil.apiClosureRetP(ret, invoke(ClosureArgs.pointer(args, 0),
                    ClosureArgs.pointer(args, 1),
                    memGetDouble(point), memGetDouble(point + 8)));
        }
        long invoke(long self, long cmd, double x, double y);
    }

    private abstract static class HitTest extends Callback implements HitTestI, Shaped {
        protected HitTest() { super(HitTestI.DESCRIPTOR); }
        @Override public final AxSelectors.Kind kind() { return AxSelectors.Kind.ID_OF_POINT; }
    }
}
