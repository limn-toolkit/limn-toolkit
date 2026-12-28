package limn.demo.a11y;

import limn.demo.a11y.AccessibilityGallery.ReaderScript;
import limn.demo.a11y.AccessibilityGallery.Step;
import limn.input.Keys;

import java.util.List;

import static limn.accessibility.Accessible.Role.BUTTON;
import static limn.accessibility.Accessible.Role.CHECK_BOX;
import static limn.accessibility.Accessible.Role.CHECK_MENU_ITEM;
import static limn.accessibility.Accessible.Role.CELL;
import static limn.accessibility.Accessible.Role.COMBO_BOX;
import static limn.accessibility.Accessible.Role.COLUMN_HEADER;
import static limn.accessibility.Accessible.Role.GROUP;
import static limn.accessibility.Accessible.Role.LIST;
import static limn.accessibility.Accessible.Role.LIST_ITEM;
import static limn.accessibility.Accessible.Role.MENU_ITEM;
import static limn.accessibility.Accessible.Role.SPIN_BUTTON;
import static limn.accessibility.Accessible.Role.SWITCH;
import static limn.accessibility.Accessible.Role.TAB;
import static limn.accessibility.Accessible.Role.TEXT_FIELD;
import static limn.accessibility.Accessible.Role.TREE_ITEM;
import static limn.accessibility.Accessible.State.CHECKED;
import static limn.accessibility.Accessible.State.ENABLED;
import static limn.accessibility.Accessible.State.EXPANDABLE;
import static limn.accessibility.Accessible.State.EXPANDED;
import static limn.accessibility.Accessible.State.HAS_POPUP;
import static limn.accessibility.Accessible.State.INVALID;
import static limn.accessibility.Accessible.State.REQUIRED;
import static limn.accessibility.Accessible.State.SELECTED;
import static limn.demo.a11y.AccessibilityGallery.Fact.cursor;
import static limn.demo.a11y.AccessibilityGallery.Fact.focused;
import static limn.demo.a11y.AccessibilityGallery.Fact.row;
import static limn.demo.a11y.AccessibilityGallery.Fact.shown;

/**
 * The steps each reader run drives on its gallery entry: what a person at the keyboard presses,
 * in order, what each press does to the widget, and what the published trees hold once it is
 * done. The guest recipes wait on the step lines the driver prints and label their snapshots with
 * these labels, so a step is renumbered only with the recipes that name it.
 *
 * <p>Every step changes what the entry publishes or announces something, and every step's facts
 * are true once it is done; {@code ReaderStepsTest} runs each script headlessly and fails on a
 * silent step or a false fact. Nothing here is a platform fact: the keys are the toolkit's own,
 * the command modifier is resolved on the machine that runs the step, and the facts are read off
 * the toolkit's own tree.
 */
public final class ReaderScripts {

    private ReaderScripts() {
    }

    /**
     * "Tree with branches that load". Steps 1 to 15 are the ones {@code --scene tree-reader} drove
     * on 2026-09-13, over the same first rows, so the recipes' "after step 14 RIGHT: Remote opened
     * and loaded" still reads true; 16 to 21 add the fetch that finds nothing and the folder that
     * was always empty. A row whose children are known carries their count in its
     * name ("Reports 2"); one never fetched, or fetched and found empty, carries none.
     */
    public static final ReaderScript TREE_LOADING = new ReaderScript("tree-loading", List.of(
            Step.press(Keys.DOWN, "lands on Documents")
                    .expecting(cursor(TREE_ITEM, "Documents 2").with(EXPANDED)),
            Step.press(Keys.DOWN, "moves to Reports")
                    .expecting(cursor(TREE_ITEM, "Reports 2").with(EXPANDED)),
            Step.press(Keys.LEFT, "closes Reports")
                    .expecting(cursor(TREE_ITEM, "Reports 2").with(EXPANDABLE).without(EXPANDED)),
            Step.press(Keys.RIGHT, "opens Reports again")
                    .expecting(cursor(TREE_ITEM, "Reports 2").with(EXPANDED)),
            Step.press(Keys.DOWN, "moves to the first report").expecting(cursor(TREE_ITEM,
                    "Q3 regional revenue and headcount, consolidated (final).pdf")),
            Step.press(Keys.DOWN, "moves to 2026.pdf")
                    .expecting(cursor(TREE_ITEM, "2026.pdf")),
            Step.press(Keys.DOWN, "moves to the meeting notes").expecting(cursor(TREE_ITEM,
                    "meeting notes from the Tuesday planning session.md")),
            Step.press(Keys.DOWN, "moves to Media, closed")
                    .expecting(cursor(TREE_ITEM, "Media 2").with(EXPANDABLE).without(EXPANDED)),
            Step.press(Keys.RIGHT, "opens Media")
                    .expecting(cursor(TREE_ITEM, "Media 2").with(EXPANDED)),
            Step.press(Keys.DOWN, "moves to clip.mp4")
                    .expecting(cursor(TREE_ITEM, "clip.mp4")),
            Step.press(Keys.LEFT, "climbs back to Media")
                    .expecting(cursor(TREE_ITEM, "Media 2").with(EXPANDED)),
            Step.press(Keys.LEFT, "closes Media")
                    .expecting(cursor(TREE_ITEM, "Media 2").without(EXPANDED)),
            Step.press(Keys.DOWN, "moves to Remote, whose children are not fetched")
                    .expecting(cursor(TREE_ITEM, "Remote").with(EXPANDABLE).without(EXPANDED)),
            Step.press(Keys.RIGHT, "opens Remote, busy while it fetches")
                    .expecting(cursor(TREE_ITEM, "Remote").with(EXPANDED)),
            Step.press(Keys.DOWN, "moves to index.json, fetched")
                    .expecting(cursor(TREE_ITEM, "index.json")),
            Step.press(Keys.LEFT, "climbs back to Remote")
                    .expecting(cursor(TREE_ITEM, "Remote").with(EXPANDED)),
            Step.press(Keys.LEFT, "closes Remote")
                    .expecting(cursor(TREE_ITEM, "Remote").without(EXPANDED)),
            Step.press(Keys.DOWN, "moves to Trash")
                    .expecting(cursor(TREE_ITEM, "Trash").with(EXPANDABLE).without(EXPANDED)),
            Step.press(Keys.RIGHT, "opens Trash, whose fetch finds nothing")
                    .expecting(cursor(TREE_ITEM, "Trash").with(EXPANDED)),
            Step.press(Keys.DOWN, "moves to Empty folder")
                    .expecting(cursor(TREE_ITEM, "Empty folder").without(EXPANDED)),
            Step.press(Keys.RIGHT, "opens Empty folder, empty from the start")
                    .expecting(cursor(TREE_ITEM, "Empty folder").with(EXPANDED))));

