package limn.scene;

import limn.accessibility.Accessibility;
import limn.accessibility.Accessible;
import limn.accessibility.AccessibleEvent;
import limn.accessibility.AccessibleNode;
import limn.accessibility.AccessibleTree;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Identity is a function of the widget tree alone, and never of the published one.
 *
 * <p>This is the test the rule exists for, and identity churn is the defect it is written against,
 * because churn is invisible from inside the toolkit: every tree published is correct, every event
 * is correct, and the only symptom is a screen reader whose cursor keeps jumping back to the top of
 * the window for reasons its user cannot see.
 */
class AccessibleIdentityTest extends AccessibleTestBase {

    private List<Long> identifiers() {
        List<Long> found = new ArrayList<>();
        AccessibleTree tree = tree();
        for (int i = 0; i < tree.nodeCount(); i++) {
            found.add(tree.node(i).id());
        }
        return found;
    }

    private long idOf(String name) {
        return node(name).id();
    }

    /** The id an application gives a widget is what a tool outside finds it by; no id, the number. */
    @Test
    void aWidgetsIdIsPublishedAsItsIdentifierAndAChangeOfItIsPublishedToo() {
        Group root = new Group();
        Probe named = new Probe(Accessible.Role.BUTTON, "one");
        named.setId("save");
        root.add(named);
        root.add(new Probe(Accessible.Role.BUTTON, "two"));
        bind(root);
        frame();

        assertEquals("save", node("one").identifier());
        assertEquals(Long.toString(idOf("two")), node("two").identifier(),
                "a widget given no id is found by a number that holds while it is in the scene");
        long number = idOf("one");

        named.setId("store");
        frame();
        assertEquals("store", node("one").identifier(), "an id changed is an id published");
        assertEquals(number, idOf("one"), "and the node is the same node");

        named.setId(null);
        frame();
        assertEquals(Long.toString(number), node("one").identifier());
    }

    /**
     * A container becoming interesting re-shapes the tree and re-keys nothing. Under a key derived
     * from the published parent this one property change would invalidate every element beneath it
     * at once.
     */
    @Test
    void namingATransparentAncestorChangesTheShapeAndNoIdentifierBelowIt() {
        Group root = new Group();
        Group scaffold = new Group();
        scaffold.add(new Probe(Accessible.Role.BUTTON, "one"));
        scaffold.add(new Probe(Accessible.Role.BUTTON, "two"));
        root.add(scaffold);
        bind(root);
        frame();
        long one = idOf("one");
        long two = idOf("two");
        int shapeBefore = tree().nodeCount();
        bridge.events.clear();

        scaffold.setAccessibleName("Actions");
        frame();

        assertNotEquals(shapeBefore, tree().nodeCount(), "the shape moved");
        assertEquals(one, idOf("one"), "and not one identifier below it");
        assertEquals(two, idOf("two"));
        assertEquals(0, bridge.countOf(AccessibleEvent.Type.NODE_DESTROYED),
                "structural, not a wave of destructions: " + bridge.events);
        assertTrue(bridge.countOf(AccessibleEvent.Type.STRUCTURE_CHANGED) > 0);
    }

    /**
     * The same for a scaffold widget that becomes focusable, which is the one entry point in the
     * toolkit that reaches nothing else at all: without its invalidation the change would surface
     * on some later unrelated repaint, or never.
     */
    @Test
    void makingAScaffoldWidgetFocusableChangesTheShapeAndNoIdentifier() {
        Group root = new Group();
        Group scaffold = new Group();
        scaffold.add(new Probe(Accessible.Role.BUTTON, "one"));
        root.add(scaffold);
        bind(root);
        frame();
        long one = idOf("one");
        int before = tree().nodeCount();
        window.frameRequests = 0;

        scaffold.setFocusable(true);
        assertEquals(1, window.frameRequests, "it has a flag to set and no frame of its own");
        frame();

        assertEquals(before + 1, tree().nodeCount(), describe(tree()));
        assertEquals(one, idOf("one"));
    }

    @Test
    void pushingALayerAboveASubtreeReKeysNothingInIt() {
        Group root = new Group();
        root.add(new Probe(Accessible.Role.BUTTON, "one"));
        bind(root);
        frame();
        long one = idOf("one");

        Group dialog = new Group();
        dialog.add(new Probe(Accessible.Role.BUTTON, "confirm"));
        scene.pushOverlay(dialog);
        frame();

        assertEquals(one, idOf("one"));
    }

