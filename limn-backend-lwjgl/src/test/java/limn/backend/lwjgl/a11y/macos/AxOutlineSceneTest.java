package limn.backend.lwjgl.a11y.macos;

import limn.testfixtures.IndexedRows;

import limn.components.SelectionMode;

import limn.accessibility.Accessible;
import limn.accessibility.AccessibleNode;
import limn.accessibility.AccessibleTree;
import limn.backend.lwjgl.a11y.ProbeWindow;
import limn.components.Label;
import limn.components.ListView;
import limn.components.tree.Tree;
import limn.i18n.I18nString;
import limn.scene.Scene;
import limn.scene.Widget;
import limn.scene.layout.Column;
import limn.scene.layout.SizedBox;
import limn.testing.HeadlessUi;
import limn.testing.NoopCanvas;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A real {@link Tree} and a real {@link ListView} read the way AppKit reads them, through a scene
 * over the platform's bridge with the platform left out: the outline and the list answer rows, each
 * row its place, and where the user is follows the cursor row (M1, M2, M3 over real widgets).
 *
 * <p>The outline is the one the native NSOutlineView was read over on the macOS 26.6.2 guest
 * (2026-09-15, {@code scripts/a11y/macos/outline-probe.swift}): Documents open with Reports open
 * under it, Pictures closed, Readme a leaf — so each answer here can be read against what the
 * native outline answered for the same row.
 */
@ExtendWith(PlatformFreeBridges.class)
class AxOutlineSceneTest {

    record Node(String name, List<Node> children) {
        static Node of(String name, Node... children) {
            return new Node(name, List.of(children));
        }
    }

    private HeadlessUi ui;
    private final AtomicLong nanos = new AtomicLong();
    private Scene scene;
    private AxBridge bridge;
    private final List<String> trace = new ArrayList<>();

    private final Node q1 = Node.of("Q1");
    private final Node reports = Node.of("Reports", q1);
    private final Node notes = Node.of("Notes");
    private final Node documents = Node.of("Documents", reports, notes);
    private final Node trip = Node.of("Trip");
    private final Node pictures = Node.of("Pictures", trip);
    private final Node readme = Node.of("Readme");

    @BeforeEach
    void clock() {
        ui = new HeadlessUi(nanos::get);
    }

    @AfterEach
    void unbind() {
        if (bridge != null) bridge.detach();
        ui.close();
    }

    private Tree<Node> bindTree() {
        Tree<Node> tree = new Tree<>(new Tree.Model<Node>() {
            @Override public List<Node> roots() {
                return List.of(documents, pictures, readme);
            }

            @Override public List<Node> children(Node node) {
                return node.children();
            }

            @Override public Widget<?> cellFor(Node node) {
                // A fixed height: a label measures nothing without a text ruler, and a row of no
                // height is a row the tree never realizes.
                return new SizedBox(200, 24, new Label(node.name()));
            }

            @Override public I18nString nameOf(Node node) {
                return I18nString.literal(node.name());
            }
        });
        tree.setSelectionMode(SelectionMode.SINGLE);
        tree.expand(documents);
        tree.expand(reports);
        bind(tree);
        return tree;
    }

    private void bind(Widget<?> widget) {
        Column root = new Column();
        root.add(new SizedBox(300, 400, widget));
        scene = new Scene(root, nanos::get);
        ProbeWindow window = new ProbeWindow();
        bridge = PlatformFreeBridges.make();
        bridge.trace(trace::add);
        window.accessibility = bridge;
        scene.bind(window);
        frame();
        bridge.entered();
        frame();
    }

    /** A reader's verb on an element: accepted or not, then run on the user-interface thread, then a frame. */
    private boolean perform(long element, Accessible.Action action) {
        boolean accepted = bridge.host().perform(bridge.nodeFor(element).id(), action,
                Accessible.Argument.NONE);
        ui.runtime().drain();
        frame();
        return accepted;
    }

    private void frame() {
        scene.renderFrame(new NoopCanvas(400, 500));
    }

    private AccessibleNode only(Accessible.Role role) {
        AccessibleTree tree = bridge.tree();
        AccessibleNode found = null;
        for (int i = 0; i < tree.nodeCount(); i++) {
            if (tree.node(i).role() == role) {
                assertTrue(found == null, "more than one " + role);
                found = tree.node(i);
            }
        }
        assertTrue(found != null, "no " + role + " published");
        return found;
    }

