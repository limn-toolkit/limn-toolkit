package limn.components;

import limn.accessibility.Accessibility;
import limn.accessibility.Accessible;
import limn.animation.Transition;
import limn.backend.Cursor;
import limn.components.internal.text.CodePoints;
import limn.components.internal.text.TextAccessibility;
import limn.components.internal.text.TextEditModel;
import limn.concurrent.Ui;
import limn.graphics.Canvas;
import limn.graphics.Color;
import limn.graphics.Font;
import limn.graphics.Rect;
import limn.graphics.ShapedText;
import limn.graphics.TextMetrics;
import limn.graphics.TextRuler;
import limn.i18n.I18n;
import limn.i18n.internal.LocaleServices;
import limn.input.Keys;
import limn.internal.lang.Checks;
import limn.math.Vec2;
import limn.scene.Change;
import limn.scene.Constraints;
import limn.scene.Size;
import limn.scene.Widget;
import limn.scene.event.CharEvent;
import limn.scene.event.KeyEvent;
import limn.scene.event.MouseEvent;
import limn.scene.event.PreeditEvent;
import org.jspecify.annotations.Nullable;

import java.text.BreakIterator;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Multiline text editor: hard line breaks (Enter), arrow navigation across
 * lines with a sticky column, mouse/Shift+arrow selection spanning lines,
 * clipboard shortcuts, blinking cursor, and both scrollbars: draggable
 * thumbs and wheel-responsive. Long lines scroll horizontally by default;
 * {@link #setSoftWrap} breaks them at the text column's edge instead, at the
 * opportunities the UI language's line-break rule finds, and the horizontal
 * axis goes quiet.
 *
 * <p>Colors come from the {@link Theme}, metrics from the {@link SizeTokens} row of the
 * {@link limn.scene.ControlSize} step resolved on this widget, and every stroke from
 * {@link Strokes}.
 *
 * <p><b>The content inset is anisotropic, and deliberately so.</b> Horizontally it is
 * {@code fieldPadH}, the same token {@link TextField} insets its text by, so a field and an
 * area stacked in a form put their first character on the same column. Vertically it is
 * {@code areaPad}: a text margin rather than a vertical-centring pad, which is why it is
 * its own token and nothing outside this widget has to agree with it.
 *
 * <p>The preferred box is derived per step to hold a roughly constant amount of visible
 * <em>content</em> rather than a constant box: an editor is where character count matters
 * most.
 *
 * <p><b>Every geometric question is asked of a shaped line, one per visible line.</b> Caret x, hit
 * testing and the selection band all come from the {@link ShapedText} of the line they concern
 * ({@link #shapedRow}) rather than from the measured width of a prefix of it, because with a
 * shaper in the pipeline the width of the first {@code n} characters of a line is not the width of
 * those characters inside it: they join, ligate, kern and <em>reorder</em> differently. The
 * consequences a user sees are that a click lands on the character under the pointer in mixed text,
 * that a selection crossing a direction boundary paints as the two or more boxes it really covers,
 * and that Left and Right move the caret by what is next <em>on the screen</em>.
 *
 * <p><b>Left and Right are visual; everything else is logical.</b> Home, End, word movement,
 * Backspace, Delete, Page and Up/Down all step through the <em>string</em>, because each has to
 * name a contiguous range: {@code Shift+Home} makes a selection and a selection is one range of the
 * buffer. So in right-to-left text Left and Ctrl+Left move the caret in opposite directions, which
 * is what Windows and GTK do and the lesser of the two evils.
 *
 * <p><b>Soft wrap is a row map, never a second copy of the document.</b> Wrapping, each hard
 * line holds the char offsets its rows start at (ints), a prefix sum turns a global row into a
 * line and back, and every geometry question &mdash; caret, click, selection band, scroll extent
 * &mdash; is asked of the row under it, through the same shaped-line window the unwrapped mode
 * paints from (unwrapped, a line simply <em>is</em> its one row). Building the map costs one
 * shaping per line and is paid when the text is replaced or the column width, font, ruler epoch
 * or locale moves; an <b>edit re-wraps only the lines it touched</b>, told apart by
 * {@link TextEditModel#lineDamage()}. That seam exists because re-deriving per-line state from
 * {@code textVersion()} alone means re-shaping the document per keystroke &mdash; the cliff
 * ADR&nbsp;031&nbsp;&sect;8.2 measured at 22&nbsp;ms per character typed &mdash; and a soft wrap
 * that reintroduced it would be a regression dressed as a feature.
 *
 * <p><b>The scrollbars do not follow the step</b>, so the overlay bars stay 15&nbsp;pt wide
 * while the pads shrink at the small steps and the bars float over more live text there. An
 * accepted cost: at XSMALL, prefer a trailing right margin in the surrounding layout if the
 * last column matters.
 */
public final class TextArea extends Widget<TextArea> {

    private static final double BLINK_SECONDS = 0.5;
    /**
     * The vertical-metrics probe. Ascender + descender in one string, so the line box it
     * reports is the tallest the face can produce and does not depend on the content.
     */
    private static final String PROBE = "Hg";

    private final TextEditModel model = new TextEditModel(false);
    private final ScrollBar vBar;
    private final ScrollBar hBar;
    private final ScrollGutters gutters = new ScrollGutters();
    private Consumer<String> onChange;
    /**
     * {@code < 0} means "unset": {@link #onMeasure} falls back to the resolved step's
     * {@code areaWidth}/{@code areaHeight}. A step cannot be read in a field initializer:
     * the widget has no parent yet and would latch the process default forever.
     */
    private float preferredWidth = -1;
    private float preferredHeight = -1;
    private float scrollX;
    private float scrollY;
    private boolean cursorVisible = true;
    private int blinkGeneration;
    // Active IME composition ("preedit"): shown inline at the cursor on its line,
    // underlined, NOT part of the model; the commit arrives as a CharEvent.
    private String preedit = "";
    private int preeditCaret;      // caret within the preedit, in chars
    private int preeditFocusStart; // char range of the focused (converting) block
    private int preeditFocusEnd;
    /** Widest measured line, cached; {@code < 0} = dirty. Recomputed only after edits. */
    private float cachedContentWidth = -1;
    /**
     * Each line's scanned width, the array {@link #cachedContentWidth} is the maximum of. Kept so
     * that an edit re-scans only the lines it touched ({@link #noteTextChanged}); null until the
     * first full scan, and while wrapping, where no line can be wider than the column.
     */
    private float[] lineWidths;
    /** The font the width cache was built under, half of its validity key. */
    private Font cachedWidthFont;
    /** Probe metrics under that font, the other half. See {@link #contentWidth}. */
    private TextMetrics cachedWidthProbe;
    /** Focus-ring fade: morphs the border between outline and focusRing. */
    private final Transition focusFade =
            new Transition(this).duration(Theme.of(this).animFocus).easing(Theme.of(this).animEasing)
                    // The fade morphs the BORDER and nothing else, so it repaints the border.
                    // Without this a Tab landing in a text area repainted every line of it eleven
                    // times over -- see Transition.damages.
                    .damages(this::damageBorder);
    private Validation validation = Validation.NONE;

    static {
        // As a text field: a field around an area sets the area's own state.
        limn.components.internal.FieldControls.ownBorder(TextArea.class, TextArea::setValidation);
    }
    /** Whether long lines wrap at the text column's edge instead of scrolling; see {@link #setSoftWrap}. */
    private boolean softWrap;
    /**
     * Sticky goal x for wrap-mode Up/Down/Page runs, in content space; {@code NaN} = unset. The
     * widget's own, beside the model's sticky goal <em>column</em>: a column is a count of chars
     * within a hard line, which is the right invariant while a line is one row and meaningless
     * once it is several. Cleared by everything that is not a vertical step, exactly as the
     * model clears its column.
     */
    private float goalX = Float.NaN;
    /** The caret box in widget-local coordinates and the scratch it is compared through. */
    private Rect caretBox;
    private final float[] caretScratch = new float[4];
    /** The string the accessible tree publishes and its key; see {@link #accessibleText}. */
    private String accessibleText = "";
    private long accessibleTextRevision;
    private long accessibleTextVersion = -1; // model.textVersion(); -1 forces the first build
    private boolean accessibleTextComposing;
    private int accessibleTextCursor = -1;
    private String accessibleTextPreedit = "";

    /** An empty editor. */
    public TextArea() {
        setFocusable(true);
        setCursor(Cursor.TEXT); // I-beam over editable text
        // The shared scrollbar component: same look/feel as every other scroller.
        // Each callback resolves the step itself: the ScrollBar children invoke these from
        // their OWN event handling, where there is no enclosing measure/paint pass to thread
        // a token record down from (the same reason caretRect() resolves).
        vBar = new ScrollBar(ScrollBar.Orientation.VERTICAL, new ScrollBar.Model() {
            @Override
            public float contentLength() {
                return contentHeight(tokens());
            }

            @Override
            public float viewportLength() {
                return viewHeight(tokens());
            }

            @Override
            public float offset() {
                return scrollY;
            }

            @Override
            public void setOffset(float value) {
                scrollY = value;
                clampScroll(tokens());
                invalidate();
            }
        }).setPolicy(ScrollBar.Policy.ALWAYS);
        hBar = new ScrollBar(ScrollBar.Orientation.HORIZONTAL, new ScrollBar.Model() {
            @Override
            public float contentLength() {
                return contentWidth(tokens());
            }

            @Override
            public float viewportLength() {
                return viewWidth(tokens());
            }

            @Override
            public float offset() {
                return scrollX;
            }

            @Override
            public void setOffset(float value) {
                scrollX = value;
                clampScroll(tokens());
                invalidate();
            }
        }).setPolicy(ScrollBar.Policy.ALWAYS);
        add(vBar);
        add(hBar);
    }

    // ------------------------------------------------------------------- API

    /** The full contents, lines joined by {@code \n}. */
    public String text() {
        return model.text();
    }

    /**
     * Replaces the contents, clearing the selection and undo history. Announces a {@code TEXT}
     * edit as {@code CODE} when the text moved, and reaches no handler; the undo history and the
     * caret are reset even when it is handed the string it already holds. UI thread only.
     */
    public TextArea setText(String text) {
        Ui.checkUiThread();
        boolean moved = !model.text().equals(text);
        selectionLeft = null; // the caret goes to the end of the new text, and that is what comes back
        long before = model.textVersion();
        model.setText(text);
        if (moved) {
            rangeLeft = null; // its offsets name characters of a text that is gone
        } else if (rangeLeft != null && rangeLeft[2] == before) {
            // The same text (a binding that writes its value back as the keyboard leaves): every
            // character is where it was, so what was selected is still there for the commands.
            // Only a record that was current: one an earlier, different text ended (a binding
            // that trims on blur and then hears its model echo the trimmed value) stays ended.
            rangeLeft[2] = model.textVersion();
        }
        scrollX = 0;
        scrollY = 0;
        goalX = Float.NaN;
        invalidateContentWidth();
        invalidate();
        if (moved) {
            announceTextEdit(Change.Origin.CODE);
        } else {
            model.clearCharDamage();
        }
        return this;
    }

    /**
     * Turns soft wrap on or off (default off: long lines scroll). Wrapping, a line wider than
     * the text column breaks at the opportunities {@link BreakIterator} finds under the
     * {@linkplain I18n#locale() UI language} &mdash; the same walk {@link Label} wraps with, so a
     * paragraph breaks in an editor exactly where it breaks in the prose beside it, unspaced CJK
     * and dictionary-segmented Thai included &mdash; and the horizontal axis goes quiet: nothing
     * overflows it, {@link #scrollXOffset()} pins at {@code 0}, and the horizontal bar shows no
     * thumb. Reading right to left every row is flush against the edge reading starts from, the
     * right one, exactly as unwrapped lines are.
     *
     * <p>Wrapped, Up, Down and Page move by <b>visual row</b> on a sticky goal <em>x</em>, where
     * unwrapped they move by hard line on the model's sticky goal column: a column is the right
     * invariant while a line is one row and meaningless once it is several. Left and Right step
     * onto the neighbouring row when the current one runs out, exactly as they already step onto
     * the neighbouring line. Home, End and Shift+Home stay hard-line and logical, as everywhere
     * else in the toolkit, so a selection is always one range of the buffer.
     *
     * <p>A caret whose index sits exactly on a soft break is two places on screen &mdash; the end
     * of one row and the start of the next &mdash; and the caret's
     * {@linkplain ShapedText.Affinity side} says which, the same side that already disambiguates
     * a direction boundary. The whitespace a break drops is not deleted: it hangs past the
     * margin, undrawn, and a caret inside it shows at the row's drawn end.
     *
     * <p>Toggling resets the horizontal scroll, because the axis changes meaning; the vertical
     * offset keeps its value and re-clamps against the new extent. UI thread only.
     */
    public TextArea setSoftWrap(boolean wrap) {
        Ui.checkUiThread();
        if (softWrap == wrap) {
            return this;
        }
        softWrap = wrap;
        scrollX = 0;
        goalX = Float.NaN;
        rowStartsByLine = null;
        rowOffsets = null;
        rowMapVersion = -1;
        rowMapOverlayLine = -1;
        rowMapGeneration++; // drops the shaped-row window: its slots were the other mode's rows
        invalidateContentWidth();
        markNeedsLayout();
        return this;
    }

    /** Whether long lines wrap at the text column's edge instead of scrolling. */
    public boolean isSoftWrap() {
        return softWrap;
    }

    /**
     * The application's response to the user editing the text: typing, pasting, undo and redo, an
     * IME commit, an assistive technology's set. Never for {@link #setText} or
     * {@link #insertText}, which are a caller's writes; to hear every edit whatever caused it,
     * {@linkplain #observeChanges watch} the area, which also hands over the edit's offsets.
     *
     * @param listener the handler, or {@code null} to clear the slot
     * @return this area
     * @throws IllegalStateException if a handler is already registered
     */
    public TextArea onChange(@Nullable Consumer<String> listener) {
        Ui.checkUiThread();
        this.onChange = Checks.handlerSlot(onChange, listener, "TextArea.onChange");
        return this;
    }

    @Override
    protected void handleUserChange(Change.Aspect aspect) {
        if (aspect == Change.Aspect.TEXT) {
            if (onChange != null) {
                onChange.accept(model.text());
            }
            return;
        }
        super.handleUserChange(aspect);
    }

    /**
     * Inserts {@code text} at the cursor (replacing any selection): a caller's write, announced
     * as a {@code TEXT} edit at {@code CODE}. UI thread.
     */
    public TextArea insertText(@Nullable String text) {
        Ui.checkUiThread();
        if (text == null || text.isEmpty()) {
            return this;
        }
        selectionLeft = null;
        model.insert(text);
        announceTextEdit(Change.Origin.CODE);
        ensureCursorVisible();
        resetBlink();
        invalidate();
        return this;
    }

    /** Sets the validation state; colors the border danger/warning/success. */
    public TextArea setValidation(Validation state) {
        Ui.checkUiThread();
        this.validation = Objects.requireNonNull(state, "state");
        invalidate();
        return this;
    }

    /** Convenience: {@code ERROR} when true, {@code NONE} when false. */
    public TextArea setError(boolean error) {
        return setValidation(error ? Validation.ERROR : Validation.NONE);
    }

    /** The current validation state, which drives the border's colour, as a text field's does. */
    public Validation validation() {
        return validation;
    }

    /** Hands a dimension back to its default, for {@link #setPreferredSize}. */
    public static final float UNSET = -1;

    /**
     * Overrides the step's {@code areaWidth}/{@code areaHeight}. {@link #UNSET} on either axis
     * (any negative is taken as it) restores that axis's token, so
     * {@code setPreferredSize(TextArea.UNSET, 150)} pins the height and lets the width follow the
     * step.
     */
    public TextArea setPreferredSize(float width, float height) {
        Ui.checkUiThread();
        this.preferredWidth = width;
        this.preferredHeight = height;
        markNeedsLayout();
        return this;
    }

    // ------------------------------------------------------------ caret and selection

    /** @return where the caret is, as a {@code char} offset into {@link #text()} */
    public int caretPosition() {
        return model.cursor();
    }

    /** @return where the selection starts, or the caret's offset when nothing is selected */
    public int selectionStart() {
        return model.selectionStart();
    }

    /** @return where the selection ends, or the caret's offset when nothing is selected */
    public int selectionEnd() {
        return model.selectionEnd();
    }

    /** @return the selected text, empty when nothing is selected */
    public String selectedText() {
        return model.selectedText();
    }

    /**
     * Puts the caret at an offset and selects nothing. See {@link #select(int, int)}.
     *
     * @param offset a {@code char} offset, from 0 to the text's length
     * @return this {@code TextArea}
     * @throws IndexOutOfBoundsException when {@code offset} is outside the text
     */
    public TextArea setCaretPosition(int offset) {
        return select(offset, offset);
    }

    /**
     * Selects from {@code anchor} to {@code caret}, and the caret ends at {@code caret}, so a
     * {@code caret} before the anchor is a selection made backwards, as Shift+Left makes one. An
     * offset inside a grapheme cluster (a combining mark, an emoji sequence) moves to the start of
     * that cluster, because a caret is never drawn inside one. Announces {@code SELECTION} as
     * {@code CODE} when the caret or the selection moved, and reaches no handler. UI thread only.
     *
     * @param anchor where the selection starts, a {@code char} offset from 0 to the text's length
     * @param caret  where it ends and the caret goes, likewise
     * @return this {@code TextArea}
     * @throws IndexOutOfBoundsException when either offset is outside the text
     */
    public TextArea select(int anchor, int caret) {
        Ui.checkUiThread();
        Objects.checkIndex(anchor, model.length() + 1);
        Objects.checkIndex(caret, model.length() + 1);
        int start = model.selectionStart();
        int end = model.selectionEnd();
        int before = model.cursor();
        int from = model.alignToGrapheme(anchor);
        int to = model.alignToGrapheme(caret);
        selectionLeft = null; // set while the area is away, it is what the keyboard comes back to
        model.setCursor(from, false);
        model.setCursor(to, from != to);
        goalX = Float.NaN;
        ensureCursorVisible();
        resetBlink();
        invalidate();
        if (model.selectionStart() != start || model.selectionEnd() != end || model.cursor() != before) {
            notifyChange(Change.of(Change.Aspect.SELECTION, Change.Origin.CODE));
        }
        return this;
    }

    /**
     * Selects the whole text, the caret at its end. See {@link #select(int, int)}.
     *
     * @return this {@code TextArea}
     */
    public TextArea selectAll() {
        return select(0, model.length());
    }

    /** The editing model, for this package's own tests. */
    TextEditModel model() {
        return model;
    }

    /**
     * Horizontal scroll offset in logical points, {@code 0} at the <b>leading</b> edge: the left
     * edge in a left-to-right subtree and the right edge in a right-to-left one. The range is
     * {@code [0, maxScrollX]} in both, so "scrolled to the start" is {@code 0} either way and a
     * reset on a content change needs no branch. Under {@linkplain #setSoftWrap soft wrap}
     * nothing overflows this axis and the offset stays {@code 0}.
     */
    public float scrollXOffset() {
        return scrollX;
    }

    /** Vertical scroll offset in logical points, {@code 0} at the first line. */
    public float scrollYOffset() {
        return scrollY;
    }

    /** Scrolls by a delta in logical points (clamped to the content). UI thread only. */
    public TextArea scrollBy(float dx, float dy) {
        Ui.checkUiThread();
        scrollX += dx;
        scrollY += dy;
        clampScroll(tokens());
        invalidate();
        return this;
    }

    // -------------------------------------------------------------- metrics

    /**
     * Entry-point resolve: one call, into a local, for the paths the toolkit enters from
     * outside a measure/paint pass (the scrollbar model callbacks, the async blink chain,
     * the public scroll API). Everything reached from measure, paint or an event handler
     * takes the record as a parameter instead; two resolutions that disagree inside one
     * component put the click on a different line from the one that was drawn.
     */
    private SizeTokens tokens() {
        return Theme.of(this).tokensFor(this);
    }

    private float lineHeight(SizeTokens t) {
        return textRuler().measure(PROBE, t.body()).lineHeight();
    }

    // Overlay scrollbars: the content uses the full padded area; the thin bars
    // float over the edge (in the padding gutter) instead of reserving a strip
    // that would clip the content on the right and bottom. See the class note on
    // what that costs at XSMALL, where the bar is wider than 2x the pad.
    //
    // The two axes read DIFFERENT tokens: fieldPadH across, areaPad down. Every
    // consumer of the horizontal inset (the clip, the translate, the caret clamp and the
    // press mapping) goes through these two or through the same pair of locals in the
    // paint/event pass; splitting the pad without moving all of them together lands a click
    // on a different character from the one under the pointer.
    /**
     * The text column: the box less its padding, and less any strip a reserved bar
     * has taken. Everything downstream (the clip, the caret's reveal, the two
     * bars' own models) is measured from here, so reserving a strip narrows the
     * text rather than letting a thumb sit on the end of a line.
     */
    private float viewWidth(SizeTokens t) {
        return Math.max(0, width() - 2 * t.fieldPadH() - gutters.verticalStrip());
    }


    /**
     * Physical left edge of the text column: the pad, plus the vertical bar's strip when that
     * bar is on this side. Reading right to left the bar takes the side reading ends on, which
     * is the left, so the column starts after it. {@link ScrollGutters} answers how much a strip
     * takes and never which side takes it, so the side is resolved here.
     */
    private float columnLeft(SizeTokens t) {
        return t.fieldPadH() + (isRightToLeft() ? gutters.verticalStrip() : 0);
    }

    /**
     * Where content space puts its <b>left</b> edge in this widget's own coordinates: the paint
     * translate, and the one conversion every click, caret and clamp goes through.
     *
     * <p>Reading left to right the content starts at the pad and {@code scrollX} pulls it back.
     * Reading right to left it is pushed out until its right edge meets the viewport's right
     * edge, and {@code scrollX} pushes it further, which is the same convention a
     * {@link ScrollView} uses: zero is the leading edge and the offset is a distance travelled.
     */
    private float contentOriginX(SizeTokens t) {
        return isRightToLeft()
                ? columnLeft(t) + viewWidth(t) - contentWidth(t) + scrollX
                : columnLeft(t) - scrollX;
    }

    /**
     * Where the visible window starts <b>in content coordinates</b>: what {@code scrollX} means
     * once the direction has been applied. It grows with {@code scrollX} one way round and
     * shrinks with it the other, which is all {@link #ensureCursorVisible} has to know.
     */
    private float viewStartX(SizeTokens t) {
        return columnLeft(t) - contentOriginX(t);
    }

    /**
     * Where one row puts its left edge inside content space (unwrapped, a line is its one row).
     * Reading left to right every row starts at zero; reading right to left each is flush
     * against the content's <em>right</em> edge, so a short row and a long one share the edge
     * reading starts from rather than the one it ends on. Wrapped, the content is exactly the
     * text column, so that edge is the column's own right edge.
     */
    private float rowOriginX(ShapedText row, SizeTokens t) {
        return isRightToLeft() ? contentWidth(t) - row.metrics().width() : 0;
    }

    private float viewHeight(SizeTokens t) {
        return Math.max(0, height() - 2 * t.areaPad() - gutters.horizontalStrip());
    }

    /**
     * Sets whether the bars float over the text or reserve strips of their own
     * (default {@link ScrollGutters.Layout#OVERLAY}, which is what prose wants).
     */
    public TextArea setBarLayout(ScrollGutters.Layout layout) {
        Ui.checkUiThread();
        gutters.setLayout(layout);
        markNeedsLayout();
        return this;
    }

    /** Whether the scrollbars overlay the text or reserve a gutter. */
    public ScrollGutters.Layout barLayout() {
        return gutters.layout();
    }

    /**
     * Widest line. Cached because measuring every line is O(lines) string scans plus a measure
     * per line, and it is consulted several times per paint/scroll event.
     *
     * <p><b>The cache is keyed on the metrics that produced it, not on a dirty flag alone</b>
     *. The flag is cleared by {@link #invalidateContentWidth}, which only the text-changing paths
     * call, so nothing clears it on the metrics path and the cache was <em>already</em>
     * stale after a runtime {@code Fonts.setDefaultFamily} switch: {@code Scene.relayout} only
     * marks measure caches dirty and never reaches a widget's private state. The size axis adds
     * a second such path, since a step change swaps the body font underneath the same text.
     * Validating against a probe measurement closes both without a cross-file hook, and it has
     * to be the <em>measurement</em> rather than the {@link Font}: a family re-bound underneath
     * {@code Font.DEFAULT_FAMILY} leaves the record identical and only its metrics move.
     *
     * <p><b>This scans the document, so it must not <em>hold</em> the document &mdash; and it must
     * not make the ruler hold it either.</b> One {@link ShapedText} kept per <em>painted</em> line
     * is the budget; one kept per line of the buffer is a second copy of a long document, and the
     * scrollbar's extent is the one question that has to look at every line. So the scan asks
     * {@link TextRuler#scanWidth} and keeps one float per line ({@link #lineWidths}), which is
     * what lets an edit re-scan the lines it touched and nothing else; the strings themselves are
     * kept at neither end.
     *
     * <p><b>{@code scanWidth} rather than {@code measure}, and the difference is the whole cost of
     * typing in a long document.</b> A shaping ruler answers {@code measure} by shaping into a
     * bounded memo, which is right for the strings a frame is about to paint and wrong for this
     * loop in every way a loop can be wrong for a cache: it touches every line, in the same cyclic
     * order, so past the memo's depth it misses on every line every time; it used to re-run on
     * every keystroke, because every edit dropped the cache and the {@link #ensureCursorVisible}
     * that follows the edit read it straight back (an edit now re-scans only the lines it
     * replaced, see {@link #noteTextChanged}, and the whole scan is for a font or ruler change);
     * and the memo is
     * process-wide, so on its way through it evicts the captions belonging to widgets that did
     * nothing, which then repaint cold. Measured on a 1000-line document, that is a whole
     * re-shaping of the document per character typed. A scan over text nobody is drawing must not
     * be what decides which strings live in a shared shape memo.
     *
     * <p><b>A scanned width is not guaranteed to be an upper bound on a shaped one, and where the
     * two differ the difference is not a hairline.</b> {@code scanWidth} is allowed to be the cheap
     * answer, and the backend's is: a sum of per-code-point advances, which resolves a face per
     * character where shaping resolves one per run. A space between two Hebrew words is scanned in
     * the Latin primary that covers it and shaped in the Hebrew face the run resolved to, and the
     * two faces disagree about how wide a space is. That is a per-seam difference in the
     * <em>wider</em> direction and it accumulates, so a 200-character Hebrew line can shape some ten
     * points wider than it scans. An extent short by ten points is not a rounding error &mdash;
     * {@link #ensureCursorVisible} asks for a scroll the clamp refuses, and the caret is painted
     * outside the clip and simply vanishes.
     *
     * <p>So the gap is now deliberate rather than a ruler's inconsistency, and
     * {@link #shapedWidthFloor} is load-bearing rather than defensive. It would be needed anyway:
     * {@link TextRuler} does not <em>promise</em> that any of its widths agree, and cannot &mdash;
     * the interface's own default {@code shape} measures a cluster at a time and loses the kern at
     * every cluster seam, so a ruler that inherits it disagrees with its own {@code measure} by
     * construction. A widget does not know which kind of ruler it has, and the failure mode of
     * assuming is a caret that vanishes rather than a line that is a hair short.
     *
     * <p>So the extent is the larger of the two answers this widget has: the measured maximum over
     * the whole document, and {@link #shapedWidthFloor}, the widest line it has actually shaped.
     * Those two together are exactly enough, and the reason is that <b>reaching a line is what
     * shapes it</b>: the caret's line goes through {@link #shapedRow} before the clamp reads this,
     * and a line whose ink is on screen was shaped to paint it. A line the user has never been near
     * contributes its measured width, which can only make the extent too small for text nobody can
     * see yet &mdash; and the moment they scroll to it, it is shaped and the extent is right.
     */
    private float contentWidth(SizeTokens t) {
        if (softWrap) {
            // Wrapped, the content is exactly as wide as the column it wraps to: nothing can
            // overflow the horizontal axis, the clamp pins scrollX at 0, and the bar has no
            // thumb to show. The scan below, the floor and their whole reconciliation problem
            // exist only where a line is allowed to be wider than the viewport.
            return viewWidth(t);
        }
        Font f = t.body();
        TextMetrics probe = textRuler().measure(PROBE, f);
        if (cachedContentWidth < 0 || lineWidths == null || !f.equals(cachedWidthFont)
                || !probe.equals(cachedWidthProbe)) {
            TextRuler ruler = textRuler();
            int lines = model.lineCount();
            float[] widths = new float[lines];
            float widest = 0;
            for (int line = 0; line < lines; line++) {
                widths[line] = ruler.scanWidth(model.lineText(line), f);
                widest = Math.max(widest, widths[line]);
            }
            lineWidths = widths;
            cachedContentWidth = widest;
            cachedWidthFont = f;
            cachedWidthProbe = probe;
            model.clearLineDamage();
        }
        return Math.max(cachedContentWidth, shapedWidthFloor);
    }

    /**
     * Re-scans only the lines an edit replaced and keeps every other width, so that a keystroke
     * costs one scan and not one per line of the document. The maximum is kept with it: an edit
     * that did not touch the widest line can only raise it, and one that did is the rare case
     * where the array is walked again, which is arithmetic over floats and asks the ruler nothing.
     */
    private void spliceLineWidths(TextEditModel.LineDamage damage) {
        int first = damage.firstLine();
        int removed = damage.oldLastLine() - first + 1;
        int inserted = damage.newLastLine() - first + 1;
        int lines = model.lineCount();
        if (first < 0 || removed < 0 || inserted < 0 || first + removed > lineWidths.length
                || lineWidths.length - removed + inserted != lines) {
            // Damage that does not describe the array held: a full scan is always right.
            cachedContentWidth = -1;
            lineWidths = null;
            return;
        }
        boolean widestRemoved = false;
        for (int line = first; line < first + removed; line++) {
            widestRemoved |= lineWidths[line] == cachedContentWidth;
        }
        float[] widths = new float[lines];
        System.arraycopy(lineWidths, 0, widths, 0, first);
        System.arraycopy(lineWidths, first + removed, widths, first + inserted,
                lineWidths.length - first - removed);
        TextRuler ruler = textRuler();
        float widest = widestRemoved ? 0 : cachedContentWidth;
        for (int line = first; line < first + inserted; line++) {
            widths[line] = ruler.scanWidth(model.lineText(line), cachedWidthFont);
            widest = Math.max(widest, widths[line]);
        }
        if (widestRemoved) {
            for (int line = 0; line < first; line++) {
                widest = Math.max(widest, widths[line]);
            }
            for (int line = first + inserted; line < lines; line++) {
                widest = Math.max(widest, widths[line]);
            }
        }
        lineWidths = widths;
        cachedContentWidth = widest;
    }

    /**
     * The widest line this widget has shaped since the last time its text, font or ruler moved:
     * the half of {@link #contentWidth} that a scan of measured widths cannot supply.
     *
     * <p>Fed on <em>every</em> call that hands out a shaping, not only on the calls that build one,
     * so that a reset re-fills from the values already held rather than waiting for them to be
     * rebuilt. Dropped wherever a held shaping is dropped, because a width from a line that has
     * since been edited away is scroll range over nothing.
     */
    private float shapedWidthFloor;

    /** Folds one shaped line into {@link #shapedWidthFloor} and hands it straight back. */
    private ShapedText noteShaped(ShapedText line) {
        shapedWidthFloor = Math.max(shapedWidthFloor, line.metrics().width());
        return line;
    }

    private float contentHeight(SizeTokens t) {
        return totalRows(t) * lineHeight(t);
    }

    private float maxScrollX(SizeTokens t) {
        return Math.max(0, contentWidth(t) - viewWidth(t));
    }

    private float maxScrollY(SizeTokens t) {
        return Math.max(0, contentHeight(t) - viewHeight(t));
    }

    /**
     * Both offsets into their ranges. The horizontal clamp keeps its form in both directions:
     * {@code scrollX} is a distance travelled from the leading edge, never a coordinate, so only
     * the translation that consumes it knows which way that is.
     */
    private void clampScroll(SizeTokens t) {
        scrollX = Math.max(0, Math.min(scrollX, maxScrollX(t)));
        scrollY = Math.max(0, Math.min(scrollY, maxScrollY(t)));
    }

    @Override
    protected Size onMeasure(Constraints constraints) {
        SizeTokens t = Theme.of(this).tokensFor(this);
        return constraints.constrain(
                preferredWidth >= 0 ? preferredWidth : t.areaWidth(),
                preferredHeight >= 0 ? preferredHeight : t.areaHeight());
    }

    /**
     * The first line's baseline, the very expression {@link #onPaint} draws line 0 with, taken
     * at {@code scrollY == 0}. Deliberately <em>not</em> scroll-dependent: the scroll offset is
     * view state, and a BASELINE row that re-aligned itself as the user scrolled would jitter.
     *
     * <p>No empty-text guard here, unlike the single-line controls. An editor always paints a
     * line box (the caret sits in it) whether or not the model holds text, so falling back to
     * {@code super.baselineOffset()} (the bottom edge) would make typing the first character
     * jump a whole ~140 pt row.
     */
    @Override
    protected float baselineOffset() {
        SizeTokens t = Theme.of(this).tokensFor(this);
        // areaPad, not fieldPadH: this is the VERTICAL inset, and only the horizontal one is
        // shared with TextField.
        return t.areaPad() + textRuler().measure(PROBE, t.body()).ascent();
    }

    @Override
    protected void onLayout() {
        // ScrollBar does NOT participate in the size axis: thickness() is
        // static and stays 15 pt at every step, so this reserves 15 at every step too.
        float t = ScrollBar.thickness();
        // Settle the strips first. Unwrapped the content does not move with the viewport (this
        // area scrolls long lines), so the sizes handed over are the same on either pass.
        // Wrapped, the height follows the width: contentWidth/contentHeight re-derive the row
        // map under each candidate viewport, and the second pass ScrollGutters may take is
        // exactly what settles a vertical bar whose strip re-wrapped the text a hair taller.
        SizeTokens tokens = tokens();
        gutters.resolve(width(), height(), vBar, hBar,
                (viewW, viewH) -> new Size(contentWidth(tokens), contentHeight(tokens)));
        boolean reserved = gutters.layout() == ScrollGutters.Layout.RESERVED;
        // Leave the corner square clear so the two bars never overlap and each thumb
        // reaches its own end (shortened by the other bar's thickness). Reserved, the
        // strips already are that square, and only on an axis that overflows.
        // Floored: both branches subtract a strip from a side that may be smaller than it. An
        // area laid out narrower than a bar is a legitimate box -- a collapsed pane, a zero
        // preferred size -- and Constraints refuses a negative extent, so the throw would come
        // out of the layout pass, where the scene's guard abandons the whole frame: nothing in
        // the window paints, and the tree that frame would have published is not published at
        // all. The widget itself survives a zero-width layout; every read of the caret is
        // already guarded for it.
        float vLen = Math.max(0, reserved ? height() - gutters.horizontalStrip() : height() - t);
        float hLen = Math.max(0, reserved ? width() - gutters.verticalStrip() : width() - t);
        // The vertical bar sits on the side reading ends on, and the horizontal one starts
        // after whatever strip that leaves, so the clear corner square is on the bar's own side.
        boolean rtl = isRightToLeft();
        vBar.measure(Constraints.tight(t, vLen));
        vBar.layoutBox(rtl ? 0 : width() - t, 0, t, vLen);
        hBar.measure(Constraints.tight(hLen, t));
        hBar.layoutBox(rtl ? width() - hLen : 0, height() - t, hLen, t);
        // Last, because the extent is only known once the strips are settled, and because nothing
        // else on a layout does it: clampScroll is reached from a wheel, a drag, a reveal and the
        // two bar models, and from none of them when the CONTENT shrinks under a standing offset.
        // Turning soft wrap off on an area scrolled to the bottom is the shipped case -- the
        // demo's own switch does it -- and it leaves an offset larger than the new maximum, which
        // paints a thumb past the end of its track and publishes a scroll percentage above one to
        // a client that is promised nought to one. setSoftWrap's own javadoc already claimed this
        // re-clamp happened.
        clampScroll(tokens);
    }

    // ---------------------------------------------------- cursor geometry

    /**
     * Top of line {@code line}'s box in content space: the one vertical anchor the baseline,
     * the selection band, the caret and the IME underline all derive from. Before this existed
     * the underline was placed from the <em>baseline</em> by a literal {@code +2} while
     * everything else was placed from the line top, two expressions that only look alike at
     * 14&nbsp;pt: at 19&nbsp;pt the underline landed 2.6&nbsp;pt above the descender's ink edge
     * and cut it.
     *
     * <p>The ink box is <em>top-aligned</em> in the line box rather than centred in it, which is
     * what keeps the painted baseline byte-identical: the two differ only by the face's line
     * gap, and every face the toolkit ships has {@code lineGap == 0}
     * ({@code lineHeight == ascent + descent}).
     */
    private static float lineTop(int line, float lineHeight) {
        return line * lineHeight;
    }

    /**
     * The caret in {@code line}'s own index space: {@link TextEditModel#caret()} rebased onto the
     * line and clamped into it. The side travels unchanged, because it is a property of the caret
     * and not of which line the caret is on.
     *
     * <p>Clamping rather than rejecting is the same rule {@link ShapedText} states for every index
     * it takes: a caret restored from a stale view, or read while the model has moved on, has to
     * produce a position rather than an exception.
     */
    private static ShapedText.Position lineLocal(ShapedText.Position caret, int lineStart,
                                                 ShapedText line) {
        return new ShapedText.Position(rowLocal(caret.charIndex(), lineStart, line),
                caret.affinity());
    }

    /**
     * {@link #lineLocal}'s clamp with no {@code Position} at either end: a buffer index rebased
     * onto one row, for the callers that hold the index and the side as two values.
     *
     * <p>It exists for the same reason {@link ShapedText#caretX(int, ShapedText.Affinity)} does.
     * The accessible tree reads the caret's x once per damaged frame, the blink guarantees a
     * damaged frame twice a second, and a pair minted only to be destructured on the next line is
     * a per-frame cost for a value read once and dropped.
     *
     * @param index    a buffer index, or a line-local one where the row's start is line-local too
     * @param rowStart where {@code row} begins in whatever space {@code index} is counted in
     * @param row      the row it is being rebased onto
     * @return the index inside {@code row}, clamped into it
     */
    private static int rowLocal(int index, int rowStart, ShapedText row) {
        return Math.max(0, Math.min(index - rowStart, row.text().length()));
    }

    /**
     * X of the caret within its row, including any in-progress composition up to the preedit
     * caret. The one expression the scroll clamp, the candidate window and the painted caret all
     * read, so those three cannot disagree about where the caret is.
     *
     * <p><b>Nothing is minted along the way</b>, and that is a cost contract rather than a style.
     * The caret rectangle the accessible tree publishes is built from this on every damaged frame,
     * and the widget whose caret blinks damages a frame twice a second whether or not anything
     * moved. Every branch therefore asks {@link ShapedText#caretX(int, ShapedText.Affinity)} with
     * an index and a side rather than building a {@link ShapedText.Position} to ask with, and takes
     * the side from {@link TextEditModel#caretAffinity()} rather than from
     * {@link TextEditModel#caret()}, which mints the pair.
     */
    private float caretContentX(SizeTokens t) {
        int line = model.lineOf(model.cursor());
        if (!preedit.isEmpty()) {
            // The composed line, not the committed one plus a measured preedit: Arabic and Indic
            // join across the seam the caret sits on, so three measurements are three wrong
            // numbers.
            int composedLocal = composedCaretInLine(line);
            if (softWrap) {
                syncRowMap(t);
                int[] starts = rowStartsByLine[line];
                int r = rowInLine(starts, composedLocal, ShapedText.Affinity.UPSTREAM);
                ShapedText rowShaped = composedRowAt(r, t);
                return rowOriginX(rowShaped, t)
                        + rowShaped.caretX(rowLocal(composedLocal, starts[r], rowShaped),
                                ShapedText.Affinity.UPSTREAM);
            }
            ShapedText composedForLine = composedLine(t);
            return rowOriginX(composedForLine, t)
                    + composedForLine.caretX(composedLocal, ShapedText.Affinity.UPSTREAM);
        }
        int row = caretRow(t);
        ShapedText shaped = shapedRow(row, t);
        int rowStart = model.lineStartOfLine(line) + rowStartInLine(row, line);
        return rowOriginX(shaped, t)
                + shaped.caretX(rowLocal(model.cursor(), rowStart, shaped), model.caretAffinity());
    }

    /**
     * Where the caret sits on the composed line: inside the preedit, at the preedit's own caret.
     *
     * <p>One expression, because the scroll clamp reads it through {@link #caretContentX} and
     * {@link #paintComposingRow} draws it, and a second copy is a caret painted somewhere the
     * scroll does not know it is.
     *
     * @param cursorAt the cursor's char offset within the committed line, which is where the
     *                 preedit begins inside the composed one
     */
    private ShapedText.Position composedCaret(int cursorAt) {
        // UPSTREAM is not arbitrary: the preedit caret TRAILS the text just typed, so the next
        // character of the same script appears where the caret is drawn.
        return new ShapedText.Position(composedCaretAt(cursorAt), ShapedText.Affinity.UPSTREAM);
    }

    /**
     * The same index without the pair, for the callers that already know the side is
     * {@link ShapedText.Affinity#UPSTREAM}: the caret x the accessible tree reads per damaged
     * frame, and the row the caret is on.
     *
     * @param cursorAt where the preedit begins, in whatever space the answer is wanted in
     * @return that offset advanced by the preedit's own caret
     */
    private int composedCaretAt(int cursorAt) {
        return cursorAt + Math.min(preeditCaret, preedit.length());
    }

    /** The composed caret's offset within {@code line}'s own composed text. */
    private int composedCaretInLine(int line) {
        return composedCaretAt(cursorInLine(line));
    }

    /**
     * The composed caret's offset into the <b>composed document</b>: the whole buffer with the
     * preedit spliced in at the cursor, which is the string {@link #accessibleText} publishes.
     *
     * <p>The cursor is clamped for the same reason {@link #cursorInLine} clamps: this is read on
     * the describe path, which runs on frames the widget did not ask for, and an offset past the
     * buffer is a number a client would hold rather than an exception the walk would throw.
     *
     * @return where a reader is told the caret is while a composition is open
     */
    private int composedCaretIndex() {
        return composedCaretAt(Math.min(model.cursor(), model.length()));
    }

    /**
     * The cursor's char offset within line {@code line}, clamped into that line's own text. From
     * the line-start index rather than from {@code lineText(line).length()}: this runs once per
     * paint of a composing line, and the substring would be built only to be measured.
     */
    private int cursorInLine(int line) {
        int start = model.lineStartOfLine(line);
        return Math.max(0, Math.min(model.cursor() - start, model.lineEnd(start) - start));
    }

    /**
     * The caret a click at a content-space point (already scroll- and inset-adjusted) asks for:
     * buffer index <em>and side</em>, because on a direction boundary the index alone names two
     * points on the line and the next arrow press has to leave from the one that was clicked.
     */
    private ShapedText.Position caretAtContent(float px, float py, SizeTokens t) {
        int row = Math.max(0, Math.min((int) (py / lineHeight(t)), totalRows(t) - 1));
        int line = lineOfRow(row);
        ShapedText shaped = shapedRow(row, t);
        // Out of content space and into this row's own: the two differ by where the row was
        // placed, which reading right to left is its flush-right offset and not zero.
        px -= rowOriginX(shaped, t);
        // Empty space to the right of the row means the LOGICAL end of the row: the hard end of
        // the line on its last row, the drawn end — before the whitespace hanging at the soft
        // break — on any other. On a row that ends in the direction opposite the paragraph's,
        // the nearest cluster to the right edge is not the last character, so hitTest's
        // clamp-to-nearest is wrong exactly here.
        ShapedText.Position hit = px > shaped.metrics().width()
                ? new ShapedText.Position(shaped.text().length(), ShapedText.Affinity.UPSTREAM)
                : shaped.hitTest(px);
        // No alignToGrapheme: hitTest already lands on a caret stop, and where the shaper's
        // clusters disagree with the grapheme rule — a Devanagari conjunct is the case that bites
        // — the shaper's win, because a caret cannot be placed inside a glyph.
        int local = rowStartInLine(row, line) + hit.charIndex();
        if (softWrap && !preedit.isEmpty() && line == rowMapOverlayLine) {
            // The map holds the composed rows for this line; the model's cursor lives in the
            // committed text, so a click inside the preedit lands at the composition point.
            local = composedToCommitted(local, line);
        }
        return new ShapedText.Position(model.lineStartOfLine(line) + local, hit.affinity());
    }

    /** A char offset in the composed line mapped back to the committed buffer's line. */
    private int composedToCommitted(int composedLocal, int line) {
        int at = cursorInLine(line);
        if (composedLocal <= at) {
            return composedLocal;
        }
        return composedLocal >= at + preedit.length() ? composedLocal - preedit.length() : at;
    }

    // ------------------------------------------------------- shaped row cache

    /**
     * The shaped form of one row &mdash; the whole line unwrapped, its slice of the line under
     * soft wrap &mdash; held rather than recomputed: shaping is the expensive half of drawing
     * text, and the answer is needed twice per frame &mdash; once to place the caret and the
     * selection, once to paint &mdash; and those two have to agree.
     *
     * <p><b>Bounded by the viewport, never by the document.</b> The window array covers the rows
     * {@link #onPaint} is about to draw; anything outside it (the caret's row while it is still
     * scrolled away, the row under a drag that has left the viewport) goes through the one-slot
     * spill, so a query off screen costs one shaping and never grows the cache to the size of the
     * buffer. Holding every row a long document has would be a second copy of the text, and the
     * viewport is the only part any repaint touches.
     *
     * <p>Slots fill lazily, which is what makes a keystroke cost one shaping rather than two: the
     * edit invalidates the window, {@link #ensureCursorVisible} shapes the caret's row into its
     * slot, and the paint that follows finds it there.
     *
     * <p>While a composition is up, the composing line's rows come from {@link #composedRowAt}
     * rather than from a slot: they are shapings of the <em>composed</em> text, keyed on a
     * preedit the window cannot see.
     */
    private ShapedText shapedRow(int row, SizeTokens t) {
        Font f = t.body();
        TextRuler ruler = textRuler();
        syncRowMap(t);
        syncRowWindow(f, ruler);
        int line = lineOfRow(row);
        if (softWrap && !preedit.isEmpty() && line == rowMapOverlayLine) {
            return noteShaped(composedRowAt(row - rowOffsets[line], t));
        }
        int slot = row - cachedFirstRow;
        if (cachedRows != null && slot >= 0 && slot < cachedRows.length) {
            ShapedText held = cachedRows[slot];
            if (held == null) {
                held = shapeRow(ruler, line, row, f);
                cachedRows[slot] = held;
            }
            return noteShaped(held);
        }
        if (spilledRow == null || spilledRowIndex != row) {
            spilledRow = shapeRow(ruler, line, row, f);
            spilledRowIndex = row;
        }
        return noteShaped(spilledRow);
    }

    /** One row's shaped form, built fresh: the whole line unwrapped, a trimmed slice wrapped. */
    private ShapedText shapeRow(TextRuler ruler, int line, int row, Font f) {
        String lineText = model.lineText(line);
        if (!softWrap) {
            return shapeOneLine(ruler, lineText, f);
        }
        // Every row is shaped at the LINE's base direction, never its own first-strong
        // resolution: the line decided where it broke, and a row of digits and punctuation
        // inside a right-to-left line would come out left to right — disagreeing with the line
        // that decided — if it re-derived. The same rule, for the same reason, as Label.wrapText.
        ShapedText.Direction base = ShapedText.Direction.of(lineText, neutralBase());
        return ruler.shape(rowText(lineText, rowStartsByLine[line], row - rowOffsets[line]),
                f, base);
    }

    /**
     * The text one row draws: its slice of the line, with the whitespace hanging at a soft break
     * dropped. Only a soft cut trims &mdash; the last row runs to the hard end of its line, where
     * a trailing space is content the caret sits after, exactly as it is unwrapped. The hung
     * whitespace is not deleted, merely undrawn: its indices stay on this row, and a caret in
     * them clamps to the drawn end.
     */
    private static String rowText(String lineText, int[] starts, int r) {
        int start = starts[r];
        if (r + 1 == starts.length) {
            return start == 0 ? lineText : lineText.substring(start);
        }
        return lineText.substring(start, LineBreaks.trimEnd(lineText, start, starts[r + 1]));
    }

    /**
     * Drops every held shaping whose inputs have moved. One guard for the window and the spill
     * alike: a stale value surviving in one because the other happened to be consulted is the
     * shape of bug that puts the caret a run away from the click, one keystroke later.
     *
     * <p>Keyed on {@link TextEditModel#textVersion()} rather than through
     * {@link ShapedText#matches}: {@code model.lineText} builds a fresh {@code String} every call,
     * so {@code matches} would miss its identity fast path and pay a character scan per line per
     * paint. The font and the ruler's {@linkplain TextRuler#epoch() epoch} are the other two thirds
     * of that same test, and the epoch is the part that catches what the widget cannot see &mdash;
     * a family re-bound underneath {@code Font.DEFAULT_FAMILY}, a face evicted and closed. The
     * row-map generation is the wrap-mode third: a slot names a global <em>row</em>, and a map
     * that re-wrapped has renamed every row after the edit.
     */
    private void syncRowWindow(Font f, TextRuler ruler) {
        long version = model.textVersion();
        long epoch = ruler.epoch();
        ShapedText.Direction base = neutralBase();
        if (version == cachedTextVersion && f.equals(cachedRowFont) && epoch == cachedRowEpoch
                && base == cachedRowBase && rowMapGeneration == cachedRowGeneration) {
            return;
        }
        if (cachedRows != null) {
            Arrays.fill(cachedRows, null);
        }
        spilledRow = null;
        spilledRowIndex = -1;
        // Every width in the floor came from a value being dropped on the two lines above, so it
        // goes with them. It re-fills from the next shaping, which is the same pass that needed it.
        shapedWidthFloor = 0;
        cachedTextVersion = version;
        cachedRowFont = f;
        cachedRowEpoch = epoch;
        cachedRowBase = base;
        cachedRowGeneration = rowMapGeneration;
    }

    /**
     * One line, shaped for the direction the surrounding interface reads. The first-strong rule
     * still decides everything a strong character can decide; the fallback is what this widget
     * knows and the string does not.
     */
    private ShapedText shapeOneLine(TextRuler ruler, String text, Font f) {
        return ruler.shape(text, f, ShapedText.Direction.of(text, neutralBase()));
    }

    /** Points the window at the rows about to be painted, dropping slots that now name others. */
    private void setRowWindow(int firstRow, int count) {
        if (cachedRows == null || cachedRows.length != count) {
            cachedRows = new ShapedText[count];
        } else if (cachedFirstRow != firstRow) {
            Arrays.fill(cachedRows, null);
        }
        cachedFirstRow = firstRow;
    }

    /**
     * {@link ShapedText#selection(int, int, float[])} into {@link #spans}, grown to the exact
     * bound the value states. The buffer form and not the list: a selection drag repaints at frame
     * rate, and the list form puts a list and a record per box on the floor each time.
     *
     * @return how many boxes were written; box {@code i} is {@code spans[2i] .. spans[2i + 1]}
     */
    private int fillSpans(ShapedText line, int from, int to) {
        int need = 2 * line.runs().size();
        if (spans.length < need) {
            spans = new float[need];
        }
        return line.selection(from, to, spans);
    }

    /** The shaped viewport window; slot {@code i} is row {@code cachedFirstRow + i}. */
    private ShapedText[] cachedRows;
    private int cachedFirstRow = -1;
    private long cachedTextVersion = -1;
    /** The font the window and the spill were shaped under, part of their validity key. */
    private Font cachedRowFont;
    /** The ruler epoch they were shaped under, another part. See {@link #syncRowWindow}. */
    private long cachedRowEpoch = -1;
    /**
     * The neutral fallback they were shaped under. Part of the key because this cache is
     * hand-written and never asks {@link ShapedText#matches}: a direction change is invisible to
     * the version, the font and the epoch alike, and the lines it produced are wrong by a
     * fraction of a point in every geometry query asked of them.
     */
    private ShapedText.Direction cachedRowBase;
    /** The row-map generation the slots were filled under; see {@link #syncRowWindow}. */
    private int cachedRowGeneration = -1;
    /** One row outside the window, shaped on demand; see {@link #shapedRow}. */
    private ShapedText spilledRow;
    private int spilledRowIndex = -1;
    /** Selection boxes, reused across paints; see {@link #fillSpans}. */
    private float[] spans = new float[8];

    // ------------------------------------------------------------- soft-wrap row map

    /** One shared answer for the overwhelmingly common line that fits: a single row at 0. */
    private static final int[] SINGLE_ROW = {0};
    /** Per line, the char offsets its rows start at; {@code null} until soft wrap builds it. */
    private int[][] rowStartsByLine;
    /** Prefix sums of rows per line: {@code rowOffsets[i]} is the global row line {@code i} starts at. */
    private int[] rowOffsets;
    private long rowMapVersion = -1;
    private Font rowMapFont;
    private long rowMapEpoch = -1;
    private ShapedText.Direction rowMapBase;
    private float rowMapBudget = -1;
    private Locale rowMapLocale;
    /** The preedit (by identity, like {@link #composedPreedit}) the map was built with. */
    private String rowMapPreedit = "";
    /** The line whose entry holds COMPOSED row starts while a composition is up; -1 = none. */
    private int rowMapOverlayLine = -1;
    /** Bumped whenever the map is rebuilt or spliced; the row window and the composed rows key on it. */
    private int rowMapGeneration;
    /** Shaped composed rows while composing under wrap, lazily filled; see {@link #composedRowAt}. */
    private ShapedText[] composedRowShapes;
    private ShapedText composedRowShapesFor;
    private int composedRowShapesGeneration = -1;

    /**
     * Brings the row map up to date with everything it is derived from: the text, the column
     * width, the font, the ruler epoch, the neutral base, the break locale, and the composition.
     *
     * <p><b>A full pass shapes every line once</b>, and is paid exactly when one of the
     * whole-document inputs moves: the text replaced, the column resized, the font or locale
     * switched, the epoch bumped. That is the honest price of wrapping &mdash; a break position is
     * a fact about shaped advances, and a map built from anything cheaper puts rows a few points
     * past the column and the caret outside the clip. What must <em>not</em> pay it is the
     * keystroke: an edit re-wraps only the lines {@link TextEditModel#lineDamage()} names, spliced
     * into the map it already has, and the prefix sums are rebuilt from ints alone. A composition
     * is the same splice in miniature: the composing line's entry holds the <em>composed</em>
     * text's rows while the preedit is up, so the rows below it move honestly when the
     * composition grows a row, and the entry is re-derived from the committed text the moment it
     * ends.
     */
    private void syncRowMap(SizeTokens t) {
        if (!softWrap) {
            return;
        }
        Font f = t.body();
        TextRuler ruler = textRuler();
        float budget = viewWidth(t);
        long epoch = ruler.epoch();
        ShapedText.Direction base = neutralBase();
        Locale locale = I18n.locale();
        long version = model.textVersion();
        int overlayLine = preedit.isEmpty() ? -1 : model.lineOf(model.cursor());
        boolean frameMatches = rowStartsByLine != null && f.equals(rowMapFont)
                && epoch == rowMapEpoch && base == rowMapBase && budget == rowMapBudget
                && locale.equals(rowMapLocale);
        boolean textMatches = frameMatches && version == rowMapVersion;
        if (textMatches && preedit == rowMapPreedit && overlayLine == rowMapOverlayLine) {
            return;
        }
        BreakIterator breaks = LocaleServices.lineBreaks(locale);
        TextEditModel.LineDamage damage = model.lineDamage();
        int lineCount = model.lineCount();
        if (textMatches) {
            // Only the composition moved: re-derive the line it left and the line it covers.
            // The committed text under both is unchanged, so nothing else can have.
            if (rowMapOverlayLine >= 0 && rowMapOverlayLine != overlayLine
                    && rowMapOverlayLine < lineCount) {
                rowStartsByLine[rowMapOverlayLine] =
                        lineRowStarts(rowMapOverlayLine, -1, t, ruler, f, breaks, budget);
            }
            if (overlayLine >= 0) {
                rowStartsByLine[overlayLine] =
                        lineRowStarts(overlayLine, overlayLine, t, ruler, f, breaks, budget);
            }
        } else if (frameMatches && damage != null
                && rowStartsByLine.length - 1 - damage.oldLastLine()
                        == lineCount - 1 - damage.newLastLine()
                // An entry holding composed rows may only survive a splice re-derived, so the
                // damage has to cover it; a composition running through an edit it did not cause
                // is the rare case, and a full pass there is correct rather than clever.
                && (rowMapOverlayLine < 0 || (rowMapOverlayLine >= damage.firstLine()
                        && rowMapOverlayLine <= damage.oldLastLine()))) {
            spliceRowMap(damage, overlayLine, t, ruler, f, breaks, budget, lineCount);
        } else {
            rowStartsByLine = new int[lineCount][];
            for (int line = 0; line < lineCount; line++) {
                rowStartsByLine[line] =
                        lineRowStarts(line, overlayLine, t, ruler, f, breaks, budget);
            }
        }
        rebuildRowOffsets();
        rowMapGeneration++;
        rowMapVersion = version;
        rowMapFont = f;
        rowMapEpoch = epoch;
        rowMapBase = base;
        rowMapBudget = budget;
        rowMapLocale = locale;
        rowMapPreedit = preedit;
        rowMapOverlayLine = overlayLine;
        model.clearLineDamage();
    }

    /**
     * Re-derives the damaged lines and keeps everything the edit did not touch: the prefix by
     * position, the suffix shifted to follow the new last damaged line. The counts agree by
     * {@link TextEditModel.LineDamage}'s contract, which {@link #syncRowMap} has already checked.
     */
    private void spliceRowMap(TextEditModel.LineDamage damage, int overlayLine, SizeTokens t,
                              TextRuler ruler, Font f, BreakIterator breaks, float budget,
                              int lineCount) {
        if (lineCount == rowStartsByLine.length) {
            // The common keystroke: no line added or removed, so the damaged entries are
            // replaced in place and nothing per-line is allocated.
            for (int line = damage.firstLine(); line <= damage.newLastLine(); line++) {
                rowStartsByLine[line] = lineRowStarts(line, overlayLine, t, ruler, f, breaks,
                        budget);
            }
            return;
        }
        int[][] old = rowStartsByLine;
        int[][] next = new int[lineCount][];
        System.arraycopy(old, 0, next, 0, damage.firstLine());
        for (int line = damage.firstLine(); line <= damage.newLastLine(); line++) {
            next[line] = lineRowStarts(line, overlayLine, t, ruler, f, breaks, budget);
        }
        int suffix = lineCount - 1 - damage.newLastLine();
        System.arraycopy(old, damage.oldLastLine() + 1, next, damage.newLastLine() + 1, suffix);
        rowStartsByLine = next;
    }

    /** Row starts for one line as it will be painted: the composed text on the composing line. */
    private int[] lineRowStarts(int line, int overlayLine, SizeTokens t, TextRuler ruler, Font f,
                                BreakIterator breaks, float budget) {
        if (line == overlayLine) {
            return computeRowStarts(composedLine(t), budget, breaks);
        }
        String text = model.lineText(line);
        if (text.isEmpty()) {
            return SINGLE_ROW;
        }
        return computeRowStarts(shapeOneLine(ruler, text, f), budget, breaks);
    }

    /**
     * Where one line's rows start, by the shared break walk ({@link LineBreaks#rowEnd}). Unlike
     * {@link Label#wrapText}, <b>every segment becomes a row</b>, a whitespace-only one included:
     * rows must tile the line, because every buffer index has to live on some row for the caret
     * to have somewhere to be. What {@code Label} handles by skipping, this handles by trimming
     * at draw time ({@link #rowText}).
     */
    private static int[] computeRowStarts(ShapedText paragraph, float budget,
                                          BreakIterator breaks) {
        String text = paragraph.text();
        if (budget <= 0 || paragraph.metrics().width() <= budget) {
            return SINGLE_ROW;
        }
        breaks.setText(text);
        int[] starts = new int[4];
        int count = 1;
        int start = 0;
        while (true) {
            int end = LineBreaks.rowEnd(paragraph, breaks, start, budget);
            if (end >= text.length()) {
                break;
            }
            if (count == starts.length) {
                starts = Arrays.copyOf(starts, count * 2);
            }
            starts[count++] = end;
            start = end;
        }
        return count == 1 ? SINGLE_ROW : Arrays.copyOf(starts, count);
    }

    private void rebuildRowOffsets() {
        int lines = rowStartsByLine.length;
        if (rowOffsets == null || rowOffsets.length != lines + 1) {
            rowOffsets = new int[lines + 1];
        }
        int rows = 0;
        for (int line = 0; line < lines; line++) {
            rowOffsets[line] = rows;
            rows += rowStartsByLine[line].length;
        }
        rowOffsets[lines] = rows;
    }

    /** Rows in the whole document; the line count while soft wrap is off. Syncs the map. */
    private int totalRows(SizeTokens t) {
        if (!softWrap) {
            return model.lineCount();
        }
        syncRowMap(t);
        return rowOffsets[rowStartsByLine.length];
    }

    /**
     * The line global row {@code row} belongs to; the row itself while soft wrap is off. Wrapped
     * callers reach this behind a sync ({@link #totalRows}, {@link #shapedRow},
     * {@link #caretRow}), so the map is current when the search runs.
     */
    private int lineOfRow(int row) {
        if (!softWrap) {
            return row;
        }
        int lo = 0;
        int hi = rowStartsByLine.length - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (rowOffsets[mid] <= row) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    /** The char offset within line {@code line} at which global row {@code row} starts; 0 unwrapped. */
    private int rowStartInLine(int row, int line) {
        return softWrap ? rowStartsByLine[line][row - rowOffsets[line]] : 0;
    }

    /**
     * Which of a line's rows a caret at {@code local} sits on. An index exactly on a soft break
     * is two places on the screen &mdash; the end of one row and the start of the next &mdash;
     * and the caret's side says which: {@code UPSTREAM} trails what precedes the break, so it
     * stays on the earlier row. The same {@link ShapedText.Affinity} that disambiguates a
     * direction boundary, doing the same job one level up, which is why no second flag exists.
     */
    private static int rowInLine(int[] starts, int local, ShapedText.Affinity affinity) {
        int lo = 0;
        int hi = starts.length - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (starts[mid] <= local) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        if (lo > 0 && starts[lo] == local && affinity == ShapedText.Affinity.UPSTREAM) {
            lo--;
        }
        return lo;
    }

    /**
     * The caret's global row: its line while soft wrap is off; wrapped, the row its index and
     * side name ({@link #rowInLine}). While a composition is up the map holds the composed rows
     * for the caret's line, so the caret is located in the composed text, at the preedit's own
     * caret.
     */
    private int caretRow(SizeTokens t) {
        int line = model.lineOf(model.cursor());
        if (!softWrap) {
            return line;
        }
        syncRowMap(t);
        int[] starts = rowStartsByLine[line];
        if (starts.length == 1) {
            return rowOffsets[line];
        }
        int local;
        ShapedText.Affinity affinity;
        if (!preedit.isEmpty()) {
            local = composedCaretInLine(line);
            affinity = ShapedText.Affinity.UPSTREAM;
        } else {
            local = Math.max(0, model.cursor() - model.lineStartOfLine(line));
            affinity = model.caretAffinity();
        }
        return rowOffsets[line] + rowInLine(starts, local, affinity);
    }

    /**
     * The composed line's rows, shaped on demand while a composition is up: what the composing
     * line paints and measures instead of window slots, because these are shapings of the
     * <em>composed</em> text, keyed on a preedit the window's key cannot see. Dropped with the
     * generation, which moves whenever the map (the row boundaries these slice by) does.
     */
    private ShapedText composedRowAt(int r, SizeTokens t) {
        ShapedText line = composedLine(t);
        int[] starts = rowStartsByLine[rowMapOverlayLine];
        if (composedRowShapes == null || composedRowShapesFor != line
                || composedRowShapesGeneration != rowMapGeneration) {
            composedRowShapes = new ShapedText[starts.length];
            composedRowShapesFor = line;
            composedRowShapesGeneration = rowMapGeneration;
        }
        ShapedText held = composedRowShapes[r];
        if (held == null) {
            held = textRuler().shape(rowText(line.text(), starts, r), t.body(),
                    line.baseDirection());
            composedRowShapes[r] = held;
        }
        return held;
    }

    /**
     * One Left or Right press: a step <b>on the screen</b>, and the row change when there is no
     * step left to take on this row. Unwrapped a row is a hard line; wrapped it is one visual
     * row, so the same {@code false} that used to change line now also crosses a soft break,
     * with no second rule.
     *
     * <p>The model answers the step over the row's own shaping and reports whether anything
     * moved; {@code false} means the caret was already at that visual edge, and the row change is
     * this widget's because the model holds no rows. The caret enters the neighbouring row at
     * <em>its</em> opposite edge, and the two edge positions are {@code hitTest(0)} and
     * {@code hitTest(width)} rather than index {@code 0} and index {@code length}: on a row whose
     * last cluster reads against the paragraph, the last character is not the one at the right
     * edge, and entering at the wrong one puts the caret a run away from where the key pointed.
     *
     * <p>A {@code false} return is the <em>only</em> thing that changes row. In particular the
     * model returns {@code true} when it merely collapses a selection, which is what keeps
     * Left-with-a-selection from collapsing and hopping a row in one keystroke.
     *
     * <p><b>Up and Down do not come through here.</b> Unwrapped they keep the model's sticky goal
     * <em>column</em> &mdash; a char offset within the line, the invariant a line-per-row editor
     * has always kept &mdash; and wrapped they go through {@link #moveCaretVertically}, which
     * keeps a goal <em>x</em> instead, because one column is several places once a line is
     * several rows. The widget can answer the x question the model cannot: it holds the shaped
     * rows.
     *
     * @param left  whether this is the Left arrow rather than the Right
     * @param shift whether the press extends the selection
     */
    private void moveCaretVisually(boolean left, boolean shift) {
        SizeTokens t = tokens();
        if (softWrap && !preedit.isEmpty()) {
            // The map holds the composed rows while a composition is up, and the model's cursor
            // lives in the committed text; step logically rather than mix the two index spaces.
            if (left) {
                model.moveLeft(shift);
            } else {
                model.moveRight(shift);
            }
            return;
        }
        int row = caretRow(t);
        int line = lineOfRow(row);
        int rowStart = model.lineStartOfLine(line) + rowStartInLine(row, line);
        ShapedText shaped = shapedRow(row, t);
        boolean moved = left
                ? model.moveVisualLeft(shaped, rowStart, shift)
                : model.moveVisualRight(shaped, rowStart, shift);
        if (moved) {
            return;
        }
        int target = left ? row - 1 : row + 1;
        if (target < 0 || target >= totalRows(t)) {
            return; // the document's own edge: the key does nothing, as it always has
        }
        int targetLine = lineOfRow(target);
        ShapedText neighbour = shapedRow(target, t);
        ShapedText.Position edge = left
                ? neighbour.hitTest(neighbour.metrics().width())
                : neighbour.hitTest(0);
        model.setCaret(new ShapedText.Position(
                model.lineStartOfLine(targetLine) + rowStartInLine(target, targetLine)
                        + edge.charIndex(),
                edge.affinity()), shift);
    }

    /**
     * Wrap-mode Up, Down and Page: the vertical unit is the <b>row</b>, and the horizontal
     * anchor is a sticky goal <em>x</em> ({@link #goalX}), taken from the caret the first press
     * of a run sees and held until something that is not a vertical step clears it &mdash; the
     * same lifetime the model gives its goal column. The target position is the row's own
     * {@code hitTest} at that x, so a run of presses through a short row comes back to the
     * column it left, and on a bidi row the caret lands side included.
     *
     * <p>At the document's edges this mirrors the model's logical moves: Up with no row above
     * lands at index {@code 0} on the paragraph's own start side, Down with no row below at the
     * end. Both keep {@code shift} extending the selection.
     *
     * @param rowDelta rows to move by: -1/+1 for the arrows, a viewport's worth for Page
     * @param shift    whether the press extends the selection
     */
    private void moveCaretVertically(int rowDelta, boolean shift) {
        SizeTokens t = tokens();
        int row = caretRow(t);
        if (Float.isNaN(goalX)) {
            goalX = caretContentX(t);
        }
        int target = row + rowDelta;
        if (target < 0) {
            model.setCaret(new ShapedText.Position(0, ShapedText.Affinity.UPSTREAM), shift);
            return;
        }
        if (target >= totalRows(t)) {
            model.setCaret(new ShapedText.Position(model.length(),
                    ShapedText.Affinity.DOWNSTREAM), shift);
            return;
        }
        int line = lineOfRow(target);
        ShapedText shaped = shapedRow(target, t);
        float px = goalX - rowOriginX(shaped, t);
        // Same empty-space rule as a click past the row: the row's logical end, not the cluster
        // nearest the edge; see caretAtContent.
        ShapedText.Position hit = px > shaped.metrics().width()
                ? new ShapedText.Position(shaped.text().length(), ShapedText.Affinity.UPSTREAM)
                : shaped.hitTest(px);
        model.setCaret(new ShapedText.Position(
                model.lineStartOfLine(line) + rowStartInLine(target, line) + hit.charIndex(),
                hit.affinity()), shift);
    }

    /**
     * Moves the caret one viewport of lines, the way every multi-line editor on every desktop
     * does. {@code shift} extends the selection, because Shift+Page is how a keyboard user takes a
     * screenful.
     *
     * <p>At least one line, whatever the viewport measures: a control laid out shorter than a line
     * (or not laid out at all, which is where a key can arrive from a test) would otherwise make
     * Page a key that does nothing, and a dead key reads as a broken widget rather than a small
     * one. The caret's own clamping at the document edges is the model's.
     *
     * @param direction -1 for Page Up, 1 for Page Down
     */
    private void movePage(int direction, boolean shift) {
        SizeTokens t = tokens();
        float lineHeight = lineHeight(t);
        int lines = lineHeight <= 0 ? 1 : Math.max(1, (int) (viewHeight(t) / lineHeight));
        if (softWrap && preedit.isEmpty()) {
            // Wrapped, a screenful is a screenful of ROWS, through the same goal-x step the
            // arrows take — one hit test, not a loop of them.
            moveCaretVertically(direction * lines, shift);
            return;
        }
        for (int step = 0; step < lines; step++) {
            if (direction < 0) {
                model.moveUp(shift);
            } else {
                model.moveDown(shift);
            }
        }
    }

    private void ensureCursorVisible() {
        ensureCursorVisible(tokens());
    }

    private void ensureCursorVisible(SizeTokens t) {
        float lineHeight = lineHeight(t);
        float cx = caretContentX(t); // includes any in-progress composition
        // The caret's ROW, which is its line unwrapped: wrapped, the reveal has to reach the
        // visual row the caret is on, not the top of the hard line that may be a screen tall.
        float cy = caretRow(t) * lineHeight;
        // Where the window onto content space starts, and where it would have to start for the
        // caret to be inside it. Both are content coordinates, so the arithmetic is the one this
        // always had; only turning the answer back into a scroll offset knows a direction.
        float view = viewStartX(t);
        float wanted = view;
        // The two CLIP_CLEARANCE terms must stay identical or the caret oscillates per keystroke.
        if (cx - wanted > viewWidth(t) - Strokes.CLIP_CLEARANCE) {
            wanted = cx - viewWidth(t) + Strokes.CLIP_CLEARANCE;
        }
        if (cx < wanted) {
            wanted = cx;
        }
        if (wanted != view) {
            scrollX = isRightToLeft() ? contentWidth(t) - viewWidth(t) - wanted : wanted;
        }
        if (cy + lineHeight - scrollY > viewHeight(t)) {
            scrollY = cy + lineHeight - viewHeight(t);
        }
        if (cy < scrollY) {
            scrollY = cy;
        }
        clampScroll(t);
    }

    // ---------------------------------------------------------------- paint

    @Override
    protected void onPaint(Canvas canvas) {
        Theme theme = Theme.of(this);
        SizeTokens t = theme.tokensFor(this);
        Font f = t.body();
        TextRuler ruler = textRuler();
        TextMetrics metrics = ruler.measure(PROBE, f);
        float lineHeight = metrics.lineHeight();
        // The content inset is anisotropic: fieldPadH across (shared with TextField so a
        // stacked field and area agree on the text's x column), areaPad down.
        float padX = t.fieldPadH();
        float padY = t.areaPad();

        float focus = focusFade.value();
        Color border = switch (validation) {
            case NONE -> theme.controlBorder().lerp(theme.focusRing(), focus);
            case ERROR -> theme.danger();
            case WARNING -> theme.warning();
            case SUCCESS -> theme.success();
            case INFO -> theme.info();
        };
        // ONE stroke that thickens continuously 1 -> 2 as the fade runs, inward, so the box
        // stays the box. A ternary here (focus > 0 ? FOCUS_RING : BORDER) deletes the
        // animation outright.
        canvas.fillRoundRectWithBorder(0, 0, width(), height(), t.radiusMedium(),
                isEnabled() ? theme.surface() : theme.disabledFill(),
                Strokes.BORDER + (Strokes.FOCUS_RING - Strokes.BORDER) * focus, border);

        canvas.save();
        // The horizontal clip carries TextField's AA allowance, the same -AA_BLEED /
        // +2*AA_BLEED expression. Clipping tight to the pad cut the antialiasing fringe off the
        // first and last glyph on every line, a hard vertical edge through the ink that reads
        // as a lighter stem, and the one place the area visibly differed from a field showing
        // the same string. The bleed is an absolute device effect, so it does not scale.
        //
        // The VERTICAL clip stays tight: it is a scroll boundary against the border, not an
        // inset text run. Bleeding it by 2 pt would let a half-scrolled line's ink cross the
        // pad and sit on the rounded border.
        canvas.clipRect(columnLeft(t) - Strokes.AA_BLEED, padY,
                viewWidth(t) + 2 * Strokes.AA_BLEED, viewHeight(t));
        canvas.translate(contentOriginX(t), padY - scrollY);

        // A line height of zero is what a ruler reports before a real one is installed, and the
        // division would be infinite: (int) of it saturates at Integer.MAX_VALUE, the +1 wraps to
        // MIN_VALUE, and the row window below allocates an array of negative length. With no
        // height there is no row to draw either, so the window is the first row alone.
        int firstRow = lineHeight > 0 ? Math.max(0, (int) (scrollY / lineHeight)) : 0;
        int lastRow = Math.min(totalRows(t) - 1,
                lineHeight > 0 ? (int) ((scrollY + viewHeight(t)) / lineHeight) + 1 : 0);
        Color ink = isEnabled() ? theme.text() : theme.disabledText();
        int selStart = model.selectionStart();
        int selEnd = model.selectionEnd();
        boolean selection = model.hasSelection() && isFocused();
        boolean composing = !preedit.isEmpty();
        int composingLine = composing ? model.lineOf(model.cursor()) : -1;

        Color selectionFill = theme.primary().withAlpha(0.35f);
        setRowWindow(firstRow, lastRow - firstRow + 1);
        for (int row = firstRow; row <= lastRow; row++) {
            int line = lineOfRow(row);
            float top = lineTop(row, lineHeight);
            if (composing && line == composingLine) {
                // The composed line's own rows, underline and highlight rebased into each; the
                // caret is drawn by the row rowInLine puts it on, so it cannot appear twice.
                if (softWrap) {
                    int r = row - rowOffsets[line];
                    int[] starts = rowStartsByLine[line];
                    ShapedText.Position caret = composedCaret(cursorInLine(line));
                    boolean caretHere = rowInLine(starts, caret.charIndex(), caret.affinity()) == r;
                    ShapedText rowShaped = composedRowAt(r, t);
                    paintComposingRow(canvas, theme, rowShaped, starts[r], cursorInLine(line),
                            top, metrics, lineHeight, ink, rowOriginX(rowShaped, t), caretHere);
                } else {
                    ShapedText composedForLine = composedLine(t);
                    paintComposingRow(canvas, theme, composedForLine, 0, cursorInLine(line), top,
                            metrics, lineHeight, ink, rowOriginX(composedForLine, t), true);
                }
                continue; // composition suppresses selection painting on this line
            }
            ShapedText shaped = shapedRow(row, t);
            // Where this row sits inside content space: zero reading left to right, and flush
            // against the content's right edge reading right to left. Threaded through every x
            // below rather than applied as a transform, so one row's placement can never leak
            // into the next one's.
            float ox = rowOriginX(shaped, t);
            if (selection) {
                int lineStart = model.lineStartOfLine(line);
                int rowStart = lineStart + rowStartInLine(row, line);
                // The row's UNTRIMMED range: the whitespace hanging at a soft break belongs to
                // this row's indices even though it draws no ink, and the shaped row clamps
                // whatever falls past its drawn end.
                boolean lastRowOfLine = !softWrap
                        || row - rowOffsets[line] == rowStartsByLine[line].length - 1;
                int rowEnd = lastRowOfLine
                        ? model.lineEnd(lineStart)
                        : lineStart + rowStartsByLine[line][row - rowOffsets[line] + 1];
                int from = Math.max(selStart, rowStart);
                int to = Math.min(selEnd, rowEnd);
                boolean breakSelected = lastRowOfLine && selStart <= rowEnd && selEnd > rowEnd;
                if (from < to || breakSelected) {
                    // N boxes, never one: a range that is contiguous in the string stops being
                    // contiguous on the line the moment it crosses a direction boundary, and the
                    // smallest rectangle covering both halves would highlight the untouched text
                    // drawn between them.
                    int boxes = fillSpans(shaped, from - rowStart, to - rowStart);
                    for (int i = 0; i < boxes; i++) {
                        float x0 = spans[i * 2];
                        canvas.fillRect(ox + x0, top, spans[i * 2 + 1] - x0, lineHeight,
                                selectionFill);
                    }
                    if (breakSelected) {
                        // An optical gap next to the type it trails, so it rides the em-tuned gap
                        // ramp: hints that the newline is part of the selection. Its own rect at
                        // the line's LOGICAL end edge, extending in the reading direction — for a
                        // right-to-left line that is to the LEFT of x=0, which is where the next
                        // line continues from and is what "the break is selected" means there.
                        // Only a HARD break earns it: a soft break is this widget's artifact, not
                        // a character the selection can contain.
                        float endEdge = shaped.caretX(new ShapedText.Position(
                                shaped.text().length(), ShapedText.Affinity.DOWNSTREAM));
                        float hintX = shaped.baseDirection() == ShapedText.Direction.LTR
                                ? endEdge
                                : endEdge - t.newlineHint();
                        canvas.fillRect(ox + hintX, top, t.newlineHint(), lineHeight,
                                selectionFill);
                    } else if (boxes == 0) {
                        // selection(i, i) is an empty list — a caret is not a zero-width selection
                        // — and a range of zero-advance clusters yields none either. The band still
                        // has to show, so the widget draws it at the row's START edge: 2 pt is the
                        // minimum that survives AA at ANY size, so the floor is locked.
                        float startEdge = shaped.caretX(
                                new ShapedText.Position(0, ShapedText.Affinity.UPSTREAM));
                        float sliverX = shaped.baseDirection() == ShapedText.Direction.LTR
                                ? startEdge
                                : startEdge - Strokes.MIN_SELECTION_SLIVER;
                        canvas.fillRect(ox + sliverX, top, Strokes.MIN_SELECTION_SLIVER,
                                lineHeight, selectionFill);
                    }
                }
            }
            canvas.drawText(shaped, ox, top + metrics.ascent(), ink);
        }

        // Normal caret (the composing line draws its own caret inside the preedit). Inset by
        // the locked ink bleed at both ends so a 1 pt pen brackets the glyphs without touching
        // the neighbouring line boxes.
        //
        // ONE mark, not two: the model stores the caret's side, so there is no ambiguity left to
        // show, and caretRect() describes one column — a second mark elsewhere on the line would
        // not be repainted by a blink and would leave an artifact behind. The side also names the
        // row when the index sits exactly on a soft break, which is the same rule caretRow reads.
        if (isFocused() && cursorVisible && !model.hasSelection() && !composing) {
            int caretRowIdx = caretRow(t);
            int caretLine = lineOfRow(caretRowIdx);
            ShapedText shaped = shapedRow(caretRowIdx, t);
            float cx = rowOriginX(shaped, t) + shaped.caretX(lineLocal(model.caret(),
                    model.lineStartOfLine(caretLine) + rowStartInLine(caretRowIdx, caretLine),
                    shaped));
            float cy = lineTop(caretRowIdx, lineHeight);
            canvas.drawLine(cx, cy + Strokes.INK_BLEED, cx, cy + lineHeight - Strokes.INK_BLEED,
                    Strokes.CARET, theme.text());
        }
        canvas.restore();
    }

    /**
     * Draws one row of the cursor's line with the IME composition injected at the caret: the
     * composed line shaped <b>once</b> with the preedit already in it, the preedit underlined,
     * the block being converted highlighted, and the caret inside the preedit. Unwrapped the one
     * row is the whole composed line; wrapped each of its rows comes through here with its own
     * start offset, and the decoration ranges rebase into it &mdash; the shaped row clamps
     * whatever falls outside, so a block split by a soft break is highlighted and underlined in
     * as many pieces as it is drawn in.
     *
     * <p>One shaping and not three is a bug fix rather than a port. Measuring the committed
     * prefix, the preedit and the committed suffix separately is three answers to a question that
     * only has one, because Arabic and Indic <em>join across the seams those three measurements
     * cut</em>: a preedit typed into the middle of a word changes the forms on both sides of
     * itself, and the underline drawn from separate measurements lands somewhere the ink is not.
     * Shaping the composed line and asking it for sub-ranges cannot drift from what it draws.
     *
     * @param row       the composed row: the whole composed line, or one wrapped slice of it
     * @param rowStart  char offset of {@code row} within the composed line; {@code 0} unwrapped
     * @param cursorAt  the cursor's char offset within the committed line, which is where the
     *                  preedit begins inside the composed one
     * @param originX   where this row sits inside content space; zero reading left to right
     * @param caretHere whether the caret's row is this one; the caller decides by the same
     *                  {@link #rowInLine} rule the scroll clamp reads, so the two cannot disagree
     */
    private void paintComposingRow(Canvas canvas, Theme theme, ShapedText row, int rowStart,
                                   int cursorAt, float top, TextMetrics metrics, float lineHeight,
                                   Color ink, float originX, boolean caretHere) {
        float baseline = top + metrics.ascent();
        // Asked once and read twice, and only when there IS a converting block: an empty range
        // still allocates a scratch box array inside selection(), on a path that runs per blink.
        boolean converting = preeditFocusEnd > preeditFocusStart;
        List<ShapedText.Span> focusBoxes = converting
                ? row.selection(cursorAt + preeditFocusStart - rowStart,
                        cursorAt + preeditFocusEnd - rowStart)
                : List.of();

        // Highlight first, so it sits behind the ink rather than over it.
        for (ShapedText.Span s : focusBoxes) {
            canvas.fillRect(originX + s.x0(), top, s.width(), lineHeight,
                    theme.primary().withAlpha(0.18f));
        }
        canvas.drawText(row, originX, baseline, ink);
        // The BOTTOM OF THE INK BOX, from the line's own anchor, not "baseline + 2". A fixed
        // 2 pt drop is inside the descender at every step and cuts it outright at 19 pt, since
        // the descender runs 3.42 pt below the baseline at MEDIUM and 4.64 at XLARGE. TextField
        // has always anchored here; this is the same expression.
        float underlineY = top + metrics.height();
        // The 1-vs-2 contrast is what says "this block is converting"; scaling either erases it.
        // One stroke per box, because a preedit that spans a direction boundary is underlined in
        // as many pieces as it is drawn in.
        for (ShapedText.Span s : row.selection(cursorAt - rowStart,
                cursorAt + preedit.length() - rowStart)) {
            canvas.drawLine(originX + s.x0(), underlineY, originX + s.x1(), underlineY,
                    Strokes.IME_UNDERLINE, theme.textMuted());
        }
        for (ShapedText.Span s : focusBoxes) {
            canvas.drawLine(originX + s.x0(), underlineY, originX + s.x1(), underlineY,
                    Strokes.IME_UNDERLINE_ACTIVE, theme.primary());
        }

        if (caretHere && isFocused() && cursorVisible) {
            // The same x the scroll clamp reads, which composes it the same way.
            float cx = originX
                    + row.caretX(lineLocal(composedCaret(cursorAt), rowStart, row));
            canvas.drawLine(cx, top + Strokes.INK_BLEED, cx, top + lineHeight - Strokes.INK_BLEED,
                    Strokes.CARET, theme.text());
        }
    }

    /**
     * The cursor's line with the composition spliced in at the caret, shaped once and held while
     * the composition lasts. What {@link #paintComposingRow} draws, and what the scroll clamp and
     * {@link #caretRect()} read while composing, so all three speak of the same geometry.
     *
     * <p>Keyed on the five things it is built from. The preedit is compared by <b>identity</b>
     * rather than by {@code equals}: this widget is the only writer of that field and it writes
     * the {@code String} the event carried, so identity is exact here and a recomposition that
     * happens to produce the same characters still rebuilds &mdash; which is right, because it is
     * the cheap direction to be wrong in.
     */
    private ShapedText composedLine(SizeTokens t) {
        Font f = t.body();
        TextRuler ruler = textRuler();
        long version = model.textVersion();
        long epoch = ruler.epoch();
        int cursor = model.cursor();
        ShapedText.Direction base = neutralBase();
        if (composed == null || composedVersion != version || composedCursor != cursor
                || composedPreedit != preedit || !f.equals(composedFont) || composedEpoch != epoch
                || composedBase != base) {
            int line = model.lineOf(cursor);
            String lineText = model.lineText(line);
            int at = cursorInLine(line);
            composed = shapeOneLine(ruler,
                    lineText.substring(0, at) + preedit + lineText.substring(at), f);
            composedVersion = version;
            composedCursor = cursor;
            composedPreedit = preedit;
            composedFont = f;
            composedEpoch = epoch;
            composedBase = base;
        }
        // Into the extent like any other shaped line, and for the same reason: while a composition
        // is up this IS the caret's line, so it is what the scroll clamp has to be able to reach.
        // The committed line it stands in for is narrower, so leaving it out would clamp the caret
        // out of the clip for exactly the composition that grew past the right edge.
        return noteShaped(composed);
    }

    /** The composed line while a preedit is up; see {@link #composedLine}. */
    private ShapedText composed;
    private ShapedText.Direction composedBase;
    private long composedVersion = -1;
    private int composedCursor = -1;
    private String composedPreedit;
    private Font composedFont;
    private long composedEpoch = -1;

    // The scrollbars are child widgets (see the constructor), painted on top by
    // the default children pass, the same component every scroller uses.

    // ---------------------------------------------------------------- input

    @Override
    protected void onMouseEvent(MouseEvent event) {
        long text = model.textVersion();
        int start = model.selectionStart();
        int end = model.selectionEnd();
        handleMouse(event);
        announceCaretIfMoved(text, start, end);
    }

    /**
     * The caret or the selection moved under a gesture that did not edit: {@code SELECTION} as
     * the user's. An edit is not doubled -- its caret move is implied by the {@code TEXT} it
     * announced, and a watcher re-reads the caret with the text.
     */
    private void announceCaretIfMoved(long textBefore, int startBefore, int endBefore) {
        if (model.textVersion() == textBefore
                && (model.selectionStart() != startBefore || model.selectionEnd() != endBefore)) {
            notifyChange(Change.of(Change.Aspect.SELECTION, Change.Origin.USER));
        }
    }

    private void handleMouse(MouseEvent event) {
        // Scrollbar drags never reach here; the ScrollBar children consume them.
        SizeTokens t = Theme.of(this).tokensFor(this);
        // The same two pads onPaint translates by, per axis. A press maps to the character
        // that was drawn under it only while these two expressions stay identical.
        float padX = t.fieldPadH();
        float padY = t.areaPad();
        Vec2 local = sceneToLocal(event.x(), event.y());
        float lx = local.x();
        float ly = local.y();
        switch (event.type()) {
            case PRESS -> {
                if (ContextMenus.isRequest(event)) {
                    // Focus first: the menu's Cut and Paste act on this area, and one that was
                    // not focused when they run would edit while the caret lives elsewhere.
                    requestFocus();
                    showContextMenu(lx, ly);
                    event.consume();
                    return;
                }
                if (event.button() != Keys.MOUSE_LEFT) {
                    return;
                }
                ShapedText.Position at =
                        caretAtContent(lx - contentOriginX(t), ly - padY + scrollY, t);
                boolean shift = (event.modifiers() & Keys.MOD_SHIFT) != 0;
                // A double click takes the word, a triple click the line, as every platform's
                // text view does; the backend counts the clicks.
                if (!shift && event.clickCount() == 2) {
                    model.selectWordAt(at.charIndex());
                } else if (!shift && event.clickCount() >= 3) {
                    model.selectLineAt(at.charIndex());
                } else {
                    model.setCaret(at, shift);
                }
                if (model.hasSelection()) {
                    invalidate(); // the selection band; a lone caret damages its column
                }
                goalX = Float.NaN; // a click ends a vertical run, exactly as it ends the model's
                resetBlink();
                event.consume();
            }
            case DRAG -> {
                ShapedText.Position at =
                        caretAtContent(lx - contentOriginX(t), ly - padY + scrollY, t);
                // After a double or triple click the drag extends by words or lines.
                if (!model.extendUnitTo(at.charIndex())) {
                    model.setCaret(at, true);
                }
                goalX = Float.NaN;
                ensureCursorVisible(t);
                resetBlink();
                invalidate();
                event.consume();
            }
            case MOVE -> {
                vBar.onHostActivity();
                hBar.onHostActivity();
            }
            case WHEEL -> {
                // Per axis: only steal the delta this area can actually use, so
                // an orthogonal scroll still reaches an outer scroller.
                boolean useY = maxScrollY(t) > 0 && event.scrollY() != 0;
                boolean useX = maxScrollX(t) > 0 && event.scrollX() != 0;
                if (useY || useX) {
                    // A wheel detent is a DEVICE unit: the same physical flick must move the
                    // same physical distance in a dense editor and a roomy one.
                    float wasX = scrollX;
                    float wasY = scrollY;
                    if (useY) {
                        scrollY -= event.scrollY() * Strokes.WHEEL_STEP;
                    }
                    if (useX) {
                        scrollX -= event.scrollX() * Strokes.WHEEL_STEP;
                    }
                    clampScroll(t);
                    // Consumed only when the text moved: at an end of the axis the detent goes
                    // on to the scroller that holds the area, as a list's and a table's do.
                    if (scrollY != wasY) {
                        vBar.onScrolled();
                    }
                    if (scrollX != wasX) {
                        hBar.onScrolled();
                    }
                    if (scrollX != wasX || scrollY != wasY) {
                        invalidate();
                        event.consume();
                    }
                }
            }
            default -> {
            }
        }
    }

    /**
     * The selection this widget had when it lost the keyboard, as start, end, the text's version
     * then and where the caret was left, to be given back with the keyboard; {@code null} when it
     * had none. The selection itself is let go with the focus, as it always was.
     *
     * <p>Forgotten by everything that sets the caret or the selection while the area is away
     * ({@link #select}, {@link #setText}, {@link #insertText}, the context menu's Select All, a key
     * an edit command sends, an assistive technology's set): a menu item or a panel button that
     * selected everything or moved the caret runs before the overlay gives the keyboard back, and
     * what it did is what the person comes back to.
     */
    private long @Nullable [] selectionLeft;

    /**
     * The same selection as start, end and the text's version then, for the commands: a menu takes
     * the keyboard to be walked, and its Cut, Copy and Paste are for what was selected before it
     * did, and each selects it again to act on it. Kept apart from {@link #selectionLeft} because
     * a caret moved while the area is away (a listener that shows the head of the value when the
     * keyboard leaves) says the selection is not to come back, not that the person chose the
     * command over something else; only an edit of the text (setting the text it already holds is
     * not one), or the keyboard coming back, ends it, and nothing brings an ended one back.
     */
    private long @Nullable [] rangeLeft;

    private boolean hasSelectionLeft() {
        long[] left = rangeLeft;
        return left != null && !isFocused() && left[2] == model.textVersion();
    }

    @Override
    protected boolean onCanEdit(limn.scene.EditCommand command) {
        TextContextMenu.Host host = contextMenuHost();
        TextContextMenu.Rows rows = TextContextMenu.rowsFor(host);
        boolean left = hasSelectionLeft() && host.allowsCopy();
        return switch (command) {
            case UNDO -> isEnabled() && model.canUndo();
            case REDO -> isEnabled() && model.canRedo();
            case CUT -> rows.cut() || left && host.isEditable();
            case COPY -> rows.copy() || left;
            case PASTE -> rows.paste();
            case SELECT_ALL -> rows.selectAll();
        };
    }

    @Override
    protected boolean onEdit(limn.scene.EditCommand command) {
        switch (command) {
            case CUT, COPY -> selectLeftForCommand();
            case PASTE -> {
                if (!clipboard().text().isEmpty()) {
                    selectLeftForCommand();
                }
            }
            default -> {
            }
        }
        return limn.components.internal.EditKeys.send(command, this::onKeyEvent);
    }

    /**
     * Selects again the selection left with the keyboard, for a Cut, a Copy or a Paste from a menu
     * that took it: the person chose the command over what they had selected, and the command
     * takes it out, copies it (and it is selected when the keyboard comes back, from an overlay or
     * not) or puts the clipboard over it. Nothing when the area has a selection of its own now, or
     * none was left.
     */
    private void selectLeftForCommand() {
        long[] left = rangeLeft;
        if (left != null && !model.hasSelection() && hasSelectionLeft()) {
            select((int) left[0], (int) left[1]);
        }
    }

    @Override
    protected void onKeyEvent(KeyEvent event) {
        if (event.isPressed() && !preedit.isEmpty()) {
            // A key pressed while the input method is composing belongs to the input method,
            // which is steering the composition with it: Return accepts, Escape abandons,
            // Backspace and the arrows edit the composition, Space converts it. So the area
            // neither acts on it nor lets it go on up, or Return inserts a newline beside the
            // composition, Escape cancels the dialog around the area, Tab leaves it and drops the
            // composition, and a menu accelerator runs under the candidate list. macOS reports no
            // key at all while marked text exists, Command chords included, and Windows drops the
            // keys the IME took before they reach the toolkit, but X11 reports a key even when the
            // input method's filter consumed it; this is what makes X11 behave like the other
            // two, the way a browser marks the same events as composing for a page to ignore.
            // Every press and every auto-repeat, whatever the key and whatever the modifiers. A
            // release acts on nothing here, and its press has already been swallowed.
            event.consume();
            return;
        }
        if (!isFocused()) {
            selectionLeft = null; // an edit command's key (Select All), sent while the area is away
        }
        long text = model.textVersion();
        int start = model.selectionStart();
        int end = model.selectionEnd();
        handleKey(event);
        announceCaretIfMoved(text, start, end);
    }

    private void handleKey(KeyEvent event) {
        if (ContextMenus.isRequest(event)) {
            event.consume();
            showContextMenuForFocus();
            return;
        }
        if (!event.isPressed()) {
            return;
        }
        int mods = event.modifiers();
        boolean shift = (mods & Keys.MOD_SHIFT) != 0;
        boolean ctrl = (mods & Keys.MOD_CONTROL) != 0;
        // Word-wise with Ctrl (Windows/Linux) or Alt/Option (macOS). Cmd (macOS)
        // jumps to the line edge (←/→) or the document edge (↑/↓); Ctrl+Home/End
        // jump to the document edge on Windows/Linux.
        boolean word = ctrl || (mods & Keys.MOD_ALT) != 0;
        boolean cmd = (mods & Keys.MOD_SUPER) != 0;
        // Ctrl+Alt together is AltGr (Windows synthesizes LCtrl+RAlt for it), so a
        // printable AltGr combo must fall through to the char callback instead of
        // firing the Ctrl letter shortcuts.
        boolean altGr = ctrl && (mods & Keys.MOD_ALT) != 0;
        boolean shortcut = cmd || (ctrl && !altGr);
        boolean handled = true;
        // Where the caret was, when this key can only move it: see the end of this method. Nothing
        // is being composed here, because onKeyEvent swallows every press while something is.
        Rect caretWas = !shift && isCaretMoveKey(event.key()) && !model.hasSelection()
                ? heldCaretBox(tokens()) : null;
        float scrollXWas = scrollX;
        float scrollYWas = scrollY;
        switch (event.shortcutKey()) {
            // Left/Right are VISUAL and Ctrl/Alt+Left/Right are LOGICAL, so in right-to-left text
            // the two move the caret in OPPOSITE directions. That is deliberate, it is what
            // Windows and GTK do, and it is forced: deleteWordBackward has to remove a contiguous
            // range of the string, so the boundary word movement lands on has to be the end of
            // one. Cmd+Left/Right are Home/End and logical for the same reason.
            case Keys.LEFT -> {
                if (word) {
                    model.moveWordLeft(shift);
                } else if (cmd) {
                    model.moveHome(shift);
                } else {
                    moveCaretVisually(true, shift);
                }
            }
            case Keys.RIGHT -> {
                if (word) {
                    model.moveWordRight(shift);
                } else if (cmd) {
                    model.moveEnd(shift);
                } else {
                    moveCaretVisually(false, shift);
                }
            }
            // Up/Down stay logical, on the model's sticky goal COLUMN in chars — except under
            // soft wrap, where a column is meaningless (one line is several rows) and they step
            // by visual row on a sticky goal x instead; see moveCaretVertically.
            case Keys.UP -> {
                if (cmd) {
                    model.moveDocumentStart(shift);
                } else if (softWrap) {
                    moveCaretVertically(-1, shift);
                } else {
                    model.moveUp(shift);
                }
            }
            case Keys.DOWN -> {
                if (cmd) {
                    model.moveDocumentEnd(shift);
                } else if (softWrap) {
                    moveCaretVertically(1, shift);
                } else {
                    model.moveDown(shift);
                }
            }
            case Keys.PAGE_UP -> movePage(-1, shift);
            case Keys.PAGE_DOWN -> movePage(1, shift);
            case Keys.HOME -> {
                if (ctrl) {
                    model.moveDocumentStart(shift);
                } else {
                    model.moveHome(shift);
                }
            }
            case Keys.END -> {
                if (ctrl) {
                    model.moveDocumentEnd(shift);
                } else {
                    model.moveEnd(shift);
                }
            }
            case Keys.ENTER -> editFromUser(() -> model.insert("\n"));
            case Keys.BACKSPACE -> editFromUser(word ? model::deleteWordBackward : model::backspace);
            case Keys.DELETE -> editFromUser(word ? model::deleteWordForward : model::deleteForward);
            case Keys.A -> {
                if (shortcut) {
                    model.selectAll();
                } else {
                    handled = false;
                }
            }
            case Keys.C -> handled = shortcut && copySelection(false);
            case Keys.X -> handled = shortcut && copySelection(true);
            case Keys.V -> {
                if (shortcut) {
                    String pasted = clipboard().text();
                    if (!pasted.isEmpty()) {
                        editFromUser(() -> model.insert(pasted));
                    }
                } else {
                    handled = false;
                }
            }
            case Keys.Z -> {
                if (shortcut) {
                    editFromUser(shift ? () -> model.redo() : () -> model.undo());
                } else {
                    handled = false;
                }
            }
            case Keys.Y -> {
                if (shortcut) {
                    editFromUser(() -> model.redo());
                } else {
                    handled = false;
                }
            }
            default -> handled = false;
        }
        if (handled) {
            // The sticky goal x survives exactly a run of vertical steps, the same lifetime the
            // model gives its goal column; Cmd+Up/Down are document jumps, not steps in a run.
            boolean vertical = (!cmd && (event.key() == Keys.UP || event.key() == Keys.DOWN))
                    || event.key() == Keys.PAGE_UP || event.key() == Keys.PAGE_DOWN;
            if (!vertical) {
                goalX = Float.NaN;
            }
            ensureCursorVisible();
            resetBlink(); // damages the caret where it now is
            if (caretWas != null && !model.hasSelection()
                    && scrollX == scrollXWas && scrollY == scrollYWas) {
                // A caret that moved and nothing else: the one mark it draws, where it was and
                // where it is. Every arrow key used to repaint the whole area -- every line of it
                // -- for a one-point mark, which is the widget's most common key. Narrowed only
                // when the case is proven rather than assumed: the key cannot edit, no selection
                // band existed or exists, nothing is being composed, and the view did not scroll.
                // Anything else is still the whole area, because a band, an edit or a scroll
                // moves pixels this cannot name.
                damageCaret(caretWas);
            } else {
                invalidate();
            }
            event.consume();
        }
    }

    /**
     * Raises the Cut/Copy/Paste/Select All menu at a point in this widget's own coordinates: the
     * same menu, and the same enabled rules, as {@link TextField}'s.
     */
    protected void showContextMenu(float localX, float localY) {
        TextContextMenu.showAt(this, contextMenuHost(), localX, localY);
    }

    /**
     * Raises the same menu for a request that carries no point: the Menu key or Shift+F10,
     * where the caret is the only place the user can have meant. Protected for the same
     * reason as its pointer twin, and a subclass suppressing one has to suppress both.
     */
    protected void showContextMenuForFocus() {
        // At the caret, not at a corner of the box: on a wide field the two are far apart, and
        // the caret is the only place the request can have meant.
        Rect caret = heldCaretBox(tokens());
        showContextMenu(caret.x(), caret.y() + caret.height());
    }

    private TextContextMenu.Host contextMenuHost() {
        return new TextContextMenu.Host() {
            @Override
            public boolean hasSelection() {
                return model.hasSelection();
            }

            @Override
            public boolean isEditable() {
                return isEnabled();
            }

            @Override
            public boolean allowsCopy() {
                return true;
            }

            @Override
            public boolean isEmpty() {
                return model.text().isEmpty();
            }

            @Override
            public String clipboardText() {
                return clipboard().text();
            }

            @Override
            public void cut() {
                selectLeftForCommand();
                copySelection(true);
                ensureCursorVisible();
                invalidate();
            }

            @Override
            public void copy() {
                selectLeftForCommand();
                copySelection(false);
            }

            @Override
            public void paste() {
                String pasted = clipboard().text();
                if (!pasted.isEmpty()) {
                    selectLeftForCommand();
                    editFromUser(() -> model.insert(pasted));
                    ensureCursorVisible();
                    invalidate();
                }
            }

            @Override
            public void selectAll() {
                selectionLeft = null;
                model.selectAll();
                invalidate();
            }
        };
    }

    private boolean copySelection(boolean cut) {
        if (!model.hasSelection()) {
            return false;
        }
        clipboard().setText(model.selectedText());
        if (cut) {
            model.deleteSelection();
            announceTextEdit(Change.Origin.USER);
        }
        return true;
    }

    @Override
    protected void onCharTyped(CharEvent event) {
        int cp = event.codepoint();
        if (cp < 0x20 || cp == 0x7F) {
            return;
        }
        model.insertCodePoint(cp);
        announceTextEdit(Change.Origin.USER);
        ensureCursorVisible();
        resetBlink();
        invalidate();
        event.consume();
    }

    @Override
    protected boolean acceptsTextInput() {
        return true;
    }

    /** @return the text currently being composed by the IME (empty when not composing) */
    public String composingText() {
        return preedit;
    }

    @Override
    protected void onPreedit(PreeditEvent event) {
        // The composed line about to be replaced contributed a width to the extent; a composition
        // that shrank or was cancelled must not leave that width behind. The clamp two lines down
        // re-shapes the caret's line and puts back what is still true.
        shapedWidthFloor = 0;
        goalX = Float.NaN;
        preedit = event.text();
        preeditCaret = CodePoints.charIndex(preedit, event.caret());
        computeFocusedBlock(event);
        ensureCursorVisible();
        resetBlink();
        invalidate();
        event.consume();
    }

    /** Resolves the target's code-point range to a char range within the preedit. */
    private void computeFocusedBlock(PreeditEvent event) {
        preeditFocusStart = 0;
        preeditFocusEnd = 0;
        int count = preedit.codePointCount(0, preedit.length());
        int start = event.targetStart();
        int end = start + event.targetLength();
        if (event.targetLength() <= 0 || start < 0 || end > count) {
            return;
        }
        preeditFocusStart = CodePoints.charIndex(preedit, start);
        preeditFocusEnd = CodePoints.charIndex(preedit, end);
    }


    /**
     * The caret's box in this widget's <b>own</b> coordinates, written into {@code out} as x, y,
     * width and height.
     *
     * <p>Split out of {@link #caretRect()} because the accessible tree asks for the same rectangle
     * on every damaged frame of the one widget whose blink guarantees a damaged frame twice a
     * second, and the whole-{@code Rect} form cannot be asked that often: it produces a box. This
     * writes into a buffer instead, so the caller can compare four floats against the four it is
     * holding and produce nothing when the caret has not moved.
     *
     * @param out four floats to write x, y, width and height into
     * @param t   the step's metrics, resolved once by whoever is asking
     * @return whether there is a caret box at all; {@code false} before the first layout
     */
    private boolean caretBoxLocal(float[] out, SizeTokens t) {
        if (width() <= 0) {
            return false; // not laid out yet
        }
        float padY = t.areaPad();
        float lh = lineHeight(t);
        float cxContent = caretContentX(t);
        float cyContent = lineTop(caretRow(t), lh);
        // Content space → local (the paint translate is padX/padY - scroll), clamped so
        // the candidate window stays anchored inside the visible padded viewport. The clamp
        // is per axis for the same reason the translate is.
        float left = columnLeft(t);
        out[0] = Math.max(left, Math.min(contentOriginX(t) + cxContent, left + viewWidth(t)));
        out[1] = Math.max(padY, Math.min(padY - scrollY + cyContent, height() - padY));
        out[2] = Strokes.CARET;
        out[3] = lh;
        return true;
    }

    /**
     * The held caret box, in this widget's own coordinates: the one value the IME's rectangle and
     * the accessible tree's are both built from, refreshed only when one of its four floats moves.
     *
     * <p>That the two come from here rather than from two expressions is the invariant worth
     * pinning. An assistive technology draws its cursor around the box this hands over and the
     * platform places a candidate window under the box {@link #caretRect()} hands over, and an
     * area whose two answers drifted would put them in different places on the same row.
     *
     * @param t the step's metrics, resolved once by whoever is asking
     * @return the box, or {@code null} before the first layout
     */
    private Rect heldCaretBox(SizeTokens t) {
        if (!caretBoxLocal(caretScratch, t)) {
            caretBox = null;
            return null;
        }
        if (caretBox == null || caretBox.x() != caretScratch[0] || caretBox.y() != caretScratch[1]
                || caretBox.width() != caretScratch[2]
                || caretBox.height() != caretScratch[3]) {
            caretBox = new Rect(caretScratch[0], caretScratch[1],
                    caretScratch[2], caretScratch[3]);
        }
        return caretBox;
    }

    @Override
    protected @Nullable Rect caretRect() {
        // Its own resolve: the scene also calls this from the async blink chain, where there
        // is no enclosing measure/paint pass to thread tokens down from.
        Rect local = heldCaretBox(tokens());
        return local == null ? null
                : localToSceneBounds(local.x(), local.y(), local.width(), local.height());
    }

    /**
     * Announces the edit the model just recorded, with {@code origin}, after this widget's own
     * cache work: the horizontal extent is spliced from the model's line damage first and the
     * vertical run ended, so a watcher that measures reads a cache already updated. Two
     * independent damages, two independent clears -- the line damage by the extent cache, the
     * character damage by the announcement -- and the announcement last.
     */
    private void announceTextEdit(Change.Origin origin) {
        noteTextChanged(); // text changed: widest line may differ
        goalX = Float.NaN; // an edit ends a vertical run, exactly as it resets the model's column
        if (!model.hasCharDamage()) {
            return;
        }
        int offset = model.damageOffset();
        int removed = model.damageRemoved();
        int inserted = model.damageInserted();
        model.clearCharDamage();
        notifyTextEdit(origin, offset, removed, inserted);
    }

    /**
     * What an edit does to the horizontal extent. The shaped floor goes, as it must (see
     * {@link #invalidateContentWidth}); the scanned widths are spliced rather than dropped when
     * the model can say which lines moved. Unwrapped, this widget is the only reader of that
     * damage and clears it; wrapping, the row map is, and nothing here is derived per line.
     */
    private void noteTextChanged() {
        shapedWidthFloor = 0;
        if (softWrap || lineWidths == null || cachedContentWidth < 0) {
            cachedContentWidth = -1;
            lineWidths = null;
            return;
        }
        TextEditModel.LineDamage damage = model.lineDamage();
        if (damage == null) {
            cachedContentWidth = -1;
            lineWidths = null;
            return;
        }
        spliceLineWidths(damage);
        model.clearLineDamage();
    }

    /**
     * Drops both halves of the horizontal extent because the text they were taken over has moved.
     * Together, and never one without the other: a floor kept past an edit is scroll range over a
     * line that is no longer there, and a scan dropped without it would still be floored by one.
     */
    private void invalidateContentWidth() {
        cachedContentWidth = -1;
        lineWidths = null;
        shapedWidthFloor = 0;
    }

    /**
     * Runs {@code edit} as the user's; announces it (and dirties the width cache) if the text
     * changed. Told by the model's version, not by copying the document out twice and comparing:
     * that was two full copies per edit on every path through here, for a question the model
     * already answers.
     */
    private void editFromUser(Runnable edit) {
        long before = model.textVersion();
        model.clearCharDamage();
        edit.run();
        if (model.textVersion() != before) {
            announceTextEdit(Change.Origin.USER);
        }
    }

    // -------------------------------------------------------- accessibility

    /**
     * The string the accessible tree publishes, and the counter that says when it moved.
     *
     * <p><b>{@link TextEditModel#textVersion()} alone is the wrong witness</b>, exactly as it is
     * for {@link TextField}: a preedit does not touch the model, so an area keyed on the model's
     * counter would publish the string it had before the composition opened and go on publishing
     * it for the whole composition, with a caret offset pointing inside text the tree does not
     * carry. So the widget holds its own string and its own counter, and the counter moves when
     * <em>this</em> string does.
     *
     * <p><b>Where this differs from a text field is what "the composed view" means.</b> A field's
     * composed line <em>is</em> its whole document, so it publishes {@link #composedLine}'s own
     * {@link ShapedText#text()} whole. This widget's composed line is only the caret's <b>hard
     * line</b> with the preedit spliced into it, so publishing that would hand a reader one line
     * of a document under offsets counted through the whole of it. The composed document is built
     * instead — the buffer before the caret's line, that line as the very shaping the pixels came
     * from, and the buffer after it — so the tree and the screen cannot describe different text
     * and the offsets stay the document's. The two slices go through
     * {@link TextEditModel#textRange}, which exists so a hot path can take a substring without
     * copying the buffer.
     *
     * <p>The preedit is compared by identity, as {@link #composedLine} compares it and for the
     * same reason: this widget is the only writer of that field and writes the {@code String} the
     * event carried, so the comparison can only rebuild more often than strictly necessary, which
     * is the cheap direction to be wrong in. The cursor joins the key only while composing, and it
     * has to: the preedit is spliced in <em>at</em> the cursor, so moving the caret through a
     * composition moves the same characters to another place in the same string.
     *
     * <p><b>The counter moves when the string does and not when the rebuild does.</b>
     * {@link TextEditModel#setText} bumps the model's counter for a value equal to the one already
     * there, which an application bound to a formatted value writes back on every change of it,
     * and a bump per such write would publish a whole snapshot while reporting no event.
     *
     * @param t the step's metrics, resolved once by whoever is asking
     * @return the text as a reader is told it, held across frames
     */
    private String accessibleText(SizeTokens t) {
        boolean composing = !preedit.isEmpty();
        long version = model.textVersion();
        int cursor = model.cursor();
        if (accessibleTextVersion != version || accessibleTextComposing != composing
                || (composing && (accessibleTextPreedit != preedit
                        || accessibleTextCursor != cursor))) {
            String rebuilt;
            if (composing) {
                int line = model.lineOf(cursor);
                int lineStart = model.lineStartOfLine(line);
                int lineEnd = model.lineEnd(lineStart);
                rebuilt = model.textRange(0, lineStart) + composedLine(t).text()
                        + model.textRange(lineEnd, model.length());
            } else {
                rebuilt = model.text();
            }
            accessibleTextVersion = version;
            accessibleTextComposing = composing;
            accessibleTextCursor = cursor;
            accessibleTextPreedit = preedit;
            if (!rebuilt.equals(accessibleText)) {
                accessibleText = rebuilt;
                accessibleTextRevision++;
            }
        }
        return accessibleText;
    }

    /**
     * One multi-line editor: what it is, what is in it, where the caret and the selection are, how
     * far its two axes have scrolled, and that it raises a menu.
     *
     * <p><b>No name of its own, and that is a fact about the widget rather than an omission
     * here.</b> This class holds no {@link limn.i18n.I18nString} of any kind — there is no
     * placeholder to fall back on the way a {@link TextField} has one — so the only names an area
     * can have are the walk's tooltip default and an application's {@code setAccessibleName}. A
     * focusable node with neither is a real gap, and it is the widget's, not the tree's.
     *
     * <p>No description either: what {@link #setValidation} holds is a colour, and the message
     * beside an area is a {@code Label} the application owns.
     *
     * <p><b>{@code MULTI_LINE} is unconditional and is not about wrapping.</b> It is a fact about
     * the model this widget holds — {@code new TextEditModel(false)}, whose sanitize keeps every
     * newline — and about Enter inserting one. Soft wrap decides how a line is drawn and says
     * nothing about how many lines there are.
     *
     * <p>The two {@link ScrollBar} children are real widgets and publish themselves through the
     * ordinary walk, so nothing is declared about them here. Each ignores itself while its axis
     * fits, which is why an area whose text fits is a childless leaf and one that overflows grows
     * one or two {@code SCROLL_BAR} children.
     *
     * @param a the node being described
     */
    @Override
    protected void onAccessibility(Accessibility a) {
        // One resolve, threaded through everything below: the two facets and the caret box all ask
        // the step for metrics, and two resolutions inside one pass are what tokens() forbids.
        SizeTokens t = tokens();
        a.role(Accessible.Role.TEXT_AREA);
        // Always editable, and never read-only: this class has no read-only mode, and a disabled
        // area is still an editable control that happens to be disabled. Conflating the two tells
        // a reader the text can never be typed into, which is a different and false fact.
        a.state(Accessible.State.EDITABLE);
        a.state(Accessible.State.MULTI_LINE);
        // ERROR alone, and not "validation() != NONE": SUCCESS is the valid-input state, and
        // publishing INVALID there would announce an area that just passed as failing. WARNING and
        // INFO carry no bit either -- the platform flag is a boolean, so folding this widget's
        // five-way vocabulary into it loses the distinction the vocabulary exists to draw.
        a.state(Accessible.State.INVALID, validation == Validation.ERROR);
        // The area raises the Cut/Copy/Paste/Select All menu from the pointer and from the
        // keyboard, and without the verb a reader has no route to any of those four operations at
        // all. The verb alone, and not HAS_POPUP, for the reason TextField's hook gives: the state
        // says activating the control opens something, and a context menu is an operation the
        // node offers, not what it is.
        // The single-argument form; the variable-argument one allocates an array per call. FOCUS
        // and SCROLL_INTO_VIEW arrive free from the walk, and the two paging verbs belong to the
        // ScrollBar children, which declare them on their own nodes.
        a.action(Accessible.Action.SHOW_MENU);
        publishText(a, t);
        publishScroll(a, t);
    }


    /** The half of this widget the shared text-facet publish and verbs reach; see {@link TextAccessibility}. */
    private final TextAccessibility.Host editHost = new TextAccessibility.Host() {
        @Override public TextEditModel model() { return model; }
        @Override public boolean composing() { return !preedit.isEmpty(); }
        @Override public int composedCaretIndex() { return TextArea.this.composedCaretIndex(); }
        @Override public boolean laidOut() { return width() > 0; }
        @Override public void requestFocus() { TextArea.this.requestFocus(Change.Origin.USER); }
        @Override public void showContextMenuForFocus() { TextArea.this.showContextMenuForFocus(); }
        @Override public void edit(Runnable change) {
            selectionLeft = null;
            editFromUser(change);
        }
        @Override public void caretMoved() {
            selectionLeft = null;
            // The sticky goal column goes: a caret placed by an assistive technology is a click,
            // and every non-vertical path of this widget's own clears it.
            goalX = Float.NaN;
            ensureCursorVisible();
            resetBlink();
            invalidate();
            notifyChange(Change.of(Change.Aspect.SELECTION, Change.Origin.USER));
        }
    };

    /**
     * The text facet: the contents, the caret with its side, the selection, the line count and the
     * caret's box.
     *
     * <p><b>The line count is the model's hard lines and never the visual rows</b>, which is where
     * ADR&nbsp;039&nbsp;&sect;7's row for this widget is wrong. Four reasons, any one of them
     * enough. A count of rows is a number no client could reconcile with the string handed over in
     * the same facet, whose line structure is {@code \n} and whose offsets — caret and selection —
     * are indices into it. Rows are derived from the column width, so a resize, a
     * {@link limn.scene.ControlSize} step change or a reserved bar appearing would each publish a
     * text-facet change with the document untouched. Rows are broken under the <em>process</em>
     * locale, because the wrap walk reads {@code I18n.locale()} and not {@link #locale()}, so the
     * one fact in this node would be resolved under a language the node does not claim. And rows
     * move under a composition that has changed no text at all, because the row map holds the
     * composed rows for the caret's line while a preedit is up.
     *
     * <p>While composing, the model's own text and caret describe a different string from the one
     * on the screen, so the composed view is published: the spliced document, the caret at
     * {@link #composedCaretIndex()} with the upstream side {@link #paintComposingRow} draws it on,
     * and a collapsed selection, because a composition paints no selection band.
     *
     * <p>The selection is the model's and not the paint's. The band is drawn only while focused,
     * but every operation on a selection reads the model and {@link #onFocusLost} clears it
     * anyway, so the two can differ only for a programmatic {@code model().selectAll()} on an area
     * nobody is in.
     *
     * <p>The caret box only while focused: an unfocused area draws no caret, and the facet
     * documents {@code null} as "no caret to draw". Never read-only, for the reason
     * {@link #onAccessibility} gives.
     */
    private void publishText(Accessibility a, SizeTokens t) {
        TextAccessibility.publish(a, editHost, accessibleText(t), accessibleTextRevision,
                isFocused() ? heldCaretBox(t) : null);
    }

    /**
     * Raises the context menu, replaces the contents, moves the caret or sets the selection, each
     * through the path the user's own gesture takes; the rules are {@link TextAccessibility}'s.
     *
     * @param action what is being asked
     * @param arg    the text for {@code SET_TEXT} and the range for the other two
     * @return whether this widget did it
     */
    @Override
    protected boolean onAccessibilityAction(Accessible.Action action, Accessible.Argument arg) {
        return TextAccessibility.perform(editHost, action, arg);
    }

    /**
     * The scroll facet, derived from the same four numbers the wheel and the two bars read, so
     * that what a reader is told can scroll is what a wheel notch would move.
     *
     * <p><b>A view size is keyed on whether the axis scrolls at all, not on whether the content
     * has a width.</b> {@link limn.accessibility.ScrollFacet} says in its own words that an axis
     * that does not scroll reports a percentage of {@code 0} and a view size of {@code 1}, "which
     * is what every platform reads as all of it, nowhere to go" — and an area two lines deep in a
     * box ten lines tall shows more than its content, so the ratio there is greater than one and
     * publishing it would be a fraction over 100%. Where the axis does scroll the content is
     * wider (or taller) than the viewport by definition, so the divisor cannot be zero and the
     * ratio cannot leave {@code (0, 1)}.
     *
     * <p>Those guards are not defensive in the other direction either: the tree's difference
     * compares these fields with {@code !=}, and an area described before its first layout would
     * otherwise publish a {@code NaN}, which differs from itself on every damaged frame and copies
     * the whole tree each time.
     *
     * <p>{@link #scrollXOffset() scrollX} is published <b>unflipped</b> reading right to left. It
     * is already a distance travelled from the leading edge rather than a coordinate, which is the
     * facet's own "zero at the start" and the same convention {@code ScrollView} publishes. Under
     * {@linkplain #setSoftWrap soft wrap} the content is exactly the column by construction, so
     * the horizontal axis reports zero, one and not-scrollable with no branch of its own.
     */
    private void publishScroll(Accessibility a, SizeTokens t) {
        float maxX = maxScrollX(t);
        float maxY = maxScrollY(t);
        a.scrollFrom(scrollX, maxX, viewWidth(t), contentWidth(t),
                scrollY, maxY, viewHeight(t), contentHeight(t));
    }



    // Cursor blink via self-rescheduling Ui.postDelayed (see TextField): a
    // focused area lets the loop sleep between blinks.
    private void resetBlink() {
        cursorVisible = true;
        invalidateCaret();
        scheduleBlink(++blinkGeneration);
    }

    private void scheduleBlink(int generation) {
        Ui.postDelayed(() -> {
            if (generation != blinkGeneration || !isFocused()) {
                return;
            }
            cursorVisible = !cursorVisible;
            invalidateCaret();
            scheduleBlink(generation);
        }, Math.round(BLINK_SECONDS * 1000));
    }

    /** Damages just the caret column: a blink repaints ~1×line-height, not the whole area. */
    private void invalidateCaret() {
        damageCaret(heldCaretBox(tokens())); // this area's coordinates
    }

    /**
     * Whether a key can only move the caret: never an edit, whatever its modifiers do to how far.
     * Shift turns every one of these into a selection, and the caller rules that out separately.
     */
    private static boolean isCaretMoveKey(int key) {
        return key == Keys.LEFT || key == Keys.RIGHT || key == Keys.UP || key == Keys.DOWN
                || key == Keys.HOME || key == Keys.END
                || key == Keys.PAGE_UP || key == Keys.PAGE_DOWN;
    }

    /** Damages one caret column given in this area's coordinates, or the whole area without one. */
    private void damageCaret(@Nullable Rect caret) {
        if (caret != null && scene() != null) {
            // Local-coords invalidate: the damage then clamps against clipping
            // ancestors: a caret scrolled out of a viewport damages nothing.
            // Margin for AA + hairline snap. Locked: growing it per step inflates per-blink
            // damage and defeats the partial rendering this is here to enable.
            invalidate(caret.x() - Strokes.DAMAGE_MARGIN,
                    caret.y() - Strokes.DAMAGE_MARGIN,
                    caret.width() + 2 * Strokes.DAMAGE_MARGIN,
                    caret.height() + 2 * Strokes.DAMAGE_MARGIN);
        } else {
            invalidate();
        }
    }

    /**
     * Damages the four strips the border runs through, rather than the whole area inside it.
     *
     * <p>What the focus fade changes is one stroke on this widget's own outline, thickening
     * 1&nbsp;&rarr;&nbsp;2 as it runs; the fill and every line of text are the same pixels
     * before and after. A text area is the one widget in this family big enough for that
     * distinction to be worth anything &mdash; a field is a rim and little else &mdash; and it is
     * measured: eleven whole-widget frames for a Tab, against four strips of about a tenth the
     * area.
     *
     * <p>The strips are as thick as the corner radius plus the stroke, which covers the rounded
     * corners outright rather than by an argument about how far an arc bulges inward. Four
     * rectangles and not one: the scene merges damage whose union wastes little, and a rim's
     * union is the whole box, so these stay four.
     *
     * <p>What changes with focus and is <em>not</em> the border &mdash; the caret appearing, the
     * selection colouring &mdash; flips in the single frame focus moves, and the scene damages
     * this widget's whole box for that frame on its own.
     */
    private void damageBorder() {
        float thickness = Theme.of(this).tokensFor(this).radiusMedium()
                + Strokes.FOCUS_RING + 1;
        float w = width();
        float h = height();
        if (w <= 0 || h <= 0) {
            return;
        }
        if (h <= 2 * thickness || w <= 2 * thickness) {
            invalidate(); // too small to have an inside; the rim IS the widget
            return;
        }
        invalidate(0, 0, w, thickness);
        invalidate(0, h - thickness, w, thickness);
        invalidate(0, thickness, thickness, h - 2 * thickness);
        invalidate(w - thickness, thickness, thickness, h - 2 * thickness);
    }

    @Override
    protected void onFocusGained() {
        long[] left = selectionLeft;
        selectionLeft = null;
        rangeLeft = null;
        focusFade.to(1);
        resetBlink();
        // The keyboard back from an overlay that took it (a dialog opened over the form in the
        // scene, a menu), with the text as it was: the selection it let go of comes back, as it
        // stays in a window a dialog of its own was opened over. Only when nothing set the caret
        // or the selection meanwhile: whatever did forgot the record, and a caret that is not
        // where it was left, or a selection, says something did.
        if (left != null && left[2] == model.textVersion() && !model.hasSelection() && model.cursor() == left[3]
                && limn.scene.internal.SceneAccess.focusReturnedFromOverlay(this)) {
            int caret = model.cursor();
            int anchor = caret == (int) left[0] ? (int) left[1] : (int) left[0];
            model.setCursor(anchor, false);
            model.setCursor(caret, true);
            invalidate();
        }
    }

    @Override
    protected void onFocusLost() {
        focusFade.to(0);
        blinkGeneration++;
        cursorVisible = true;
        boolean had = model.hasSelection();
        long start = model.selectionStart();
        long end = model.selectionEnd();
        model.clearSelection();
        selectionLeft = had ? new long[] {start, end, model.textVersion(), model.cursor()} : null;
        rangeLeft = had ? new long[] {start, end, model.textVersion()} : null;
        preedit = ""; // drop any in-progress composition
        composed = null; // and the shaping of it, which nothing can ask for again
        composedRowShapes = null; // and its wrapped rows, sliced from that shaping
        shapedWidthFloor = 0; // and the scroll range it was holding open
        preeditCaret = 0;
        preeditFocusStart = 0;
        preeditFocusEnd = 0;
        invalidate();
    }
}