    /** Moving a widget in the tree keeps its identity, because it is the same object. */
    @Test
    void movingAWidgetKeepsItsIdentity() {
        Group root = new Group();
        Group left = new Group();
        left.setAccessibleName("left");
        Group right = new Group();
        right.setAccessibleName("right");
        Probe moved = new Probe(Accessible.Role.BUTTON, "moved");
        left.add(moved);
        root.add(left);
        root.add(right);
        bind(root);
        frame();
        long id = idOf("moved");

        left.remove(moved);
        right.add(moved);
        frame();

        assertEquals(id, idOf("moved"),
                "a client holding the element finds it still valid, which is what it would want");
    }

    @Test
    void noTwoNodesShareAnIdentifier() {
        Group root = new Group();
        for (int i = 0; i < 12; i++) {
            root.add(new Probe(Accessible.Role.BUTTON, "button " + i));
        }
        bind(root);
        frame();

        List<Long> all = identifiers();
        Set<Long> unique = new HashSet<>(all);
        assertEquals(all.size(), unique.size(), describe(tree()));
        assertTrue(unique.stream().noneMatch(id -> id == 0), "zero is never an identifier");
    }

    /**
     * A container that pools its children owns their identity, and nothing else can. This is the
     * case the widget-keyed rule cannot serve: a cell recycled from row three to row nine would
     * otherwise tell an assistive technology that row three <em>became</em> row nine.
     */
    @Test
    void aPooledCellKeyedByItsParentCarriesTheDataIndexAndNotTheWidget() {
        Pool pool = new Pool();
        pool.firstRow = 3;
        bind(pool);
        frame();
        long rowThree = node("row 3").id();
        long rowFour = node("row 4").id();
        assertNotEquals(rowThree, rowFour);

        pool.firstRow = 8;                  // scroll: the same two widgets, different data
        pool.markNeedsLayout();
        frame();
        assertEquals(AccessibleNode.NONE, tree().indexOf(rowThree),
                "row three is not on screen, so it is not in the tree: " + describe(tree()));
        assertNotEquals(rowThree, node("row 8").id(),
                "the recycled cell must not carry row three's element to row eight");

        pool.firstRow = 3;                  // and back
        pool.markNeedsLayout();
        frame();

        assertEquals(rowThree, node("row 3").id(),
                "row three's element is the one a client was already holding: " + describe(tree()));
        assertEquals(rowFour, node("row 4").id());
    }

    /**
     * Everything inside a pooled cell follows the row, not the widget (decision 33 of
     * 2026-09-13; ADR 039 §1.3 amended 2026-09-14). The rule above held only for the cell's own
     * node: a label inside a recycled composite cell, and a synthetic child the cell declared,
     * kept one identifier from row three to row eight and told a reader that row three's badge
     * had been renamed rather than replaced.
     */
    @Test
    void aPooledCompositeCellsInnerNodesFollowTheRowAndNotTheWidget() {
        CompositePool pool = new CompositePool();
        pool.firstRow = 3;
        bind(pool);
        frame();
        long labelThree = node("row 3").id();
        long badgeThree = node("badge 3").id();
        long rowThree = node("cell 3").id();
        assertNotEquals(labelThree, node("row 4").id());
        assertNotEquals(badgeThree, node("badge 4").id());

        pool.firstRow = 8;                  // scroll: the same two widgets, different data
        pool.markNeedsLayout();
        frame();
        assertEquals(AccessibleNode.NONE, tree().indexOf(labelThree),
                "row three's label left with row three: " + describe(tree()));
        assertEquals(AccessibleNode.NONE, tree().indexOf(badgeThree),
                "and so did its badge: " + describe(tree()));
        assertNotEquals(labelThree, node("row 8").id(),
                "the recycled cell's inner label must not carry row three's element to row eight");
        assertNotEquals(badgeThree, node("badge 8").id());
        assertNotEquals(rowThree, node("cell 8").id());

        pool.firstRow = 3;                  // and back
        pool.markNeedsLayout();
        frame();
        assertEquals(labelThree, node("row 3").id(),
                "row three's label is the element a client was already holding");
        assertEquals(badgeThree, node("badge 3").id());
        assertEquals(rowThree, node("cell 3").id());
    }