    /** The names of the rows an element array names, in order. */
    private List<String> names(long[] elements) {
        List<String> names = new ArrayList<>();
        for (long element : elements) names.add(bridge.nodeFor(element).name());
        return names;
    }

    @Test
    void theOutlinesRowsAreItsVisibleRowsInOrderEachAtItsZeroBasedPlace() {
        bindTree();
        AxGrid grid = new AxGrid(bridge);
        AccessibleNode outline = only(Accessible.Role.TREE);
        long[] rows = grid.rows(outline);
        assertEquals(List.of("Documents", "Reports", "Q1", "Notes", "Pictures", "Readme"), names(rows),
                "the rows the native outline answered for the same data, in the same order");
        for (int i = 0; i < rows.length; i++) {
            assertEquals(i, grid.index(bridge.nodeFor(rows[i])),
                    names(rows).get(i) + ": AXIndex as the native outline answered it, 0 to 5");
        }
        assertTrue(AxGate.allows(grid, outline, "accessibilityRows"));
        assertTrue(!AxGate.allows(grid, outline, "accessibilityRowCount"),
                "the native outline answers no AXRowCount");
    }

    @Test
    void closingABranchReleasesTheElementsOfTheRowsItHidAndKeepsTheRest() {
        // MACOS-NEW-1 over a real Tree: the rows a collapse hides leave the tree, and the elements a
        // client pulled for them go when the frame ends, where they stayed retained and answering nil.
        Tree<Node> tree = bindTree();
        AxGrid grid = new AxGrid(bridge);
        long[] rows = grid.rows(only(Accessible.Role.TREE));
        long readme = rows[5];
        int before = bridge.elementCount();
        tree.collapse(documents);
        frame();
        assertEquals(before - 3, bridge.elementCount(),
                "Reports, Q1 and Notes left the tree, and their elements went with them");
        assertEquals(readme, grid.rows(only(Accessible.Role.TREE))[2], "a row that stayed keeps its object");
    }

        @Test
    void aRealOutlinesRowsDiscloseAsTheNativeOutlinesDidAndOpeningOneIsToldOnTheRow() {
        Tree<Node> tree = bindTree();
        AxGrid grid = new AxGrid(bridge);
        long[] rows = grid.rows(only(Accessible.Role.TREE));
        long[] levels = new long[rows.length];
        boolean[] open = new boolean[rows.length];
        for (int i = 0; i < rows.length; i++) {
            levels[i] = grid.disclosureLevel(bridge.nodeFor(rows[i]));
            open[i] = grid.disclosed(bridge.nodeFor(rows[i]));
        }
        assertEquals(List.of(0L, 1L, 2L, 1L, 0L, 0L), java.util.Arrays.stream(levels).boxed().toList(),
                "AXDisclosureLevel as the native outline answered it for the same rows");
        assertEquals(List.of(true, true, false, false, false, false),
                List.of(open[0], open[1], open[2], open[3], open[4], open[5]), "AXDisclosing likewise");
        assertEquals(List.of("Reports", "Notes"), names(grid.disclosedRows(bridge.nodeFor(rows[0]))));
        assertEquals("Reports", bridge.nodeFor(grid.disclosedByRow(bridge.nodeFor(rows[2]))).name());

        trace.clear();
        tree.expand(pictures);
        frame();
        List<String> posted = trace.stream().filter(line -> line.startsWith("posted "))
                .map(line -> line.substring("posted ".length())).toList();
        assertTrue(posted.contains("NSAccessibilityRowExpandedNotification"), String.valueOf(trace));
        assertTrue(posted.contains("NSAccessibilityRowCountChangedNotification"), String.valueOf(trace));
        assertTrue(!posted.contains("NSAccessibilityValueChangedNotification"),
                "an outline row's opening is not a value change: " + trace);
        long[] after = grid.rows(only(Accessible.Role.TREE));
        assertEquals(List.of("Documents", "Reports", "Q1", "Notes", "Pictures", "Trip", "Readme"), names(after));
        assertEquals(List.of("Trip"), names(grid.disclosedRows(bridge.nodeFor(after[4]))));
        assertEquals(1, grid.disclosureLevel(bridge.nodeFor(after[5])),
                "Trip at level 1, as the native outline answered once Pictures opened");
        assertEquals(6, grid.index(bridge.nodeFor(after[6])), "and Readme moved down to 6");
    }

