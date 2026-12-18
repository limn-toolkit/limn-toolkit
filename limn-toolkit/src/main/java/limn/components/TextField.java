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
import limn.graphics.Icon;
import limn.graphics.Rect;
import limn.graphics.RoundRect;
import limn.graphics.ShapedText;
import limn.graphics.TextMetrics;
import limn.graphics.TextRuler;
import limn.i18n.I18nString;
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

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Single-line text input: blinking cursor (frame-clock ticker), mouse and
 * Shift+arrow selection, Home/End, Ctrl/Cmd+A/C/V/X through the system
 * clipboard, placeholder, and horizontal scrolling that keeps the cursor
 * visible when the text overflows. Colors come from the {@link Theme}, metrics from the
 * {@link SizeTokens} row of the step resolved on this widget, and every stroke from
 * {@link Strokes}, which is why a focus ring is the same weight at XSMALL and XLARGE.
 *
 * <p>The reference implementation for the text cluster: {@link PasswordField} and
 * {@link SearchField} inherit all of this geometry and declare none of their own.
 *
 * <p><b>Every horizontal coordinate here comes from one shaped line</b>, held in a field and
 * re-shaped only when its inputs change. Caret x is {@link ShapedText#caretX}, a click is
 * {@link ShapedText#hitTest}, the selection band is the {@code N} boxes
 * {@link ShapedText#selection(int, int, float[]) selection} returns, and the arrow keys step
 * through {@link ShapedText#caretLeft}/{@link ShapedText#caretRight}. None of it is the width of a
 * prefix of the string, because with a shaper in the pipeline that width is not a thing that
 * exists: inside their line characters join, ligate, kern and <em>reorder</em> differently than
 * they do alone, so a prefix measurement is not a slower way to place a caret but a wrong one.
 * {@link #shapeDisplay} is where a subclass substitutes a display form, and its index space is the
 * model's, which is what lets the substitution happen without any index arithmetic at all.
 */
public sealed class TextField extends Widget<TextField> permits PasswordField, SearchField, ComboBox.Editor {

    private static final double BLINK_SECONDS = 0.5;

    /**
     * The key of the one synthetic child this widget declares, the trailing coupled button.
     *
     * <p>A constant, because there is exactly one such button and it stands for the same thing
     * across every {@link #setTrailingButton} call: replacing its icon or its action is a rename
     * and not a re-key, so an assistive technology holding the node keeps holding it.
     */
    private static final long TRAILING_BUTTON = 1L;

    final TextEditModel model = new TextEditModel(true);
    private I18nString placeholder = I18nString.EMPTY;
    /** The pattern the text is fitted to, or null; and what the last fitting left. */
    private limn.components.internal.text.@Nullable InputMask mask;
    private String maskedText = "";
    private String maskedRaw = "";
    /**
     * Whether the edit being fitted is a Backspace ({@code -1}) or a Delete ({@code +1}) with
     * nothing selected, {@code 0} for any other edit. Only such a key, having taken a literal
     * alone, meant the character beyond it: an edit that replaced or removed a selection said
     * exactly what it took, and stepping over there took a character the user never chose.
     */
    private int collapsedDelete;
    /**
     * Whether the edit being fitted is an undo or a redo, which puts back a text the mask wrote:
     * read as it stands, since reading it afresh could take one of its literals for a value.
     */
    private boolean restoringHistory;
    /**
     * Whether the mask refused the edit just fitted, which puts the text back as it was: the
     * caret and the selection go back too, so a refused edit does nothing at all.
     */
    private boolean maskRefused;
    /**
     * Whether the edit being announced is the user typing or pasting, which over a selection that
     * holds a position of the mask overwrites those positions instead of replacing the selection.
     */
    private boolean typingOver;
    /** Whether that edit is one key typed, read from the first selected position, not a paste. */
    private boolean typedKey;
    /**
     * The caret and the selection as the edit being announced found them, so that an edit the
     * mask turns into nothing leaves them as they were, or reports only how they moved; {@code
     * null} for a caller's {@link #setText}, which places the caret itself.
     */
    private ShapedText.@Nullable Position caretBeforeEdit;
    private int selectionStartBeforeEdit;
    private int selectionEndBeforeEdit;
    /** The guide's unfilled tail as last shaped, kept while it reads the same. */
    private @Nullable String guideTailText;
    private @Nullable ShapedText guideTailLine;
    /** The whole guide as last shaped for an empty focused field, kept while it reads the same. */
    private @Nullable ShapedText guideHintLine;
    private Consumer<String> onChange;
    private Consumer<String> onSubmit;
    /**
     * {@code < 0} means "unset": {@link #onMeasure} falls back to the resolved step's
     * {@code fieldWidth}. A step cannot be read in a field initializer: the widget has no
     * parent yet and would latch the process default forever.
     */
    private float preferredWidth = -1;
    private float scrollX;
    private boolean cursorVisible = true;
    // Optional in-field adornments (icons rasterize/select lazily at paint).
    private Icon leadingIcon;
    private Icon trailingIcon;
    private I18nString trailingName;
    /** Whether each icon turns around in a right-to-left subtree; the application's word. */
    private Icon.Mirroring leadingMirroring = Icon.Mirroring.NEVER;
    private Icon.Mirroring trailingMirroring = Icon.Mirroring.NEVER;
    private Runnable onTrailing = () -> {
    };
    private boolean trailingHover;
    private boolean trailingArmed; // trailing button pressed, draws the press feedback
    private Validation validation = Validation.NONE;

    static {
        // A field around a text field sets the field's own state, so the two cannot disagree; the
        // subclasses (a password, a search, an editable combo's editor) inherit the entry.
        limn.components.internal.FieldControls.ownBorder(TextField.class, TextField::setValidation);
    }
    // Active IME composition ("preedit"): shown inline at the caret, underlined,
    // NOT part of the model; the commit later arrives as an ordinary CharEvent.
    private String preedit = "";
    private int preeditCaret;      // caret within the preedit, in chars
    private int preeditFocusStart; // char range of the focused (converting) block
    private int preeditFocusEnd;
    /** The held display line and its key; see {@link #displayLine(SizeTokens)}. */
    private ShapedText display;
    private long displayVersion = -1; // model.textVersion(); -1 forces the first build
    private Font displayFont;
    private long displayEpoch;
    private ShapedText.Direction displayBase;
    /** The held composed line and its key while an IME composition is open; see {@link #composedLine}. */
    private ShapedText composed;
    private long composedVersion = -1;
    private int composedCursor = -1;
    private String composedPreedit;
    private Font composedFont;
    private long composedEpoch = -1;
    private ShapedText.Direction composedBase;
    /** Selection boxes, reused across paints; see {@link #fillSpans}. */
    private float[] spans = new float[8];
    /** The caret box in widget-local coordinates and the scratch it is compared through. */
    private Rect caretBox;
    private final float[] caretScratch = new float[4];
    /** The string the accessible tree publishes and its key; see {@link #accessibleText()}. */
    private String accessibleText = "";
    private long accessibleTextRevision;
    private long accessibleTextVersion = -1; // model.textVersion(); -1 forces the first build
    private boolean accessibleTextComposing;
    private int accessibleTextCursor = -1;
    private String accessibleTextPreedit = "";
    /** Bumped whenever the blink phase restarts; stale scheduled toggles no-op. */
    private int blinkGeneration;
    /** Focus-ring fade: morphs the border between outline and focusRing. */
    private final Transition focusFade =
            new Transition(this).duration(Theme.of(this).animFocus).easing(Theme.of(this).animEasing);

    /** An empty single-line field. */
    public TextField() {
        setFocusable(true);
        setCursor(Cursor.TEXT); // I-beam over editable text
    }

    // ------------------------------------------------------------------- API

    /** The current contents. */
    public String text() {
        return model.text();
    }

    /**
     * Replaces the contents, clearing the selection and undo history. Announces a
     * {@code TEXT} edit as {@code CODE} when the text moved, and reaches no handler; the undo
     * history and the caret are reset even when it is handed the string it already holds, because
     * the guard is on the announcement and not on the call. UI thread only.
     *
     * @param text the new contents; {@code null} is the empty string
     * @return this field
     */
    public TextField setText(@Nullable String text) {
        Ui.checkUiThread();
        setText(text, Change.Origin.CODE);
        return this;
    }

    /** The seam {@link SearchField#clear()} enters with the trailing button's origin. */
    void setText(String text, Change.Origin origin) {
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
        // Show the head of the text; onPaint re-clamps against the real width
        // (which may still be 0 here: set before the first layout pass).
        scrollX = 0;
        invalidate();
        if (moved) {
            announceTextEdit(origin);
        } else {
            model.clearCharDamage();
        }
    }

    /** Sets a fixed placeholder, shown only while the field is empty. */
    public TextField setPlaceholder(String newPlaceholder) {
        return setPlaceholder(I18nString.literal(
                Objects.requireNonNull(newPlaceholder, "newPlaceholder")));
    }

    /**
     * Sets a placeholder that follows the UI language. A subclass shipping a default
     * one (see {@code SearchField}) simply calls this in its constructor: an
     * application's own {@code setPlaceholder} replaces the value, so there is no
     * "did the app override it" state to track.
     */
    public TextField setPlaceholder(I18nString newPlaceholder) {
        Ui.checkUiThread();
        Objects.requireNonNull(newPlaceholder, "newPlaceholder");
        if (newPlaceholder.equals(placeholder)) {
            return this;
        }
        this.placeholder = newPlaceholder;
        invalidate();
        notifyChange(Change.of(Change.Aspect.DESCRIPTION, Change.Origin.CODE));
        return this;
    }

    /** The placeholder as it currently reads. */
    public String placeholder() {
        return placeholder.get();
    }

    /**
     * Fits what is typed to a pattern: {@code 0} takes a digit, {@code A} a letter, {@code *} any
     * character, and every other character is a literal the field writes by itself as the next
     * position is filled, so {@code "000.000.000-00"} turns {@code 12345678900} into
     * {@code 123.456.789-00}; the literals that end a pattern arrive with its last position, so
     * {@code "00 kg"} turns {@code 12} into {@code 12 kg}. Characters a position does not take
     * are passed over, and pasting a value with its literals or without them comes out the same.
     * A literal typed by hand shows as it is typed, when it is a character the next position
     * would refuse or follows one: the {@code D} and then the {@code E} of {@code "'DE'00"}, the
     * {@code +1} of {@code "+1 (000)"}; Backspace takes such literals back one at a time, and
     * typing the literal under the caret, anywhere in the text, steps over it.
     * While the field has the keyboard, the positions still to fill show as a guide
     * ({@code ___.___.___-__}), and the caret at the end of the text is drawn where the next
     * character will appear, past the literals the guide shows before it (after {@code DE} in an
     * empty {@code "'DE'00"}); the text holds no literal it has not written. Without the keyboard,
     * an empty field shows its placeholder. A reader hears
     * the text with its literals but not the pattern, which is syntax and not words: say what the
     * field expects in the user's language with a tooltip or
     * {@link #setAccessibleDescription(I18nString)}.
     *
     * <p>Text between single quotes is literal, so a {@code 0}, an {@code A} or a {@code *} can be
     * one: {@code "+'0' 000"} writes {@code +0 } before three digits. Two single quotes are one
     * apostrophe, inside quotes and out ({@code "'o''clock' 00"}). This is the quoting of
     * {@link java.text.SimpleDateFormat}.
     *
     * <p>A character a position takes is never lost to a literal that happens to be the same
     * character: under {@code "+55 (00) 00000-0000"}, {@code 51987654321} keeps its area code 51
     * and reads {@code +55 (51) 98765-4321}, which reads back as the same value. A text is read
     * with its literals when it carries them, and a literal no position would take ({@code +}, a
     * space, a parenthesis) is what shows it does. A run of literals made only of characters its
     * position takes ({@code "'55'00000"}) is the one case the text cannot tell: a value that
     * begins with that run is read as carrying it, so set such a field from its formatted text.
     *
     * <p>An edit before the end of the text is made to the value: the characters it takes go,
     * those typed or pasted go in where the caret is, and the text is written again, so the
     * literals stay where the pattern has them however the edit shifts what follows, and none of
     * them is ever read as a character typed into a position. An edit never pushes characters
     * already typed off the end: typing or pasting into a field with no position free changes
     * nothing, as typing at the end of a full field does, and what finds no free position of a
     * longer paste is dropped. To replace characters, select them and type over them: typing or
     * pasting over a selection that holds positions overwrites them one by one from the first,
     * and nothing moves. With {@code 12} of {@code ABC-1234-XY} selected, a {@code 5} reads
     * {@code ABC-5234-XY} with the {@code 2} still selected, and a {@code 6} then
     * {@code ABC-5634-XY} with the caret after it; stopping midway leaves what is still selected
     * as it was, in the direction it was made. A key goes to the first selected position even
     * when the selection begins on a literal that is the same character: the {@code 1} typed over
     * {@code 1 (4} of {@code +1 (415)} is the area code's. A character the next selected position
     * does not take is refused, the selection unchanged. A paste fills the selected positions in
     * order with the characters each takes and leaves those it does not reach as they were and
     * still selected; what is left of it is dropped where a character of the value follows the
     * selection, and where none does, the selection ends the value and what is left fills the
     * free positions after it, which moves nothing: {@code +1 (415) 5} with the {@code 5}
     * selected and {@code 9990123} pasted reads {@code +1 (415) 999-0123}. Each keystroke is an
     * undo step of its own. A selection that holds every position the text fills, with or
     * without the literals around them ({@code Ctrl+A}, or the digits alone of
     * {@code +1 (555) 123-4567}), is the whole value: typing or pasting over it starts a new
     * value, as in any field, fitted afresh, so a literal typed by hand begins it as typing it
     * into an empty field would ({@code Ctrl+A}, then {@code +}, leaves {@code +}); one from which
     * no position takes anything and no literal is written is refused.
     *
     * <p>An edit that is not an overwrite (a Backspace, a Delete, a Cut, typing with nothing
     * selected or over literals alone) moves the characters after it by as many positions as it
     * inserts more, or fewer, than it takes. On a pattern whose positions are all of one kind
     * each still lands in a position that takes it. On one that mixes them
     * ({@code "AAA-0000-**"}), an edit that would move a character into a position that does not
     * take it, where it would be lost, is refused: {@code ABC-1234-X} with a {@code Q} typed after
     * the {@code B}, or {@code ABC-1234-XY} with Backspace among the digits, stays as it is. A
     * digit moving within its run of digits with nothing of another kind after it, or on into an
     * any position, still fits, and that edit is made: {@code ABC-1234-X} with a {@code 5} typed
     * after the {@code 3} reads {@code ABC-1235-4X}. A refused edit, here or in a full field,
     * does nothing: the text, the caret and the selection stay, no handler runs, no watcher
     * hears of it, no undo step is left, and a refused Cut leaves the clipboard as it was. A Cut
     * of literals alone, which the field writes back at once, copies nothing either, and leaves
     * the caret where the selection began.
     *
     * <p>A masked field lays its text out left to right in every language, since what it holds
     * is a code or a number written in a fixed shape: its groups, the stretches between
     * literals, run left to right in the order they are written, whatever script their
     * characters are in. In an Arabic or a Hebrew layout a card reads {@code 4111 1111 1111 1112},
     * and in Arabic-Indic digits {@code ٤١١١ ١١١١ ١١١١ ١١١٢}, its first group on the left, and a
     * phone {@code +1 (415) 555-0123}, not their groups reversed. Inside a group each script
     * keeps its own direction: a group of Hebrew letters under {@code "AAA-AAA"} reads right to
     * left within its box, and the second group follows it on the right. One shape is left to the
     * bidirectional algorithm: a quoted literal of right-to-left letters that touches a group of
     * them, with no space or punctuation between, is read with it as one right-to-left run, so
     * under {@code "AAA'ש'AAA"} the second group stands on the left of the first. The text starts at the
     * left edge of the box, where the caret, the selection, a click, a double click and the
     * arrow keys follow it and the guide continues it to the right, so each position stays where
     * it is as it fills; a placeholder stands there too, laid out as the text when the pattern
     * would write it (an example value, or the pattern itself), and otherwise left to right unless
     * its own words say otherwise. The field's icons, its trailing button and its pads still
     * follow the layout direction.
     *
     * <p>The text already in the field is fitted at once. When fitting changes it, the text is
     * replaced as {@link #setText} replaces it: the undo history starts again from the fitted
     * text, and the caret goes to its end; a text that already fits is left alone, history and
     * caret included. {@code null} takes the mask away and leaves the text as it is.
     *
     * @param pattern the pattern, or {@code null}
     * @return this field
     * @throws IllegalArgumentException if the pattern has no position to fill outside quotes, or
     *                                  opens a quote it never closes; the message names the
     *                                  pattern, and the field keeps the mask it had
     */
    public TextField setMask(@Nullable String pattern) {
        Ui.checkUiThread();
        mask = pattern == null ? null : limn.components.internal.text.InputMask.of(pattern);
        if (mask != null) {
            limn.components.internal.text.InputMask.Conformed fit =
                    mask.conform(model.text(), model.cursor());
            maskedText = fit.text();
            maskedRaw = fit.raw();
            if (!fit.text().equals(model.text())) {
                setText(fit.text(), Change.Origin.CODE);
            }
        }
        // A mask decides the direction the text is laid out in, which the held lines are not keyed
        // on when the layout reads left to right: drop them. The guide is drawn and nothing else
        // moves: the text, if the fitting changed it, was announced by setText, and the pattern is
        // no part of what a reader hears.
        display = null;
        composed = null;
        guideHintLine = null;
        invalidate();
        return this;
    }

    /** @return the pattern the text is fitted to, or {@code null} */
    public @Nullable String mask() {
        return mask == null ? null : mask.pattern();
    }

    /**
     * @return the characters typed into the positions of the mask, without its literals: the
     *         {@code 12345678900} of {@code 123.456.789-00}. Without a mask, the text
     */
    public String unmaskedText() {
        return mask == null ? model.text() : maskedRaw;
    }

    /**
     * @return whether every position of the mask holds a character typed, pasted or set into
     *         it, never a literal; without a mask, {@code true}
     */
    public boolean isMaskComplete() {
        return mask == null || maskedRaw.codePointCount(0, maskedRaw.length()) == mask.slots();
    }

    /**
     * Fits the text the last edit left to the mask, folding the fitting into that edit so one undo
     * takes both back. An edit of part of the text is applied to the value
     * ({@link limn.components.internal.text.InputMask#edit}), so the literals it shifts are never
     * read again as characters a position takes; a whole new text (set from code, typed or pasted
     * over everything, set by an assistive technology) is fitted as a value from scratch; an undo
     * or a redo reads the text it puts back as the mask wrote it.
     */
    private void fitToMask(boolean typed, boolean key, boolean backwards) {
        String text = model.text();
        int caret = model.cursor();
        int offset = model.damageOffset();
        int removed = model.damageRemoved();
        int inserted = model.damageInserted();
        String before = maskedText;
        boolean editOfWritten = offset + removed <= maskedText.length()
                && maskedText.length() - removed + inserted == text.length()
                && text.regionMatches(0, maskedText, 0, offset)
                && text.regionMatches(offset + inserted, maskedText, offset + removed,
                        maskedText.length() - offset - removed);
        int selectFrom = -1;
        limn.components.internal.text.InputMask.Conformed fit =
                restoringHistory ? mask.written(text, caret) : null;
        if (fit != null) {
            // Put back as it was written.
        } else if (typed && editOfWritten && removed > 0 && inserted > 0
                && offset == selectionStartBeforeEdit && offset + removed == selectionEndBeforeEdit
                && mask.selectsWholeValue(maskedText, offset, offset + removed)) {
            // Typed or pasted over the whole value: a new value, as in any field. One of which
            // no character is taken, and no literal typed by hand, is refused rather than
            // emptying the field.
            String fresh = text.substring(offset, offset + inserted);
            fit = mask.conform(fresh, fresh.length());
            if (fit.text().isEmpty()) {
                maskRefused = true;
                fit = new limn.components.internal.text.InputMask.Conformed(maskedText,
                        Math.min(caret, maskedText.length()), maskedRaw);
            }
        } else if (typed && editOfWritten && removed > 0 && inserted > 0
                && offset == selectionStartBeforeEdit && offset + removed == selectionEndBeforeEdit
                && mask.holdsPosition(maskedText, offset, offset + removed)) {
            // Typed or pasted over a selection: the selected positions are overwritten one by one
            // and nothing moves; those not reached stay selected.
            limn.components.internal.text.InputMask.Overwritten over = mask.overwrite(maskedText,
                    offset, offset + removed, text.substring(offset, offset + inserted), key);
            if (over == null) {
                maskRefused = true;
                fit = new limn.components.internal.text.InputMask.Conformed(maskedText,
                        Math.min(caret, maskedText.length()), maskedRaw);
            } else {
                fit = new limn.components.internal.text.InputMask.Conformed(over.text(),
                        over.selectionEnd(), over.raw());
                selectFrom = over.selectionStart();
            }
        } else if (offset == 0 && inserted == text.length()) {
            fit = mask.conform(text, caret);
        } else if (editOfWritten) {
            fit = mask.edit(maskedText, offset, offset + removed,
                    text.substring(offset, offset + inserted), collapsedDelete);
            if (fit == null) {
                // Refused: no position free for what was inserted, or a character the edit moved
                // would land where it is not taken. The text goes back as the mask wrote it.
                maskRefused = true;
                fit = new limn.components.internal.text.InputMask.Conformed(maskedText,
                        Math.min(caret, maskedText.length()), maskedRaw);
            }
        } else {
            // The text moved by some other way than an edit of what the mask wrote.
            fit = mask.conform(text, caret);
        }
        maskedText = fit.text();
        maskedRaw = fit.raw();
        // An edit that came to nothing is folded away too, so it leaves no undo step behind,
        // even when the characters it typed were the very ones it replaced.
        boolean nothing = !restoringHistory && fit.text().equals(before);
        if (nothing || !fit.text().equals(text) || fit.caret() != caret) {
            model.amendLastEdit(fit.text(), fit.caret());
            // A literal stepped over may carry a combining mark the next position took.
            int aligned = model.alignToGraphemeForward(model.cursor());
            if (aligned != model.cursor()) {
                model.setCursor(aligned, false);
            }
        }
        if (selectFrom >= 0 && selectFrom != fit.caret()) {
            // What stays selected keeps the direction it was made in: a selection made backwards
            // keeps its caret at the start, so Shift+Left goes on extending it.
            int anchor = backwards ? fit.caret() : selectFrom;
            int cursor = backwards ? selectFrom : fit.caret();
            model.setCursor(anchor, false);
            model.setCursor(cursor, true);
        }
    }

    /**
     * The application's response to the user editing the text: typing, pasting, undo and redo, an
     * IME commit, an assistive technology's set. Never for {@link #setText} or
     * {@link #insertText}, which are a caller's writes; to hear every edit whatever caused it,
     * {@linkplain #observeChanges watch} the field, which also hands over the edit's offsets.
     *
     * @param listener the handler, or {@code null} to clear the slot
     * @return this field
     * @throws IllegalStateException if a handler is already registered
     */
    public TextField onChange(@Nullable Consumer<String> listener) {
        Ui.checkUiThread();
        this.onChange = Checks.handlerSlot(onChange, listener, "TextField.onChange");
        return this;
    }

    /**
     * The application's response to the user pressing Enter in the field, called with the text.
     * Announced to the {@linkplain #observeChanges watchers} as {@code SUBMITTED} first. Without a
     * handler Enter is left alone, so a {@link Dialog}'s default button still answers it, and it is
     * never taken while an input method is composing, where Enter commits the composition.
     *
     * <p>What a subclass overriding the key hook used to do, before this class was sealed: the
     * route the forms guide taught for submitting on Enter.
     *
     * @param listener the handler, or {@code null} to clear the slot
     * @return this field
     * @throws IllegalStateException if a handler is already registered
     */
    public TextField onSubmit(@Nullable Consumer<String> listener) {
        Ui.checkUiThread();
        this.onSubmit = Checks.handlerSlot(onSubmit, listener, "TextField.onSubmit");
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
        if (aspect == Change.Aspect.SUBMITTED) {
            if (onSubmit != null) {
                onSubmit.accept(model.text());
            }
            return;
        }
        super.handleUserChange(aspect);
    }

    /**
     * Inserts {@code text} at the cursor (replacing any selection): a caller's write, announced
     * as a {@code TEXT} edit at {@code CODE}. UI thread.
     */
    public TextField insertText(@Nullable String text) {
        Ui.checkUiThread();
        if (text == null || text.isEmpty()) {
            return this;
        }
        noteCaretBeforeEdit();
        selectionLeft = null;
        model.insert(text);
        announceTextEdit(Change.Origin.CODE);
        ensureCursorVisible();
        resetBlink();
        invalidate();
        return this;
    }

    /** Hands a dimension back to its default, for {@link #setPreferredWidth}. */
    public static final float UNSET = -1;

    /** Overrides the step's {@code fieldWidth}; {@link #UNSET}, as any negative, restores it. */
    public TextField setPreferredWidth(float width) {
        Ui.checkUiThread();
        this.preferredWidth = width;
        markNeedsLayout();
        return this;
    }

    /**
     * A leading icon inside the field, tinted to the muted text color ({@code null} clears).
     * Drawn as authored whichever way the field reads; use
     * {@link #setLeadingIcon(Icon, Icon.Mirroring)} for an icon that means a direction.
     */
    public TextField setLeadingIcon(@Nullable Icon icon) {
        return setLeadingIcon(icon, Icon.Mirroring.NEVER);
    }

    /**
     * A leading icon that says whether it turns around when the interface does. Only the code that
     * placed an icon knows whether its arrow means "back" or "download", which is why this is a
     * flag here and never a classification inside the toolkit.
     */
    public TextField setLeadingIcon(@Nullable Icon icon, Icon.Mirroring mirroring) {
        Ui.checkUiThread();
        this.leadingIcon = icon;
        this.leadingMirroring = Objects.requireNonNull(mirroring, "mirroring");
        markNeedsLayout();
        return this;
    }

    /**
     * A trailing coupled button (icon + action) inside the field, the caret/arrow
     * region idiom of {@link ComboBox}. {@code icon == null} removes it.
     *
     * <p>The button it makes has <b>no name</b>. It is an operable control, so the accessible tree
     * cannot leave it out, and an icon and a callback carry nothing to announce it by; use
     * {@link #setTrailingButton(Icon, I18nString, Runnable)} for a button a screen reader can name.
     */
    public TextField setTrailingButton(@Nullable Icon icon, @Nullable Runnable action) {
        return setTrailingButton(icon, action, Icon.Mirroring.NEVER);
    }

    /**
     * A trailing coupled button whose icon says whether it turns around when the interface does;
     * see {@link #setLeadingIcon(Icon, Icon.Mirroring)} for why the toolkit does not decide that.
     *
     * <p>The button it makes has no name; see {@link #setTrailingButton(Icon, Runnable)}.
     */
    public TextField setTrailingButton(@Nullable Icon icon, @Nullable Runnable action, Icon.Mirroring mirroring) {
        return setTrailingButton(icon, null, action, mirroring);
    }

    /**
     * A trailing coupled button with a name: what it does, said in words, for whoever cannot see
     * the icon.
     *
     * <p>The other two overloads take an icon and a callback and have nowhere to put one, so the
     * button they make is an operable control the tree publishes unnamed — which the gallery check
     * refuses for any scene that uses it, and rightly.
     *
     * @param icon   the glyph, or {@code null} to remove the button
     * @param name   what the button does, following the UI language; {@code null} leaves it unnamed
     * @param action what to run when it is pressed; {@code null} for nothing
     * @return this field
     */
    public TextField setTrailingButton(@Nullable Icon icon, @Nullable I18nString name, @Nullable Runnable action) {
        return setTrailingButton(icon, name, action, Icon.Mirroring.NEVER);
    }

    /**
     * A named trailing button whose icon says whether it turns around when the interface does.
     *
     * <p><b>A second call replaces the button whole</b> — icon, name and action — because the button
     * is configuration and not a handler slot: a field that swaps a search glass for a clear cross
     * as the text changes is the case it serves. The replacement is announced as
     * {@code CHILDREN}/{@code CODE}, since the button is a child an assistive technology reads.
     *
     * @param icon      the glyph, or {@code null} to remove the button
     * @param name      what the button does; {@code null} leaves it unnamed
     * @param action    what to run when it is pressed; {@code null} for nothing
     * @param mirroring whether the icon turns around in a right-to-left interface
     * @return this field
     * @throws NullPointerException if {@code mirroring} is {@code null}
     */
    public TextField setTrailingButton(@Nullable Icon icon, @Nullable I18nString name, @Nullable Runnable action,
                                       Icon.Mirroring mirroring) {
        Ui.checkUiThread();
        Objects.requireNonNull(mirroring, "mirroring");
        boolean had = trailingIcon != null;
        this.trailingIcon = icon;
        this.trailingName = name;
        this.trailingMirroring = mirroring;
        this.onTrailing = action != null ? action : () -> {
        };
        markNeedsLayout();
        if (had || icon != null) {
            invalidateAccessible();
            notifyChange(Change.of(Change.Aspect.CHILDREN, Change.Origin.CODE));
        }
        return this;
    }

    /**
     * @return what the trailing button does, said in words, or {@code null} when it has no name or
     *         there is no trailing button
     */
    public @Nullable I18nString trailingButtonName() {
        return trailingIcon == null ? null : trailingName;
    }

    /** Sets the validation state; colors the border danger/warning/success. */
    public TextField setValidation(Validation state) {
        Ui.checkUiThread();
        Objects.requireNonNull(state, "state");
        if (state == validation) {
            return this;
        }
        this.validation = state;
        invalidate();
        notifyChange(Change.of(Change.Aspect.VALIDITY, Change.Origin.CODE));
        return this;
    }

    /** Convenience: {@code ERROR} when true, {@code NONE} when false. */
    public TextField setError(boolean error) {
        return setValidation(error ? Validation.ERROR : Validation.NONE);
    }

    /** The current validation state, which drives the border and helper colours. */
    public Validation validation() {
        return validation;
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
     * @return this {@code TextField}
     * @throws IndexOutOfBoundsException when {@code offset} is outside the text
     */
    public TextField setCaretPosition(int offset) {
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
     * @return this {@code TextField}
     * @throws IndexOutOfBoundsException when either offset is outside the text
     */
    public TextField select(int anchor, int caret) {
        Ui.checkUiThread();
        Objects.checkIndex(anchor, model.length() + 1);
        Objects.checkIndex(caret, model.length() + 1);
        int start = model.selectionStart();
        int end = model.selectionEnd();
        int before = model.cursor();
        int from = model.alignToGrapheme(anchor);
        int to = model.alignToGrapheme(caret);
        selectionLeft = null; // set while the field is away, it is what the keyboard comes back to
        model.setCursor(from, false);
        model.setCursor(to, from != to);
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
     * @return this {@code TextField}
     */
    public TextField selectAll() {
        return select(0, model.length());
    }

    /** The editing model, for this package's own tests. */
    TextEditModel model() {
        return model;
    }

    // -------------------------------------------------------- display hooks

    /** Whether copy/cut may export the content (password fields say no). */
    protected boolean allowClipboardCopy() {
        return true;
    }

    /**
     * The display form of this field's content as a shaped line: the <b>one</b> place a subclass
     * changes what is drawn and how wide it is.
     *
     * <p><b>Its index space is the model's.</b> {@link ShapedText#caretX},
     * {@link ShapedText#hitTest} and {@link ShapedText#selection(int, int, float[]) selection} on
     * the returned value take and return offsets into {@code text}, with no translation anywhere in
     * this component. That is what <em>deletes</em> the prefix arithmetic the caret used to rest on
     * rather than moving it one layer down, and it is the whole contract: an override that returns
     * a line shaped from some other string, with its own boundaries, puts the caret on a neighbour
     * of the character it edits and a click one mark away from the pointer. An override that
     * substitutes marks keeps {@code text} as the returned value's {@link ShapedText#text()} and
     * changes only the geometry — {@link ShapedText#uniform} builds exactly that, from one
     * multiplication, with no glyphs and without the content reaching a shaper at all.
     *
     * <p>{@code font} is the font this line must be shaped for, and it is half the key the held
     * value is refreshed against, so an override that shapes in some <em>other</em> font makes that
     * value lie about when it is stale. There is deliberately no {@link SizeTokens} parameter: the
     * font is the only thing in that row a display line can legitimately depend on, and two ways to
     * reach it is one too many.
     *
     * <p>An override whose display form depends on its own state — a reveal toggle — must call
     * {@link #invalidateDisplayLine()} when that state changes: the key is text, font and ruler
     * epoch, and it cannot see a field it does not know about.
     *
     * @param text the model's text, which is the index space of the result
     * @param font the font the line is drawn in
     * @return the shaped display line; never null
     */
    protected ShapedText shapeDisplay(String text, Font font) {
        return mask != null ? maskedLine(text, font, 0) : shapeText(text, font);
    }

    /**
     * A line of a masked field, laid out on the pattern from entry {@code first} on: its groups,
     * the stretches between literals, set left to right in written order, each shaped alone so
     * its own script keeps its direction inside it.
     */
    private ShapedText maskedLine(String text, Font font, int first) {
        return limn.components.internal.text.MaskedLine.shape(textRuler(), text, font,
                mask.literals(text, first));
    }

    /**
     * Draws a display line with its left edge at {@code x}: the paint-side twin of
     * {@link #shapeDisplay}. {@code metrics} is passed rather than only the baseline so an override
     * can place ink against the same band the caret and the selection fill use: the ink box starts
     * at {@code baseline - metrics.ascent()} and is {@code metrics.height()} tall.
     *
     * @param canvas   where to draw
     * @param display  the shaped display line, as {@link #shapeDisplay} produced it
     * @param x        left edge of the line, in this widget's coordinates
     * @param baseline the text baseline, in this widget's coordinates
     * @param metrics  the line's vertical band
     * @param t        the size row resolved for this pass
     * @param ink      the colour to draw in
     */
    protected void paintDisplayText(Canvas canvas, ShapedText display, float x, float baseline,
                                    TextMetrics metrics, SizeTokens t, Color ink) {
        // TRAP: a display line carries its own CONTENT as text() -- it has to, because the model's
        // indices have to be its indices -- so a subclass that substitutes marks for a secret hands
        // this method the secret with instructions not to typeset it. This is the only call in the
        // component that gives a display line to the canvas, and that is the whole of the
        // guarantee: an override that paints its own marks and does not delegate here cannot leak.
        canvas.drawText(display, x, baseline, ink);
    }

    /**
     * The display line, re-shaped only when one of its inputs actually changed.
     *
     * <p>Keyed on {@link TextEditModel#textVersion()} and <b>not</b> through
     * {@link ShapedText#matches}, which is the idiom for a widget that holds a {@code String}:
     * {@code model.text()} builds a fresh {@code String} on every call, so {@code matches} would
     * miss its identity fast path and pay a full character scan on every paint, every blink and
     * every frame of a drag. The version is the model's own answer to "did the text change", it is
     * one comparison, and a caret move does not bump it. The other two parts of staleness are the
     * ones {@code matches} would have tested anyway: the {@link Font} (a value, so a control-size
     * step or a theme change is caught here with no extra machinery) and the ruler's
     * {@linkplain TextRuler#epoch() epoch}, which covers every input this widget cannot see.
     */
    private ShapedText displayLine(SizeTokens t) {
        Font f = t.body();
        TextRuler ruler = textRuler();
        long version = model.textVersion();
        // The paragraph direction is part of the key because this cache is hand-written and
        // never asks ShapedText.matches: the direction a line was shaped for is not recoverable
        // from the version, the font or the epoch, and a line shaped for the other one is wrong
        // by a fraction of a point in every geometry query asked of it.
        ShapedText.Direction base = textBase();
        if (display == null || displayVersion != version || !f.equals(displayFont)
                || displayEpoch != ruler.epoch() || displayBase != base) {
            display = shapeDisplay(model.text(), f);
            displayVersion = version;
            displayFont = f;
            displayEpoch = ruler.epoch();
            displayBase = base;
        }
        return display;
    }

    /**
     * Entry-point form: resolves the step once for callers that have no tokens in hand.
     *
     * <p>Package-private rather than private because a subclass that substitutes marks has to read
     * this line to describe itself: the caret stop table is where the number of marks and the
     * mapping between a model offset and a mark offset both come from, and there is no second
     * expression of either. One reader and not three narrow ones — a count, a forward map, an
     * inverse map — because each of those would resolve the step again, and a describe hook needs
     * all three answers off the same line.
     *
     * <p><b>TRAP: the value carries the CONTENT as its {@link ShapedText#text()}</b>, because the
     * model's indices have to be its indices, so on a masked field this line <em>is</em> the
     * secret. It is read for its caret stops and never for its text, exactly as
     * {@link #paintDisplayText} is the one call that may hand it to a canvas.
     */
    ShapedText displayLine() {
        return displayLine(Theme.of(this).tokensFor(this));
    }

    /**
     * {@link ShapedText#selection(int, int, float[])} into {@link #spans}, grown to the exact
     * bound the value states. The buffer form and not the list: a selection drag repaints at frame
     * rate, and the list form puts a list and a record per box on the floor each time. The sizing
     * lives here rather than beside the held line because the call throws on a short buffer, and a
     * guarantee written one screen away from the call it guards is one an edit can separate.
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

    /**
     * Drops the held display line, so the next paint rebuilds it through {@link #shapeDisplay}.
     *
     * <p>For a subclass whose display form depends on state of its own: the held value is refreshed
     * against the text, the font and the ruler's epoch, and none of those changes when a reveal
     * toggle does.
     */
    protected final void invalidateDisplayLine() {
        display = null;
    }

    /**
     * The composed line: the committed text with the IME's preedit spliced in at the caret, shaped
     * <b>once</b>.
     *
     * <p>Once, because three measurements of three pieces are three wrong numbers under a shaper.
     * Arabic and Indic join across exactly the seams the splice cuts, so the preedit's width inside
     * this line is not its width measured alone, and the committed tail does not begin where the
     * preedit's own advance ends. One shaping is the only form that is right, and the multi-box
     * {@link ShapedText#selection(int, int) selection} turns out to be precisely the primitive the
     * underline and the converting block's highlight need — asked of a sub-range of the same
     * shaping, so neither can drift from the run it sits in.
     *
     * <p>Keyed on the five things it is built from, and <b>not</b> through
     * {@link ShapedText#matches}, for the same reason {@link #displayLine} is not: this value is
     * derived from the model, so testing it by content means splicing the composed string on every
     * call merely to discover it is unchanged &mdash; and the callers are the scroll clamp,
     * {@link #caretRect()} and the paint, which between them run on every blink of a composing
     * field. The key answers the question without building anything.
     *
     * <p>The preedit is compared by <b>identity</b>: this widget is the only writer of that field
     * and it writes the {@code String} the event carried, so a hit needs the very same object and
     * therefore the very same characters. It can only rebuild more often than strictly necessary,
     * which is the cheap direction to be wrong in.
     */
    private ShapedText composedLine(SizeTokens t) {
        Font f = t.body();
        TextRuler ruler = textRuler();
        long version = model.textVersion();
        long epoch = ruler.epoch();
        int cursor = model.cursor();
        ShapedText.Direction neutral = textBase();
        if (composed == null || composedVersion != version || composedCursor != cursor
                || composedPreedit != preedit || !f.equals(composedFont) || composedEpoch != epoch
                || composedBase != neutral) {
            String committed = model.text();
            int c = Math.min(cursor, committed.length());
            String spliced = committed.substring(0, c) + preedit + committed.substring(c);
            if (mask != null) {
                // The committed text's literals stay literals; what is being composed is value.
                boolean[] literal = new boolean[spliced.length()];
                boolean[] written = mask.literals(committed, 0);
                System.arraycopy(written, 0, literal, 0, c);
                System.arraycopy(written, c, literal, c + preedit.length(), committed.length() - c);
                composed = limn.components.internal.text.MaskedLine.shape(ruler, spliced, f, literal);
            } else {
                composed = ruler.shape(spliced, f, ShapedText.Direction.of(spliced, neutral));
            }
            composedVersion = version;
            composedCursor = cursor;
            composedPreedit = preedit;
            composedFont = f;
            composedEpoch = epoch;
            composedBase = neutral;
        }
        return composed;
    }

    /**
     * Where the caret sits on the composed line: inside the preedit, at its own caret.
     *
     * <p>The index alone, and the side is {@link ShapedText.Affinity#UPSTREAM} wherever this is
     * used — which is not arbitrary: the preedit caret TRAILS the text just typed, so the next
     * character of the same script appears where the caret is drawn. The pair used to be minted
     * here as a {@link ShapedText.Position}, which put one object on the floor per blink of a
     * composing field and one more per damaged frame once the accessible tree started asking.
     */
    private int composedCaretIndex() {
        return Math.min(model.cursor(), model.length())
                + Math.min(preeditCaret, preedit.length());
    }

    // ----------------------------------------------------------- measurement

    /**
     * Top of the text <em>ink</em> box: the single vertical anchor for the baseline, the
     * caret, the selection band, the preedit underlines and {@link #caretRect()}. Before this
     * existed the baseline was centred while everything else was placed from {@code padV},
     * two expressions that only agreed at MEDIUM: at the steps where the height floor binds
     * the locked 1&nbsp;pt {@code INK_BLEED} silently became 0.03–1.97&nbsp;pt and the preedit
     * underline landed inside the descender ink.
     *
     * <p>The line is placed by its capitals, as every single-line control places it
     * ({@link limn.graphics.TextRuler#centredBaseline}), and the box hangs from that baseline by
     * the ascent, so the caret and the bands still span the whole line.
     */
    private float textTop(TextMetrics metrics, Font font) {
        return textRuler().centredBaseline(font, height()) - metrics.ascent();
    }

    /**
     * Space reserved before the text starts, on the side reading starts from: the pad and any
     * leading icon. A magnitude and not a coordinate, which is what lets it stay one expression
     * in both directions; {@link #contentLeft} turns it into an x.
     */
    private float leadingInset(SizeTokens t) {
        return t.fieldPadH() + (leadingIcon == null ? 0 : t.fieldIcon() + t.gapIcon());
    }

    /**
     * The coupled trailing button's extent: one expression for the painted region <em>and</em>
     * the hit region, so the two can never drift apart.
     *
     * <p>No {@code MIN_HIT_TARGET} clamp here, deliberately: {@code fieldTrailing} is the
     * control height at every step, so it is already 24 at its smallest. {@link Strokes} and
     * {@link limn.scene.ControlSize} both enumerate the surviving clamp sites exhaustively
     * ({@code MenuBar.titleWidth} and {@code SegmentedControl}'s segment width, and nothing
     * else), and a third one here, however harmless, would make those statements false. That
     * enforcement is meant to be structural rather than editorial.
     */
    private float trailingWidth(SizeTokens t) {
        return t.fieldTrailing();
    }

    /**
     * Space reserved after the text ends, on the side reading ends on: the pad, or the whole
     * trailing button region when there is one. A magnitude, for {@link #leadingInset}'s reason.
     */
    private float trailingInset(SizeTokens t) {
        return trailingIcon == null ? t.fieldPadH() : trailingWidth(t);
    }


    /**
     * Whether the text is laid out from the right: in a right-to-left layout, except on a masked
     * field. A mask's text is a code, a number or a document in a fixed shape, which runs left
     * to right in every language, so its paragraph is left to right and it starts at the
     * content's left edge, where the guide that continues it to the right keeps every position
     * in place as it fills. The chrome (the icons, the trailing button, the pads) still follows
     * the layout: {@link #contentLeft} and {@link #trailingRegionX} ask {@link #isRightToLeft()}.
     */
    private boolean textRightToLeft() {
        return mask == null && isRightToLeft();
    }

    /**
     * The direction a line of the field's text falls back to where it has no strong character,
     * and the key its held lines are kept by: the layout's, or left to right on a masked field,
     * whose lines are shaped left to right whatever they hold.
     */
    private ShapedText.Direction textBase() {
        return mask != null ? ShapedText.Direction.LTR : neutralBase();
    }

    /**
     * Physical left edge of the text area: the leading inset reading left to right, and the
     * trailing one reading right to left. Every coordinate in this widget is composed from this
     * and {@link #innerWidth}, so the leading icon, the trailing button, the clip, the caret and
     * the hit test cannot disagree about which side is which.
     */
    private float contentLeft(SizeTokens t) {
        return isRightToLeft() ? trailingInset(t) : leadingInset(t);
    }

    /**
     * Where a shaped line of {@code lineWidth} puts its <b>left</b> edge, which is what
     * {@code drawText} places against.
     *
     * <p>Reading left to right the line's leading edge is its left one, so it starts at the
     * content's left edge and {@code scrollX} pulls it back. Reading right to left the leading
     * edge is the right one, so the line is pushed out until its right edge meets the content's
     * right edge, and {@code scrollX} pushes it further. Same convention as a horizontal scroll:
     * zero is the leading edge, and the offset is a distance travelled.
     */
    private float originX(SizeTokens t, float lineWidth) {
        float left = contentLeft(t);
        return textRightToLeft() ? left + innerWidth(t) - lineWidth + scrollX : left - scrollX;
    }

    /**
     * Where the visible window starts <b>in line coordinates</b>: what {@code scrollX} means once
     * the direction has been applied. It grows with {@code scrollX} in one direction and shrinks
     * with it in the other, which is the whole of what {@link #ensureCursorVisible} has to know.
     */
    private float viewStart(SizeTokens t, float lineWidth) {
        return contentLeft(t) - originX(t, lineWidth);
    }

    /** Physical left edge of the trailing button's region; it sits on the trailing side. */
    private float trailingRegionX(SizeTokens t) {
        return isRightToLeft() ? 0 : width() - trailingWidth(t);
    }

    @Override
    protected Size onMeasure(Constraints constraints) {
        SizeTokens t = Theme.of(this).tokensFor(this);
        TextMetrics metrics = textRuler().measure("Hg", t.body());
        return constraints.constrain(preferredWidth >= 0 ? preferredWidth : t.fieldWidth(),
                t.resolvedHeight(metrics.lineHeight()));
    }

    @Override
    protected float baselineOffset() {
        return textRuler().centredBaseline(Theme.of(this).tokensFor(this).body(), height());
    }

    private float innerWidth(SizeTokens t) {
        return Math.max(0, width() - leadingInset(t) - trailingInset(t));
    }

    /**
     * The caret position a click at display-x {@code px} asks for, side included.
     *
     * <p>Side included because an index alone is a caret that jumps the next time it moves: on a
     * direction boundary one index is two points on the line, and which of them the click meant is
     * the thing {@link ShapedText#hitTest} resolved and the thing this hands to the model. It also
     * never has to snap the answer to a grapheme boundary, the way a search over code-point offsets
     * did: caret stops are the shaper's own cluster boundaries, and there is nothing between them
     * to land in.
     */
    private ShapedText.Position positionAt(float px, SizeTokens t) {
        ShapedText line = displayLine(t);
        // Empty space to the right of the line means the LOGICAL end of the line. On a line that
        // ends in the direction opposite the paragraph's, the nearest cluster to the right edge is
        // not the last character, so hitTest's clamp -- which is what a drag past the end wants --
        // is wrong exactly here.
        return px > line.metrics().width()
                ? new ShapedText.Position(model.length(), ShapedText.Affinity.UPSTREAM)
                : line.hitTest(px);
    }

    /**
     * The display-x on the live line under a click at this widget's local {@code lx}: the inverse
     * of {@link #originX}, and the only place a pointer coordinate becomes a line coordinate.
     */
    private float displayX(float lx, SizeTokens t) {
        float lineWidth = liveWidth(t);
        return lx - originX(t, lineWidth);
    }

    /**
     * The width the field lays its text out by: the line, and after it the guide's unfilled
     * positions while a masked field has the keyboard, so the guide scrolls and aligns with the
     * text it continues rather than running out of the box.
     */
    private float liveWidth(SizeTokens t) {
        float width = (preedit.isEmpty() ? displayLine(t) : composedLine(t)).metrics().width();
        ShapedText tail = guideTail(t);
        return tail == null ? width : width + tail.metrics().width();
    }

    /** The guide's positions still to fill, shaped, while a masked field with text has the keyboard. */
    private @Nullable ShapedText guideTail(SizeTokens t) {
        if (mask == null || !isFocused() || !preedit.isEmpty() || model.length() == 0) {
            return null;
        }
        String guide = mask.guide();
        // By entries, which are code points: a character outside the Basic Multilingual Plane
        // in an any position is two chars of the text and one low line of the guide.
        int written = maskedText.codePointCount(0, maskedText.length());
        if (written >= guide.codePointCount(0, guide.length())) {
            return null;
        }
        String tail = guide.substring(guide.offsetByCodePoints(0, written));
        Font f = t.body();
        if (!tail.equals(guideTailText) || guideTailLine == null || !f.equals(guideTailLine.font())
                || guideTailLine.epoch() != textRuler().epoch()) {
            guideTailText = tail;
            guideTailLine = maskedLine(tail, f, written);
        }
        return guideTailLine;
    }

    /** Entry-point form: resolves the step once for callers that have no tokens in hand. */
    private void ensureCursorVisible() {
        ensureCursorVisible(Theme.of(this).tokensFor(this));
    }

    private void ensureCursorVisible(SizeTokens t) {
        if (width() <= 0) {
            return; // not laid out yet; onPaint clamps once real bounds exist
        }
        float cursorX = caretDisplayX(t); // includes any in-progress composition
        float inner = innerWidth(t);
        float lineWidth = liveWidth(t);
        // Where the window onto the line currently starts, and where it would have to start for
        // the caret to be inside it. Both are line coordinates, so the arithmetic is the one this
        // always had; only turning the answer back into a scroll offset knows a direction.
        float view = viewStart(t, lineWidth);
        float wanted = view;
        // The two CLIP_CLEARANCE terms must stay identical or the caret oscillates per keystroke.
        if (cursorX - wanted > inner - Strokes.CLIP_CLEARANCE) {
            wanted = cursorX - inner + Strokes.CLIP_CLEARANCE;
        }
        if (cursorX < wanted) {
            wanted = cursorX;
        }
        if (wanted != view) {
            scrollX = textRightToLeft() ? lineWidth - inner - wanted : wanted;
        }
        clampScrollX(t);
    }

    /**
     * Keeps scrollX within [0, overflow] against the CURRENT width. The range is the same in both
     * layout directions: {@code scrollX} is a distance travelled from the leading edge and never
     * a coordinate, so only the translation that consumes it knows which edge that is.
     */
    private void clampScrollX(SizeTokens t) {
        // The composed line's width already includes the preedit, and includes it correctly: a
        // separately measured preedit added to a separately measured committed line counts the
        // splice's own joining twice, once wrongly at each seam.
        float content = liveWidth(t);
        float overflow = Math.max(0, content - innerWidth(t));
        scrollX = Math.max(0, Math.min(scrollX, overflow));
    }

    /**
     * Display-x of the caret, on whichever line is live: the composed one while composing.
     *
     * <p>Through the index-and-side form of {@link ShapedText#caretX}, never the
     * {@link ShapedText.Position} one: this runs on every keystroke, on every blink and once more
     * per damaged frame for the box the accessible tree publishes, and the pair is two values the
     * model already stores apart.
     */
    private float caretDisplayX(SizeTokens t) {
        if (!preedit.isEmpty()) {
            return composedLine(t).caretX(composedCaretIndex(), ShapedText.Affinity.UPSTREAM);
        }
        ShapedText line = displayLine(t);
        float x = line.caretX(model.cursor(), model.caretAffinity());
        return x + guideLead(t, line, x);
    }

    /**
     * How far past the caret a masked field draws it, so that it stands where the next character
     * will appear: after the literals the guide shows before the next position to fill, the
     * {@code DE} of an empty {@code 'DE'00} or the dot after {@code 123} under {@code 000.000},
     * which the text itself writes only with that character. Drawn there and never written, so
     * the text, the value and an empty field stay what they are; the caret box the input method
     * and a reader are handed is this same x, and a click past the end lands at the end, which
     * draws here.
     *
     * <p>Only with the caret at the end of the text and nothing selected, and only where the
     * guide continues the line, which a masked field lays out left to right in any language: on a
     * line whose end is not its right edge (letters that run right to left end it, so its end is
     * the left edge of their run) the caret stays where it was.
     */
    private float guideLead(SizeTokens t, ShapedText line, float caretX) {
        if (mask == null || !isFocused() || model.hasSelection() || model.cursor() != model.length()) {
            return 0;
        }
        String lead = mask.literalsAt(maskedText.codePointCount(0, maskedText.length()));
        if (lead.isEmpty()) {
            return 0;
        }
        if (model.length() == 0) {
            // The guide is the hint, shaped left to right and placed from the content's left edge,
            // as the paint places it.
            return guideHint(t).caretX(lead.length(), ShapedText.Affinity.UPSTREAM);
        }
        ShapedText tail = guideTail(t);
        float end = line.metrics().width();
        if (tail == null || Math.abs(caretX - end) > 0.01f) {
            return 0;
        }
        return tail.caretX(lead.length(), ShapedText.Affinity.UPSTREAM);
    }

    /** The whole guide as an empty focused field shows it, shaped as the paint shapes its hint. */
    private ShapedText guideHint(SizeTokens t) {
        Font f = t.body();
        String guide = mask.guide();
        if (guideHintLine == null || !guideHintLine.text().equals(guide) || !f.equals(guideHintLine.font())
                || guideHintLine.epoch() != textRuler().epoch()) {
            guideHintLine = maskedLine(guide, f, 0);
        }
        return guideHintLine;
    }

    // ---------------------------------------------------------------- paint

    @Override
    protected void onPaint(Canvas canvas) {
        Theme theme = Theme.of(this);
        SizeTokens t = theme.tokensFor(this);
        Font f = t.body();
        TextMetrics metrics = textRuler().measure("Hg", f);

        // Resolved once for the whole pass: the leading icon, the trailing button, the clip, the
        // selection band, the text and the caret all compose from this one answer.
        boolean rtl = isRightToLeft();

        // ONE border that thickens continuously as the focus fade runs, and a fill that stops
        // at its centre line whatever its weight; a ternary here deletes the animation.
        float focus = focusFade.value();
        float pen = Strokes.BORDER + (Strokes.FOCUS_RING - Strokes.BORDER) * focus;
        Color fill = isEnabled() ? theme.surface() : theme.disabledFill();
        canvas.fillRoundRectInsideBorder(0, 0, width(), height(), t.radiusMedium(), pen, fill);

        // Leading icon, tinted to the muted ink, inside the pad on the side reading starts from.
        if (leadingIcon != null) {
            float ico = t.fieldIcon();
            float iconX = rtl ? width() - t.fieldPadH() - ico : t.fieldPadH();
            leadingIcon.paint(canvas, iconX, (height() - ico) / 2, ico,
                    isEnabled() ? theme.textMuted() : theme.disabledText(), theme.isDark(),
                    rtl && leadingMirroring == Icon.Mirroring.IN_RTL);
        }
        // Trailing coupled button (ComboBox-caret idiom): a themed background that
        // lights up on hover and deepens on press (click feedback), then the divider
        // and the icon on top. The background fills the whole region after the
        // divider (square on the divider side, the field's own corners on the outer
        // side), so it reads as one coupled button, not a floating pill.
        if (trailingIcon != null) {
            float regionW = trailingWidth(t);
            float regionX = trailingRegionX(t);
            if (isEnabled() && (trailingHover || trailingArmed)) {
                Color bg = trailingArmed
                        ? theme.surfaceRaised().lerp(theme.text(), 0.10f)
                        : theme.surfaceRaised();
                // Square on the divider side, which the divider covers, and on the three outer
                // sides the field's own fill, stopping at the border's centre line with its
                // radius, so the border covers its edge there too. Which side is which is the
                // direction's.
                float half = pen / 2;
                float r = Math.max(0, t.radiusMedium() - half);
                float w = Math.max(0, regionW - half);
                float h = Math.max(0, height() - pen);
                canvas.fillRoundRect(rtl
                        ? new RoundRect(regionX + half, half, w, h, r, 0, 0, r)
                        : new RoundRect(regionX, half, w, h, 0, r, r, 0), bg);
            }
            // Its own inset token: the divider is a paint coordinate, and padV is not one. It
            // stands on the region's inner edge, which is the far one reading right to left.
            float dividerX = rtl ? regionX + regionW : regionX;
            canvas.drawLine(dividerX, t.fieldDividerInset(), dividerX,
                    height() - t.fieldDividerInset(), Strokes.BORDER, theme.outline());
            float ico = t.fieldIcon();
            Color tint = !isEnabled() ? theme.disabledText()
                    : (trailingHover || trailingArmed) ? theme.primary() : theme.textMuted();
            trailingIcon.paint(canvas, regionX + (regionW - ico) / 2,
                    (height() - ico) / 2, ico, tint, theme.isDark(),
                    rtl && trailingMirroring == Icon.Mirroring.IN_RTL);
        }

        // Bounds may have changed since the last edit (resize, or setText
        // before the first layout): keep the horizontal scroll valid so the
        // text is never clipped fully out of view.
        clampScrollX(t);

        float left = contentLeft(t);
        float inner = innerWidth(t);
        canvas.save();
        canvas.clipRect(left - Strokes.AA_BLEED, 0,
                inner + 2 * Strokes.AA_BLEED, height());
        float inkTop = textTop(metrics, f);
        float baseline = inkTop + metrics.ascent();
        float liveWidth = liveWidth(t);
        float originX = originX(t, liveWidth);

        boolean composing = !preedit.isEmpty();
        // A masked field holding the keyboard shows its guide where the placeholder would be.
        boolean guided = mask != null && isFocused() && !composing;
        String hint = guided ? mask.guide() : placeholder.get();
        // The model's own emptiness, not the display line's: a substituted display form has the
        // model's index space, so the two agree, and asking the model never touches the content.
        if (model.length() == 0 && !composing && !paintsEmptyContent()) {
            // Something drawn over the empty field stands in its place (an editable combo's
            // chips): neither the hint nor the caret goes under it.
        } else if (model.length() == 0 && !composing && !hint.isEmpty()) {
            // Keep the hint visible even while focused (only the caret joins it). The hint is a
            // string and not a held line, so it is shaped here for the field's own direction and
            // placed against the leading edge, which is the edge the caret is on.
            // On a masked field the hint stands where the text will, from the left edge, and a
            // placeholder with no letter of its own, an example such as +1 (415) 555-0123, reads
            // left to right as that text does; one in words still reads in their direction.
            ShapedText hintLine = guided ? guideHint(t) : placeholderLine(hint, f);
            float hintX = textRightToLeft() ? left + inner - hintLine.metrics().width() : left;
            // The caret is where the caret box says, so the input method's window, a reader's
            // cursor and the line drawn agree: the leading edge, or past the literals a guide
            // starts with, where the first character will appear.
            float caretX = originX + caretDisplayX(t);
            // Muted, and the disabled ink on a disabled field, where it read brighter than the
            // disabled text beside it.
            canvas.drawText(hintLine, hintX, baseline,
                    isEnabled() ? theme.textMuted() : theme.disabledText());
            if (isFocused() && cursorVisible) {
                canvas.drawLine(caretX, inkTop - Strokes.INK_BLEED,
                        caretX, inkTop + metrics.height() + Strokes.INK_BLEED,
                        Strokes.CARET, theme.text());
            }
        } else if (composing) {
            paintComposing(canvas, theme, t, metrics, originX, inkTop, baseline);
        } else {
            ShapedText line = displayLine(t);
            if (model.hasSelection() && isFocused()) {
                // N boxes, never one. A range contiguous in the string stops being contiguous on
                // the line the moment it crosses a direction boundary, and the smallest rectangle
                // covering both halves would highlight text the user did not select.
                int boxes = fillSpans(line, model.selectionStart(), model.selectionEnd());
                for (int i = 0; i < boxes; i++) {
                    float x0 = spans[i * 2];
                    canvas.fillRect(originX + x0, inkTop - Strokes.INK_BLEED, spans[i * 2 + 1] - x0,
                            metrics.height() + 2 * Strokes.INK_BLEED,
                            theme.primary().withAlpha(0.35f));
                }
            }
            Color ink = isEnabled() ? theme.text() : theme.disabledText();
            paintDisplayText(canvas, line, originX, baseline, metrics, t, ink);
            ShapedText tail = guideTail(t);
            if (tail != null) {
                canvas.drawText(tail, originX + line.metrics().width(), baseline, theme.textMuted());
            }
            if (isFocused() && cursorVisible && !model.hasSelection()) {
                // ONE caret, not the two caretAt() offers: the model stores the side, so there is
                // no ambiguity left to show -- and caretRect() describes one column, which is what
                // a blink damages, so a second mark elsewhere on the line would not be repainted.
                float cx = originX + caretDisplayX(t);
                canvas.drawLine(cx, inkTop - Strokes.INK_BLEED,
                        cx, inkTop + metrics.height() + Strokes.INK_BLEED,
                        Strokes.CARET, theme.text());
            }
        }
        canvas.restore();

        // Focus/validation border LAST: nothing (not even the trailing-button
        // background) paints above the focus ring. It thickens inward, so the box
        // stays the box at every weight.
        Color border = borderColor(theme, focus);
        canvas.drawRoundRectBorder(0, 0, width(), height(), t.radiusMedium(), pen, border);
    }

    /**
     * The placeholder, shaped. On a masked field a placeholder the pattern would write (an example
     * value, or the pattern itself, as {@code AAA-0000-**}) is laid out as its text would be,
     * group by group; one in words reads left to right unless its own words say otherwise.
     */
    private ShapedText placeholderLine(String hint, Font f) {
        if (mask != null && mask.written(hint, 0) != null) {
            return maskedLine(hint, f, 0);
        }
        return textRuler().shape(hint, f, ShapedText.Direction.of(hint, textBase()));
    }

    /**
     * Whether an empty field paints its hint and its caret: false where something the field's owner
     * draws over it stands in their place.
     */
    boolean paintsEmptyContent() {
        return true;
    }

    private Color borderColor(Theme theme, float focus) {
        return switch (validation) {
            case NONE -> theme.controlBorder().lerp(theme.focusRing(), focus);
            case ERROR -> theme.danger();
            case WARNING -> theme.warning();
            case SUCCESS -> theme.success();
            case INFO -> theme.info();
        };
    }

    /**
     * Draws the composition: the committed text with the preedit spliced in at the caret, as
     * <b>one</b> shaped line, with the preedit underlined, the block being converted highlighted,
     * and the caret placed inside it.
     *
     * <p>One line, and the pieces are never measured apart. Under a shaper the committed prefix,
     * the preedit and the committed suffix join across the two seams the splice cuts — Arabic and
     * Indic do it, and the joining changes the width of every piece — so measuring the three and
     * adding them up is three wrong numbers that also disagree with what is drawn. The underline
     * and the converting block are sub-ranges of the same shaping, asked for with the same
     * multi-box {@code selection} the resting selection band uses, so neither can drift from the
     * text it marks.
     */
    private void paintComposing(Canvas canvas, Theme theme, SizeTokens t, TextMetrics metrics,
                                float originX, float inkTop, float baseline) {
        ShapedText line = composedLine(t);
        int c = Math.min(model.cursor(), model.length());
        Color ink = isEnabled() ? theme.text() : theme.disabledText();
        float bandTop = inkTop - Strokes.INK_BLEED;
        float bandH = metrics.height() + 2 * Strokes.INK_BLEED;
        float underlineY = inkTop + metrics.height();
        // Asked once and read twice, and only when there IS a converting block: an empty range
        // still allocates a scratch box array inside selection(), on a path that runs per blink.
        boolean converting = preeditFocusEnd > preeditFocusStart;
        List<ShapedText.Span> focusBoxes = converting
                ? line.selection(c + preeditFocusStart, c + preeditFocusEnd)
                : List.of();

        // Highlight first, so it sits behind the ink rather than over it.
        for (ShapedText.Span s : focusBoxes) {
            canvas.fillRect(originX + s.x0(), bandTop, s.width(), bandH,
                    theme.primary().withAlpha(0.18f));
        }
        // NOT through paintDisplayText, deliberately: that seam exists for a subclass that
        // substitutes its own marks, and there is no such thing as a masked composition -- the one
        // subclass that masks refuses text input precisely so a secret never reaches an IME. Cutting
        // this line back into halves to route them through the seam would undo the single shaping.
        canvas.drawText(line, originX, baseline, ink);
        for (ShapedText.Span s : line.selection(c, c + preedit.length())) {
            canvas.drawLine(originX + s.x0(), underlineY, originX + s.x1(), underlineY,
                    Strokes.IME_UNDERLINE, theme.textMuted());
        }
        // The 1-vs-2 contrast is what says "this block is converting"; scaling either erases it.
        for (ShapedText.Span s : focusBoxes) {
            canvas.drawLine(originX + s.x0(), underlineY, originX + s.x1(), underlineY,
                    Strokes.IME_UNDERLINE_ACTIVE, theme.primary());
        }
        if (isFocused() && cursorVisible) {
            float cx = originX + caretDisplayX(t); // the same x caretRect() reports
            canvas.drawLine(cx, bandTop, cx, bandTop + bandH, Strokes.CARET, theme.text());
        }
    }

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
        SizeTokens t = Theme.of(this).tokensFor(this);
        Vec2 local = sceneToLocal(event.x(), event.y());
        float lx = local.x();
        float ly = local.y();
        // Bounded on both axes: a DRAG that leaves the field vertically used to keep
        // reporting "over the trailing button" because Y was ignored entirely.
        float trailingLeft = trailingRegionX(t);
        boolean overTrailing = trailingIcon != null
                && lx >= trailingLeft && lx < trailingLeft + trailingWidth(t)
                && ly >= 0 && ly < height();
        switch (event.type()) {
            case MOVE, ENTER -> {
                if (overTrailing != trailingHover) {
                    trailingHover = overTrailing;
                    setCursor(overTrailing ? Cursor.POINTER : Cursor.TEXT);
                    invalidate();
                }
            }
            case EXIT -> {
                if (trailingHover || trailingArmed) {
                    trailingHover = false;
                    trailingArmed = false;
                    setCursor(Cursor.TEXT);
                    invalidate();
                }
            }
            case RELEASE -> {
                if (trailingArmed) {
                    trailingArmed = false;
                    invalidate();
                }
            }
            case PRESS -> {
                if (ContextMenus.isRequest(event)) {
                    // Focus first: the menu's Cut and Paste act on this field, and a field that
                    // was not focused when they run would edit while the caret lives elsewhere.
                    requestFocus();
                    showContextMenu(lx, ly);
                    event.consume();
                } else if (event.button() == Keys.MOUSE_LEFT) {
                    if (overTrailing) {
                        // The same guarded call an assistive technology's press reaches; the armed
                        // shade is the pointer's alone, because only a pointer sends the RELEASE
                        // that clears it.
                        if (pressTrailing()) {
                            trailingArmed = true; // press feedback until release
                            invalidate();
                        }
                    } else {
                        ShapedText.Position at = positionAt(displayX(lx, t), t);
                        boolean shift = (event.modifiers() & Keys.MOD_SHIFT) != 0;
                        // A double click takes the word, a triple click the whole line, as every
                        // platform's field does; the backend counts the clicks.
                        if (!shift && event.clickCount() == 2) {
                            model.selectWordAt(at.charIndex());
                        } else if (!shift && event.clickCount() >= 3) {
                            model.selectLineAt(at.charIndex());
                        } else {
                            model.setCaret(at, shift);
                        }
                        resetBlink();
                        if (model.hasSelection()) {
                            invalidate(); // the selection band; a lone caret damages its column
                        }
                    }
                    event.consume();
                }
            }
            case DRAG -> {
                if (!overTrailing) {
                    ShapedText.Position at = positionAt(displayX(lx, t), t);
                    // After a double or triple click the drag extends by words or lines.
                    if (!model.extendUnitTo(at.charIndex())) {
                        model.setCaret(at, true);
                    }
                    ensureCursorVisible(t);
                    resetBlink();
                }
                event.consume();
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
     * <p>Forgotten by everything that sets the caret or the selection while the field is away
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
     * a caret moved while the field is away (a listener that shows the head of the value when the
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
            case CUT, COPY -> {
                if (allowClipboardCopy()) {
                    selectLeftForCommand();
                }
            }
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
     * not) or puts the clipboard over it. Nothing when the field has a selection of its own now, or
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
            // Backspace and the arrows edit the composition, Space converts it. So the field
            // neither acts on it nor lets it go on up, or the dialog around the field answers
            // Return, Tab leaves the field and drops the composition, and a menu accelerator runs
            // under the candidate list. macOS reports no key at all while marked text exists,
            // Command chords included, and Windows drops the keys the IME took before they reach
            // the toolkit, but X11 reports a key even when the input method's filter consumed
            // it; this is what makes X11 behave like the other two, the way a browser marks the
            // same events as composing for a page to ignore. Every press and every auto-repeat,
            // whatever the key and whatever the modifiers. A release acts on nothing here, and
            // its press has already been swallowed.
            event.consume();
            return;
        }
        if (!isFocused()) {
            selectionLeft = null; // an edit command's key (Select All), sent while the field is away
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
        // Word-wise with Ctrl (Windows/Linux) or Alt/Option (macOS); Cmd jumps to the
        // line edge (macOS). Ctrl/Cmd still trigger the letter shortcuts below.
        boolean word = allowsWordJumps() && (mods & (Keys.MOD_CONTROL | Keys.MOD_ALT)) != 0;
        boolean lineEdge = (mods & Keys.MOD_SUPER) != 0;
        // Ctrl+Alt together is AltGr (Windows synthesizes LCtrl+RAlt for it), so a
        // printable AltGr combo must fall through to the char callback instead of
        // firing the Ctrl letter shortcuts; else typing 'ą' (AltGr+A) select-alls
        // and the arriving char replaces the whole field.
        boolean altGr = (mods & Keys.MOD_CONTROL) != 0 && (mods & Keys.MOD_ALT) != 0;
        boolean shortcut = (mods & Keys.MOD_SUPER) != 0
                || (!altGr && (mods & Keys.MOD_CONTROL) != 0);
        boolean handled = true;
        switch (event.shortcutKey()) {
            // Left and Right are VISUAL: the keys are named for a direction on the screen, so they
            // step one cluster left or right ON THE LINE whatever direction the text under them
            // runs. Home, End and the word jumps stay LOGICAL, and in right-to-left text that means
            // Left and Ctrl+Left move the caret in opposite directions -- which is what Windows and
            // GTK do, and is forced anyway: Shift+Ctrl+Left has to produce a selection, a selection
            // is one contiguous range of the string, and the range from the caret to the visual
            // left edge of a mixed line is not one. The boolean result is ignored here: a
            // single-line field has no other line for the caret to enter.
            case Keys.LEFT -> {
                if (word) {
                    model.moveWordLeft(shift);
                } else if (lineEdge) {
                    model.moveHome(shift);
                } else {
                    model.moveVisualLeft(displayLine(), 0, shift);
                }
            }
            case Keys.RIGHT -> {
                if (word) {
                    model.moveWordRight(shift);
                } else if (lineEdge) {
                    model.moveEnd(shift);
                } else {
                    model.moveVisualRight(displayLine(), 0, shift);
                }
            }
            case Keys.ENTER -> {
                if (onSubmit != null && !event.isRepeat()) {
                    notifyChange(Change.of(Change.Aspect.SUBMITTED, Change.Origin.USER));
                } else {
                    handled = false;
                }
            }
            case Keys.HOME -> model.moveHome(shift);
            case Keys.END -> model.moveEnd(shift);
            case Keys.BACKSPACE -> {
                collapsedDelete = model.hasSelection() ? 0 : -1;
                try {
                    editFromUser(word ? model::deleteWordBackward : model::backspace);
                } finally {
                    collapsedDelete = 0;
                }
            }
            case Keys.DELETE -> {
                collapsedDelete = model.hasSelection() ? 0 : 1;
                try {
                    editFromUser(word ? model::deleteWordForward : model::deleteForward);
                } finally {
                    collapsedDelete = 0;
                }
            }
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
                    // Pasting an empty clipboard must not destroy the selection.
                    if (!pasted.isEmpty()) {
                        pasteFromUser(pasted);
                    }
                } else {
                    handled = false;
                }
            }
            case Keys.Z -> {
                if (shortcut) {
                    editHistory(shift);
                } else {
                    handled = false;
                }
            }
            case Keys.Y -> {
                if (shortcut) {
                    editHistory(true);
                } else {
                    handled = false;
                }
            }
            default -> handled = false;
        }
        if (handled) {
            ensureCursorVisible();
            resetBlink();
            invalidate();
            event.consume();
        }
    }

    /** Undoes, or redoes, as the user's edit. */
    private void editHistory(boolean redo) {
        restoringHistory = true;
        try {
            editFromUser(redo ? () -> model.redo() : () -> model.undo());
        } finally {
            restoringHistory = false;
        }
    }

    private boolean copySelection(boolean cut) {
        if (!model.hasSelection() || !allowClipboardCopy()) {
            return false;
        }
        String selected = model.selectedText();
        if (cut) {
            // The clipboard takes what was cut only once the removal is made: a mask that refuses
            // it leaves the text, and a Cut that wrote the clipboard anyway would be a Copy.
            String before = model.text();
            noteCaretBeforeEdit();
            model.deleteSelection();
            announceTextEdit(Change.Origin.USER);
            if (model.text().equals(before)) {
                return true;
            }
        }
        clipboard().setText(selected);
        return true;
    }

    @Override
    protected void onCharTyped(CharEvent event) {
        int cp = event.codepoint();
        if (cp < 0x20 || cp == 0x7F) {
            return;
        }
        noteCaretBeforeEdit();
        model.insertCodePoint(cp);
        typingOver = true;
        typedKey = true;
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

    /** Whether modifier+arrow/delete may move word-wise (see {@link PasswordField}). */
    protected boolean allowsWordJumps() {
        return true;
    }

    /** @return the text currently being composed by the IME (empty when not composing) */
    public String composingText() {
        return preedit;
    }

    @Override
    protected void onPreedit(PreeditEvent event) {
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
     * width, height.
     *
     * <p>Split out of {@link #caretRect()} because the accessible tree asks for the same rectangle
     * on every damaged frame of the one widget whose blink guarantees a damaged frame twice a
     * second, and the whole-{@code Rect} form cannot be asked that often: it produces a box. This
     * writes into a buffer instead, so the caller can compare four floats against the four it is
     * holding and produce nothing when the caret has not moved.
     *
     * @param out four floats to write x, y, width and height into
     * @return whether there is a caret box at all; {@code false} before the first layout
     */
    private boolean caretBoxLocal(float[] out) {
        if (width() <= 0) {
            return false; // not laid out yet
        }
        // Its own resolve: the scene also calls this from the async blink chain, where there
        // is no enclosing measure/paint pass to thread tokens down from.
        SizeTokens t = Theme.of(this).tokensFor(this);
        TextMetrics metrics = textRuler().measure("Hg", t.body());
        float left = contentLeft(t);
        float liveWidth = liveWidth(t);
        float localX = originX(t, liveWidth) + caretDisplayX(t);
        out[0] = Math.max(left, Math.min(localX, left + innerWidth(t)));
        out[1] = textTop(metrics, t.body()) - Strokes.INK_BLEED;
        out[2] = Strokes.CARET;
        out[3] = metrics.height() + 2 * Strokes.INK_BLEED;
        return true;
    }

    /**
     * The held caret box, in this widget's own coordinates: the one value the IME's rectangle and
     * the accessible tree's are both built from, refreshed only when one of its four floats moves.
     *
     * <p>That the two come from here rather than from two expressions is the invariant worth
     * pinning. An assistive technology draws its cursor around the box this hands over and the
     * platform places a candidate window under the box {@link #caretRect()} hands over, and a field
     * whose two answers drifted would put them in different places on the same line.
     *
     * <p>Package-private for the same reason it is held: a subclass that publishes the text facet
     * itself hands over this rectangle as one of that facet's arguments, and a second caller
     * strengthens the invariant rather than weakening it. What it answers on a masked field is
     * already mask geometry, because it is measured from the display line the mask replaced.
     *
     * @return the box, or {@code null} before the first layout
     */
    Rect heldCaretBox() {
        if (!caretBoxLocal(caretScratch)) {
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
        Rect local = heldCaretBox();
        return local == null ? null
                : localToSceneBounds(local.x(), local.y(), local.width(), local.height());
    }

    /**
     * Raises the Cut/Copy/Paste/Select All menu at a point in this widget's own coordinates.
     *
     * <p>Protected so a subclass with different clipboard rules can suppress or replace it;
     * {@link PasswordField} does not need to, because {@link #allowClipboardCopy()} already greys
     * the two rows that would let a secret out.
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
        Rect caret = heldCaretBox();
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
                return allowClipboardCopy();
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
                if (allowClipboardCopy()) {
                    selectLeftForCommand();
                }
                copySelection(true);
                ensureCursorVisible(Theme.current().tokensFor(TextField.this));
                invalidate();
            }

            @Override
            public void copy() {
                if (allowClipboardCopy()) {
                    selectLeftForCommand();
                }
                copySelection(false);
            }

            @Override
            public void paste() {
                String pasted = clipboard().text();
                if (!pasted.isEmpty()) {
                    selectLeftForCommand();
                    pasteFromUser(pasted);
                    ensureCursorVisible(Theme.current().tokensFor(TextField.this));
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

    /**
     * Announces the edit the model just recorded -- its offset, what it removed and what it
     * inserted -- with {@code origin}, and clears the model's character damage. The base class
     * builds the {@code Change.TextEdit} only if something is watching, and runs the handler for
     * {@code USER}.
     */
    private void announceTextEdit(Change.Origin origin) {
        ShapedText.Position caretBefore = caretBeforeEdit;
        caretBeforeEdit = null;
        boolean typed = typingOver;
        boolean key = typedKey;
        typingOver = false;
        typedKey = false;
        if (!model.hasCharDamage()) {
            return;
        }
        if (mask != null) {
            String before = maskedText;
            fitToMask(typed, key, caretBefore != null && selectionStartBeforeEdit != selectionEndBeforeEdit
                    && caretBefore.charIndex() == selectionStartBeforeEdit);
            boolean refused = maskRefused;
            maskRefused = false;
            if (!restoringHistory && model.text().equals(before)) {
                // The mask refused the edit, or put back all it took: the text did not change,
                // so no handler runs and no watcher hears of it. A refused edit leaves the caret
                // and the selection where they were; otherwise only a caret that moved, past a
                // literal typed over or off a selection, is reported.
                model.clearCharDamage();
                if (caretBefore != null) {
                    if (refused) {
                        int caretAt = caretBefore.charIndex();
                        if (selectionStartBeforeEdit != selectionEndBeforeEdit) {
                            model.setCursor(caretAt == selectionStartBeforeEdit
                                    ? selectionEndBeforeEdit : selectionStartBeforeEdit, false);
                            model.setCaret(caretBefore, true);
                        } else {
                            model.setCaret(caretBefore, false);
                        }
                    } else if (selectionStartBeforeEdit == selectionEndBeforeEdit
                            && model.cursor() == caretBefore.charIndex()) {
                        model.setCaret(caretBefore, false);
                    } else {
                        notifyChange(Change.of(Change.Aspect.SELECTION, origin));
                    }
                }
                return;
            }
        }
        int offset = model.damageOffset();
        int removed = model.damageRemoved();
        int inserted = model.damageInserted();
        model.clearCharDamage();
        notifyTextEdit(origin, offset, removed, inserted);
    }

    /**
     * Runs {@code edit} as the user's and announces it if the text moved. Told by the model's
     * damage rather than by copying the document out twice and comparing, which was two full
     * copies per keystroke for a question the model already answers.
     */
    private void editFromUser(Runnable edit) {
        model.clearCharDamage();
        noteCaretBeforeEdit();
        edit.run();
        announceTextEdit(Change.Origin.USER);
    }

    /** Pastes {@code pasted} as the user's edit: over a selection of a masked field, an overwrite. */
    private void pasteFromUser(String pasted) {
        model.clearCharDamage();
        noteCaretBeforeEdit();
        model.insert(pasted);
        typingOver = true;
        announceTextEdit(Change.Origin.USER);
    }

    /** Keeps the caret and the selection an edit is about to change; see {@link #caretBeforeEdit}. */
    private void noteCaretBeforeEdit() {
        caretBeforeEdit = model.caret();
        selectionStartBeforeEdit = model.selectionStart();
        selectionEndBeforeEdit = model.selectionEnd();
    }

    // -------------------------------------------------------- accessibility

    /**
     * The string the accessible tree publishes, and the counter that says when it moved.
     *
     * <p><b>{@link TextEditModel#textVersion()} alone is the wrong witness here</b>, which is the
     * one thing about this widget a survey written from the outside could not have known. A preedit
     * does not touch the model, so a composing field keyed on the model's counter would publish the
     * string it had before the composition opened and would go on publishing it for the whole
     * composition, with a caret offset pointing inside text the tree does not carry. So the widget
     * holds its own string and its own counter, and the counter moves when <em>this</em> string
     * does.
     *
     * <p>While composing the string is the composed line's own {@link ShapedText#text()} — the very
     * String the single shaping was built from, not a second splice of the same pieces — so the
     * tree and the pixels cannot describe different text. The preedit is compared by identity, as
     * {@link #composedLine} compares it and for the same reason: this widget is the only writer of
     * that field and writes the String the event carried, so the comparison can only rebuild more
     * often than strictly necessary, which is the cheap direction to be wrong in.
     *
     * <p><b>The counter moves when the string does and not when the rebuild does</b>, which is one
     * {@code equals} on the rebuild path and is what the tree means by a witness. Bumping it on
     * every rebuild is correct and not enough: {@link TextEditModel#setText} bumps the model's
     * counter for a value equal to the one already there, which a widget bound to a colour or a
     * number writes back on every change of it, and the tree would then publish a whole snapshot
     * per such write while reporting no event, since the difference compares the strings before it
     * reports one. A neighbouring widget's own promise that a damaged frame says nothing is what
     * found it.
     *
     * <p>Package-private, so a subclass that publishes the facet itself takes <em>this</em>
     * reference rather than calling {@link TextEditModel#text()} again: that call builds a fresh
     * {@code String} every time, and on a masked field a second copy of the value is a second copy
     * of the secret. {@link #accessibleTextRevision()} is the counter that goes with it, and this
     * call is what refreshes both.
     *
     * @return the text as a reader is told it, held across frames
     */
    String accessibleText() {
        boolean composing = !preedit.isEmpty();
        long version = model.textVersion();
        int cursor = model.cursor();
        // The cursor is part of the key only while composing, and it has to be: the preedit is
        // spliced in AT the cursor, so moving the caret through a composition moves the same
        // characters to another place in the same string.
        if (accessibleTextVersion != version || accessibleTextComposing != composing
                || (composing && (accessibleTextPreedit != preedit
                        || accessibleTextCursor != cursor))) {
            String rebuilt = composing
                    ? composedLine(Theme.of(this).tokensFor(this)).text()
                    : model.text();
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
     * The counter {@link #accessibleText()} was last rebuilt against: the witness that string is
     * handed to the tree with.
     *
     * <p><b>Ask {@link #accessibleText()} first</b>, because that call is what refreshes both. Read
     * on its own this answers the counter of the string the last call produced, which is the
     * previous one whenever the text has moved since.
     *
     * @return the witness, moving only when the string does
     */
    long accessibleTextRevision() {
        return accessibleTextRevision;
    }

    /**
     * One text field: what it is, what is in it, where the caret and the selection are, and — when
     * there is one — the trailing button as a child node of its own.
     *
     * <p>The name is the placeholder, handed over as the {@link I18nString} this widget holds and
     * never as a resolved string, and an unset one is {@link I18nString#EMPTY}, which names nothing
     * and leaves the walk's tooltip default somewhere to go. The order that falls out is the right
     * one and costs no application a line: an explicit name wins, then a bound {@code Label}'s
     * caption, then the placeholder — the field's own visible word for what goes in it — and then
     * the tooltip, which becomes the description instead when the placeholder already named the
     * node.
     *
     * <p>No description of its own, a mask's pattern included. The pattern is syntax and not
     * words: {@code AA-0000} read aloud is "A A dash zero zero zero zero" where it means two
     * letters and four digits, in every language; the toolkit cannot word a pattern of the
     * application's in the user's language either, since its literals and counts are the
     * application's; and a description set here would take the tooltip's place, which the walk
     * gives only to a node with none. So the field describes nothing, and what it expects is said
     * by the application in its own words, a tooltip or {@link #setAccessibleDescription}, while
     * the literals the field writes are read as part of its text. The validation message beside
     * a field is a {@code Label} the application owns and binds with
     * {@link Label#setDescriptionFor}, which is what makes it the field's description and gives
     * the field a {@code DESCRIBED_BY} relation to it; this widget holds no string for it, and
     * what {@link #setValidation} holds is a colour.
     */
    @Override
    protected void onAccessibility(Accessibility a) {
        a.role(Accessible.Role.TEXT_FIELD);
        a.name(placeholder, Accessible.NameFrom.PLACEHOLDER);
        // Always editable, and never read-only: this class has no read-only mode, and a disabled
        // field is still an editable control that happens to be disabled. Conflating the two tells
        // a reader the text can never be typed into, which is a different and false fact.
        a.state(Accessible.State.EDITABLE);
        // ERROR alone, and not "validation() != NONE": SUCCESS is the valid-input state, and
        // publishing INVALID there would announce a field that just passed as failing. WARNING and
        // INFO carry no bit either -- the platform flag is a boolean, so folding this widget's
        // four-way vocabulary into it loses the distinction the vocabulary exists to draw, and the
        // message that draws it is an application Label bound through Label.setDescriptionFor.
        a.state(Accessible.State.INVALID, validation == Validation.ERROR);
        // The field raises the Cut/Copy/Paste/Select All menu from the pointer and from the
        // keyboard, and without the verb a reader has no route to any of those four operations at
        // all. The verb alone, and NOT HAS_POPUP: that state says activating the control opens
        // something -- a combo box, a menu bar's title, a button that drops a picker -- and the
        // one bridge that maps the bit (AT-SPI's STATE_HAS_POPUP) hands a reader exactly that
        // claim about every plain field in the interface; the macOS probe run read it off the
        // tree and flagged it. A context menu is an operation the node offers, not what it is.
        // The single-argument form; the variable-argument one allocates an array per call. FOCUS
        // and SCROLL_INTO_VIEW arrive free from the walk. No PRESS: pressing a text field is not an
        // activation, and the caret placement a click performs has no verb in the vocabulary.
        a.action(Accessible.Action.SHOW_MENU);
        publishText(a);
        if (trailingIcon != null) {
            SizeTokens t = Theme.of(this).tokensFor(this);
            a.child(TRAILING_BUTTON);
            // The hit region's own two expressions, which are the painted region's: the icon's
            // centred square is smaller than what a click lands in, and a node whose box is the
            // glyph would send a platform hit test past the edges of a control it can operate.
            // They mirror, so the button is at x = 0 in a right-to-left subtree.
            a.bounds(trailingRegionX(t), 0, trailingWidth(t), height());
            a.role(Accessible.Role.BUTTON);
            // By source, and null when the unnamed overloads made it: an operable control is never
            // deleted, so it publishes nameless rather than not at all, which is what makes the
            // omission visible instead of silent.
            a.name(trailingName, Accessible.NameFrom.CONTENT);
            a.action(Accessible.Action.PRESS);
            a.endChild();
            // Not focusable, and that is the truth rather than an omission: Tab steps over this
            // button and only the pointer reaches it. Enabled, visible and showing are written onto
            // it by the walk, from the field's own.
        }
        // The leading icon is not a node. Its setter takes a glyph and a mirroring flag, there is
        // nothing to name it by and no operation behind it, so it is decoration.
    }


    /** The half of this widget the shared text-facet publish and verbs reach; see {@link TextAccessibility}. */
    private final TextAccessibility.Host editHost = new TextAccessibility.Host() {
        @Override public TextEditModel model() { return model; }
        @Override public boolean composing() { return !preedit.isEmpty(); }
        @Override public int composedCaretIndex() { return TextField.this.composedCaretIndex(); }
        @Override public boolean laidOut() { return width() > 0; }
        @Override public void requestFocus() { TextField.this.requestFocus(Change.Origin.USER); }
        @Override public void showContextMenuForFocus() { TextField.this.showContextMenuForFocus(); }
        @Override public void edit(Runnable change) {
            selectionLeft = null;
            editFromUser(change);
        }
        @Override public void caretMoved() {
            selectionLeft = null;
            ensureCursorVisible();
            resetBlink();
            invalidate();
            notifyChange(Change.of(Change.Aspect.SELECTION, Change.Origin.USER));
        }
    };

    /**
     * The text facet: the contents, the caret with its side, the selection, and the caret's box.
     *
     * <p><b>Nothing is published at all when the content may not leave the widget.</b>
     * {@link #allowClipboardCopy()} is already the widget's own answer to that question — a
     * password field says no until it is revealed — and a subclass inherits this hook the moment it
     * exists, so without the gate the first masked field to be bound would publish its secret as
     * plain text under the role of a plain field. {@link PasswordField} now answers that question
     * for itself — it publishes its <em>mask</em> and the mask's own offsets over whatever this
     * writes — so the gate is no longer an interim; it is the floor under the next subclass to
     * refuse the clipboard, which is told nothing rather than something it must not be told until
     * its own hook says otherwise. The display line is never the source of this string under any
     * circumstances: for a masked field that value <em>is</em> the secret, because its index space
     * has to be the model's.
     *
     * <p>While composing, the model's own text and caret would describe a different string from the
     * one on the screen — the preedit is spliced in at the caret and the caret sits inside it — so
     * the composed view is published whole: the spliced string, the caret at
     * {@link #composedCaretIndex()} with the upstream side {@link #paintComposing} draws it on, and
     * a collapsed selection, because a composition paints no selection band.
     *
     * <p>The selection is the model's and not the paint's. The band is drawn only while focused,
     * but every operation on a selection reads the model, and {@link #onFocusLost} clears it
     * anyway, so the two can differ only for a programmatic {@code model().selectAll()} on a field
     * nobody is in.
     *
     * @param a the node being described
     */
    private void publishText(Accessibility a) {
        if (!allowClipboardCopy()) {
            return;
        }
        // The caret box only while focused: an unfocused field draws no caret, and the facet
        // documents null as "no caret to draw", which confines that geometry to one field per window.
        TextAccessibility.publish(a, editHost, accessibleText(), accessibleTextRevision,
                isFocused() ? heldCaretBox() : null);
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
     * Presses the trailing button, if there is one and this field is enabled.
     *
     * @param key    the synthetic child's key
     * @param action what was asked
     * @param arg    unused; the press takes no argument
     * @return whether this widget did it
     */
    @Override
    protected boolean onSyntheticAction(long key, Accessible.Action action,
                                        Accessible.Argument arg) {
        if (key != TRAILING_BUTTON || action != Accessible.Action.PRESS) {
            return false;
        }
        // Deliberately not the pointer branch's trailingArmed: that shade is cleared by a RELEASE
        // or an EXIT, a press from an assistive technology has neither, and the button would stay
        // drawn pressed for the rest of the session.
        return pressTrailing();
    }

    /**
     * Runs the trailing button's action, holding the enabled guard both routes to it share.
     *
     * @return whether it ran, which is the same answer both routes need
     */
    private boolean pressTrailing() {
        if (trailingIcon == null || !isEnabled()) {
            return false;
        }
        onTrailing.run(); // the coupled action (e.g. clear/submit)
        return true;
    }

    // ---------------------------------------------------------------- blink

    /**
     * Cursor blink via a self-rescheduling {@link Ui#postDelayed} rather than a
     * per-frame ticker, so a focused field lets the event loop sleep between
     * blinks instead of pinning it at the frame rate.
     */
    private void resetBlink() {
        cursorVisible = true;
        invalidateCaret();
        scheduleBlink(++blinkGeneration);
    }

    private void scheduleBlink(int generation) {
        Ui.postDelayed(() -> {
            if (generation != blinkGeneration || !isFocused()) {
                return; // superseded by a newer phase, or focus was lost
            }
            cursorVisible = !cursorVisible;
            invalidateCaret();
            scheduleBlink(generation);
        }, Math.round(BLINK_SECONDS * 1000));
    }

    /** Damages just the caret column: a blink repaints ~1×line-height, not the whole field. */
    private void invalidateCaret() {
        Rect caret = heldCaretBox(); // this field's coordinates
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

    @Override
    protected void onFocusGained() {
        long[] left = selectionLeft;
        selectionLeft = null;
        rangeLeft = null;
        focusFade.to(1);
        resetBlink();
        // Tabbed into: take the contents, so the first keystroke replaces them and a copy needs
        // no extra gesture. Clicked into: leave them, because the click already chose a caret.
        // The neighbouring Spinner has made the same distinction for typing since it shipped.
        if (focusArrivedByTraversal()) {
            model.selectAll();
        } else {
            takeBackSelection(left);
        }
    }

    /**
     * Puts back the selection the field let go of with the keyboard, when the keyboard comes back
     * from an overlay that took it (a dialog opened over the form in the scene, a menu) and the
     * text is as it was: in a window of its own the dialog takes only the window's focus, and the
     * selection stays; in the scene it took the keyboard, and the person came back to a bare caret,
     * so the next key typed was inserted where it should have replaced what they had selected.
     * Only when nothing set the caret or the selection meanwhile: whatever did forgot the record,
     * and a caret that is not where it was left, or a selection, says something did.
     */
    private void takeBackSelection(long @Nullable [] left) {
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
        blinkGeneration++; // stop the pending blink
        cursorVisible = true;
        boolean had = model.hasSelection();
        long start = model.selectionStart();
        long end = model.selectionEnd();
        model.clearSelection();
        selectionLeft = had ? new long[] {start, end, model.textVersion(), model.cursor()} : null;
        rangeLeft = had ? new long[] {start, end, model.textVersion()} : null;
        preedit = ""; // drop any in-progress composition
        preeditCaret = 0;
        preeditFocusStart = 0;
        preeditFocusEnd = 0;
        composed = null; // and the shaping of it: nothing may hold a dead composition's line
        invalidate();
    }
}