    /**
     * "Table with a header and rows": the table's reader recipe. The wheel away from the cursor row
     * the recipe ends with is a pointer gesture and not a step; a reader run does it by hand. In
     * MULTI a plain arrow selects the row it lands on, so the Space of step 9 takes the row step 1
     * selected back out of the selection.
     */
    public static final ReaderScript TABLE = new ReaderScript("table", List.of(
            Step.press(Keys.DOWN, "moves the focus row to Caucasus")
                    .expecting(cursor(CELL, "Caucasus"), row("Caucasus").with(SELECTED)),
            Step.chord(Keys.TAB, Keys.MOD_SHIFT, "moves into the header, on Range")
                    .expecting(cursor(COLUMN_HEADER, "Range")),
            Step.press(Keys.RIGHT, "moves the header cursor to Continent")
                    .expecting(cursor(COLUMN_HEADER, "Continent")),
            Step.press(Keys.SPACE, "sorts by Continent, ascending")
                    .expecting(cursor(COLUMN_HEADER, "Continent").described("Sorted ascending")),
            Step.press(Keys.TAB, "moves back to the rows, on Caucasus where the sort put it")
                    .expecting(cursor(CELL, "Caucasus").inRow("Caucasus")),
            Step.press(Keys.RIGHT, "moves to Caucasus's continent")
                    .expecting(cursor(CELL, "Europe").inRow("Caucasus")),
            Step.press(Keys.RIGHT, "moves to its summit")
                    .expecting(cursor(CELL, "5,642").inRow("Caucasus")),
            Step.press(Keys.RIGHT, "moves to its Visited switch")
                    .expecting(cursor(SWITCH, "Visited").inRow("Caucasus")),
            Step.press(Keys.SPACE, "takes Caucasus out of the selection")
                    .expecting(cursor(SWITCH, "Visited").inRow("Caucasus"),
                            row("Caucasus").without(SELECTED)),
            Step.press(Keys.DOWN, "moves the focus row to Pyrenees, in the Visited column")
                    .expecting(cursor(SWITCH, "Visited").inRow("Pyrenees")),
            Step.chord(Keys.DOWN, Keys.MOD_SHIFT, "extends the selection from the anchor to Urals")
                    .expecting(cursor(SWITCH, "Visited").inRow("Urals"),
                            row("Pyrenees").with(SELECTED), row("Urals").with(SELECTED)),
            Step.press(Keys.END, "moves to the last row, Andes")
                    .expecting(cursor(SWITCH, "Visited").inRow("Andes")),
            Step.chord(Keys.A, Step.COMMAND, "selects every row")
                    .expecting(row("Andes").with(SELECTED), row("Urals").with(SELECTED))));

    /**
     * "Table with nothing to show": what a table with no rows shows. The run starts on the table,
     * which a reader hears described by its message; Tab reaches the button under the message,
     * which is not a row, and Shift+Tab comes back to the table. Reaching the button by the
     * reader's own navigation (browse mode, VO+Right, flat review) is the recipe's, not a step's.
     */
    public static final ReaderScript EMPTY_TABLE = new ReaderScript("empty-table", List.of(
            Step.press(Keys.TAB, "moves to Clear filter, under the table's message")
                    .expecting(focused(BUTTON, "Clear filter")),
            Step.chord(Keys.TAB, Keys.MOD_SHIFT, "moves back to the table, described by its message")
                    .expecting(focused(limn.accessibility.Accessible.Role.TABLE, "Orders")
                            .described("No orders match the filter"))));