    private List<String> postedSinceCleared() {
        return trace.stream().filter(line -> line.startsWith("posted "))
                .map(line -> line.substring("posted ".length())).toList();
    }

    @Test
    void aLoadLandingUnderARowAlreadyOpenIsARowCountChangeOnTheOutline() {
        Node remote = Node.of("Remote");
        List<Node> fetched = List.of(Node.of("One"), Node.of("Two"));
        Tree<Node> tree = new Tree<>(new Tree.Model<Node>() {
            @Override public List<Node> roots() {
                return List.of(remote, readme);
            }

            @Override public List<Node> children(Node node) {
                return node == remote ? null : node.children();   // not known yet: load fetches them
            }

            @Override public limn.concurrent.Work<List<Node>> load(Node node) {
                return limn.concurrent.Ui.work(progress -> fetched);
            }

            @Override public Widget<?> cellFor(Node node) {
                return new SizedBox(200, 24, new Label(node.name()));
            }

            @Override public I18nString nameOf(Node node) {
                return I18nString.literal(node.name());
            }
        });
        bind(tree);
        tree.expand(remote);
        frame();
        AxGrid grid = new AxGrid(bridge);
        assertEquals(List.of("Remote", "Readme"), names(grid.rows(only(Accessible.Role.TREE))),
                "the fixture: the row is open and its children are on their way");

        trace.clear();
        ui.pumpUntil(() -> tree.visibleRowCount() == 4);
        frame();
        assertEquals(List.of("Remote", "One", "Two", "Readme"), names(grid.rows(only(Accessible.Role.TREE))));
        List<String> posted = postedSinceCleared();
        assertEquals(1, posted.stream().filter("NSAccessibilityRowCountChangedNotification"::equals).count(),
                "the outline's rows went from two to four with no row opening or closing, and a native "
                        + "outline tells its rows' change as a row-count change on itself (M1 correction 2): "
                        + trace);
        assertTrue(!posted.contains("NSAccessibilityRowExpandedNotification"), "no row opened: " + trace);
    }

    @Test
    void aListWhoseRowsGrowIsARowCountChangeAndAScrollIsNone() {
        java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger(50);
        ListView<Integer> list = IndexedRows.list(new IndexedRows() {
            @Override public int rowCount() {
                return count.get();
            }

            @Override public Widget<?> rowAt(int index) {
                return new SizedBox(200, 24, new Label("Row " + index));
            }
        });
        bind(list);
        AxGrid grid = new AxGrid(bridge);
        long[] rows = grid.rows(only(Accessible.Role.LIST));

        trace.clear();
        assertTrue(perform(rows[rows.length - 1], Accessible.Action.SCROLL_INTO_VIEW));
        assertTrue(only(Accessible.Role.LIST).scroll().verticalPercent() > 0, "the fixture: it scrolled");
        assertTrue(!postedSinceCleared().contains("NSAccessibilityRowCountChangedNotification"),
                "a scroll changes which rows are realized, not how many the list has: " + trace);

        trace.clear();
        count.set(60);
        list.refresh();
        frame();
        assertEquals(1, postedSinceCleared().stream()
                        .filter("NSAccessibilityRowCountChangedNotification"::equals).count(),
                "fifty rows became sixty, told once on the list: " + trace);
    }

    /** A reader's write through the setter half, as the closure makes it: mapped, then performed. */
    private boolean write(AxSetters.Setting setting, long element) {
        if (setting == null) return false;
        boolean accepted = bridge.perform(bridge.nodeFor(element).id(), setting.action(), setting.argument());
        ui.runtime().drain();
        frame();
        return accepted;
    }

