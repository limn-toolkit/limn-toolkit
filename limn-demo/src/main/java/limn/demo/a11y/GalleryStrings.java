package limn.demo.a11y;

import limn.i18n.I18n;
import limn.i18n.I18nString;
import limn.i18n.PropertyBundle;

import java.util.List;
import java.util.Map;

/**
 * Every word a screen reader speaks in a gallery entry a reader run drives, in the run's language.
 *
 * <p>A reader pass is monolingual or it is not a pass: the driver pins pt-BR, the guests' reader
 * language, and everything the toolkit says — a spin button's "Dia", a day cell's
 * "21 de setembro de 2026", the tree's "Carregando…" — already follows it, because those strings
 * are the toolkit's own and ship in 21 locales. What did not follow it was the gallery's own
 * English: the caption bound to a field, the name of a switch in a table cell, the mark on a
 * calendar day, and the two sentences the {@code Announcements} entry speaks straight through from
 * the application. A pt-BR run heard "Due date" in the middle of a Portuguese sentence.
 *
 * <p>So the entries a run drives take their captions, labels and marks from here, and the run's
 * language chooses between the English each constant carries and the {@code /i18n/gallery} bundle
 * beside it. Two languages, not twenty-one: the catalogue exists for the reader passes, which run
 * in pt-BR, and for the English every test and every site capture is taken in. {@code ShowcaseStrings}
 * is the shape it follows — one domain, registered where its constants are. A run asked for a third
 * language ({@code --locale fr}) hears the toolkit in it and these words in English, which is what
 * a bundle with no file for a language always does; the decision names two.
 *
 * <p><b>What is deliberately not here: the entries' data.</b> The table's mountain ranges and
 * continents, and the tree's folder and file names, stay as they are in every language, because a
 * reader script identifies a row by the name of its first cell in <em>both</em> languages
 * ({@code AccessibilityGallery.Fact}: "a run in another language compares the roles, the states and
 * the rows, whose first cell holds data no language translates"). Translating a record would break
 * every pt-BR step that names a row, and an application's records are not the toolkit's words
 * anyway. {@code ReaderEntryLanguageTest} holds exactly that line: everything a reader entry
 * publishes in both languages at once is the data it declares, and nothing else.
 *
 * <p>The entries no reader run drives keep their plain English: nothing reads them aloud, and the
 * completeness invariants and transcript goldens they exist for are taken in English.
 */
public final class GalleryStrings {

    static {
        I18n.addBundle(PropertyBundle.family("/i18n/gallery"));
    }

    // ------------------------------------------------- the entries' names, as the picker lists them

