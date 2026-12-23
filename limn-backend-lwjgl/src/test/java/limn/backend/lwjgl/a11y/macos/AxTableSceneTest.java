package limn.backend.lwjgl.a11y.macos;

import limn.accessibility.Accessible;
import limn.accessibility.AccessibleNode;
import limn.accessibility.AccessibleTree;
import limn.backend.lwjgl.a11y.ProbeWindow;
import limn.components.Checkbox;
import limn.components.date.CalendarView;
import limn.components.table.Column;
import limn.components.table.Table;
import limn.input.Keys;
import limn.scene.Scene;
import limn.scene.Widget;
import limn.scene.layout.SizedBox;
import limn.testing.HeadlessUi;
import limn.testing.NoopCanvas;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static limn.testing.SceneDriver.drive;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A real {@link Table} and a real {@link CalendarView} read the way AppKit reads a table, through a
 * scene over the platform's bridge with the platform left out: a cell found by its column and row, a
 * row's index, and a cell's column header (MACOS-NEW-4, MACOS-NEW-9, MACOS-NEW-10; semantics 2 and 3).
 */
@ExtendWith(PlatformFreeBridges.class)
class AxTableSceneTest {

    record Chore(String name, boolean done) {
    }

    private HeadlessUi ui;
    private final AtomicLong nanos = new AtomicLong();
    private AxBridge bridge;
    private Scene scene;

    @BeforeEach
    void clock() {
        ui = new HeadlessUi(nanos::get);
    }

    @AfterEach
    void close() {
        ui.close();
    }

    private void bind(Widget<?> widget) {
        scene = new Scene(new SizedBox(420, 360, widget), nanos::get);
        ProbeWindow window = new ProbeWindow();
        bridge = PlatformFreeBridges.make();
        window.accessibility = bridge;
        scene.bind(window);
        scene.renderFrame(new NoopCanvas(480, 400));
    }

    private AccessibleNode first(Accessible.Role role) {
        AccessibleTree tree = bridge.tree();
        for (int i = 0; i < tree.nodeCount(); i++) {
            if (tree.node(i).role() == role) return tree.node(i);
        }
        throw new AssertionError("no " + role + " published");
    }

    private Table<Chore> choresTable() {
        List<Chore> chores = new ArrayList<>();
        for (int i = 0; i < 4; i++) chores.add(new Chore("Chore " + i, i % 2 == 0));
        Table<Chore> table = new Table<>(List.of(
                Column.text("Name", Chore::name).width(160).footer("Four chores"),
                Column.<Chore>widget("Done", chore -> new Checkbox(Checkbox.Variant.SWITCH, chore.name()))
                        .width(120)));
        table.setRows(chores);
        return table;
    }

    @Test
    void aWidgetColumnsControlIsTheCellAtItsColumnAndRowAndItsHeaderIsTheColumnsTitle() {
        bind(choresTable());
        AxGrid grid = new AxGrid(bridge);
        AccessibleTree tree = bridge.tree();
        AccessibleNode table = first(Accessible.Role.TABLE);
        int rows = 0;
        for (AccessibleNode row : tree.children(table)) {
            if (row.role() != Accessible.Role.ROW) continue;
            AccessibleNode control = null;
            for (AccessibleNode child : tree.children(row)) {
                if (child.role() == Accessible.Role.SWITCH || child.role() == Accessible.Role.CHECK_BOX) {
                    control = child;
                }
            }
            assertTrue(control != null && control.cell() != null,
                    "decision 3: the control hangs under its row, carrying its cell facet");
            int r = control.cell().row();
            assertEquals(r, grid.index(row), "the row's index is its cells' row");
            assertEquals(bridge.elementFor(control.id()), grid.cellAt(table, 1, r),
                    "MACOS-NEW-10: the widget cell is found at its column and row");
            long[] header = grid.columnHeaderElements(control);
            assertTrue(header != null && header.length == 1, "and it is told its column's header");
            assertEquals("Done", bridge.nodeFor(header[0]).name());
            rows++;
        }
        assertEquals(4, rows);

        // M4 (decision 34): the columns a native NSTableView vends, over the real table.
        long[] columns = grid.columns(table);
        assertEquals(2, columns.length, "one column element per shown column");
        long[] done = grid.columnCells(table, 1, false);
        assertEquals(4, done.length, "the Done column's AXRows are its four controls");
        for (int r = 0; r < 4; r++) {
            assertEquals(r, bridge.nodeFor(done[r]).cell().row(), "in row order");
        }
        assertEquals("Done", bridge.nodeFor(grid.columnHeader(table, 1)).name());
        assertEquals(table.id(), grid.tableOfColumn(columns[1]).id());
    }