    /**
     * MODEL-NEW-2: a keyed row's name is looked up under the identifier it was published with,
     * so a quiet second frame carries it over unresolved. Before the identity hook ran first,
     * the lookup ran under the widget's serial, missed every keyed node, scanned the whole
     * previous walk and re-resolved: correct output, quadratic cost, and nothing an output could
     * show, which is why the builder counts.
     */
    @Test
    void aKeyedChildCarriesItsNameOverUnderItsFinalIdentifier() {
        Pool pool = new Pool();
        pool.firstRow = 3;
        bind(pool);
        frame();
        long before = limn.accessibility.internal.AccessibilityAccess.carriedOver(scene.accessibleWalk().builder());

        pool.invalidate();
        frame();

        assertEquals(before + 2, limn.accessibility.internal.AccessibilityAccess.carriedOver(scene.accessibleWalk().builder()),
                "the two keyed rows' names were carried over, not resolved again");
        assertEquals("row 3", node("row 3").name());
    }

    /**
     * The one way an identifier changes under a widget that stayed: the widget says what it
     * publishes is another object. A calendar's month of days giving way to a year of months was
     * one table whose row and column count changed, and Orca 51, which keeps the count of a table
     * it has read, went on saying the count of the grid that was gone.
     */
    @Test
    void aWidgetThatRenewsItsIdentityIsANewNodeWithEverythingInItAndNothingElseMoves() {
        honoursRenewal = true;
        Group root = new Group();
        CompositeCell grid = new CompositeCell();
        grid.name = limn.i18n.I18nString.literal("grid");
        grid.badge = limn.i18n.I18nString.literal("badge");
        grid.label.name = limn.i18n.I18nString.literal("inner");
        grid.setFocusable(true);
        root.add(grid);
        root.add(new Probe(Accessible.Role.BUTTON, "beside"));
        bind(root);
        scene.requestFocus(grid);
        frame();
        long gridBefore = idOf("grid");
        long badgeBefore = idOf("badge");
        long innerBefore = idOf("inner");
        long beside = idOf("beside");
        assertEquals(gridBefore, tree().focused());

        grid.invalidate();
        frame();
        assertEquals(gridBefore, idOf("grid"), "a frame in which nothing was renewed renews nothing");
        bridge.events.clear();

        grid.renewAccessibleIdentity();
        frame();

        assertNotEquals(gridBefore, idOf("grid"), describe(tree()));
        assertNotEquals(badgeBefore, idOf("badge"), "the child it draws is new with it");
        assertNotEquals(innerBefore, idOf("inner"), "and so is the widget it holds");
        assertEquals(beside, idOf("beside"), "nothing outside it moved");
        for (long gone : new long[] {gridBefore, badgeBefore, innerBefore}) {
            assertEquals(AccessibleNode.NONE, tree().indexOf(gone),
                    "the node published until now left: " + describe(tree()));
        }
        assertEquals(3, bridge.countOf(AccessibleEvent.Type.NODE_DESTROYED), bridge.events.toString());
        assertEquals(idOf("grid"), tree().focused(), "focus is on the node the widget is now");
        assertEquals(idOf("grid"), bridge.first(AccessibleEvent.Type.FOCUS_CHANGED).nodeId(),
                "and a client is told it arrived there: " + bridge.events);
        Set<Long> all = new HashSet<>(identifiers());
        assertEquals(identifiers().size(), all.size(), describe(tree()));

        long gridAfter = idOf("grid");
        long badgeAfter = idOf("badge");
        grid.invalidate();
        frame();
        assertEquals(gridAfter, idOf("grid"), "renewed once is one new node, not one a frame");
        assertEquals(badgeAfter, idOf("badge"));
    }

    /**
     * A renewal is a new node only where the platform's bridge asks for one. Where it does not
     * &mdash; every platform but Linux &mdash; the widget is the node it was: VoiceOver followed a
     * renewed table instead of the cell the cursor landed on, and NVDA read its name again.
     */
    @Test
    void whereTheBridgeDoesNotAskForItARenewalChangesNothing() {
        Group root = new Group();
        Probe grid = new Probe(Accessible.Role.TABLE, "grid");
        grid.setFocusable(true);
        root.add(grid);
        bind(root);
        scene.requestFocus(grid);
        frame();
        long before = idOf("grid");
        bridge.events.clear();

        grid.renewAccessibleIdentity();
        frame();

        assertEquals(before, idOf("grid"), describe(tree()));
        assertEquals(0, bridge.countOf(AccessibleEvent.Type.NODE_DESTROYED), bridge.events.toString());
        assertEquals(0, bridge.countOf(AccessibleEvent.Type.FOCUS_CHANGED), bridge.events.toString());
    }