    /** "Table with a header and rows". */
    public static final I18nString ENTRY_TABLE =
            new I18nString("gallery.entry.table", "Table with a header and rows");
    /** "Tree with branches that load". */
    public static final I18nString ENTRY_TREE_LOADING =
            new I18nString("gallery.entry.treeLoading", "Tree with branches that load");
    /** "Announcements". */
    public static final I18nString ENTRY_ANNOUNCEMENTS =
            new I18nString("gallery.entry.announcements", "Announcements");
    /** "Calendar grid". */
    public static final I18nString ENTRY_CALENDAR =
            new I18nString("gallery.entry.calendar", "Calendar grid");
    /** "Date field, segmented". */
    public static final I18nString ENTRY_DATE_FIELD =
            new I18nString("gallery.entry.dateField", "Date field, segmented");
    /** "Date picker, closed". */
    public static final I18nString ENTRY_DATE_PICKER_CLOSED =
            new I18nString("gallery.entry.datePickerClosed", "Date picker, closed");
    /** "Combo box, driven". */
    public static final I18nString ENTRY_COMBO =
            new I18nString("gallery.entry.combo", "Combo box, driven");
    /** "Combo box, editable". */
    public static final I18nString ENTRY_COMBO_EDITABLE =
            new I18nString("gallery.entry.comboEditable", "Combo box, editable");
    /** "Combo box, many". */
    public static final I18nString ENTRY_COMBO_MANY =
            new I18nString("gallery.entry.comboMany", "Combo box, many");
    /** "Combo box, many, editable". */
    public static final I18nString ENTRY_COMBO_MANY_EDITABLE =
            new I18nString("gallery.entry.comboManyEditable", "Combo box, many, editable");
    /** "Menu bar, driven". */
    public static final I18nString ENTRY_MENU_BAR =
            new I18nString("gallery.entry.menuBar", "Menu bar, driven");
    /** "Context menu, driven". */
    public static final I18nString ENTRY_CONTEXT_MENU =
            new I18nString("gallery.entry.contextMenu", "Context menu, driven");
    /** "List view, several selected". */
    public static final I18nString ENTRY_LIST_MULTI =
            new I18nString("gallery.entry.listMulti", "List view, several selected");
    /** "Fields, required and invalid". */
    public static final I18nString ENTRY_FIELDS =
            new I18nString("gallery.entry.fields", "Fields, required and invalid");
    /** "Tab list". */
    public static final I18nString ENTRY_TAB_LIST = new I18nString("gallery.entry.tabList", "Tab list");
    /** "Table with nothing to show". */
    public static final I18nString ENTRY_EMPTY_TABLE =
            new I18nString("gallery.entry.emptyTable", "Table with nothing to show");
    /** "Popover, driven". */
    public static final I18nString ENTRY_POPOVER =
            new I18nString("gallery.entry.popover", "Popover, driven");
    /** "Tool bar, too narrow". */
    public static final I18nString ENTRY_TOOL_BAR =
            new I18nString("gallery.entry.toolBar", "Tool bar, too narrow");
    /** "Tool bar that gets room". */
    public static final I18nString ENTRY_TOOL_BAR_ROOM =
            new I18nString("gallery.entry.toolBarRoom", "Tool bar that gets room");
    /** "Selection bar over a list". */
    public static final I18nString ENTRY_SELECTION_BAR =
            new I18nString("gallery.entry.selectionBar", "Selection bar over a list");
    /** "Breadcrumbs, too narrow". */
    public static final I18nString ENTRY_BREADCRUMBS =
            new I18nString("gallery.entry.breadcrumbs", "Breadcrumbs, too narrow");

    // ------------------------------------------------------------------ what the entries say

    /** The caption of the table entry's table. */
    public static final I18nString MOUNTAIN_RANGES =
            new I18nString("gallery.table.caption", "Mountain ranges");
    /** The table's first column. */
    public static final I18nString RANGE = new I18nString("gallery.table.range", "Range");
    /** The table's second column. */
    public static final I18nString CONTINENT =
            new I18nString("gallery.table.continent", "Continent");
    /** The table's numeric column. */
    public static final I18nString SUMMIT = new I18nString("gallery.table.summit", "Summit");
    /** The table's widget column, and the name of the switch in every cell of it. */
    public static final I18nString VISITED = new I18nString("gallery.table.visited", "Visited");

    /** The caption of the tree entry's tree. */
    public static final I18nString FILES = new I18nString("gallery.tree.caption", "Files");
    /** The button an application puts in a document's row. */
    public static final I18nString OPEN = new I18nString("gallery.tree.open", "Open");

    /** The button that announces politely. */
    public static final I18nString SAVE = new I18nString("gallery.announcement.save", "Save");
    /** What it announces. */
    public static final I18nString SAVED = new I18nString("gallery.announcement.saved", "Saved");
    /** The button that announces assertively. */
    public static final I18nString STOP = new I18nString("gallery.announcement.stop", "Stop");
    /** What that one announces: the one whole sentence the gallery speaks. */
    public static final I18nString STOPPED =
            new I18nString("gallery.announcement.stopped", "Stopped, nothing was saved");

