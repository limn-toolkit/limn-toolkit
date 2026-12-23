package limn.components;

import limn.accessibility.Accessibility;
import limn.accessibility.Accessible;
import limn.components.internal.a11y.PopupOwnerAccessibility;
import limn.concurrent.Subscription;
import limn.concurrent.Ui;
import limn.i18n.I18nString;
import limn.graphics.Canvas;
import limn.graphics.Color;
import limn.scene.Change;
import limn.scene.Constraints;
import limn.scene.ControlSize;
import limn.scene.LayoutDirection;
import limn.scene.Size;
import limn.scene.Widget;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A horizontal strip of controls (buttons, toggles, segmented controls,
 * {@link Separator}s…) on a rounded {@link Theme#surface} background. Lays its
 * items out from the leading edge, vertically centered, with a configurable gap. Purely
 * a styled container: the items handle their own input.
 *
 * <p>The strip follows its resolved {@link LayoutDirection}: reading left to right the first
 * item added is the leftmost, reading right to left it is the rightmost, and the order in
 * between is the order it was added in either way. Only the placed coordinate moves — the
 * padding, the gap and the measured width are the same numbers in both directions, so a bar
 * cannot change size by changing side.
 *
 * <p>Sizes follow the {@link ControlSize} resolved on this widget: the padding on all four
 * edges, the default gap and the inset of the separators {@link #addSeparator()} builds come
 * from the {@link SizeTokens} row; the border weight comes from {@link Strokes} and is the
 * same at every step, which is what makes a bar and the buttons inside it read as one object.
 *
 * <p>The bar has <b>no height table of its own</b>: its height stays
 * {@code tallestChild + 2 * toolBarPad}. Giving it one would let a bar full of MEDIUM buttons
 * disagree with itself about how tall those buttons are, depending only on the bar's own step.
 * Items added through {@link #addItem} are children, so they inherit the bar's step: that
 * propagation is the whole point of setting a step on a toolbar.
 *
 * <p><b>When the items do not fit</b> the box the bar is given, a "More" button appears at
 * the trailing end and items leave the bar for its menu until the rest fit: lowest
 * {@linkplain #setOverflowPriority priority} first, and among equals the trailing one first. The
 * bar still measures its natural width, so a bar that fits lays out as it always did. In the menu a
 * {@link Button} is an action named by its caption that presses it as a click does, a
 * {@link Checkbox} is a check row that toggles it, and a {@link Separator} a divider, dropped at
 * either end; any other widget leaves only when the application says what it is in a menu, with
 * {@link #addItem(Widget, MenuItem)}, and otherwise stays {@linkplain #setPinned pinned}. A
 * divider with nothing shown on one side of it is dropped from the bar. The bar hides the items it
 * moves with {@code setVisible(false)}; an application's own {@code setVisible} on one of them wins.
 *
 * <p><b>The keyboard</b> is never left on a widget the bar hid. An item that leaves the bar while
 * holding it hands it to the "More" button, which the item is now behind; and the button, when it
 * goes while holding it because every item fits again, hands it to the first of the items that
 * were behind it, which stands where the button was. An item that takes no keyboard is passed over
 * for the next of them, and when none of them takes it the last item of the bar that does is
 * given it.
 *
 * <p><b>To an assistive technology</b> this is one horizontal tool bar and nothing more. Every
 * item is a widget that describes itself, in the order it was added in either direction, and the
 * dividers {@link #addSeparator()} builds are real {@link Separator}s publishing their own rules.
 * The bar says nothing on any item's behalf: it holds no notion of a selected one, carries no
 * string that names itself, and takes no input at all, so it offers no verb either. An application
 * that wants the strip named calls {@code setAccessibleName} or gives it a tooltip, and one that
 * calls {@code setAccessibleIgnored(true)} on it takes every control inside it out of the tree.
 * The "More" button is the bar's last child while it shows, a button that owns a popup, named
 * "More", and is out of the tree while it does not; an item moved into its menu is published as
 * an invisible node, as any invisible widget is, and is reached through the menu.
 */
public final class ToolBar extends Widget<ToolBar> {

    /**
     * The gap the app asked for, meaningful only while {@link #gapExplicit}. An explicit
     * {@link #gap(float)} latches: a step change must never stomp a number the app chose,
     * and the flag (not the value) is what records that it chose one. Inferring "explicit"
     * from {@code gap != toolBarGap()} would silently un-latch a caller who happened to pass
     * this step's default.
     */
    private float gap;
    private boolean gapExplicit;

    /** The separators this bar built itself, and whose inset it therefore owns. */
    private final List<Separator> ownSeparators = new ArrayList<>();
    /** Last inset pushed onto {@link #ownSeparators}; NaN forces a sync (never equal). */
    private float appliedSepInset = Float.NaN;

    /** What the bar knows of one item beyond its being a child: its overflow facts. */
    private static final class Entry {
        @Nullable MenuItem overflowItem;
        int priority;
        boolean pinned;
        /** The bar hid this item to move it into the menu, and will show it again. */
        boolean barHidden;
        @Nullable Subscription visibility;
    }

    private final Map<Widget<?>, Entry> entries = new IdentityHashMap<>();

    /** The trailing "More" button, always the last child, shown only while items are out. */
    private final Button moreButton = new Button(I18nString.literal(""));
    /** The menu the button has open, or null. */
    private @Nullable PopupMenu openMenu;
    /** True while the bar itself moves an item's visibility, so its own write is not heard as the app's. */
    private boolean adjusting;
    private int overflowCount;
    /**
     * The items behind the "More" button the last time any was, in the bar's order: the first of
     * them is the one that stands where the button was once they are all back.
     */
    private final List<Widget<?>> behindButton = new ArrayList<>();
    /** Drawn in the accent, as a bar that stands for a mode (a selection's) is; package-private. */
    private boolean accent;

    /** An empty bar. */
    public ToolBar() {
        moreButton.setStyle(Button.Style.TERTIARY);
        // Three dots, which have no direction to mirror: an icon-only button, named by its tooltip.
        moreButton.setIcon(limn.graphics.SvgIcon.fromResource("/limn/components/icons/more.svg"));
        moreButton.setTooltip(ComponentStrings.TOOLBAR_MORE);
        moreButton.setAccessibleName(ComponentStrings.TOOLBAR_MORE);
        moreButton.attachMenuOwner(new PopupOwnerAccessibility.Host() {
            @Override
            public boolean isOpen() {
                return openMenu != null && openMenu.isOpen();
            }

            @Override
            public void open() {
                openOverflowMenu();
            }

            @Override
            public void close() {
                if (openMenu != null) {
                    openMenu.close();
                }
            }
        });
        moreButton.setVisible(false);
        // Out of the tree while it is not shown, so a bar that fits publishes its items and nothing
        // else: the tree a bar had before it could overflow.
        moreButton.setAccessibleIgnored(true);
        add(moreButton);
    }

    /** Adds an item to the end of the bar. */
    public ToolBar addItem(Widget<?> item) {
        Ui.checkUiThread();
        return insertItem(item, moreButton);
    }

    /**
     * Adds an item before {@code before}, an item of this bar or the "More" button for the end.
     * Package-private, for {@link SelectionBar}, whose clear button stays last.
     */
    ToolBar insertItem(Widget<?> item, Widget<?> before) {
        Ui.checkUiThread();
        Objects.requireNonNull(item, "item");
        int at = children().indexOf(before);
        if (at < 0) {
            throw new IllegalArgumentException("not a child of this tool bar: " + before);
        }
        add(at, item);
        Entry entry = new Entry();
        entries.put(item, entry);
        entry.visibility = item.observeChanges((source, change) -> {
            if (change.aspect() == Change.Aspect.VISIBLE && !adjusting) {
                // The application's own setVisible: it wins over whatever the bar had done.
                Entry e = entries.get(source);
                if (e != null && e.barHidden) {
                    e.barHidden = false;
                }
                markNeedsLayout();
            }
        });
        markNeedsLayout();
        return this;
    }

    /**
     * Adds an item to the end of the bar, saying what it is in the "More" menu when the bar has no
     * room for it. For a widget the bar cannot turn into a menu row by itself, this is
     * what lets it leave the bar; for a button or a check box it replaces the row the bar builds.
     *
     * @param item         the widget shown in the bar
     * @param overflowItem the menu row shown in its place while it is out of the bar
     * @return this bar
     */
    public ToolBar addItem(Widget<?> item, MenuItem overflowItem) {
        Ui.checkUiThread();
        return insertItem(item, overflowItem, moreButton);
    }

    /** {@link #insertItem(Widget, Widget)} with the item's menu row. Package-private. */
    ToolBar insertItem(Widget<?> item, MenuItem overflowItem, Widget<?> before) {
        Objects.requireNonNull(overflowItem, "overflowItem");
        insertItem(item, before);
        entries.get(item).overflowItem = overflowItem;
        return this;
    }

    /**
     * Which items leave first when the bar has no room: lower first, and among equals the trailing
     * one first. Every item starts at 0; a "Save" that should be the last to go takes a higher
     * number. UI thread only.
     *
     * @param item     an item of this bar
     * @param priority any number
     * @return this bar
     * @throws IllegalArgumentException if {@code item} is not an item of this bar
     */
    public ToolBar setOverflowPriority(Widget<?> item, int priority) {
        Ui.checkUiThread();
        entryOf(item).priority = priority;
        markNeedsLayout();
        return this;
    }

    /**
     * Keeps an item in the bar whatever its width: it never moves into the "More" menu. An item
     * the bar cannot turn into a menu row is pinned whatever this says. UI thread only.
     *
     * @param item   an item of this bar
     * @param pinned whether it stays
     * @return this bar
     * @throws IllegalArgumentException if {@code item} is not an item of this bar
     */
    public ToolBar setPinned(Widget<?> item, boolean pinned) {
        Ui.checkUiThread();
        entryOf(item).pinned = pinned;
        markNeedsLayout();
        return this;
    }

    /** @return whether some item is in the "More" menu since the last layout */
    public boolean isOverflowing() {
        return overflowCount > 0;
    }

    /** @return how many items, separators not counted, are in the "More" menu since the last layout */
    public int overflowCount() {
        return overflowCount;
    }

    private Entry entryOf(Widget<?> item) {
        Objects.requireNonNull(item, "item");
        Entry entry = item.parent() == this ? entries.get(item) : null;
        if (entry == null) {
            throw new IllegalArgumentException("not an item of this tool bar: " + item);
        }
        return entry;
    }

    /** Draws the bar's surface tinted in the accent and its border in it. Package-private. */
    void setAccent(boolean value) {
        if (accent != value) {
            accent = value;
            invalidate();
        }
    }

    /** The "More" button; package-private, for tests and for {@link SelectionBar}. */
    Button moreButton() {
        return moreButton;
    }

    /** The items, in the order they were added, without the "More" button. */
    private List<Widget<?>> items() {
        List<Widget<?>> all = children();
        List<Widget<?>> items = new ArrayList<>(all.size());
        for (int i = 0; i < all.size(); i++) {
            Widget<?> child = all.get(i);
            if (child != moreButton) {
                items.add(child);
            }
        }
        return items;
    }

    /** Whether an item takes part in the bar at all: shown, or hidden by the bar and not the app. */
    private boolean participates(Widget<?> item) {
        Entry entry = entries.get(item);
        return item.isVisible() || (entry != null && entry.barHidden);
    }

    /** Whether the item can be written as a menu row, by the application or by the bar. */
    private boolean hasMenuForm(Widget<?> item) {
        Entry entry = entries.get(item);
        if (entry != null && entry.overflowItem != null) {
            return true;
        }
        if (item instanceof Checkbox) {
            return true;
        }
        if (item instanceof Button button) {
            return !button.text().isEmpty() || button.tooltipSource() != null;
        }
        return false;
    }

    /** Whether the item may leave the bar: not a separator, not pinned, and with a menu form. */
    private boolean canLeave(Widget<?> item) {
        if (item instanceof Separator) {
            return false;
        }
        Entry entry = entries.get(item);
        return (entry == null || !entry.pinned) && hasMenuForm(item);
    }

    /** The menu row for an item out of the bar, or null for one with none. */
    private @Nullable MenuItem rowFor(Widget<?> item) {
        Entry entry = entries.get(item);
        if (entry != null && entry.overflowItem != null) {
            return entry.overflowItem;
        }
        if (item instanceof Checkbox box) {
            return MenuItem.check(box.textSource(), box.isChecked(), checked -> box.toggleAsUser())
                    .setEnabled(box.isEnabled());
        }
        if (item instanceof Button button) {
            I18nString label = !button.text().isEmpty() ? button.textSource() : button.tooltipSource();
            if (label == null) {
                return null;
            }
            return MenuItem.of(label, button::pressAsUser)
                    .setIcon(button.iconInternal())
                    .setEnabled(button.isEnabled());
        }
        return null;
    }

    /**
     * The "More" menu as it would open now: the rows of the items out of the bar, in the bar's
     * order, a divider only between two rows. Package-private, for tests, which have no window to
     * open it in.
     */
    Menu overflowMenu() {
        Menu menu = new Menu();
        boolean rowSinceDivider = false;
        boolean dividerPending = false;
        for (Widget<?> item : items()) {
            Entry entry = entries.get(item);
            if (item instanceof Separator) {
                if (rowSinceDivider) {
                    dividerPending = true;
                }
                continue;
            }
            if (entry == null || !entry.barHidden) {
                continue;
            }
            MenuItem row = rowFor(item);
            if (row == null) {
                continue;
            }
            if (dividerPending) {
                menu.addSeparator();
                dividerPending = false;
            }
            menu.add(row);
            rowSinceDivider = true;
        }
        return menu;
    }

    private void openOverflowMenu() {
        if (openMenu != null && openMenu.isOpen()) {
            return;
        }
        PopupMenu menu = new PopupMenu(overflowMenu());
        openMenu = menu;
        menu.observeClose(() -> {
            if (openMenu == menu) {
                openMenu = null;
            }
            moreButton.notifyExpanded();
            moreButton.invalidateAccessible();
        });
        menu.showFor(moreButton);
        moreButton.notifyExpanded();
        moreButton.invalidateAccessible();
    }

    /** Adds a vertical divider between items, inset per the bar's step. */
    public ToolBar addSeparator() {
        Ui.checkUiThread();
        return insertSeparator(moreButton);
    }

    /** {@link #addSeparator()} before {@code before}. Package-private, for {@link SelectionBar}. */
    ToolBar insertSeparator(Widget<?> before) {
        Ui.checkUiThread();
        Separator separator = Separator.vertical();
        ownSeparators.add(separator);
        // The inset cannot be applied here: a widget has no parent until add() returns, so
        // its step would resolve to the process default no matter what this bar declares.
        // Clear the memo instead and let the next measure push the resolved value.
        appliedSepInset = Float.NaN;
        return insertItem(separator, before);
    }

    /**
     * Overrides the gap between items, in points. Latches: the value survives every later
     * {@link ControlSize} change. Leave it alone to follow the step's {@code toolBarGap}.
     */
    public ToolBar gap(float newGap) {
        Ui.checkUiThread();
        this.gap = Math.max(0, newGap);
        this.gapExplicit = true;
        markNeedsLayout();
        return this;
    }

    /** The one gap expression: measure, layout and any future hit test must call this. */
    private float gapOf(SizeTokens t) {
        return gapExplicit ? gap : t.toolBarGap();
    }

    /**
     * Pushes {@code toolBarSepInset} onto the separators this bar created. Runs from measure
     * because that is the first point at which the tree is complete and the step is known,
     * and early enough that the new inset paints in the same frame. {@code setInset} marks
     * layout dirty (it cannot know the inset only moves ink), so the memo matters: without it
     * every measure would re-request a render forever.
     */
    private void syncSeparatorInsets(SizeTokens t) {
        // Prune every pass, not only when the value moves: a separator the app removed is no
        // longer ours to touch, and gating the prune on a value change leaked removed children
        // for as long as the step held still.
        ownSeparators.removeIf(separator -> separator.parent() != this);
        appliedSepInset = t.toolBarSepInset();
        for (int i = 0; i < ownSeparators.size(); i++) {
            // The internal form: no thread check, so measuring a ToolBar stays a pure geometry
            // call, and its own equality guard keeps this idempotent inside onMeasure.
            ownSeparators.get(i).setInsetInternal(appliedSepInset);
        }
    }

    @Override
    protected Size onMeasure(Constraints constraints) {
        SizeTokens t = Theme.of(this).tokensFor(this);
        syncSeparatorInsets(t);
        float pad = t.toolBarPad();
        float gapBetween = gapOf(t);
        float x = pad;
        float maxChildHeight = 0;
        List<Widget<?>> items = new ArrayList<>();
        for (Widget<?> item : items()) {
            if (participates(item)) {
                items.add(item);
            }
        }
        for (int i = 0; i < items.size(); i++) {
            // Height is UNBOUNDED here on purpose: this pass asks every item for its natural
            // height, since the bar's own height is derived from the tallest of them. Handing
            // down the incoming bound instead lets a stretchy item (Separator.vertical() fills
            // its constraint) claim the whole window and drag the bar with it, and it made
            // this pass disagree with onLayout, which offers the inner band. Stretch still
            // happens, in layout, against the band that measure produced.
            Size s = items.get(i).measure(
                    Constraints.loose(constraints.maxWidth(), Constraints.UNBOUNDED_LIMIT));
            x += s.width();
            if (i < items.size() - 1) {
                x += gapBetween;
            }
            maxChildHeight = Math.max(maxChildHeight, s.height());
        }
        return constraints.constrain(x + pad, maxChildHeight + 2 * pad);
    }

    @Override
    protected void onLayout() {
        SizeTokens t = Theme.of(this).tokensFor(this);
        float pad = t.toolBarPad();
        float gapBetween = gapOf(t);
        float innerH = Math.max(0, height() - 2 * pad);
        pruneEntries();

        List<Widget<?>> items = new ArrayList<>();
        for (Widget<?> item : items()) {
            if (participates(item)) {
                items.add(item);
            }
        }
        int n = items.size();
        Size[] sizes = new Size[n];
        for (int i = 0; i < n; i++) {
            sizes[i] = items.get(i).measure(Constraints.loose(width(), innerH));
        }
        boolean[] out = new boolean[n];
        boolean[] shown = shownWith(items, out);
        // Everything fits as it always did, or items leave, lowest priority first
        // and the trailing one first among equals, until the rest and the button fit.
        if (usedWidth(sizes, shown, pad, gapBetween, 0) > width() + 0.5f) {
            Size more = moreButton.measure(Constraints.loose(width(), innerH));
            float buttonRoom = more.width() + gapBetween;
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                if (canLeave(items.get(i))) {
                    order.add(i);
                }
            }
            order.sort((a, b) -> {
                int pa = entries.get(items.get(a)).priority;
                int pb = entries.get(items.get(b)).priority;
                return pa != pb ? Integer.compare(pa, pb) : Integer.compare(b, a);
            });
            for (int index : order) {
                out[index] = true;
                shown = shownWith(items, out);
                if (usedWidth(sizes, shown, pad, gapBetween, buttonRoom) <= width() + 0.5f) {
                    break;
                }
            }
        }

        int leaving = 0;
        for (int i = 0; i < n; i++) {
            if (out[i]) {
                leaving++;
            }
        }
        overflowCount = leaving;
        if (leaving > 0) {
            behindButton.clear();
            for (int i = 0; i < n; i++) {
                if (out[i]) {
                    behindButton.add(items.get(i));
                }
            }
        }

        // Apply: the bar's own visibility writes, heard by its observer as its own.
        Widget<?> focused = scene() != null ? scene().focusedWidget() : null;
        boolean focusMoved = false;
        boolean focusFromMore = false;
        adjusting = true;
        try {
            for (int i = 0; i < n; i++) {
                Widget<?> item = items.get(i);
                Entry entry = entries.get(item);
                if (shown[i]) {
                    if (entry != null && entry.barHidden) {
                        entry.barHidden = false;
                        item.setVisible(true);
                    }
                } else if (item.isVisible()) {
                    if (focused != null && isWithin(focused, item)) {
                        focusMoved = true;
                    }
                    if (entry != null) {
                        entry.barHidden = true;
                    }
                    item.setVisible(false);
                }
            }
            boolean needed = leaving > 0 || (openMenu != null && openMenu.isOpen());
            // The button holding the keyboard when nothing is behind it any more: a wider bar,
            // or an item the application hid. Hiding it drops the keyboard it holds.
            focusFromMore = !needed && focused == moreButton;
            moreButton.setVisible(needed);
            moreButton.setAccessibleIgnored(!needed);
        } finally {
            adjusting = false;
        }

        // Resolved once for the whole pass: two resolutions that disagreed inside one layout
        // would put one item against the leading edge and its neighbour against the other.
        // onMeasure deliberately does not read it — that pass sums a width (pad + items + gaps
        // + pad), which is the same number in either direction, and a measure that mirrored
        // would only make the two passes disagree about how wide the bar is.
        boolean rtl = isRightToLeft();
        float x = pad;
        for (int i = 0; i < n; i++) {
            if (!shown[i]) {
                continue;
            }
            Size s = sizes[i];
            float cy = pad + (innerH - s.height()) / 2;
            // The cursor walk is untouched and only the placed coordinate is reflected, which is
            // why the gap arithmetic and the equal end pads fall out unchanged: the leading and
            // trailing pad are the same token, so the reflection needs no correction term. The
            // vertical centring has no side and does not move.
            items.get(i).layoutBox(rtl ? width() - x - s.width() : x, cy, s.width(), s.height());
            x += s.width() + gapBetween;
        }
        if (moreButton.isVisible()) {
            Size s = moreButton.measure(Constraints.loose(width(), innerH));
            float cy = pad + (innerH - s.height()) / 2;
            // At the trailing end, after the last shown item, whichever way the bar reads.
            float bx = Math.min(x, Math.max(pad, width() - pad - s.width()));
            moreButton.layoutBox(rtl ? width() - bx - s.width() : bx, cy, s.width(), s.height());
        }
        if (focusMoved) {
            // The keyboard is never left on an invisible widget: the commands it was on are now
            // behind the button.
            moreButton.requestFocus();
        } else if (focusFromMore) {
            // Nor on nothing. The items that were behind the button are back, and the first of
            // them stands where it was; when none of them takes the keyboard, or the application
            // hid them itself, the last item of the bar that does is the nearest to that place.
            boolean given = false;
            for (int i = 0; i < behindButton.size() && !given; i++) {
                Widget<?> item = behindButton.get(i);
                given = item.parent() == this && giveKeyboard(firstStop(item));
            }
            for (int i = n - 1; i >= 0 && !given; i--) {
                given = shown[i] && giveKeyboard(firstStop(items.get(i)));
            }
        }
        if (!moreButton.isVisible()) {
            behindButton.clear();
        }
    }

    /** Asks the scene to put the keyboard on {@code stop}, and says whether it is there. */
    private boolean giveKeyboard(@Nullable Widget<?> stop) {
        if (stop == null) {
            return false;
        }
        stop.requestFocus();
        return scene() != null && scene().focusedWidget() == stop;
    }

    /** {@code w} or the first widget under it that takes the keyboard, or {@code null}. */
    private static @Nullable Widget<?> firstStop(Widget<?> w) {
        if (!w.isVisible() || !w.isEnabled()) {
            return null;
        }
        if (w.isFocusable()) {
            return w;
        }
        for (Widget<?> child : w.children()) {
            Widget<?> stop = firstStop(child);
            if (stop != null) {
                return stop;
            }
        }
        return null;
    }

    /** Whether {@code w} is {@code ancestor} or under it. */
    private static boolean isWithin(Widget<?> w, Widget<?> ancestor) {
        for (Widget<?> p = w; p != null; p = p.parent()) {
            if (p == ancestor) {
                return true;
            }
        }
        return false;
    }

    /** Forgets the items the application took out of the bar, and stops watching them. */
    private void pruneEntries() {
        entries.entrySet().removeIf(e -> {
            if (e.getKey().parent() == this) {
                return false;
            }
            if (e.getValue().visibility != null) {
                e.getValue().visibility.cancel();
            }
            return true;
        });
    }

    /**
     * Which items the bar shows when {@code out} have left: with none out, every item; otherwise
     * every item not out, except a divider without a shown item on both sides of it, or right
     * after another shown divider.
     */
    private static boolean[] shownWith(List<Widget<?>> items, boolean[] out) {
        int n = items.size();
        boolean[] shown = new boolean[n];
        boolean anyOut = false;
        for (boolean o : out) {
            anyOut |= o;
        }
        if (!anyOut) {
            // A bar that fits shows every item, its dividers wherever the application put them.
            java.util.Arrays.fill(shown, true);
            return shown;
        }
        int lastShown = -1;
        for (int i = 0; i < n; i++) {
            if (out[i]) {
                continue;
            }
            boolean divider = items.get(i) instanceof Separator;
            if (divider && (lastShown < 0 || items.get(lastShown) instanceof Separator)) {
                continue;
            }
            shown[i] = true;
            lastShown = i;
        }
        // A divider the shown run ends with has nothing after it.
        for (int i = n - 1; i >= 0; i--) {
            if (!shown[i]) {
                continue;
            }
            if (items.get(i) instanceof Separator) {
                shown[i] = false;
            } else {
                break;
            }
        }
        return shown;
    }

    /** The width the shown items take, with the pads, the gaps and {@code extra} for the button. */
    private static float usedWidth(Size[] sizes, boolean[] shown, float pad, float gap, float extra) {
        float w = 2 * pad + extra;
        int count = 0;
        for (int i = 0; i < sizes.length; i++) {
            if (shown[i]) {
                w += sizes[i].width();
                count++;
            }
        }
        return w + Math.max(0, count - 1) * gap;
    }

    @Override
    protected void onPaint(Canvas canvas) {
        Theme theme = Theme.of(this);
        SizeTokens t = theme.tokensFor(this);
        if (accent) {
            // The tint a badge of the accent tone takes, over the surface, and the accent's edge.
            Color fill = theme.surface().lerp(theme.primary(), theme.isDark() ? 0.26f : 0.12f);
            canvas.fillRoundRectWithBorder(0, 0, width(), height(), t.radiusMedium(), fill,
                    Strokes.BORDER, theme.primary());
            return;
        }
        canvas.fillRoundRectWithBorder(0, 0, width(), height(), t.radiusMedium(), theme.surface(),
                Strokes.BORDER, theme.outline());
    }

    /**
     * Describes this strip as one horizontal tool bar, and says nothing about what is in it.
     *
     * <p>The role is unconditional — not gated on holding items, on the step, or on the direction
     * — and it is the whole reason there is a node here at all. The class declares no name, is
     * never focusable and owns no synthetic child, so a bar that said nothing would be deleted as
     * scaffolding and its items hoisted into whatever holds it; and because the class paints its
     * own surface and border, that deletion would name a toolkit class in an application's log and
     * recommend striking it out, which on this widget takes every control in the bar with it.
     * Declaring the painting decorative is the wrong answer for the same reason: the filled surface
     * and the outline around it are the "these commands are one bar" fact, and that fact is exactly
     * what the role carries.
     *
     * <p>The orientation is fixed by the class and never read from the laid-out box. Layout only
     * ever advances along x and only ever centres on y, and there is no vertical mode to ask for;
     * the box, by contrast, is whatever the parent granted, so a bar squeezed into a tall, narrow
     * constraint would announce itself vertical to anyone who inferred the axis from it. Mirroring
     * does not reach it either: the bit names the axis the run of items lies along, and right to
     * left that is the same axis walked the other way.
     *
     * <p>No name is declared. The bar holds no string that names it, and one built here would have
     * no source to compare against, so it would allocate on every damaged frame to conclude that
     * nothing had moved. A tooltip names the node through the walk's free default, and an
     * application's own name wins over that and demotes the tooltip to the description. Nothing is
     * declared about an item either: a tool bar is not a selection container, so there is no
     * position in a set to hand down, and an item wrapped in a stretchy box would not be a direct
     * child for a hook to reach in any case. Two primitive writes and no string, so a damaged frame
     * that changed nothing costs no memory.
     *
     * @param a the node being described
     */
    @Override
    protected void onAccessibility(Accessibility a) {
        a.role(Accessible.Role.TOOL_BAR);
        a.state(Accessible.State.HORIZONTAL);
    }
}