    /**
     * "Popover, driven": the Filter button opens the popover in a window of its own where the
     * platform allows, the keyboard in its field; a letter typed there, Tab to the check box and
     * Space on it, Tab back round to the field, and Escape closes it and gives the keyboard back to
     * the button.
     */
    public static final ReaderScript POPOVER = new ReaderScript("popover", List.of(
            Step.press(Keys.SPACE, "opens the popover, the keyboard in its field")
                    .expecting(shown(GROUP, "Filter orders"),
                            focused(TEXT_FIELD, "Customer contains")),
            Step.type('k', "types a letter into the field")
                    .expecting(focused(TEXT_FIELD, "Customer contains")),
            Step.press(Keys.TAB, "moves to the check box")
                    .expecting(focused(CHECK_BOX, "Overdue only").without(CHECKED)),
            Step.press(Keys.SPACE, "checks it")
                    .expecting(focused(CHECK_BOX, "Overdue only").with(CHECKED)),
            Step.press(Keys.TAB, "goes round to the field, inside the popover")
                    .expecting(focused(TEXT_FIELD, "Customer contains")),
            Step.press(Keys.ESCAPE, "closes the popover, the keyboard back on Filter")
                    .expecting(focused(BUTTON, "Filter"))));

    /**
     * "List view, several selected": a list in {@code MULTI}, starting with Atlas selected and
     * the cursor on it. As in the table, a plain arrow selects the row it lands on and nothing
     * else; Shift grows a range from the anchor; Space toggles the cursor row and leaves the cursor
     * where it is, which is the one state a reader must tell apart from SINGLE: standing on a row
     * that is not selected.
     */
    public static final ReaderScript LIST_MULTI = new ReaderScript("list-multi", List.of(
            Step.press(Keys.DOWN, "moves to Carpathians, which alone is selected")
                    .expecting(cursor(LIST_ITEM, "Carpathians").with(SELECTED),
                            shown(LIST_ITEM, "Atlas").without(SELECTED)),
            Step.chord(Keys.DOWN, Keys.MOD_SHIFT, "extends the selection to Caucasus")
                    .expecting(cursor(LIST_ITEM, "Caucasus").with(SELECTED),
                            shown(LIST_ITEM, "Carpathians").with(SELECTED)),
            Step.chord(Keys.DOWN, Keys.MOD_SHIFT, "extends the selection to Himalayas")
                    .expecting(cursor(LIST_ITEM, "Himalayas").with(SELECTED),
                            shown(LIST_ITEM, "Carpathians").with(SELECTED),
                            shown(LIST_ITEM, "Caucasus").with(SELECTED)),
            Step.press(Keys.SPACE, "takes Himalayas out and keeps the cursor on it")
                    .expecting(cursor(LIST_ITEM, "Himalayas").without(SELECTED),
                            shown(LIST_ITEM, "Caucasus").with(SELECTED)),
            Step.press(Keys.SPACE, "puts Himalayas back")
                    .expecting(cursor(LIST_ITEM, "Himalayas").with(SELECTED)),
            Step.press(Keys.END, "moves to Zagros, which alone is selected")
                    .expecting(cursor(LIST_ITEM, "Zagros").with(SELECTED),
                            shown(LIST_ITEM, "Himalayas").without(SELECTED)),
            Step.chord(Keys.A, Step.COMMAND, "selects every row")
                    .expecting(cursor(LIST_ITEM, "Zagros").with(SELECTED),
                            shown(LIST_ITEM, "Alps").with(SELECTED)),
            Step.press(Keys.HOME, "moves to Alps, which alone is selected")
                    .expecting(cursor(LIST_ITEM, "Alps").with(SELECTED),
                            shown(LIST_ITEM, "Zagros").without(SELECTED))));

    /**
     * "Combo box, driven": the combo's list opened from the keyboard, walked, committed and opened
     * again to be dismissed. While the list is down the keyboard stays on the field and the reader
     * follows the highlighted option; Enter commits it and closes the list, Escape closes it and
     * changes nothing.
     */
    public static final ReaderScript COMBO = new ReaderScript("combo", List.of(
            Step.press(Keys.DOWN, "opens the list on Andes")
                    .expecting(shown(COMBO_BOX, "Mountain ranges").with(EXPANDED),
                            cursor(LIST_ITEM, "Andes").with(SELECTED)),
            Step.press(Keys.DOWN, "moves to Atlas")
                    .expecting(cursor(LIST_ITEM, "Atlas")),
            Step.press(Keys.DOWN, "moves to Carpathians")
                    .expecting(cursor(LIST_ITEM, "Carpathians")),
            Step.press(Keys.UP, "moves back to Atlas")
                    .expecting(cursor(LIST_ITEM, "Atlas")),
            Step.press(Keys.ENTER, "picks Atlas and closes the list")
                    .expecting(cursor(COMBO_BOX, "Mountain ranges").valued("Atlas")
                            .without(EXPANDED)),
            Step.press(Keys.DOWN, "opens the list again, on Atlas")
                    .expecting(shown(COMBO_BOX, "Mountain ranges").with(EXPANDED),
                            cursor(LIST_ITEM, "Atlas").with(SELECTED)),
            Step.press(Keys.ESCAPE, "closes the list and keeps Atlas")
                    .expecting(cursor(COMBO_BOX, "Mountain ranges").valued("Atlas")
                            .without(EXPANDED))));