    /** The caption of the calendar entry's grid, and of the picker entry's single picker. */
    public static final I18nString DELIVERY_DATE =
            new I18nString("gallery.date.deliveryDate", "Delivery date");
    /** The mark on the 21st. */
    public static final I18nString HOLIDAY = new I18nString("gallery.date.holiday", "holiday");
    /** The caption of the date field entry's first field. */
    public static final I18nString INVOICE_DATE =
            new I18nString("gallery.date.invoiceDate", "Invoice date");
    /** The caption of its second field, the one with a clock. */
    public static final I18nString APPOINTMENT =
            new I18nString("gallery.date.appointment", "Appointment");
    /** The caption of its third field, the empty one. */
    public static final I18nString DUE_DATE = new I18nString("gallery.date.dueDate", "Due date");
    /** The caption of the picker entry's range picker. */
    public static final I18nString STAY = new I18nString("gallery.date.stay", "Stay");

    /** The field the menu bar entry's keyboard starts in. */
    public static final I18nString NOTES = new I18nString("gallery.menu.notes", "Notes");
    /** The menu bar's first menu. */
    public static final I18nString FILE = new I18nString("gallery.menu.file", "File");
    /** Its first item. */
    public static final I18nString NEW = new I18nString("gallery.menu.new", "New");
    /** Its second. */
    public static final I18nString OPEN_FILE = new I18nString("gallery.menu.open", "Open…");
    /** Its last, after a separator. */
    public static final I18nString QUIT = new I18nString("gallery.menu.quit", "Quit");
    /** The menu bar's second menu. */
    public static final I18nString VIEW = new I18nString("gallery.menu.view", "View");
    /** Its one item, a check. */
    public static final I18nString STATUS_BAR = new I18nString("gallery.menu.statusBar", "Status bar");
    /** The name of the region the context menu is asked of. */
    public static final I18nString DRAFT = new I18nString("gallery.menu.draft", "Draft");
    /** The context menu's items. */
    public static final I18nString CUT = new I18nString("gallery.menu.cut", "Cut");
    /** The context menu's items. */
    public static final I18nString COPY = new I18nString("gallery.menu.copy", "Copy");
    /** The context menu's items. */
    public static final I18nString PASTE = new I18nString("gallery.menu.paste", "Paste");
    /** The context menu's submenu. */
    public static final I18nString TRANSFORM = new I18nString("gallery.menu.transform", "Transform");
    /** The submenu's items. */
    public static final I18nString UPPER_CASE = new I18nString("gallery.menu.upperCase", "Upper case");
    /** The submenu's items. */
    public static final I18nString LOWER_CASE = new I18nString("gallery.menu.lowerCase", "Lower case");

    /** The two fields of an address, their helpers and the error the postal code holds. */
    public static final I18nString EMAIL = new I18nString("gallery.field.email", "Email");
    /** The two fields of an address, their helpers and the error the postal code holds. */
    public static final I18nString EMAIL_HELP =
            new I18nString("gallery.field.emailHelp", "The receipt goes here");
    /** The two fields of an address, their helpers and the error the postal code holds. */
    public static final I18nString POSTAL_CODE = new I18nString("gallery.field.postalCode", "Postal code");
    /** The two fields of an address, their helpers and the error the postal code holds. */
    public static final I18nString POSTAL_CODE_HELP =
            new I18nString("gallery.field.postalCodeHelp", "Five digits");
    /** The two fields of an address, their helpers and the error the postal code holds. */
    public static final I18nString POSTAL_CODE_SHORT = new I18nString("gallery.field.postalCodeShort",
            "Five digits are needed, and {0} are typed");

    // ------------------------------------------------------ the empty table and the popover (ADR 075)

    /** The orders table's caption. */
    public static final I18nString ORDERS = new I18nString("gallery.orders.caption", "Orders");
    /** Its first column. */
    public static final I18nString ORDER_NUMBER = new I18nString("gallery.orders.number", "Number");
    /** Its second column. */
    public static final I18nString CUSTOMER = new I18nString("gallery.orders.customer", "Customer");
    /** What the table says when the filter leaves no row. */
    public static final I18nString NO_MATCH =
            new I18nString("gallery.orders.noMatch", "No orders match the filter");
    /** The way back from it. */
    public static final I18nString CLEAR_FILTER = new I18nString("gallery.orders.clearFilter", "Clear filter");
    /** The button that opens the popover. */
    public static final I18nString FILTER = new I18nString("gallery.orders.filter", "Filter");
    /** The popover's name. */
    public static final I18nString FILTER_ORDERS = new I18nString("gallery.orders.filterOrders", "Filter orders");
    /** Its field's caption. */
    public static final I18nString CUSTOMER_CONTAINS =
            new I18nString("gallery.orders.customerContains", "Customer contains");
    /** Its check box. */
    public static final I18nString OVERDUE_ONLY = new I18nString("gallery.orders.overdueOnly", "Overdue only");

