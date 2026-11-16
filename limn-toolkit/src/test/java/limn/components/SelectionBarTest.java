package limn.components;

import limn.components.table.Column;
import limn.components.table.Table;
import limn.components.tree.Tree;
import limn.i18n.I18n;
import limn.input.Keys;
import limn.scene.Constraints;
import limn.scene.Scene;
import limn.scene.Size;
import limn.scene.Widget;
import limn.scene.event.KeyEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR 088 §3: a {@link SelectionBar} shows the count in the language's plural, the application's
 * actions and a clear, over a table, a list or a tree; it gives its place back with nothing
 * selected, swaps faces with idle content in one box, and hands the keyboard to the rows when the
 * selection it was over is gone.
 */
class SelectionBarTest extends ComponentTestBase {

    private Table<String> table;
    private SelectionBar bar;
    private Scene scene;

    @BeforeEach
    void english() {
        I18n.setLocale(Locale.ENGLISH);
    }

    @AfterEach
    void resetLanguage() {
        I18n.setLocale(Locale.ENGLISH);
    }

    private void buildTable() {
        table = new Table<>(List.of(Column.text("Name", (String s) -> s)));
        table.setRows(List.of("a", "b", "c", "d", "e", "f"));
        table.setSelectionMode(SelectionMode.MULTI);
        bar = new SelectionBar(table);
        limn.scene.layout.Column root = new limn.scene.layout.Column();
        root.add(bar);
        root.add(table);
        scene = new Scene(root);
        scene.setTextRuler(RULER);
        scene.layoutPass(600, 400);
    }

    @Test
    void nothingSelectedTakesNoHeightAndASelectionShowsItsCount() {
        buildTable();
        assertEquals(0, bar.count());
        assertFalse(bar.toolBar().isVisible());
        assertEquals(0, bar.height(), 1e-3, "no idle content: no height");

        table.setSelectedRows(1, 3, 4);
        scene.layoutPass(600, 400);
        assertEquals(3, bar.count());
        assertTrue(bar.toolBar().isVisible());
        assertEquals("3 selected", bar.countLabel().text());
        assertTrue(bar.height() > 0);

        table.setSelectedRows(2);
        assertEquals("1 selected", bar.countLabel().text(), "every change the rows announce is read");
    }

    @Test
    void theCountIsInTheLanguagesPluralForms() {
        buildTable();
        I18n.setLocale(Locale.forLanguageTag("cs"));
        table.setSelectedRows(0);
        assertEquals("1 vybraná", bar.countLabel().text());
        table.setSelectedRows(0, 1, 2);
        assertEquals("3 vybrané", bar.countLabel().text());
        table.setSelectedRows(0, 1, 2, 3, 4);
        assertEquals("5 vybraných", bar.countLabel().text());
    }

    @Test
    void theClearLeadsTheCountFollowsAndTheActionsComeAfterADivider() {
        buildTable();
        List<Widget<?>> before = bar.toolBar().children();
        assertSame(bar.clearButton(), before.get(0), "the way out first");
        assertSame(bar.countLabel(), before.get(1));
        assertSame(bar.selectAllButton(), before.get(2));
        Separator divider = (Separator) before.get(3);
        assertFalse(divider.isVisible(), "no divider before actions that are not there");

        Button export = new Button("Export");
        bar.addAction(export).addSeparator();
        Button delete = new Button("Delete");
        bar.addAction(delete);
        assertTrue(divider.isVisible());
        List<Widget<?>> items = bar.toolBar().children();
        assertSame(export, items.get(4));
        assertTrue(items.get(5) instanceof Separator);
        assertSame(delete, items.get(6));

        table.setSelectedRows(0, 1);
        // Narrow enough that the actions must leave: the count and the clear stay.
        scene.layoutPass(150, 400);
        assertTrue(bar.countLabel().isVisible());
        assertTrue(bar.clearButton().isVisible());
        assertTrue(bar.toolBar().isOverflowing());
        assertFalse(delete.isVisible());
        assertFalse(bar.selectAllButton().isVisible(), "Select all is the first to leave");
    }

    @Test
    void selectAllShowsWhileTheSelectionIsPartial() {
        buildTable();
        table.setSelectedRows(0, 1);
        assertTrue(bar.selectAllButton().isVisible());
        bar.selectAllButton().pressAsUser();
        assertEquals(6, table.selectedRows().length);
        assertEquals(6, bar.count());
        assertFalse(bar.selectAllButton().isVisible(), "nothing left to add");
        table.setSelectionMode(SelectionMode.SINGLE);
        table.setSelectedRows(2);
        assertFalse(bar.selectAllButton().isVisible(), "a single selection has no all");
    }

    @Test
    void theClearEmptiesTheSelectionAndHandsTheKeyboardToTheRows() {
        buildTable();
        table.setSelectedRows(0, 1);
        scene.layoutPass(600, 400);
        scene.requestFocus(bar.clearButton());
        assertSame(bar.clearButton(), scene.focusedWidget());

        bar.clearButton().pressAsUser();
        assertEquals(0, table.selectedRows().length);
        assertEquals(0, bar.count());
        assertFalse(bar.toolBar().isVisible());
        assertSame(table, scene.focusedWidget(), "the keyboard is not left on a face that went");
    }

    @Test
    void escapeInsideTheBarClears() {
        buildTable();
        table.setSelectedRows(2, 3);
        KeyEvent escape = new KeyEvent(Keys.ESCAPE, true, false, 0);
        bar.onKeyEvent(escape);
        assertEquals(0, table.selectedRows().length);
    }

    @Test
    void idleContentSwapsWithTheFaceInOneBox() {
        buildTable();
        Block idle = new Block(100, 60);
        bar.setIdleContent(idle);
        scene.layoutPass(600, 400);
        assertTrue(idle.isVisible());
        float idleHeight = bar.height();
        assertEquals(60, idleHeight, 1e-3, "the taller face");

        table.setSelectedRows(0);
        scene.layoutPass(600, 400);
        assertFalse(idle.isVisible());
        assertTrue(bar.toolBar().isVisible());
        assertEquals(idleHeight, bar.height(), 1e-3, "the rows do not move");
    }

    @Test
    void aListAndATreeAreCountedToo() {
        ListView<String> list = new ListView<String>(item -> new Block(10, 10))
                .setItems(List.of("a", "b", "c"));
        list.setSelectionMode(SelectionMode.MULTI);
        SelectionBar listBar = new SelectionBar(list);
        list.selectAll();
        assertEquals(3, listBar.count());
        list.clearSelection();
        assertEquals(0, listBar.count());

        Tree<String> tree = new Tree<>(new Tree.Model<String>() {
            @Override
            public List<String> roots() {
                return List.of("x", "y");
            }

            @Override
            public List<String> children(String node) {
                return List.of();
            }

            @Override
            public Widget<?> cellFor(String node) {
                return new Block(10, 10);
            }
        });
        tree.setSelectionMode(SelectionMode.MULTI);
        SelectionBar treeBar = new SelectionBar(tree);
        new Scene(tree).layoutPass(200, 200);
        tree.setSelectedNodes(List.of("x", "y"));
        assertEquals(2, treeBar.count());
    }

    private static final class Block extends Widget<Block> {
        private final float w;
        private final float h;

        Block(float w, float h) {
            this.w = w;
            this.h = h;
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(w, h);
        }
    }
}