    /**
     * A reader drives an outline the native way — {@code AXDisclosing} to open a branch,
     * {@code AXSelected} to select a row — and since decision 79 of 2026-09-17 <b>the selection
     * write leaves the cursor where it was</b>, which is what AppKit does: writing a selection
     * there does not move the keyboard focus, the view keeps it and the rows are merely selected.
     *
     * <p>That asymmetry is the measured cause of the fight P5M-1 left open. Refusing
     * {@code AXFocused} on a row (the fix of 2026-09-16, still asserted below) closed a door
     * VoiceOver never used: every one of eighteen reverts began with {@code AXSelectedRowsChanged}
     * on the outline, VoiceOver mirroring its own one-step-stale cursor into our selection through
     * the setter a native container really does offer. While a {@code SELECT} moved our cursor,
     * that mirror dragged the application back — nine unrequested moves in nine, at +37…+69 ms.
     * So the model changed rather than the bridge, and the setter stays offered.
     */
    @Test
    void aReaderOpensARowByWritingAXDisclosingAndSelectsWithoutMovingTheCursor() {
        Tree<Node> tree = bindTree();
        bridge.clock(nanos::get);
        scene.requestFocus(tree);
        frame();
        AxGrid grid = new AxGrid(bridge);
        long[] rows = grid.rows(only(Accessible.Role.TREE));
        long picturesRow = rows[4];
        long readmeRow = rows[5];
        assertTrue(AxSetters.offers(grid, bridge.nodeFor(picturesRow), AxSetters.DISCLOSED),
                "a closed branch's AXDisclosing is settable, as a native outline's is");
        assertTrue(!AxSetters.offers(grid, bridge.nodeFor(readmeRow), AxSetters.DISCLOSED),
                "and a leaf's is not, as the native outline answered for Q1, Notes and Readme");
        assertTrue(write(AxSetters.forBool(grid, bridge.nodeFor(picturesRow), AxSetters.DISCLOSED, true),
                picturesRow));
        assertTrue(tree.isExpanded(pictures), "the write opened Pictures");
        assertEquals(7, grid.rows(only(Accessible.Role.TREE)).length);

        long notesRow = grid.rows(only(Accessible.Role.TREE))[3];
        assertTrue(!AxSetters.offers(grid, bridge.nodeFor(notesRow), AxSetters.FOCUSED),
                "a row's AXFocused is not settable, as a native row's is not (P5M-1)");
        assertTrue(AxSetters.offers(grid, bridge.nodeFor(notesRow), AxSetters.SELECTED));
        assertTrue(perform(rows[0], Accessible.Action.FOCUS), "a reader puts the cursor on Documents");
        assertEquals(documents, tree.cursorNode(), "the fixture: FOCUS is the verb that moves it");

        // A reader's own select, a second after the cursor moved: within that second a select on
        // another row is VoiceOver's stale cursor and refused (decision 112, the test below).
        nanos.addAndGet(AxBridge.STALE_SELECT_NANOS);
        assertTrue(write(AxSetters.forBool(grid, bridge.nodeFor(notesRow), AxSetters.SELECTED, true), notesRow));
        assertEquals(List.of(notes), tree.selectedNodes(), "the write selects the row, as natively");
        assertEquals(documents, tree.cursorNode(),
                "and leaves the cursor where it was, as AppKit does: writing a selection there "
                        + "does not move the keyboard focus (decision 79)");
        assertEquals("Documents", bridge.nodeFor(bridge.focusedElement()).name(),
                "so the focused element is still the cursor row the reader put the cursor on");
    }

    @Test
    void aReaderSelectsRowsOfARealMultiSelectTreeByWritingAXSelectedRows() {
        Tree<Node> tree = bindTree();
        tree.setSelectionMode(SelectionMode.MULTI);
        frame();
        AxGrid grid = new AxGrid(bridge);
        AccessibleNode outline = only(Accessible.Role.TREE);
        long[] rows = grid.rows(outline);
        assertTrue(AxSetters.offers(grid, outline, AxSetters.SELECTED_ROWS));
        List<AccessibleNode> written = List.of(bridge.nodeFor(rows[3]), bridge.nodeFor(rows[5]));
        for (AxSetters.RowSetting setting : AxSetters.forSelectedRows(grid, outline, written)) {
            assertTrue(bridge.perform(setting.nodeId(), setting.action()), String.valueOf(setting));
        }
        ui.runtime().drain();
        frame();
        assertEquals(List.of(notes, readme), tree.selectedNodes(),
                "the tree's selection is exactly the two rows written, as the native outline's became");

        trace.clear();
        rows = grid.rows(only(Accessible.Role.TREE));
        for (AxSetters.RowSetting setting : AxSetters.forSelectedRows(grid, only(Accessible.Role.TREE),
                List.of(bridge.nodeFor(rows[0])))) {
            assertTrue(bridge.perform(setting.nodeId(), setting.action()), String.valueOf(setting));
        }
        ui.runtime().drain();
        frame();
        assertEquals(List.of(documents), tree.selectedNodes(), "and one row written replaces them");
    }