    // ------------------------------------- the tool bar, the selection bar and the breadcrumbs (ADR 088)

    /** The narrow tool bar's two commands that stay in it. */
    public static final I18nString BAR_NEW = new I18nString("gallery.bar.new", "New");
    /** The narrow tool bar's two commands that stay in it. */
    public static final I18nString BAR_OPEN = new I18nString("gallery.bar.open", "Open");
    /** The three that leave it for the "More" menu. */
    public static final I18nString BAR_EXPORT = new I18nString("gallery.bar.export", "Export as a document");
    /** The three that leave it for the "More" menu. */
    public static final I18nString BAR_PRINT = new I18nString("gallery.bar.print", "Print every page");
    /** The three that leave it for the "More" menu. */
    public static final I18nString BAR_SHARE = new I18nString("gallery.bar.share", "Share with the team");
    /** What choosing "Print every page" in the menu says, politely. */
    public static final I18nString BAR_PRINTED = new I18nString("gallery.bar.printed", "Sent to the printer");
    /** The command, in the "More" menu of the bar that gets room, that gives it the room. */
    public static final I18nString BAR_SHOW_ALL =
            new I18nString("gallery.bar.showAll", "Show every command");
    /** The selection bar's two actions. */
    public static final I18nString ROWS_EXPORT = new I18nString("gallery.rows.export", "Export");
    /** The selection bar's two actions. */
    public static final I18nString ROWS_ARCHIVE = new I18nString("gallery.rows.archive", "Archive");
    /** The breadcrumbs' levels, first to last. */
    public static final I18nString CRUMB_CLIENTS = new I18nString("gallery.crumb.clients", "Clients");
    /** The breadcrumbs' levels, first to last. */
    public static final I18nString CRUMB_REGION = new I18nString("gallery.crumb.region", "Northern region");
    /** The breadcrumbs' levels, first to last. */
    public static final I18nString CRUMB_OPEN_ORDERS = new I18nString("gallery.crumb.openOrders", "Open orders");
    /** The breadcrumbs' levels, first to last. */
    public static final I18nString CRUMB_MONTH = new I18nString("gallery.crumb.month",
            "Deliveries in September 2026");
    /** The breadcrumbs' levels, first to last. */
    public static final I18nString CRUMB_ORDER = new I18nString("gallery.crumb.order", "Order 123");

    /** Every constant above, for a test that holds the catalogue to both languages. */
    public static final List<I18nString> ALL = List.of(
            ENTRY_TABLE, ENTRY_TREE_LOADING, ENTRY_ANNOUNCEMENTS, ENTRY_CALENDAR, ENTRY_DATE_FIELD,
            ENTRY_DATE_PICKER_CLOSED, ENTRY_LIST_MULTI, ENTRY_COMBO, ENTRY_COMBO_EDITABLE, ENTRY_COMBO_MANY, ENTRY_COMBO_MANY_EDITABLE, ENTRY_MENU_BAR, ENTRY_CONTEXT_MENU, ENTRY_TAB_LIST,
            ENTRY_FIELDS, EMAIL, EMAIL_HELP, POSTAL_CODE, POSTAL_CODE_HELP, POSTAL_CODE_SHORT,
            MOUNTAIN_RANGES, RANGE, CONTINENT, SUMMIT,
            VISITED, FILES, OPEN, SAVE, SAVED, STOP, STOPPED, DELIVERY_DATE, HOLIDAY, INVOICE_DATE, APPOINTMENT,
            DUE_DATE, STAY, NOTES, FILE, NEW, OPEN_FILE, QUIT, VIEW, STATUS_BAR, DRAFT, CUT, COPY,
            PASTE, TRANSFORM, UPPER_CASE, LOWER_CASE, ENTRY_EMPTY_TABLE, ENTRY_POPOVER, ORDERS, ORDER_NUMBER,
            CUSTOMER, NO_MATCH, CLEAR_FILTER, FILTER, FILTER_ORDERS, CUSTOMER_CONTAINS, OVERDUE_ONLY,
            ENTRY_TOOL_BAR, ENTRY_SELECTION_BAR, ENTRY_BREADCRUMBS, BAR_NEW, BAR_OPEN, BAR_EXPORT,
            BAR_PRINT, BAR_SHARE, BAR_PRINTED, ENTRY_TOOL_BAR_ROOM, BAR_SHOW_ALL, ROWS_EXPORT, ROWS_ARCHIVE, CRUMB_CLIENTS, CRUMB_REGION,
            CRUMB_OPEN_ORDERS, CRUMB_MONTH, CRUMB_ORDER);