    /**
     * A pooled row is renewed too, while it stands for the key it was renewed under; mounted for
     * another row it is that row, and back on its own it is the node its key always had.
     */
    @Test
    void aKeyedCellThatRenewsIsNewForThatKeyAndIsItsKeysNodeWhenRemounted() {
        honoursRenewal = true;
        Pool pool = new Pool();
        pool.firstRow = 3;
        bind(pool);
        frame();
        long rowThree = node("row 3").id();
        long rowFour = node("row 4").id();

        pool.cells[0].renewAccessibleIdentity();
        frame();
        long renewed = node("row 3").id();
        assertNotEquals(rowThree, renewed, describe(tree()));
        assertEquals(rowFour, node("row 4").id(), "the row beside it was not renewed");

        pool.invalidate();
        frame();
        assertEquals(renewed, node("row 3").id(), "and it stays the node it became");

        pool.firstRow = 8;                  // the same widget, mounted for another row
        pool.markNeedsLayout();
        frame();
        long rowEight = node("row 8").id();
        assertNotEquals(renewed, rowEight, "row eight is not the node row three became");
        assertNotEquals(rowThree, rowEight);

        pool.firstRow = 3;                  // and back
        pool.markNeedsLayout();
        frame();
        assertEquals(rowThree, node("row 3").id(),
                "nobody renewed the row it stands for now: " + describe(tree()));
    }

    /** A list that mounts two cells and rebinds them to whatever rows are in view. */
    private static final class Pool extends Widget<Pool> {
        int firstRow;
        private final Probe[] cells = {new Probe(), new Probe()};

        Pool() {
            for (Probe cell : cells) {
                cell.role = Accessible.Role.LIST_ITEM;
                add(cell);
            }
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(100, 40);
        }

        @Override
        protected void onLayout() {
            for (int i = 0; i < cells.length; i++) {
                cells[i].name = limn.i18n.I18nString.literal("row " + (firstRow + i));
                cells[i].layoutBox(0, i * 20, 100, 20);
            }
        }

        @Override
        protected void onAccessibility(Accessibility a) {
            a.role(Accessible.Role.LIST);
            a.selection(false, false);
        }

        @Override
        protected void onAccessibilityChildIdentity(Widget<?> child, Accessibility a) {
            for (int i = 0; i < cells.length; i++) {
                if (cells[i] == child) {
                    a.key(firstRow + i);        // the data index, which is what identity is here
                }
            }
        }

        @Override
        protected void onAccessibilityChild(Widget<?> child, Accessibility a) {
            for (int i = 0; i < cells.length; i++) {
                if (cells[i] == child) {
                    a.selectionItem(false, firstRow + i + 1, 100);
                }
            }
        }
    }

    /** A cell that is a group holding a named label and declaring one synthetic child. */
    private static final class CompositeCell extends Group {
        final Probe label = new Probe(Accessible.Role.LABEL, "");
        limn.i18n.I18nString name;
        limn.i18n.I18nString badge;

        CompositeCell() {
            add(label);
        }

        @Override
        protected void onAccessibility(Accessibility a) {
            a.role(Accessible.Role.LIST_ITEM);
            a.name(name);
            a.child(1);
            a.role(Accessible.Role.IMAGE);
            a.name(badge);
            a.bounds(80, 0, 20, 20);
            a.endChild();
        }
    }

    /** The same list, mounting composite cells. */
    private static final class CompositePool extends Widget<CompositePool> {
        int firstRow;
        private final CompositeCell[] cells = {new CompositeCell(), new CompositeCell()};

        CompositePool() {
            for (CompositeCell cell : cells) {
                add(cell);
            }
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(100, 40);
        }

        @Override
        protected void onLayout() {
            for (int i = 0; i < cells.length; i++) {
                cells[i].name = limn.i18n.I18nString.literal("cell " + (firstRow + i));
                cells[i].badge = limn.i18n.I18nString.literal("badge " + (firstRow + i));
                cells[i].label.name = limn.i18n.I18nString.literal("row " + (firstRow + i));
                cells[i].layoutBox(0, i * 20, 100, 20);
            }
        }

        @Override
        protected void onAccessibility(Accessibility a) {
            a.role(Accessible.Role.LIST);
            a.selection(false, false);
        }

        @Override
        protected void onAccessibilityChildIdentity(Widget<?> child, Accessibility a) {
            for (int i = 0; i < cells.length; i++) {
                if (cells[i] == child) {
                    a.key(firstRow + i);
                }
            }
        }
    }
}