    /**
     * "Fields, required and invalid": the run starts on the empty email, which is required and
     * described by its helper; Tab moves to the postal code, required and invalid, described by
     * its message; the fifth digit typed fixes it, and the description is the helper again. The
     * last two steps leave the postal code and come back, because a reader says a field's states
     * when it arrives there and not when one of them goes: that the field is no longer invalid is
     * heard only on the way back.
     */
    public static final ReaderScript FIELD_STATES = new ReaderScript("field-states", List.of(
            Step.press(Keys.TAB, "moves to the postal code, which holds an error")
                    .expecting(focused(TEXT_FIELD, "Postal code").with(REQUIRED, INVALID)
                            .described("Five digits are needed, and 4 are typed")),
            Step.press(Keys.END, "puts the caret after the four digits")
                    .expecting(focused(TEXT_FIELD, "Postal code").with(INVALID)),
            Step.type('5', "types the fifth digit, and the error is gone")
                    .expecting(focused(TEXT_FIELD, "Postal code").with(REQUIRED).without(INVALID)
                            .described("Five digits")),
            Step.chord(Keys.TAB, Keys.MOD_SHIFT, "moves back to the email")
                    .expecting(focused(TEXT_FIELD, "Email").with(REQUIRED).without(INVALID)
                            .described("The receipt goes here")),
            Step.press(Keys.TAB, "moves to the postal code again, required and no longer invalid")
                    .expecting(focused(TEXT_FIELD, "Postal code").with(REQUIRED).without(INVALID)
                            .described("Five digits"))));

    /**
     * "Combo box, editable": the field's text selected whole and typed over, the list filtering
     * as it goes with its first row the cursor, an arrow down it, Enter picking, and the field
     * holding the pick. The keyboard stays in the field, which a reader stands on as a text field
     * while the list's highlighted option is its cursor.
     */
    public static final ReaderScript COMBO_EDITABLE = new ReaderScript("combo-editable", List.of(
            Step.chord(Keys.A, Step.COMMAND, "selects the field's text")
                    .expecting(focused(TEXT_FIELD, "Mountain ranges")),
            Step.type('a', "types a over it, and the list opens on Alps")
                    .expecting(shown(COMBO_BOX, null).with(EXPANDED),
                            cursor(LIST_ITEM, "Alps")),
            Step.type('t', "types t, and the list narrows to Atlas and Carpathians")
                    .expecting(cursor(LIST_ITEM, "Atlas")),
            Step.press(Keys.DOWN, "moves to Carpathians")
                    .expecting(cursor(LIST_ITEM, "Carpathians")),
            Step.press(Keys.ENTER, "picks Carpathians, which the field now holds")
                    .expecting(focused(TEXT_FIELD, "Mountain ranges"),
                            shown(COMBO_BOX, null).valued("Carpathians").without(EXPANDED))));

    /**
     * "Combo box, many": the list of a combo holding Andes and Carpathians opened on the first of
     * them, the cursor walked apart from the selection, Space toggling the row it is on with the
     * list left down, and Escape closing it on the field whose value is the count and the names.
     */
    public static final ReaderScript COMBO_MANY = new ReaderScript("combo-many", List.of(
            Step.press(Keys.DOWN, "opens the list on Andes, which is selected")
                    .expecting(shown(COMBO_BOX, "Mountain ranges").with(EXPANDED),
                            cursor(LIST_ITEM, "Andes").with(SELECTED)),
            Step.press(Keys.DOWN, "moves to Atlas, which is not")
                    .expecting(cursor(LIST_ITEM, "Atlas").without(SELECTED)),
            Step.press(Keys.SPACE, "selects Atlas and leaves the list down")
                    .expecting(cursor(LIST_ITEM, "Atlas").with(SELECTED),
                            shown(COMBO_BOX, "Mountain ranges").with(EXPANDED)),
            Step.press(Keys.DOWN, "moves to Carpathians, which is selected")
                    .expecting(cursor(LIST_ITEM, "Carpathians").with(SELECTED)),
            Step.press(Keys.SPACE, "takes Carpathians out")
                    .expecting(cursor(LIST_ITEM, "Carpathians").without(SELECTED)),
            Step.press(Keys.ESCAPE, "closes the list on the field that holds Andes and Atlas")
                    .expecting(cursor(COMBO_BOX, "Mountain ranges")
                            .valued("2 selected: Andes, Atlas").without(EXPANDED))));

    /**
     * "Combo box, many, editable": two letters typed to find Atlas, Enter toggling it with the list
     * left down and the text gone, and Escape closing the list; the field, where the keyboard stays,
     * tells the selection as its description.
     */
    public static final ReaderScript COMBO_MANY_EDITABLE = new ReaderScript("combo-many-editable",
            List.of(
            Step.type('a', "types a, and the list opens on Alps")
                    .expecting(shown(COMBO_BOX, null).with(EXPANDED), cursor(LIST_ITEM, "Alps")),
            Step.type('t', "types t, and the list narrows to Atlas and Carpathians")
                    .expecting(cursor(LIST_ITEM, "Atlas").without(SELECTED)),
            Step.press(Keys.ENTER, "selects Atlas, empties the text, and leaves the list down")
                    .expecting(cursor(LIST_ITEM, "Atlas").with(SELECTED),
                            shown(COMBO_BOX, null).with(EXPANDED)),
            Step.press(Keys.ESCAPE, "closes the list on the field, which tells what it holds")
                    .expecting(focused(TEXT_FIELD, "Mountain ranges").described("1 selected: Atlas"),
                            shown(COMBO_BOX, null).without(EXPANDED))));