    /**
     * 2026-09-23, the hybrid idiom: while the cursor is on a data cell, the element VoiceOver is told
     * is focused is the table, as a native NSTableView's is, so a row move is read by the selection
     * change and nothing is written back; a move along the row is said as one announcement naming the
     * cell, a toggle's state and the column.
     */
    @Test
    void theTableIsFocusedWhileTheCursorWalksItsCellsAndAMoveAlongTheRowIsSaid() {
        Table<Chore> table = choresTable();
        bind(table);
        List<String> trace = new ArrayList<>();
        bridge.trace(trace::add);
        bridge.entered();
        scene.requestFocus(table);
        scene.renderFrame(new NoopCanvas(480, 400));
        AccessibleTree tree = bridge.tree();
        AccessibleNode tableNode = first(Accessible.Role.TABLE);
        AccessibleNode nameCell = null;
        AccessibleNode doneCell = null;
        for (int i = 0; i < tree.nodeCount(); i++) {
            AccessibleNode node = tree.node(i);
            if (node.cell() != null && node.cell().row() == 1) {
                if (node.cell().column() == 0) nameCell = node;
                if (node.cell().column() == 1) doneCell = node;
            }
        }
        assertTrue(nameCell != null && doneCell != null, "row 1's two cells are published");
        assertTrue(bridge.host().perform(nameCell.id(), Accessible.Action.FOCUS, Accessible.Argument.NONE));
        ui.runtime().drain();
        scene.renderFrame(new NoopCanvas(480, 400));
        assertEquals(nameCell.id(), bridge.tree().effectiveFocus(), "the cursor is on the name cell");
        assertEquals(bridge.elementFor(tableNode.id()), bridge.focusedElement(),
                "and VoiceOver is told the table is focused, as a native table answers");
        assertTrue(bridge.isFocused(tableNode));
        assertFalse(bridge.isFocused(bridge.tree().find(nameCell.id())), "the cell does not say it is");

        trace.clear();
        assertTrue(bridge.host().perform(doneCell.id(), Accessible.Action.FOCUS, Accessible.Argument.NONE));
        ui.runtime().drain();
        scene.renderFrame(new NoopCanvas(480, 400));
        String said = trace.stream().filter(line -> line.startsWith(
                "posted NSAccessibilityAnnouncementRequestedNotification")).findFirst().orElse(null);
        String off = limn.accessibility.StateNames.ofToggle(limn.accessibility.ToggleFacet.State.OFF,
                true, bridge.tree().find(doneCell.id()).locale());
        assertTrue(said != null && said.contains("'Chore 1, " + off + ", Done'"),
                "the move along the row is said: name, the switch's state, the column: " + trace);
        assertFalse(trace.stream().anyMatch(line -> line.startsWith(
                        "posted NSAccessibilityFocusedUIElementChangedNotification")),
                "and the focus is not re-announced, because it is still the table: " + trace);
    }