    /**
     * The name of every entry a reader run drives, keyed by the English name
     * {@link AccessibilityGallery.Entry#name()} keeps. The name stays English and identifies the
     * entry — the picker's argument, an exemption's key, a transcript's window title — and this is
     * what is <em>shown</em>, so a reader pointed at the gallery window reads the list in the run's
     * language too.
     */
    private static final Map<String, I18nString> ENTRY_NAMES = Map.ofEntries(
            Map.entry(ENTRY_TABLE.english(), ENTRY_TABLE),
            Map.entry(ENTRY_TREE_LOADING.english(), ENTRY_TREE_LOADING),
            Map.entry(ENTRY_ANNOUNCEMENTS.english(), ENTRY_ANNOUNCEMENTS),
            Map.entry(ENTRY_CALENDAR.english(), ENTRY_CALENDAR),
            Map.entry(ENTRY_DATE_FIELD.english(), ENTRY_DATE_FIELD),
            Map.entry(ENTRY_DATE_PICKER_CLOSED.english(), ENTRY_DATE_PICKER_CLOSED),
            Map.entry(ENTRY_LIST_MULTI.english(), ENTRY_LIST_MULTI),
            Map.entry(ENTRY_TAB_LIST.english(), ENTRY_TAB_LIST),
            Map.entry(ENTRY_EMPTY_TABLE.english(), ENTRY_EMPTY_TABLE),
            Map.entry(ENTRY_POPOVER.english(), ENTRY_POPOVER),
            Map.entry(ENTRY_COMBO.english(), ENTRY_COMBO),
            Map.entry(ENTRY_MENU_BAR.english(), ENTRY_MENU_BAR),
            Map.entry(ENTRY_CONTEXT_MENU.english(), ENTRY_CONTEXT_MENU),
            Map.entry(ENTRY_COMBO_EDITABLE.english(), ENTRY_COMBO_EDITABLE),
            Map.entry(ENTRY_COMBO_MANY.english(), ENTRY_COMBO_MANY),
            Map.entry(ENTRY_COMBO_MANY_EDITABLE.english(), ENTRY_COMBO_MANY_EDITABLE),
            Map.entry(ENTRY_FIELDS.english(), ENTRY_FIELDS),
            Map.entry(ENTRY_TOOL_BAR.english(), ENTRY_TOOL_BAR),
            Map.entry(ENTRY_TOOL_BAR_ROOM.english(), ENTRY_TOOL_BAR_ROOM),
            Map.entry(ENTRY_SELECTION_BAR.english(), ENTRY_SELECTION_BAR),
            Map.entry(ENTRY_BREADCRUMBS.english(), ENTRY_BREADCRUMBS));

    /**
     * @param name an entry's name, the English one it is identified by
     * @return what to show for it: the catalogue's string for an entry a reader run drives, and the
     *         name itself for one no run drives
     */
    public static I18nString label(String name) {
        I18nString known = ENTRY_NAMES.get(name);
        return known != null ? known : I18nString.literal(name);
    }

    private GalleryStrings() {
    }
}