    /**
     * "Menu bar, driven": F10 from a text field into the bar, a menu opened and walked past its
     * separator, the neighbour opened with an arrow, and both ways out. A menu drawn in a window of
     * its own holds the OS keyboard while it is open, which a combo's list does not, so this is
     * the run that hears whether a reader follows it there (2026-09-29).
     */
    public static final ReaderScript MENU_BAR = new ReaderScript("menu-bar", List.of(
            Step.press(Keys.F10, "moves the keyboard to the menu bar, on File")
                    .expecting(cursor(MENU_ITEM, "File").without(EXPANDED)),
            Step.press(Keys.DOWN, "opens File on New")
                    .expecting(shown(MENU_ITEM, "File").with(EXPANDED), cursor(MENU_ITEM, "New")),
            Step.press(Keys.DOWN, "moves to Open…")
                    .expecting(cursor(MENU_ITEM, "Open…")),
            Step.press(Keys.DOWN, "skips the separator to Quit")
                    .expecting(cursor(MENU_ITEM, "Quit")),
            Step.press(Keys.RIGHT, "closes File and opens View on Status bar, checked")
                    .expecting(shown(MENU_ITEM, "View").with(EXPANDED),
                            cursor(CHECK_MENU_ITEM, "Status bar").with(CHECKED)),
            Step.press(Keys.ESCAPE, "closes View and stays on it in the bar")
                    .expecting(cursor(MENU_ITEM, "View").without(EXPANDED)),
            Step.press(Keys.ESCAPE, "leaves the bar for Notes")
                    .expecting(focused(TEXT_FIELD, "Notes"))));

    /**
     * "Context menu, driven": the keyboard's request for a context menu (Shift+F10) on a button,
     * walked down to its submenu over a disabled row the arrows stop on, the submenu opened and
     * closed with the arrows, and the menu dismissed back to the button. The same window-of-its-own question as {@link #MENU_BAR}, for
     * the menu a pointer or the Menu key raises.
     */
    public static final ReaderScript CONTEXT_MENU = new ReaderScript("context-menu", List.of(
            Step.chord(Keys.F10, Keys.MOD_SHIFT, "opens the context menu on Cut")
                    .expecting(cursor(MENU_ITEM, "Cut")),
            Step.press(Keys.DOWN, "moves to Copy")
                    .expecting(cursor(MENU_ITEM, "Copy")),
            Step.press(Keys.DOWN, "moves to Paste, which is disabled, and stops on it")
                    .expecting(cursor(MENU_ITEM, "Paste").without(ENABLED)),
            Step.press(Keys.DOWN, "skips the separator to Transform, which has a submenu")
                    .expecting(cursor(MENU_ITEM, "Transform").without(EXPANDED)),
            Step.press(Keys.RIGHT, "opens Transform on Upper case")
                    .expecting(shown(MENU_ITEM, "Transform").with(EXPANDED),
                            cursor(MENU_ITEM, "Upper case")),
            Step.press(Keys.LEFT, "closes Transform and stays on it")
                    .expecting(cursor(MENU_ITEM, "Transform").without(EXPANDED)),
            Step.press(Keys.ESCAPE, "closes the menu, the keyboard back on Draft")
                    .expecting(focused(BUTTON, "Draft"))));

    /**
     * "Announcements": the application speaking. Nothing else in the gallery calls
     * {@code Scene#announce}, so this is the only script that can put a bridge's announcement path
     * in front of a reader. Both politeness levels are pressed, because the three platforms map
     * them to different values.
     *
     * <p>Every step's fact is only where the cursor stands, and that is the point: a press that
     * announces changes nothing in any tree, so {@code ReaderStepsTest}'s "changed something"
     * rule is satisfied by the announcement alone, and a scene that stopped announcing would fail
     * it as a silent step.
     */
    public static final ReaderScript ANNOUNCEMENT = new ReaderScript("announcement", List.of(
            Step.press(Keys.SPACE, "presses Save, which announces \"Saved\" politely")
                    .expecting(cursor(BUTTON, "Save")),
            Step.press(Keys.TAB, "moves to Stop")
                    .expecting(cursor(BUTTON, "Stop")),
            Step.press(Keys.SPACE, "presses Stop, which announces assertively and cuts in")
                    .expecting(cursor(BUTTON, "Stop"))));