    @Test
    void aReadersScrollToVisibleOnAPartlyShownRowScrollsTheListToIt() {
        ListView<Integer> list = IndexedRows.list(new IndexedRows() {
            @Override public int rowCount() {
                return 50;
            }

            @Override public Widget<?> rowAt(int index) {
                return new SizedBox(200, 24, new Label("Row " + index));
            }
        });
        bind(list);
        AxGrid grid = new AxGrid(bridge);
        long[] rows = grid.rows(only(Accessible.Role.LIST));
        long last = rows[rows.length - 1];
        assertTrue(AxActions.actionSymbolsFor(bridge.nodeFor(last)).contains(AxActions.SCROLL_TO_VISIBLE_SYMBOL),
                "a list row lists AXScrollToVisible");
        assertEquals(0, only(Accessible.Role.LIST).scroll().verticalPercent(), 1e-9);
        Accessible.Action verb = AxActions.verbForActionSymbol(bridge.nodeFor(last),
                AxActions.SCROLL_TO_VISIBLE_SYMBOL);
        assertEquals(Accessible.Action.SCROLL_INTO_VIEW, verb);
        assertTrue(perform(last, verb));
        assertTrue(only(Accessible.Role.LIST).scroll().verticalPercent() > 0,
                "the row the reader asked for was scrolled into view: " + only(Accessible.Role.LIST).scroll());
    }

    @Test
    void aReaderWritesAFieldsTextAndASlidersValueThroughAXValue() {
        limn.components.TextField field = new limn.components.TextField();
        limn.components.Slider slider = new limn.components.Slider(0, 100);
        Column column = new Column();
        column.add(new SizedBox(200, 30, field));
        column.add(new SizedBox(200, 30, slider));
        bind(column);
        AccessibleNode fieldNode = only(Accessible.Role.TEXT_FIELD);
        AccessibleNode sliderNode = only(Accessible.Role.SLIDER);
        long fieldElement = bridge.elementFor(fieldNode.id());
        long sliderElement = bridge.elementFor(sliderNode.id());
        assertTrue(write(AxSetters.forValue(fieldNode, "hello", null), fieldElement));
        assertEquals("hello", field.text());
        assertTrue(write(AxSetters.forValue(sliderNode, null, 40.0), sliderElement));
        assertEquals(40f, slider.value(), 0.001f);
    }

    @Test
    void theFocusedElementIsTheCursorRowAndACursorMoveIsToldAsAFocusChange() {
        Tree<Node> tree = bindTree();
        scene.requestFocus(tree);
        frame();
        AxGrid grid = new AxGrid(bridge);
        long[] rows = grid.rows(only(Accessible.Role.TREE));
        assertEquals(only(Accessible.Role.TREE).id(), bridge.nodeFor(bridge.focusedElement()).id(),
                "a focused tree with no cursor row yet is itself where the user is");
        assertTrue(perform(rows[0], Accessible.Action.FOCUS));
        long cursor = bridge.focusedElement();
        assertEquals("Documents", bridge.nodeFor(cursor).name(),
                "a focused tree's cursor row is where the user is: " + names(rows));
        assertTrue(bridge.isFocused(bridge.nodeFor(cursor)));
        assertTrue(!bridge.isFocused(only(Accessible.Role.TREE)), "the tree only holds the keyboard");

        trace.clear();
        long readmeRow = rows[5];
        assertTrue(perform(readmeRow, Accessible.Action.FOCUS), "the row publishes FOCUS");
        assertEquals("Readme", bridge.nodeFor(bridge.focusedElement()).name(), "the cursor moved with it");
        List<String> posted = trace.stream().filter(line -> line.startsWith("posted "))
                .map(line -> line.substring("posted ".length())).toList();
        assertEquals(List.of("NSAccessibilityFocusedUIElementChangedNotification"), posted,
                "a cursor move is one focus change and nothing else; no value change on the row the "
                        + "cursor left or reached (M3 correction f): " + trace);

        // And the other half of the pair, since decision 79 of 2026-09-17 separated them: a
        // selection is told on the outline, as a native outline tells it, and moves no cursor, so
        // no focus change follows it.
        trace.clear();
        assertTrue(perform(rows[0], Accessible.Action.SELECT), "the row publishes SELECT");
        posted = trace.stream().filter(line -> line.startsWith("posted "))
                .map(line -> line.substring("posted ".length())).toList();
        assertEquals(List.of("NSAccessibilitySelectedRowsChangedNotification"), posted,
                "the selection, once, on the outline, and no focus change: " + trace);
        assertEquals("Readme", bridge.nodeFor(bridge.focusedElement()).name(),
                "the cursor is where the reader left it");
    }

