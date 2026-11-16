package limn.components;

import limn.accessibility.Accessible;
import limn.components.table.Table;
import limn.components.tree.Tree;
import limn.concurrent.Ui;
import limn.i18n.I18nString;
import limn.input.Keys;
import limn.scene.Change;
import limn.scene.Constraints;
import limn.scene.Scene;
import limn.scene.Size;
import limn.scene.Widget;
import limn.scene.event.KeyEvent;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.function.IntSupplier;

/**
 * A bar of actions over the rows a {@link Table}, a {@link ListView} or a {@link Tree} has
 * selected: "3 selected", the application's actions, and a way to clear the
 * selection. It shows while something is selected and gives its place back when nothing is.
 *
 * <pre>{@code
 * SelectionBar actions = new SelectionBar(table)
 *         .addAction(new Button("Export").onAction(this::export))
 *         .addAction(new Button("Delete").setDestructive(true).onAction(this::delete))
 *         .setIdleContent(filters); // the tool bar shown while nothing is selected
 * new Column().add(actions).add(table);
 * }</pre>
 *
 * <p><b>Where it goes.</b> Above the rows, in a column the application builds: never over a
 * table's header, which keeps its column names, sort and resize handles, and its headers in the
 * accessible tree, while rows are chosen. With {@linkplain #setIdleContent idle
 * content} the bar swaps it and the selection face in one box, as tall as the taller of the two, so
 * the rows do not move when the first one is chosen; without, it takes no height while nothing is
 * selected.
 *
 * <p><b>The selection face</b> is a {@link ToolBar} tinted in the accent, so the screen reads as
 * being in a mode: the clear button at the leading end, the count, "Select all" while the
 * selection is part of what a multiple selection could hold, and the actions. The clear button
 * and the count are pinned, so the actions move into the tool bar's "More" menu when the bar is
 * narrow, "Select all" first, and the count and the way out never do. {@link #toolBar()} gives the bar, for priorities and pinning of the actions.
 *
 * <p><b>The count</b> is written by the language's plural rules in its own digits, and re-read on
 * every selection change the rows announce, whatever made it. <b>The clear button</b> and Escape
 * inside the bar call the rows' {@code clearSelection()}, announced as the caller's write; an
 * application that must hear it {@linkplain Widget#observeChanges watches} the rows. When the
 * selection empties while the keyboard is inside the bar, it goes to the rows.
 *
 * <p><b>To an assistive technology</b> the face is the tool bar, named by the count ("3
 * selected"); a change of the count while the face is shown is announced politely.
 */
public final class SelectionBar extends Widget<SelectionBar> {

    private final Widget<?> rows;
    private final IntSupplier count;
    private final Runnable clear;
    /** How many rows there are to select, or {@code Integer.MAX_VALUE} where the widget cannot say. */
    private final IntSupplier total;
    private final java.util.function.BooleanSupplier multi;
    private final Runnable selectAll;
    private final Button selectAllButton = new Button(ComponentStrings.SELECTION_ALL);
    private final Separator divider = Separator.vertical();
    private final ToolBar bar = new ToolBar();
    private final Label countLabel = new Label("");
    private final Button clearButton = new Button(I18nString.literal(""));
    private @Nullable Widget<?> idle;
    /** The count the face shows, or -1 before the first read. */
    private int shown = -1;

    /** A bar over the rows {@code table} selects. */
    public SelectionBar(Table<?> table) {
        this(table, () -> table.selectedRows().length, table::clearSelection, table::rowCount,
                () -> table.selectionMode() == SelectionMode.MULTI, table::selectAll);
    }

    /** A bar over the items {@code list} selects. */
    public SelectionBar(ListView<?> list) {
        this(list, () -> list.selectedIndices().length, list::clearSelection, () -> list.items().size(),
                () -> list.selectionMode() == SelectionMode.MULTI, list::selectAll);
    }

    /** A bar over the nodes {@code tree} selects. */
    public SelectionBar(Tree<?> tree) {
        this(tree, () -> tree.selectedNodes().size(), tree::clearSelection, () -> Integer.MAX_VALUE,
                () -> tree.selectionMode() == SelectionMode.MULTI, tree::selectAll);
    }

    private SelectionBar(Widget<?> rows, IntSupplier count, Runnable clear, IntSupplier total,
                         java.util.function.BooleanSupplier multi, Runnable selectAll) {
        Ui.checkUiThread();
        this.rows = Objects.requireNonNull(rows, "rows");
        this.count = count;
        this.clear = clear;
        this.total = total;
        this.multi = multi;
        this.selectAll = selectAll;
        countLabel.setStrong(true);
        // The bar is named by the count; the label saying it again would be heard twice.
        countLabel.setAccessibleIgnored(true);
        clearButton.setStyle(Button.Style.TERTIARY);
        // The search field's own close glyph: an icon-only button, named by its tooltip.
        clearButton.setIcon(limn.graphics.SvgIcon.fromResource("/limn/components/icons/close.svg"));
        clearButton.setTooltip(ComponentStrings.SELECTION_CLEAR);
        clearButton.setAccessibleName(ComponentStrings.SELECTION_CLEAR);
        clearButton.onAction(this::clearAsUser);
        selectAllButton.setStyle(Button.Style.TERTIARY);
        selectAllButton.onAction(() -> this.selectAll.run());
        // The way out first, where a mode's bar keeps it, then what the actions apply to, and
        // "Select all" while the selection is part of what could be.
        bar.addItem(clearButton);
        bar.addItem(countLabel);
        bar.addItem(selectAllButton);
        bar.addItem(divider);
        bar.setPinned(countLabel, true);
        bar.setPinned(clearButton, true);
        bar.setOverflowPriority(selectAllButton, -1);
        bar.setAccent(true);
        divider.setVisible(false); // until an action comes after it
        add(bar);
        rows.observeChanges((source, change) -> {
            if (change.aspect() == Change.Aspect.SELECTION) {
                refresh();
            }
        });
        refresh();
    }