    /**
     * "Calendar grid": September 2026 with the 15th selected, days before the 2nd refused, Sundays
     * refused and the 21st marked (the cursor stops on a refused day and says so).
     * The climb to the months lands the cursor on the month on show, so step 12 names it like
     * every other step (fixed 2026-09-15; it used to say only that the months were
     * shown, because no month was published as the cursor at all).
     *
     * <p>The last five steps climb to the years and page a block of them, there and back, so a
     * reader is heard over the one move that puts twenty-four other years where twenty-four were:
     * what it must say is the row and the year the cursor is on now, and never a year of the
     * block left behind. They come after the pick so the steps before them keep their numbers,
     * which the recipes that read the tree at a step go by.
     */
    public static final ReaderScript CALENDAR = new ReaderScript("calendar", List.of(
            Step.press(Keys.RIGHT, "moves to the 16th")
                    .expecting(cursor(CELL, "September 16, 2026")),
            Step.press(Keys.DOWN, "moves to the 23rd")
                    .expecting(cursor(CELL, "September 23, 2026")),
            Step.press(Keys.LEFT, "moves to the 22nd")
                    .expecting(cursor(CELL, "September 22, 2026")),
            Step.press(Keys.LEFT, "moves to the 21st, marked")
                    .expecting(cursor(CELL, "September 21, 2026, holiday")),
            Step.press(Keys.LEFT, "moves to Sunday the 20th, refused")
                    .expecting(cursor(CELL, "September 20, 2026").without(ENABLED)),
            Step.press(Keys.END, "moves to Saturday the 26th, the last day of the week")
                    .expecting(cursor(CELL, "September 26, 2026").with(ENABLED)),
            Step.press(Keys.HOME, "moves back to Sunday the 20th, the first day of the week")
                    .expecting(cursor(CELL, "September 20, 2026").without(ENABLED)),
            Step.press(Keys.PAGE_DOWN, "pages to October the 20th")
                    .expecting(cursor(CELL, "October 20, 2026")),
            Step.press(Keys.PAGE_UP, "pages back to September the 20th")
                    .expecting(cursor(CELL, "September 20, 2026")),
            Step.chord(Keys.PAGE_DOWN, Keys.MOD_SHIFT, "pages a year ahead")
                    .expecting(cursor(CELL, "September 20, 2027")),
            Step.chord(Keys.PAGE_UP, Keys.MOD_SHIFT, "pages a year back")
                    .expecting(cursor(CELL, "September 20, 2026")),
            Step.chord(Keys.UP, Step.COMMAND, "climbs to the months")
                    .expecting(cursor(CELL, "Sep, on show")),
            Step.press(Keys.RIGHT, "moves to the next month")
                    .expecting(cursor(CELL, "Oct")),
            Step.press(Keys.ENTER, "descends into that month's days")
                    .expecting(cursor(CELL, "October 1, 2026").without(SELECTED)),
            Step.press(Keys.ENTER, "picks the day under the cursor")
                    .expecting(cursor(CELL, "October 1, 2026").with(SELECTED)),
            Step.chord(Keys.UP, Step.COMMAND, "climbs to the months again")
                    .expecting(cursor(CELL, "Oct, on show")),
            Step.chord(Keys.UP, Step.COMMAND, "climbs to the years")
                    .expecting(cursor(CELL, "2026, on show")),
            Step.press(Keys.PAGE_DOWN, "pages a block of years ahead")
                    .expecting(cursor(CELL, "2050, on show")),
            Step.press(Keys.RIGHT, "moves to the next year of that block")
                    .expecting(cursor(CELL, "2051")),
            Step.press(Keys.PAGE_UP, "pages the block back")
                    .expecting(cursor(CELL, "2027"))));

    /**
     * "Date field, segmented": the date's segments, typing into one, clearing one, then the clock
     * field and the empty field. The English segments run month, day, year and the clock ends on
     * its half of the day; pt-BR's run day, month, year and end on the minute, which the labels are
     * worded to fit.
     */
    public static final ReaderScript DATE_FIELD = new ReaderScript("date-field", List.of(
            Step.press(Keys.RIGHT, "moves to the second segment")
                    .expecting(cursor(SPIN_BUTTON, "Day")),
            Step.press(Keys.RIGHT, "moves to the third segment")
                    .expecting(cursor(SPIN_BUTTON, "Year")),
            Step.press(Keys.HOME, "moves to the first segment")
                    .expecting(cursor(SPIN_BUTTON, "Month")),
            Step.press(Keys.END, "moves to the last segment")
                    .expecting(cursor(SPIN_BUTTON, "Year")),
            Step.press(Keys.UP, "steps the last segment up")
                    .expecting(cursor(SPIN_BUTTON, "Year").valued("2027")),
            Step.press(Keys.DOWN, "steps it back down")
                    .expecting(cursor(SPIN_BUTTON, "Year").valued("2026")),
            Step.press(Keys.HOME, "moves to the first segment")
                    .expecting(cursor(SPIN_BUTTON, "Month").valued("9")),
            Step.type('1', "types a first digit")
                    .expecting(cursor(SPIN_BUTTON, "Month").valued("1")),
            Step.type('1', "types a second digit and rolls on to the next segment")
                    .expecting(cursor(SPIN_BUTTON, "Day"), shown(SPIN_BUTTON, "Month").valued("11")),
            Step.press(Keys.DELETE, "clears the segment")
                    .expecting(cursor(SPIN_BUTTON, "Day").valued("empty")),
            Step.press(Keys.TAB, "moves to the appointment field")
                    .expecting(focused(GROUP, "Appointment"), cursor(SPIN_BUTTON, "Month")),
            Step.press(Keys.END, "moves to its last segment")
                    .expecting(focused(GROUP, "Appointment"),
                            cursor(SPIN_BUTTON, "Before or after noon").valued("PM")),
            Step.press(Keys.UP, "steps the clock")
                    .expecting(cursor(SPIN_BUTTON, "Before or after noon").valued("AM")),
            Step.press(Keys.TAB, "moves to the empty due date")
                    .expecting(focused(GROUP, "Due date"),
                            cursor(SPIN_BUTTON, "Month").valued("empty")),
            Step.press(Keys.UP, "fills the empty segment from today")
                    .expecting(focused(GROUP, "Due date"),
                            cursor(SPIN_BUTTON, "Month").valued("9"))));