    @Test
    void noWriteOfAXFocusedOnARowCanDragTheCursorOffTheRowAKeyPutItOn() {
        // P5M-1. The write is the one the live client made in readings/phase5-macos/cl-outline-1
        // ("set AXFocused=true on row[3]: err=0 -> app focused is now: AXRow '2026.pdf'"), which is
        // what VoiceOver's cursor sync makes about 40 ms after every key. A native outline's row has
        // no AXFocused to write: it answers kAXErrorAttributeUnsupported for the value and for its
        // settability (readings/macos-outline-probe.txt), and a native table row's attribute names
        // carry AXSelected and no AXFocused (readings/macos-table-probe.txt).
        Tree<Node> tree = bindTree();
        bridge.clock(nanos::get);
        scene.requestFocus(tree);
        frame();
        AxGrid grid = new AxGrid(bridge);
        long[] rows = grid.rows(only(Accessible.Role.TREE));
        assertTrue(perform(rows[3], Accessible.Action.FOCUS), "a key leaves the cursor on Notes");
        assertEquals(notes, tree.cursorNode(), "the fixture: the model's cursor is on Notes");

        long documentsRow = rows[0];
        assertTrue(bridge.nodeFor(documentsRow).accepts(Accessible.Action.FOCUS),
                "the fixture: the model does take the cursor to that row, by its own verb");
        assertTrue(!AxGate.allows(grid, bridge.nodeFor(documentsRow), AxSetters.FOCUSED),
                "and a client reads the row's AXFocused as not settable, as a native row's is not");
        assertNull(AxSetters.forBool(grid, bridge.nodeFor(documentsRow), AxSetters.FOCUSED, true),
                "so the write posts nothing");
        assertEquals(notes, tree.cursorNode(), "and the cursor stayed where the key put it");

        assertTrue(AxGate.allows(grid, only(Accessible.Role.TREE), AxSetters.FOCUSED),
                "the outline itself stays focus-settable, as the native outline is (AXFocused=1 "
                        + "settable=true), so the keyboard can still be sent to the tree");
        // The selection write the native outline offers is still offered, and since decision 79 of
        // 2026-09-17 it is the one thing it is: a selection. Re-measuring the AXFocused refusal
        // with a jar carrying it showed VoiceOver never used that route — every revert began with
        // AXSelectedRowsChanged, its cursor sync mirroring a stale row into our selection through
        // this setter — so what had to stop dragging the cursor was the SELECT itself.
        // And since decision 112 of 2026-09-22 the same write within a second of the cursor move is
        // refused: it is what VoiceOver's cursor sync sends, a stale row as a selection.
        assertTrue(!write(AxSetters.forBool(grid, bridge.nodeFor(documentsRow), AxSetters.SELECTED, true),
                documentsRow), "right after the key, a select on another row is VoiceOver's stale cursor");
        nanos.addAndGet(AxBridge.STALE_SELECT_NANOS);
        assertTrue(write(AxSetters.forBool(grid, bridge.nodeFor(documentsRow), AxSetters.SELECTED, true),
                documentsRow), "AXSelected on the row is still settable, and a second later is a reader's own");
        assertEquals(List.of(documents), tree.selectedNodes(), "and selects that row");
        assertEquals(notes, tree.cursorNode(),
                "while the cursor stays on Notes: on AppKit a selection write moves no focus");
    }

