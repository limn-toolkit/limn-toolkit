package limn.components;

import limn.accessibility.Accessibility;
import limn.accessibility.Accessible;
import limn.components.internal.a11y.PopupOwnerAccessibility;
import limn.concurrent.Ui;
import limn.graphics.Canvas;
import limn.i18n.I18nString;
import limn.internal.lang.Checks;
import limn.scene.Constraints;
import limn.scene.Scene;
import limn.scene.Size;
import limn.scene.Widget;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Where a screen is in a hierarchy, root first: "Clients › ACME › Order 123". Every
 * level but the last is a button that goes back to it; the last is where the user is, and is text.
 *
 * <pre>{@code
 * Breadcrumbs<Node> crumbs = new Breadcrumbs<Node>()
 *         .setTextFunction(Node::title)
 *         .onNavigate(node -> show(node));
 * crumbs.setPath(List.of(clients, acme, order));
 * }</pre>
 *
 * <p><b>Going back</b> calls {@link #onNavigate} with the level; the path is the application's to
 * change, usually by the {@link #setPath} its navigation makes anyway.
 *
 * <p><b>When the levels do not fit,</b> middle levels collapse into a "…" button from the second
 * level onwards, "Clients › … › Order 123"; when even that does not fit, the first collapses too,
 * and the current level is cut with an ellipsis. The "…" opens a menu of the hidden levels in path
 * order. Between two levels a chevron points along the reading direction, "›" reading left to right
 * and "‹" reading right to left, and the levels' order is reflected with it.
 *
 * <p><b>The keyboard</b> is never left on a level or a button that is no longer shown. A level that
 * holds it when it collapses gives it to the "…"; the "…" keeps it through a new path while levels
 * are still hidden, and when every level fits again gives it to the level standing where it was,
 * the second, or the first of a path of two.
 *
 * <p><b>Sizes</b> are the step's: the levels are tertiary {@link Button}s and a strong
 * {@link Label}, the chevron is {@code chevronHalfW} on each side of its centre with
 * {@code spacingSmall} around it, in {@link Theme#textMuted}.
 *
 * <p><b>To an assistive technology</b> this is a group named "Breadcrumb" (an application's own
 * name wins), holding each level's button, then the current level's text described "Current
 * page". The "…" is a button that opens a popup, named "Show hidden levels" and described by the
 * hidden levels' names. The chevrons are paint. The toolkit has no navigation landmark, link role or
 * current state yet; this is what the three platforms' bridges carry today.
 *
 * @param <T> what a level is
 */
public final class Breadcrumbs<T> extends Widget<Breadcrumbs<T>> {

    private List<T> path = List.of();
    private @Nullable Function<? super T, String> textFunction;
    private @Nullable Function<? super T, limn.graphics.@Nullable Icon> iconFunction;
    private @Nullable Consumer<? super T> onNavigate;

    /** One widget per level, in path order: buttons, then the current level's label. */
    private final List<Widget<?>> crumbs = new ArrayList<>();
    private final Button more = new Button(I18nString.literal(""));
    private @Nullable PopupMenu openMenu;
    /** Which levels are collapsed into the "…", by the last layout. */
    private boolean[] collapsed = new boolean[0];
    /** The chevrons' centres, in this widget's coordinates, by the last layout. */
    private float[] chevrons = new float[0];
    private int chevronCount;
    private String hiddenDescription = "";

    /** Breadcrumbs with no levels. */
    public Breadcrumbs() {
        more.setStyle(Button.Style.TERTIARY);
        // Three dots, which have no direction to mirror: an icon-only button, named by its tooltip.
        more.setIcon(limn.graphics.SvgIcon.fromResource("/limn/components/icons/more.svg"));
        more.setTooltip(ComponentStrings.BREADCRUMBS_MORE);
        more.setAccessibleName(ComponentStrings.BREADCRUMBS_MORE);
        more.attachMenuOwner(new PopupOwnerAccessibility.Host() {
            @Override
            public boolean isOpen() {
                return openMenu != null && openMenu.isOpen();
            }

            @Override
            public void open() {
                openHiddenMenu();
            }

            @Override
            public void close() {
                if (openMenu != null) {
                    openMenu.close();
                }
            }
        });
        more.setVisible(false);
        more.setAccessibleIgnored(true);
        add(more);
    }

    /**
     * Shows a path, root first and the current level last. UI thread only.
     *
     * @param newPath the levels; may be empty
     * @return this widget
     */
    public Breadcrumbs<T> setPath(List<? extends T> newPath) {
        Ui.checkUiThread();
        path = List.copyOf(Objects.requireNonNull(newPath, "newPath"));
        rebuild();
        return this;
    }

    /** @return the levels shown, root first */
    public List<T> path() {
        return path;
    }

    /**
     * How a level is written. By default a level that is an {@link I18nString} is shown as it,
     * following the language, and any other is written by {@code String.valueOf}. UI thread only.
     *
     * @param text the function
     * @return this widget
     */
    public Breadcrumbs<T> setTextFunction(Function<? super T, String> text) {
        Ui.checkUiThread();
        textFunction = Objects.requireNonNull(text, "text");
        rebuild();
        return this;
    }

    /**
     * The icon a level is shown with, leading its text, or {@code null} for none: a drive or a
     * home for the root, a folder for the levels under it. None by default. UI thread only.
     *
     * @param icon the function, or {@code null} for no icons
     * @return this widget
     */
    public Breadcrumbs<T> setIconFunction(@Nullable Function<? super T, limn.graphics.@Nullable Icon> icon) {
        Ui.checkUiThread();
        iconFunction = icon;
        rebuild();
        return this;
    }

    /**
     * The application's response to the user choosing a level to go back to: a click, Space or
     * Enter on its button, a row of the "…" menu, an assistive technology's press. Never for the
     * current level.
     *
     * @param handler the handler, or {@code null} to clear the slot
     * @return this widget
     * @throws IllegalStateException if a handler is already registered
     */
    public Breadcrumbs<T> onNavigate(@Nullable Consumer<? super T> handler) {
        Ui.checkUiThread();
        this.onNavigate = Checks.handlerSlot(onNavigate, handler, "Breadcrumbs.onNavigate");
        return this;
    }

    /** What level {@code level} is called: see {@link #setTextFunction}. */
    private I18nString caption(T level) {
        if (textFunction == null && level instanceof I18nString localized) {
            return localized;
        }
        String text = textFunction != null ? textFunction.apply(level) : String.valueOf(level);
        return I18nString.literal(Objects.requireNonNullElse(text, ""));
    }

    private void navigate(T level) {
        if (onNavigate != null) {
            onNavigate.accept(level);
        }
    }

    private void rebuild() {
        Scene scene = scene();
        Widget<?> focused = scene != null ? scene.focusedWidget() : null;
        int focusedIndex = focused != null ? crumbs.indexOf(focused) : -1;
        for (Widget<?> crumb : crumbs) {
            remove(crumb);
        }
        crumbs.clear();
        int n = path.size();
        for (int i = 0; i < n; i++) {
            T level = path.get(i);
            I18nString text = caption(level);
            Widget<?> crumb;
            if (i < n - 1) {
                Button button = new Button(text);
                button.setStyle(Button.Style.TERTIARY);
                button.onAction(() -> navigate(level));
                if (iconFunction != null) {
                    button.setIcon(iconFunction.apply(level));
                }
                crumb = button;
            } else {
                Label current = new Label(text);
                current.setStrong(true);
                current.setOverflow(Label.Overflow.ELLIPSIS);
                current.setAccessibleDescription(ComponentStrings.BREADCRUMBS_CURRENT);
                if (iconFunction != null) {
                    current.setIcon(iconFunction.apply(level));
                }
                crumb = current;
            }
            crumbs.add(crumb);
            // The "…" sits after the first level, where the levels it holds would be.
            add(i == 0 ? 0 : children().size(), crumb);
        }
        // Keep the "…" right after the first level in the children, so tree order is path order.
        // It is left where it is when it is already there, which is every time but the first
        // path after none: taking it out of the tree would drop the keyboard it may be holding.
        if (n > 0 && children().indexOf(more) != 1) {
            remove(more);
            add(1, more);
        }
        collapsed = new boolean[n];
        if (focusedIndex >= 0 && focusedIndex < n - 1 && crumbs.get(focusedIndex).isFocusable()) {
            crumbs.get(focusedIndex).requestFocus();
        }
        markNeedsLayout();
    }

    /** The menu of the collapsed levels, as it would open now; package-private, for tests. */
    Menu hiddenMenu() {
        Menu menu = new Menu();
        for (int i = 0; i < path.size() && i < collapsed.length; i++) {
            if (collapsed[i]) {
                T level = path.get(i);
                menu.add(MenuItem.of(caption(level), () -> navigate(level)));
            }
        }
        return menu;
    }

    /** The "…" button; package-private, for tests. */
    Button moreButton() {
        return more;
    }

    /** The widget showing level {@code i}; package-private, for tests. */
    Widget<?> crumb(int i) {
        return crumbs.get(i);
    }

    private void openHiddenMenu() {
        if (openMenu != null && openMenu.isOpen()) {
            return;
        }
        PopupMenu menu = new PopupMenu(hiddenMenu());
        openMenu = menu;
        menu.observeClose(() -> {
            if (openMenu == menu) {
                openMenu = null;
            }
            more.notifyExpanded();
            more.invalidateAccessible();
        });
        menu.showFor(more);
        more.notifyExpanded();
        more.invalidateAccessible();
    }

    /**
     * The room a chevron takes between two shown levels: its own width and a little air. The
     * buttons beside it bring their padding, so the gap reads as a path and not as a row of
     * separate controls.
     */
    private static float chevronSlot(SizeTokens t) {
        return 2 * t.chevronHalfW() + t.spacingSmall();
    }

    /**
     * Where the current level's text starts inside its box: a button's caption inset, so its
     * text sits after the last chevron as every other level's does.
     */
    private static float currentInset(SizeTokens t) {
        return t.padH();
    }

    @Override
    protected Size onMeasure(Constraints constraints) {
        SizeTokens t = Theme.of(this).tokensFor(this);
        float w = 0;
        float h = 0;
        Constraints loose = Constraints.loose(Constraints.UNBOUNDED_LIMIT, constraints.maxHeight());
        for (int i = 0; i < crumbs.size(); i++) {
            Size s = crumbs.get(i).measure(loose);
            w += s.width();
            h = Math.max(h, s.height());
        }
        if (crumbs.size() > 1) {
            w += currentInset(t);
            w += (crumbs.size() - 1) * chevronSlot(t);
            h = Math.max(h, more.measure(loose).height());
        }
        return constraints.constrain(w, h);
    }

    @Override
    protected void onLayout() {
        SizeTokens t = Theme.of(this).tokensFor(this);
        int n = crumbs.size();
        float slot = chevronSlot(t);
        Constraints loose = Constraints.loose(Constraints.UNBOUNDED_LIMIT, height());
        float[] widths = new float[n];
        float[] heights = new float[n];
        for (int i = 0; i < n; i++) {
            Size s = crumbs.get(i).measure(loose);
            // The current level carries its inset in its width, so collapsing counts it.
            widths[i] = s.width() + (i == n - 1 && n > 1 ? currentInset(t) : 0);
            heights[i] = s.height();
        }
        Size moreSize = more.measure(loose);
        boolean[] out = new boolean[n];
        // The middle levels collapse from the second onwards, then the first; the
        // current level never does.
        for (int k = 0; k < n - 1; k++) {
            if (used(widths, out, slot, moreSize.width()) <= width() + 0.5f) {
                break;
            }
            out[k < n - 2 ? k + 1 : 0] = true;
        }
        boolean anyOut = false;
        for (boolean o : out) {
            anyOut |= o;
        }

        Scene scene = scene();
        Widget<?> focused = scene != null ? scene.focusedWidget() : null;
        boolean focusToMore = false;
        for (int i = 0; i < n; i++) {
            Widget<?> crumb = crumbs.get(i);
            if (out[i] && crumb == focused) {
                focusToMore = true;
            }
            crumb.setVisible(!out[i]);
        }
        // The "…" holding the keyboard when no level is hidden any more: a shorter path, or a
        // wider box. The keyboard goes to the level standing where the button was.
        boolean focusFromMore = !anyOut && more == focused;
        more.setVisible(anyOut);
        more.setAccessibleIgnored(!anyOut);
        collapsed = out;
        updateHiddenDescription();

        boolean rtl = isRightToLeft();
        float x = 0;
        chevronCount = 0;
        if (chevrons.length < n) {
            chevrons = new float[n];
        }
        boolean moreDone = false;
        boolean first = true;
        for (int i = 0; i < n; i++) {
            float w;
            float h;
            Widget<?> placed;
            if (out[i]) {
                if (moreDone) {
                    continue;
                }
                moreDone = true;
                placed = more;
                w = moreSize.width();
                h = moreSize.height();
            } else {
                placed = crumbs.get(i);
                w = widths[i];
                h = heights[i];
                if (i == n - 1) {
                    // The current level takes what is left, and its label cuts itself short.
                    w = Math.max(0, Math.min(w, width() - x - (first ? 0 : slot)));
                }
            }
            if (!first) {
                chevrons[chevronCount++] = rtl ? width() - (x + slot / 2) : x + slot / 2;
                x += slot;
            }
            if (!out[i] && i == n - 1 && n > 1) {
                float inset = currentInset(t);
                x += inset;
                w = Math.max(0, w - inset);
            }
            first = false;
            float y = (height() - h) / 2;
            placed.layoutBox(rtl ? width() - x - w : x, y, w, h);
            x += w;
        }
        if (focusToMore) {
            more.requestFocus();
        } else if (focusFromMore && n > 1) {
            // The second level is where the button stood; a path of two has only the first to
            // go back to. A path of one has nothing that takes the keyboard.
            crumbs.get(n > 2 ? 1 : 0).requestFocus();
        }
    }

    private void updateHiddenDescription() {
        StringBuilder names = new StringBuilder();
        String comma = ComponentStrings.COMBO_SEPARATOR.get();
        for (int i = 0; i < collapsed.length && i < path.size(); i++) {
            if (collapsed[i]) {
                if (names.length() > 0) {
                    names.append(comma);
                }
                names.append(caption(path.get(i)).get());
            }
        }
        String description = names.toString();
        if (!description.equals(hiddenDescription)) {
            hiddenDescription = description;
            more.setAccessibleDescription(description.isEmpty() ? (String) null : description);
        }
    }

    /** The width the shown levels take with the "…" and the chevrons between them. */
    private static float used(float[] widths, boolean[] out, float slot, float moreWidth) {
        float w = 0;
        int units = 0;
        boolean moreCounted = false;
        for (int i = 0; i < widths.length; i++) {
            if (out[i]) {
                if (!moreCounted) {
                    moreCounted = true;
                    w += moreWidth;
                    units++;
                }
                continue;
            }
            w += widths[i];
            units++;
        }
        return w + Math.max(0, units - 1) * slot;
    }

    @Override
    protected void onPaint(Canvas canvas) {
        if (chevronCount == 0) {
            return;
        }
        Theme theme = Theme.of(this);
        SizeTokens t = theme.tokensFor(this);
        float half = t.chevronHalfW();
        float cy = height() / 2;
        // Pointing along the reading direction: "›" left to right, "‹" right to left.
        float dir = isRightToLeft() ? -1 : 1;
        for (int i = 0; i < chevronCount; i++) {
            float cx = chevrons[i];
            canvas.drawLine(cx - dir * half / 2, cy - half, cx + dir * half / 2, cy, Strokes.BORDER,
                    theme.textMuted());
            canvas.drawLine(cx + dir * half / 2, cy, cx - dir * half / 2, cy + half, Strokes.BORDER,
                    theme.textMuted());
        }
    }

    /**
     * A group named "Breadcrumb", which an application's own name replaces. Its levels describe
     * themselves; the chevrons are paint.
     *
     * @param a the node being described
     */
    @Override
    protected void onAccessibility(Accessibility a) {
        a.role(Accessible.Role.GROUP);
        a.name(ComponentStrings.BREADCRUMBS_NAME);
    }
}