    /**
     * The same idiom, from the header back to the rows: the focus climbs from a header cell to the
     * table that holds it, VoiceOver says nothing of a move onto an element its cursor is already
     * inside, so the cell the keyboard lands on is said.
     */
    @Test
    void comingBackFromTheHeaderSaysTheCellTheKeyboardLandsOn() {
        List<Chore> chores = new ArrayList<>();
        for (int i = 0; i < 4; i++) chores.add(new Chore("Chore " + i, i % 2 == 0));
        // A sortable column, because the header is a keyboard stop only when a click on it would sort.
        Table<Chore> table = new Table<>(List.of(
                Column.text("Name", Chore::name).width(160).comparator(Comparator.comparing(Chore::name))));
        table.setRows(chores);
        bind(table);
        List<String> trace = new ArrayList<>();
        bridge.trace(trace::add);
        bridge.entered();
        scene.requestFocus(table);
        scene.renderFrame(new NoopCanvas(480, 400));
        AccessibleNode tableNode = first(Accessible.Role.TABLE);
        press(Keys.DOWN, 0); // a cursor row to come back to, as the gallery's script has
        press(Keys.TAB, Keys.MOD_SHIFT);
        AccessibleNode header = bridge.tree().find(bridge.tree().effectiveFocus());
        assertTrue(header != null && header.cell() != null && header.cell().row() < 0,
                "Shift+Tab put the cursor in the header: " + header);
        assertEquals(bridge.elementFor(header.id()), bridge.focusedElement(), "a header cell keeps the focus");

        trace.clear();
        press(Keys.TAB, 0);
        AccessibleNode cell = bridge.tree().find(bridge.tree().effectiveFocus());
        assertTrue(cell != null && cell.cell() != null && cell.cell().row() >= 0, "Tab went back to the rows");
        assertEquals(bridge.elementFor(tableNode.id()), bridge.focusedElement());
        assertTrue(trace.stream().anyMatch(line -> line.startsWith(
                        "posted NSAccessibilityFocusedUIElementChangedNotification")),
                "the focus change is posted: " + trace);
        assertTrue(trace.stream().anyMatch(line -> line.startsWith(
                        "posted NSAccessibilityAnnouncementRequestedNotification")
                        && line.contains("'" + cell.name() + ", Name'")),
                "and the cell is said with its column: " + trace);
    }

    private void press(int key, int modifiers) {
        drive(scene).keyEvent(key, true, false, modifiers);
        drive(scene).inputBatchEnded();
        ui.runtime().drain();
        scene.renderFrame(new NoopCanvas(480, 400));
    }

    @Test
    void aTableWithItsHeaderHiddenAndAFooterShownAnswersNoHeaderAnywhere() {
        Table<Chore> table = choresTable();
        table.setShowHeader(false);
        bind(table);
        AxGrid grid = new AxGrid(bridge);
        AccessibleTree tree = bridge.tree();
        AccessibleNode tableNode = first(Accessible.Role.TABLE);
        boolean footer = false;
        for (AccessibleNode child : tree.children(tableNode)) {
            if (child.role() == Accessible.Role.GROUP) footer = true;
        }
        assertTrue(footer, "the footer group is published, and is the table's only group");
        assertEquals(0, grid.header(tableNode), "MACOS-NEW-9: a footer is never the header");
        assertFalse(AxGate.allows(grid, tableNode, "accessibilityHeader"),
                "so AXHeader is refused, as a native headerless table answers none");
        assertNull(grid.columnHeaderElements(tableNode));
        for (AccessibleNode row : tree.children(tableNode)) {
            if (row.role() != Accessible.Role.ROW) continue;
            for (AccessibleNode cell : tree.children(row)) {
                assertNull(grid.columnHeaderElements(cell),
                        "no data cell is told the footer's text as its column header");
                assertFalse(AxGate.allows(grid, cell, "accessibilityColumnHeaderUIElements"));
            }
        }
        assertNotEquals(0, grid.cellAt(tableNode, 0, 3), "and the cells are still found");
    }

    /**
     * Only a table whose rows are its selection reports the table as VoiceOver's focus. A grid that
     * selects its cells keeps the cell: a calendar's day, and its month chooser, whose selection
     * shape was read as rows by default when no member was published, so that the chooser was
     * reported as its table and VoiceOver said nothing of the climb (graft-datepicker-1, 2026-09-24).
     */
    @Test
    void aCalendarsDaysAndItsMonthChooserKeepTheirCellFocused() {
        CalendarView calendar = new CalendarView()
                .setClock(java.time.Clock.fixed(java.time.Instant.parse("2026-09-16T12:00:00Z"),
                        java.time.ZoneOffset.UTC));
        calendar.setVisibleMonth(LocalDate.of(2026, 9, 9));
        bind(calendar);
        bridge.entered();
        scene.requestFocus(calendar);
        scene.renderFrame(new NoopCanvas(480, 400));
        long day = bridge.tree().effectiveFocus();
        assertEquals(Accessible.Role.CELL, bridge.tree().find(day).role(), "the cursor is a day");
        assertEquals(bridge.elementFor(day), bridge.focusedElement(), "and VoiceOver's focus is the day");

        press(Keys.UP, limn.components.Accelerator.commandModifier());
        long month = bridge.tree().effectiveFocus();
        assertNotEquals(day, month, "the climb moved the cursor to a month");
        assertEquals(Accessible.Role.CELL, bridge.tree().find(month).role());
        assertEquals(bridge.elementFor(month), bridge.focusedElement(),
                "and VoiceOver's focus is the month, not the chooser's table");
    }