    /**
     * Decision 112 (2026-09-22): VoiceOver's cursor sync writes {@code AXSelected} YES on a row that
     * is not the application's cursor some 40–90 ms after every cursor move — "Documents 2" eight
     * times on the tree-loading script — and since decision 79 that write no longer drags the cursor
     * but still selects a row nobody chose. A {@code SELECT} on another row of the container the
     * user is in, within a second of the application's own cursor move, is refused, and the same
     * write once the second has passed is not. The cursor's own row, which the move left unselected,
     * is refused inside that second as well (2026-12-22): it is the write that changed a calendar's
     * chosen day at the first arrow.
     */
    @Test
    void aSelectOnAnotherRowRightAfterTheCursorMovedIsVoiceOversStaleCursorAndIsRefused() {
        Tree<Node> tree = bindTree();
        bridge.clock(nanos::get);
        scene.requestFocus(tree);
        frame();
        AxGrid grid = new AxGrid(bridge);
        long[] rows = grid.rows(only(Accessible.Role.TREE));
        assertTrue(perform(rows[1], Accessible.Action.FOCUS), "the cursor moves, as a key moves it");
        assertEquals(reports, tree.cursorNode(), "the fixture: the cursor is on the second row");
        List<Node> before = tree.selectedNodes();

        long documentsRow = bridge.nodeFor(rows[0]).id();
        assertTrue(!bridge.perform(documentsRow, Accessible.Action.SELECT),
                "another row, 0 ms after the application's own cursor move: VoiceOver's stale cursor");
        ui.runtime().drain();
        frame();
        assertEquals(before, tree.selectedNodes(), "and nothing was selected");
        assertTrue(trace.stream().anyMatch(line -> line.startsWith("refused SELECT on " + documentsRow)),
                "the trace says why: " + trace);

        long reportsRow = bridge.nodeFor(rows[1]).id();
        assertTrue(!bridge.perform(reportsRow, Accessible.Action.SELECT),
                "the cursor's own row, which the move left unselected: the same sync, and refused");
        ui.runtime().drain();
        frame();
        assertEquals(before, tree.selectedNodes(), "and nothing was selected");
        assertTrue(trace.stream().anyMatch(line -> line.startsWith("refused SELECT on " + reportsRow
                        + ": the user's own member, left unselected by the application's own move")),
                "the trace says why: " + trace);
        nanos.addAndGet(AxBridge.STALE_SELECT_NANOS);
        assertTrue(bridge.perform(reportsRow, Accessible.Action.SELECT),
                "a second later it is a reader's own select on the cursor's row, and taken");
        ui.runtime().drain();
        frame();
        assertEquals(List.of(reports), tree.selectedNodes());

        // An open or a close moves no cursor and VoiceOver answers it all the same: five of its eight
        // stale writes on the tree script came after one.
        nanos.addAndGet(AxBridge.STALE_SELECT_NANOS);
        assertTrue(perform(grid.rows(only(Accessible.Role.TREE))[1], Accessible.Action.COLLAPSE),
                "Reports closes under the cursor");
        assertTrue(!bridge.perform(bridge.nodeFor(grid.rows(only(Accessible.Role.TREE))[0]).id(),
                Accessible.Action.SELECT), "and a select on Documents right after it is refused too");

        nanos.addAndGet(AxBridge.STALE_SELECT_NANOS);
        assertTrue(bridge.perform(bridge.nodeFor(grid.rows(only(Accessible.Role.TREE))[0]).id(),
                Accessible.Action.SELECT), "a second later the same write is a reader's own, and taken");
        ui.runtime().drain();
        frame();
        assertEquals(List.of(documents), tree.selectedNodes());
        assertEquals(reports, tree.cursorNode(), "and, as since decision 79, it moves no cursor");
    }