    /**
     * "Date picker, closed": the single picker opens its calendar (a window of its own by
     * default, in the scene under {@code --presentation in-scene}), walks and picks, climbs to the
     * months and backs out one level at a time, then Tab leaves for the period. The keyboard stays
     * in the field natively and moves into the popup in the scene, so the facts name where the
     * reader stands and whether the field says it is open, which both presentations share; step
     * 7 names the month the climb lands on, as every other step names where the cursor is
     * (fixed 2026-09-15).
     */
    public static final ReaderScript DATE_PICKER = new ReaderScript("date-picker", List.of(
            Step.chord(Keys.DOWN, Keys.MOD_ALT, "opens the calendar")
                    .expecting(shown(GROUP, "Delivery date").with(EXPANDED),
                            cursor(CELL, "September 9, 2026, today").with(SELECTED)),
            Step.press(Keys.RIGHT, "moves the calendar cursor a day")
                    .expecting(cursor(CELL, "September 10, 2026")),
            Step.press(Keys.DOWN, "moves it a week")
                    .expecting(cursor(CELL, "September 17, 2026")),
            Step.press(Keys.PAGE_DOWN, "pages to October")
                    .expecting(cursor(CELL, "October 17, 2026")),
            Step.press(Keys.ENTER, "picks the day and closes")
                    .expecting(shown(GROUP, "Delivery date").without(EXPANDED),
                            cursor(SPIN_BUTTON, "Month").valued("10")),
            Step.chord(Keys.DOWN, Keys.MOD_ALT, "opens the calendar again")
                    .expecting(shown(GROUP, "Delivery date").with(EXPANDED),
                            cursor(CELL, "October 17, 2026").with(SELECTED)),
            Step.chord(Keys.UP, Step.COMMAND, "climbs to the months")
                    .expecting(cursor(CELL, "Oct, on show")),
            Step.press(Keys.ESCAPE, "backs out to the days")
                    .expecting(cursor(CELL, "October 17, 2026").with(SELECTED)),
            Step.press(Keys.ESCAPE, "closes the calendar")
                    .expecting(shown(GROUP, "Delivery date").without(EXPANDED),
                            cursor(SPIN_BUTTON, "Month").valued("10")),
            Step.press(Keys.TAB, "moves to the Open calendar button")
                    .expecting(cursor(BUTTON, "Open calendar")),
            Step.press(Keys.TAB, "moves to the period's start date")
                    .expecting(cursor(SPIN_BUTTON, "Month").valued("9"))));

    /**
     * "Tab list": the list of every tab, opened from the focused tab with Alt+Down,
     * walked, a tab closed from it with the list staying, the last chosen, and the list opened
     * again to be dismissed. The keyboard stays on the tab while the list's row under its cursor
     * is where the reader stands, as with a combo's list.
     */
    public static final ReaderScript TAB_LIST = new ReaderScript("tab-list", List.of(
            Step.chord(Keys.DOWN, Keys.MOD_ALT, "opens the list on 2026-01.csv")
                    .expecting(shown(BUTTON, "All tabs").with(EXPANDED),
                            cursor(LIST_ITEM, "2026-01.csv").with(SELECTED)),
            Step.press(Keys.DOWN, "moves to 2026-02.csv")
                    .expecting(cursor(LIST_ITEM, "2026-02.csv")),
            Step.press(Keys.DELETE, "closes 2026-02.csv and the list stays, on 2026-03.csv")
                    .expecting(shown(BUTTON, "All tabs").with(EXPANDED),
                            cursor(LIST_ITEM, "2026-03.csv")),
            Step.press(Keys.END, "moves to the last tab, 2026-08.csv")
                    .expecting(cursor(LIST_ITEM, "2026-08.csv")),
            Step.press(Keys.ENTER, "chooses 2026-08.csv and closes the list")
                    .expecting(shown(BUTTON, "All tabs").without(EXPANDED),
                            cursor(TAB, "2026-08.csv").with(SELECTED)),
            Step.chord(Keys.DOWN, Keys.MOD_ALT, "opens the list again, on 2026-08.csv")
                    .expecting(shown(BUTTON, "All tabs").with(EXPANDED),
                            cursor(LIST_ITEM, "2026-08.csv").with(SELECTED)),
            Step.press(Keys.ESCAPE, "closes the list and keeps 2026-08.csv")
                    .expecting(shown(BUTTON, "All tabs").without(EXPANDED),
                            cursor(TAB, "2026-08.csv").with(SELECTED))));

    /**
     * "Tool bar, too narrow": five commands in a box that holds two, so the other three are in the
     * "More" menu. Tab reaches the button after the two that stayed; Space opens its menu, which is
     * walked to its last command and back, one is chosen, which presses its button as a
     * click does and is heard through what that button announces, and the menu is opened again to
     * be dismissed with Escape, the keyboard back on the button both times.
     */
    public static final ReaderScript TOOL_BAR = new ReaderScript("tool-bar", List.of(
            Step.press(Keys.TAB, "moves to Open")
                    .expecting(focused(BUTTON, "Open")),
            Step.press(Keys.TAB, "moves to More, which holds the three commands that did not fit")
                    .expecting(focused(BUTTON, "More").with(HAS_POPUP).without(EXPANDED)),
            Step.press(Keys.SPACE, "opens its menu on Export as a document")
                    .expecting(shown(BUTTON, "More").with(EXPANDED),
                            cursor(MENU_ITEM, "Export as a document")),
            Step.press(Keys.DOWN, "moves to Print every page")
                    .expecting(cursor(MENU_ITEM, "Print every page")),
            Step.press(Keys.DOWN, "moves to Share with the team, the last")
                    .expecting(cursor(MENU_ITEM, "Share with the team")),
            Step.press(Keys.UP, "moves back to Print every page")
                    .expecting(cursor(MENU_ITEM, "Print every page")),
            Step.press(Keys.ENTER, "chooses it, which announces \"Sent to the printer\", and the "
                    + "keyboard is back on More")
                    .expecting(focused(BUTTON, "More").without(EXPANDED)),
            Step.press(Keys.SPACE, "opens the menu again")
                    .expecting(shown(BUTTON, "More").with(EXPANDED),
                            cursor(MENU_ITEM, "Export as a document")),
            Step.press(Keys.ESCAPE, "closes it, the keyboard back on More")
                    .expecting(focused(BUTTON, "More").without(EXPANDED))));