    /**
     * A calendar's arrows move the cursor and pick nothing; Enter picks. VoiceOver's cursor sync wrote
     * {@code AXSelected} YES on the day the cursor had just reached, 80 ms after the first arrow off
     * the chosen day, and the calendar's value became the 16th with nobody choosing it (macOS 27.2,
     * 2026-12-22). Inside the second after the application's own move the write is refused; a
     * reader's own select on the cursor's day, later, is taken.
     */
    @Test
    void aSelectOnTheDayAnArrowJustReachedIsRefusedAndTheChosenDayStays() {
        CalendarView calendar = new CalendarView()
                .setClock(java.time.Clock.fixed(java.time.Instant.parse("2026-09-09T12:00:00Z"),
                        java.time.ZoneOffset.UTC));
        calendar.setSelectedDate(LocalDate.of(2026, 9, 15));
        bind(calendar);
        bridge.clock(nanos::get);
        bridge.entered();
        scene.requestFocus(calendar);
        scene.renderFrame(new NoopCanvas(480, 400));
        assertEquals(LocalDate.of(2026, 9, 15), calendar.focusedDate(), "the fixture: the cursor opens on the chosen day");
        nanos.addAndGet(AxBridge.STALE_SELECT_NANOS);

        press(Keys.RIGHT, 0);
        assertEquals(LocalDate.of(2026, 9, 16), calendar.focusedDate(), "the arrow moved the cursor");
        assertEquals(LocalDate.of(2026, 9, 15), calendar.selectedDate(), "and picked nothing");
        long day = bridge.tree().effectiveFocus();
        assertFalse(bridge.tree().find(day).has(Accessible.State.SELECTED), "the cursor's day is not the chosen one");

        assertFalse(bridge.perform(day, Accessible.Action.SELECT),
                "a select on the cursor's day, 0 ms after the arrow: VoiceOver's sync, refused");
        ui.runtime().drain();
        scene.renderFrame(new NoopCanvas(480, 400));
        assertEquals(LocalDate.of(2026, 9, 15), calendar.selectedDate(), "the chosen day stays");

        nanos.addAndGet(AxBridge.STALE_SELECT_NANOS);
        assertTrue(bridge.perform(day, Accessible.Action.SELECT),
                "a second later the same write is a reader's own, and taken");
        ui.runtime().drain();
        scene.renderFrame(new NoopCanvas(480, 400));
        assertEquals(LocalDate.of(2026, 9, 16), calendar.selectedDate());
    }

    @Test
    void aCalendarsDayIsFoundAtItsColumnAndWeekAndEachWeekIsNumberedByItsDays() {
        CalendarView calendar = new CalendarView()
                .setClock(java.time.Clock.fixed(java.time.Instant.parse("2026-09-16T12:00:00Z"),
                        java.time.ZoneOffset.UTC));
        calendar.setVisibleMonth(LocalDate.of(2026, 9, 9));
        bind(calendar);
        AxGrid grid = new AxGrid(bridge);
        AccessibleTree tree = bridge.tree();
        AccessibleNode table = first(Accessible.Role.TABLE);
        int weeks = 0;
        for (AccessibleNode week : tree.children(table)) {
            if (week.role() != Accessible.Role.ROW) continue;
            assertNull(week.selectionItem(), "a week carries no selection item, which is the case");
            List<AccessibleNode> days = tree.children(week);
            AccessibleNode day = days.get(days.size() - 1);
            int w = day.cell().row();
            assertEquals(w, grid.index(week), "MACOS-NEW-4: the week is numbered by its days");
            assertEquals(bridge.elementFor(day.id()), grid.cellAt(table, day.cell().column(), w),
                    "MACOS-NEW-4: a day is found at its column and week");
            long[] header = grid.columnHeaderElements(day);
            assertTrue(header != null && header.length == 1, "a day is told its weekday");
            assertEquals(Accessible.Role.COLUMN_HEADER, bridge.nodeFor(header[0]).role());
            assertEquals(day.cell().column(), bridge.nodeFor(header[0]).cell().column());
            weeks++;
        }
        assertEquals(6, weeks, "six weeks in the day view");
        assertEquals(7, grid.columns(table).length, "a column element per weekday");
        assertEquals(6, grid.columnCells(table, 3, false).length, "each holding its six days");
    }
}