    /**
     * Adds an action after the ones already added.
     *
     * @param action a button, a check box or any widget, as {@link ToolBar#addItem(Widget)} takes
     * @return this bar
     */
    public SelectionBar addAction(Widget<?> action) {
        Ui.checkUiThread();
        divider.setVisible(true);
        bar.addItem(action);
        return this;
    }

    /**
     * Adds an action, saying what it is in the "More" menu; see
     * {@link ToolBar#addItem(Widget, MenuItem)}.
     *
     * @param action       the widget
     * @param overflowItem its row in the menu
     * @return this bar
     */
    public SelectionBar addAction(Widget<?> action, MenuItem overflowItem) {
        Ui.checkUiThread();
        divider.setVisible(true);
        bar.addItem(action, overflowItem);
        return this;
    }

    /** Adds a divider after the actions already added. */
    public SelectionBar addSeparator() {
        Ui.checkUiThread();
        bar.addSeparator();
        return this;
    }

    /**
     * What the bar shows while nothing is selected, in the same box: typically the tool bar the
     * screen shows over its rows. {@code null} for none, and the bar then takes no height while
     * nothing is selected.
     *
     * @param content the widget, or null
     * @return this bar
     */
    public SelectionBar setIdleContent(@Nullable Widget<?> content) {
        Ui.checkUiThread();
        if (content == idle) {
            return this;
        }
        if (idle != null) {
            remove(idle);
        }
        idle = content;
        if (content != null) {
            add(0, content);
        }
        apply(count.getAsInt(), false);
        markNeedsLayout();
        return this;
    }

    /** @return the selection face's tool bar, for the actions' priorities, pinning and gap */
    public ToolBar toolBar() {
        return bar;
    }

    /** @return how many rows are selected, as the bar last read it */
    public int count() {
        return Math.max(0, shown);
    }

    /** The clear button, package-private for tests. */
    Button clearButton() {
        return clearButton;
    }

    /** The "Select all" button, package-private for tests. */
    Button selectAllButton() {
        return selectAllButton;
    }

    /** The count label, package-private for tests. */
    Label countLabel() {
        return countLabel;
    }

    private void clearAsUser() {
        clear.run();
        // refresh() has run by now through the rows' SELECTION change, and handed the keyboard
        // to the rows if it was in the bar; a clear that changed nothing keeps it here.
    }

    private void refresh() {
        apply(count.getAsInt(), true);
    }

    private void apply(int n, boolean announce) {
        boolean changed = n != shown;
        int before = shown;
        shown = n;
        if (n > 0) {
            // Held as a value that follows the language, so a switch while rows stay selected
            // rewrites the count in the new one.
            I18nString text = ComponentStrings.SELECTION_COUNT.forCount(n);
            countLabel.setText(text);
            bar.setAccessibleName(text);
            selectAllButton.setVisible(multi.getAsBoolean() && n < total.getAsInt());
        }
        boolean selecting = n > 0;
        if (!selecting && bar.isVisible()) {
            Scene scene = scene();
            Widget<?> focused = scene != null ? scene.focusedWidget() : null;
            if (focused != null && isWithin(focused, bar)) {
                rows.requestFocus();
            }
        }
        bar.setVisible(selecting);
        if (idle != null) {
            idle.setVisible(!selecting);
        }
        if (changed) {
            markNeedsLayout();
            Scene scene = scene();
            if (announce && selecting && before > 0 && scene != null) {
                scene.announce(countLabel.text(), Accessible.Politeness.POLITE);
            }
        }
    }

    private static boolean isWithin(Widget<?> w, Widget<?> ancestor) {
        for (Widget<?> p = w; p != null; p = p.parent()) {
            if (p == ancestor) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected void onKeyEvent(KeyEvent event) {
        if (event.isPressed() && event.key() == Keys.ESCAPE && event.modifiers() == 0 && shown > 0) {
            clear.run();
            event.consume();
        }
    }

    @Override
    protected Size onMeasure(Constraints constraints) {
        float w = 0;
        float h = 0;
        Constraints loose = Constraints.loose(constraints.maxWidth(), constraints.maxHeight());
        Size face = bar.measure(loose);
        boolean selecting = shown > 0;
        if (selecting || idle != null) {
            w = face.width();
            h = face.height();
        }
        if (idle != null) {
            Size other = idle.measure(loose);
            w = Math.max(w, other.width());
            h = Math.max(h, other.height());
        }
        return constraints.constrain(w, h);
    }

    @Override
    protected void onLayout() {
        if (idle != null) {
            idle.layoutBox(0, 0, width(), height());
        }
        // At its own height, centred in the box the idle content may have made taller: a bar
        // stretched to two lines of filters reads as a panel, not as a bar.
        float h = Math.min(height(), bar.measure(Constraints.loose(width(), height())).height());
        bar.layoutBox(0, (height() - h) / 2, width(), h);
    }
}