    /**
     * "Tool bar that gets room": four commands in a bar held to a width that keeps two, so the
     * other two are in the "More" menu, and the first of those lifts the limit. Tab reaches the
     * button and Space opens its menu; Enter chooses the command, the menu gives the keyboard back
     * to the button, and the bar, now wide enough for every command, takes the button away. The
     * keyboard goes to the first of the two commands that were behind the button, which stands
     * where it was, and Tab walks on to the other.
     */
    public static final ReaderScript TOOL_BAR_ROOM = new ReaderScript("tool-bar-room", List.of(
            Step.press(Keys.TAB, "moves to Open")
                    .expecting(focused(BUTTON, "Open")),
            Step.press(Keys.TAB, "moves to More, which holds the two commands that did not fit")
                    .expecting(focused(BUTTON, "More").with(HAS_POPUP).without(EXPANDED)),
            Step.press(Keys.SPACE, "opens its menu on Show every command")
                    .expecting(shown(BUTTON, "More").with(EXPANDED),
                            cursor(MENU_ITEM, "Show every command")),
            Step.press(Keys.ENTER, "chooses it: every command fits, More goes, and the keyboard "
                    + "is on Show every command, now in the bar where More was")
                    .expecting(focused(BUTTON, "Show every command")),
            Step.press(Keys.TAB, "moves to Export as a document, the other that came back")
                    .expecting(focused(BUTTON, "Export as a document"))));

    /**
     * "Selection bar over a list": a list in {@code MULTI} with Atlas selected, so the bar is
     * shown and named "1 selected". Shift+Down grows the selection twice, each change of the count
     * announced politely; Shift+Tab walks into the bar from its end, where a reader says the bar's
     * name, the count, before the action; and the clear button empties the selection, which takes
     * the bar away and gives the keyboard to the list.
     */
    public static final ReaderScript SELECTION_BAR = new ReaderScript("selection-bar", List.of(
            Step.chord(Keys.DOWN, Keys.MOD_SHIFT, "adds Carpathians, and the bar announces two selected")
                    .expecting(cursor(LIST_ITEM, "Carpathians").with(SELECTED),
                            shown(limn.accessibility.Accessible.Role.TOOL_BAR, "2 selected")),
            Step.chord(Keys.DOWN, Keys.MOD_SHIFT, "adds Caucasus, and the bar announces three selected")
                    .expecting(cursor(LIST_ITEM, "Caucasus").with(SELECTED),
                            shown(limn.accessibility.Accessible.Role.TOOL_BAR, "3 selected")),
            Step.chord(Keys.TAB, Keys.MOD_SHIFT, "moves into the bar, on Archive")
                    .expecting(focused(BUTTON, "Archive")),
            Step.chord(Keys.TAB, Keys.MOD_SHIFT, "moves to Export")
                    .expecting(focused(BUTTON, "Export")),
            Step.chord(Keys.TAB, Keys.MOD_SHIFT, "moves to Select all")
                    .expecting(focused(BUTTON, "Select all")),
            Step.chord(Keys.TAB, Keys.MOD_SHIFT, "moves to Clear selection, the bar's first")
                    .expecting(focused(BUTTON, "Clear selection")),
            Step.press(Keys.SPACE, "clears the selection: the bar goes and the keyboard is on the list")
                    .expecting(focused(LIST, "Mountain ranges"))));

    /**
     * "Breadcrumbs, too narrow": five levels in a box that holds the first, the "…" and the
     * current one. Tab reaches the "…", described by the three levels it hides; Space opens its
     * menu, which is walked and dismissed back to the button, then opened again and its first
     * level chosen, which the entry navigates to: the two levels left fit, so the "…" goes and
     * gives the keyboard to the level standing where it was. The current level takes no keyboard,
     * so its description is reached by the reader's own navigation, which is the recipe's and not
     * a step's.
     */
    public static final ReaderScript BREADCRUMBS = new ReaderScript("breadcrumbs", List.of(
            Step.press(Keys.TAB, "moves to Show hidden levels, described by the three it hides")
                    .expecting(focused(BUTTON, "Show hidden levels").with(HAS_POPUP).without(EXPANDED)
                            .described("Northern region, Open orders, Deliveries in September 2026")),
            Step.press(Keys.SPACE, "opens its menu on Northern region")
                    .expecting(shown(BUTTON, "Show hidden levels").with(EXPANDED),
                            cursor(MENU_ITEM, "Northern region")),
            Step.press(Keys.DOWN, "moves to Open orders")
                    .expecting(cursor(MENU_ITEM, "Open orders")),
            Step.press(Keys.ESCAPE, "closes the menu, the keyboard back on the button")
                    .expecting(focused(BUTTON, "Show hidden levels").without(EXPANDED)),
            Step.press(Keys.SPACE, "opens it again, on Northern region")
                    .expecting(shown(BUTTON, "Show hidden levels").with(EXPANDED),
                            cursor(MENU_ITEM, "Northern region")),
            Step.press(Keys.ENTER, "goes to Northern region, the current page now: both levels fit, "
                    + "the button is gone and the keyboard is on Clients, where it stood")
                    .expecting(focused(BUTTON, "Clients"),
                            shown(limn.accessibility.Accessible.Role.LABEL, "Northern region")
                                    .described("Current page"))));
}