    /**
     * 2026-09-23, the MULTI list's reader run: VoiceOver writes {@code AXSelected} YES on the row the
     * keyboard has just landed on, 5 ms after it is told that row is the focused element, and a
     * select replaces the selection — every Shift+arrow range collapsed to its last row. A native
     * multi-select table gets no such write under the same steps. So within the second after the
     * application's own change, a select on the user's own row, already selected with others, is
     * refused like decision 112's select on another row; a lone selected row's is still taken, and
     * so is the same write once the second has passed.
     */
    @Test
    void aSelectOnTheUsersOwnRowRightAfterTheCursorMovedIsRefusedWhileARangeIsSelected() {
        ListView<Integer> list = IndexedRows.list(new IndexedRows() {
            @Override public int rowCount() {
                return 5;
            }

            @Override public Widget<?> rowAt(int index) {
                return new SizedBox(200, 24, new Label("Row " + index));
            }
        });
        list.setSelectionMode(SelectionMode.MULTI);
        list.setSelectedIndex(1);
        bind(list);
        bridge.clock(nanos::get);
        scene.requestFocus(list);
        frame();
        AxGrid grid = new AxGrid(bridge);
        long[] rows = grid.rows(only(Accessible.Role.LIST));
        nanos.addAndGet(AxBridge.STALE_SELECT_NANOS);
        assertTrue(perform(rows[2], Accessible.Action.ADD_TO_SELECTION), "a reader's own add, later on");
        assertTrue(perform(grid.rows(only(Accessible.Role.LIST))[2], Accessible.Action.FOCUS),
                "the cursor moves onto it, as Shift+Down moves it");
        assertArrayEquals(new int[] {1, 2}, list.selectedIndices(), "the fixture: a range of two");
        assertEquals(2, list.cursorIndex(), "with the cursor on its second row");

        long own = bridge.nodeFor(grid.rows(only(Accessible.Role.LIST))[2]).id();
        trace.clear();
        assertTrue(!bridge.perform(own, Accessible.Action.SELECT),
                "the user's own row, 0 ms after the cursor move, with another row selected: refused");
        ui.runtime().drain();
        frame();
        assertArrayEquals(new int[] {1, 2}, list.selectedIndices(), "and the range is whole");
        assertTrue(trace.stream().anyMatch(line -> line.startsWith("refused SELECT on " + own
                        + ": the user's own row, already selected with others")),
                "the trace says why: " + trace);

        nanos.addAndGet(AxBridge.STALE_SELECT_NANOS);
        assertTrue(bridge.perform(own, Accessible.Action.SELECT),
                "a second later the same write is a reader's own, and taken");
        ui.runtime().drain();
        frame();
        assertArrayEquals(new int[] {2}, list.selectedIndices(), "and replaces the range, as a click does");

        assertTrue(perform(grid.rows(only(Accessible.Role.LIST))[3], Accessible.Action.SELECT),
                "a select moves the selection on");
        assertTrue(perform(grid.rows(only(Accessible.Role.LIST))[3], Accessible.Action.FOCUS),
                "and the cursor with it");
        assertTrue(bridge.perform(bridge.nodeFor(grid.rows(only(Accessible.Role.LIST))[3]).id(),
                        Accessible.Action.SELECT),
                "a lone selected row's select right after the move changes nothing, and is taken");
    }

    @Test
    void aListsRowsAreItsRealizedRowsAndEachIndexIsItsDataPosition() {
        ListView<Integer> list = IndexedRows.list(new IndexedRows() {
            @Override public int rowCount() {
                return 5;
            }

            @Override public Widget<?> rowAt(int index) {
                return new SizedBox(200, 24, new Label("Row " + index));
            }
        });
        list.setSelectedIndex(2);
        bind(list);
        AxGrid grid = new AxGrid(bridge);
        AccessibleNode node = only(Accessible.Role.LIST);
        long[] rows = grid.rows(node);
        assertEquals(5, rows.length, "five rows, all realized in a 400-high box");
        for (int i = 0; i < rows.length; i++) {
            AccessibleNode row = bridge.nodeFor(rows[i]);
            assertEquals(row.selectionItem().positionInSet() - 1, grid.index(row));
        }
        long[] selected = grid.selectedRows(node);
        assertEquals(1, selected.length);
        assertEquals(2, grid.index(bridge.nodeFor(selected[0])));

        trace.clear();
        assertTrue(perform(rows[4], Accessible.Action.SELECT));
        assertEquals(4, grid.index(bridge.nodeFor(grid.selectedRows(only(Accessible.Role.LIST))[0])));
        assertTrue(trace.stream().anyMatch(line -> line.startsWith("emitted SELECTION_CHANGED#" + node.id())),
                "the list's own selection change: " + trace);
        assertEquals(List.of("NSAccessibilitySelectedRowsChangedNotification"), trace.stream()
                        .filter(line -> line.startsWith("posted NSAccessibilitySelected"))
                        .map(line -> line.substring("posted ".length())).toList(),
                "posted on the list as its rows' change: " + trace);
    }
}
