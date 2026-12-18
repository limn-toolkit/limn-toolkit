package limn.components;

import limn.accessibility.Accessibility;
import limn.accessibility.Accessible;
import limn.concurrent.Ui;
import limn.graphics.Canvas;
import limn.graphics.Color;
import limn.graphics.Font;
import limn.graphics.ShapedText;
import limn.graphics.StyledLayout;
import limn.graphics.StyledText;
import limn.graphics.TextMetrics;
import limn.graphics.TextRuler;
import limn.i18n.I18n;
import limn.i18n.I18nString;
import limn.i18n.internal.LocaleServices;
import limn.scene.Change;
import limn.scene.Constraints;
import limn.scene.LayoutDirection;
import limn.scene.Size;
import limn.scene.Widget;
import org.jspecify.annotations.Nullable;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Single- or multi-line text. Without {@link #setWrap wrap}, text that does
 * not fit is cut with a real-measured ellipsis ({@code …}), never a blind
 * character count. With wrap, lines break greedily at the opportunities
 * {@link BreakIterator} finds under the {@linkplain I18n#locale() UI language}, so
 * unspaced CJK and dictionary-segmented Thai wrap through the same walk as prose.
 * Between the two, {@link #setMaxLines} breaks the text the same way across a set number of
 * lines and puts the ellipsis at the end of the last.
 * Horizontal and vertical alignment supported.
 * Colors come from the {@link Theme}; typography comes from the resolved
 * {@link limn.scene.ControlSize} step, picked by {@link Role}.
 *
 * <p><b>Geometry comes from one shaping of the paragraph, never from prefix widths.</b>
 * The width of the first N characters of a string is not the width of anything on screen
 * once a shaper joins, ligates or reorders, so every question this class asks about where
 * to cut is asked of a {@link ShapedText}: {@link ShapedText#fitEnd} for the budget and
 * {@link ShapedText#advanceTo} for what a candidate costs. The paragraph shaping does not
 * depend on the box, so a measure and the layout that follows share it; only the per-line
 * shapings are width-dependent, and each painted line is re-shaped because
 * {@code advanceTo} is a budget and not a promise about a substring &mdash; the forms on
 * both sides of a cut change when the cut is made.
 *
 * <p><b>Content-tight at every step</b>: the measured box is exactly the line box: no
 * minimum height, no padding, and no contribution from the icon. A Label's job beside a
 * Button or a TextField is to let the <em>parent's</em> alignment decide the row height; a
 * floor here would double-count against the container's control height.
 *
 * <p><b>The icon overhangs rather than growing the row.</b> Its square is
 * {@link Strokes#ICON_OPTICAL_BUMP} larger than the line box, so measuring
 * {@code max(lineHeight, iconBox)} would let it win unconditionally and leave an icon Label
 * taller than a bare one; a form column mixing the two goes visibly ragged. The row is the
 * line box either way and the bump hangs out of the top and bottom, which is what it is
 * for: icon glyphs carry no ascender/descender slack and must be drawn slightly larger than
 * the text box to read at the same weight. The overhang is declared to partial rendering by
 * {@link #paintOutset()} and drawn outside the text clip.
 *
 * <p><b>Reading right to left, the icon and the text swap ends and nothing else moves.</b>
 * {@link HAlign#START} and {@link HAlign#END} name where reading starts and ends, so they turn
 * around with the paragraph; {@link HAlign#CENTER} is a centre in either direction and is the one
 * arm of that decision that is the same number. The icon square is
 * {@linkplain #setIcon(limn.graphics.Icon) leading}, which is the left edge in one direction and
 * the right edge in the other, and the glyph inside it turns around only when the call that
 * placed it said it should &mdash; see {@link limn.graphics.Icon.Mirroring}.
 */
public final class Label extends Widget<Label> {

    {
        // Alt and the letter, found by the scene; not API: the letter is written in the text.
        limn.scene.internal.SceneAccess.ownAccessLetter(this, limn.scene.internal.AccessLetterOwner.of(
                this::accessLetter, this::accessLetterFocus, this::accessLetterPressed));
    }

    /**
     * What happens to text that does not fit: cut at the box's edge, or ended with an ellipsis.
     *
     * <p>A 1.x minor release may add constants to this enum: a {@code switch} over it needs a
     * {@code default} branch.
     */
    public enum Overflow { CLIP, ELLIPSIS }

    /**
     * Where a line sits in the text region, on two vocabularies that coexist on purpose.
     *
     * <p>{@link #START} and {@link #END} are <b>logical</b>: they name where reading starts and
     * ends, so they turn around with {@link limn.scene.LayoutDirection}. That is what a label
     * almost always wants, because a label is text and text has a reading order.
     *
     * <p>{@link #LEFT} and {@link #RIGHT} are <b>physical</b>: they name a side of the region and
     * keep naming it whichever way the subtree reads. Reach for one when the alignment is about
     * the box rather than about the reading order &mdash; a column of figures that must stay
     * flush with the column beside it, a caption pinned under one corner of a picture.
     *
     * <p>{@link #CENTER} is the same number in both vocabularies and in both directions.
     *
     * <p>A 1.x minor release may add constants to this enum: a {@code switch} over it needs a
     * {@code default} branch.
     */
    public enum HAlign {
        /** Against the edge reading starts from. */
        START,
        /** Centred in the text region. */
        CENTER,
        /** Against the edge reading ends on. */
        END,
        /** Against the region's left edge, whichever way the subtree reads. */
        LEFT,
        /** Against the region's right edge, whichever way the subtree reads. */
        RIGHT
    }

    /**
     * Where the lines sit vertically in the text region.
     *
     * <p>A 1.x minor release may add constants to this enum: a {@code switch} over it needs a
     * {@code default} branch.
     */
    public enum VAlign { TOP, CENTER, BOTTOM }

    /**
     * Where the icon stands against the text. {@link #START} and {@link #END} are logical, as
     * {@link HAlign#START} is: the side reading starts on and the side it ends on, so they turn
     * around with the paragraph. Beside the text the icon overhangs the line box (see the class
     * note); above or below it, the label is as tall as the icon, the gap and the text together,
     * and the icon sits across the width as {@link HAlign} puts the lines.
     *
     * <p>A 1.x minor release may add constants to this enum: a {@code switch} over it needs a
     * {@code default} branch.
     */
    public enum IconPosition {
        /** Before the text, on the side reading starts on: the default. */
        START,
        /** After the text, on the side reading ends on. */
        END,
        /** Above the text. */
        TOP,
        /** Below the text. */
        BOTTOM
    }

    /**
     * The base ink of a styled text: the label's own colour, which a paint answers with the
     * colour, tone or muted text this label is set to, so a piece that sets no ink follows them.
     */
    private static final limn.graphics.Ink LABEL_INK = () -> Color.TRANSPARENT;

    /**
     * Which typographic token the text is drawn with, orthogonal to the size step,
     * which decides how big that token is. The pair is a 3 × 5 grid, not a precedence
     * fight: {@code new Label(title).setRole(TITLE)} inside a LARGE dialog gets the
     * LARGE title, where {@code setFont(theme.title)} would pin a MEDIUM one forever.
     *
     * <p>A 1.x minor release may add constants to this enum: a {@code switch} over it needs a
     * {@code default} branch.
     */
    public enum Role { BODY, LABEL, TITLE }

    private I18nString text;
    private limn.graphics.Icon icon;
    // What the icon MEANS, not where it goes: its side is this widget's decision and turns around
    // with the paragraph, while the glyph inside the square turns around only when the call that
    // placed it said it should. NEVER by default, which is what keeps every existing setIcon call
    // drawing exactly what it drew.
    private limn.graphics.Icon.Mirroring iconMirroring = limn.graphics.Icon.Mirroring.NEVER;
    private Font font;   // null → the role's token at the resolved step
    private Role role = Role.BODY;
    private Color color; // null → theme (the tone, else text, or textMuted when muted)
    private Tone tone;   // null → none: text, or textMuted when muted
    private boolean muted;
    private boolean strong; // bold weight applied on top of the effective font
    private boolean emphasis; // italic style applied on top of the effective font
    private Overflow overflow = Overflow.ELLIPSIS;
    private HAlign hAlign = HAlign.START;
    private VAlign vAlign = VAlign.CENTER;
    private boolean wrap;
    /** The most lines the text breaks across; 1 leaves the label as {@link #setWrap} has it. */
    private int maxLines = 1;
    private IconPosition iconPosition = IconPosition.START;

    // Styled text, shown in place of `text` where set; `text` then holds what a reader hears (the
    // plain text, a list item led by its marker), kept in step at each layout. The layout is held
    // with what it was made from, and made again when any of that moves.
    private @Nullable StyledText styled;
    private @Nullable StyledLayout styledLayout;
    private float styledWidth = Float.NaN;
    private int styledLimit;
    private boolean styledEllipsis;
    private @Nullable StyledBase styledBase;
    private long styledEpoch = -1;
    // The unbroken layout a one-line label is measured with, held apart from the one it is laid
    // out and painted with: in one slot the two would replace each other on every pass, and the
    // text would be shaped twice per pass for nothing.
    private @Nullable StyledLayout styledNatural;
    private @Nullable StyledBase styledNaturalBase;
    private long styledNaturalEpoch = -1;
    // The styled text's plain text as a reader hears it, read once per language: reading it formats
    // every translated pattern and counts the markers, which no paint should do.
    private String styledReader = "";
    private long styledReaderEpoch = -1;
    private int styledNaturalLimit;
    private boolean styledNaturalEllipsis;

    // Derived-font memo. Font.bold()/italic() allocate a fresh record every call and
    // FontStore.resolved is an IdentityHashMap, so a strong/italic Label re-derived per
    // pass missed the glyph memo on every measure, layout and paint. Keyed on the base
    // instance, which is stable: the token rows are built once and setFont holds one ref.
    private Font memoBase;
    private Font memoDerived;

    // ONE shaping of text.get(), width-independent, so a measure pass and the layout pass that
    // follows it shape the paragraph once between them. Refreshed through ShapedText.matches,
    // whose identity fast path on the string costs nothing here because I18nString memoizes it.
    private ShapedText paragraph;
    /** The text read for an access letter, as a label that names a control reads it. */
    private final AccessLetters.Held marked = new AccessLetters.Held();
    /** The text as written, for a label that names nothing: an ampersand is an ampersand. */
    private final Unmarked unmarked = new Unmarked();

    /** {@link limn.i18n.internal.AccessMarks.Parsed} of a text with no mark read, memoized like the marked one. */
    private static final class Unmarked {
        private String from;
        private limn.i18n.internal.AccessMarks.Parsed parsed = limn.i18n.internal.AccessMarks.Parsed.EMPTY;

        limn.i18n.internal.AccessMarks.Parsed of(String raw) {
            if (!raw.equals(from)) {
                from = raw;
                parsed = new limn.i18n.internal.AccessMarks.Parsed(raw, -1, (char) 0);
            }
            return parsed;
        }
    }

    // computed at layout. Shaped, not String: alignment reads metrics().width() off the value it
    // is about to draw instead of re-measuring it per line per frame, and a wrapped line's width
    // is the width of the line AS SHAPED, which is not the width of that range of the paragraph.
    private final List<ShapedText> lines = new ArrayList<>();

    static {
        // A printed page may cut a wrapped label between its lines.
        limn.components.internal.LineCuts.register(Label.class, widget -> ((Label) widget).lineCuts());
    }

    /** The boundaries between the lines of the last layout, from the top, for a page's cut. */
    private float[] lineCuts() {
        if (styled != null) {
            StyledLayout laid = styledLayout;
            if (laid == null) {
                return new float[0];
            }
            float top = styledTop(laid);
            float[] cuts = laid.lineCuts();
            for (int i = 0; i < cuts.length; i++) {
                cuts[i] += top;
            }
            return cuts;
        }
        if (lines.size() < 2) {
            return new float[0];
        }
        float lineHeight = textRuler().measure("Hg", effectiveFont(Theme.of(this).tokensFor(this))).lineHeight();
        float top = textTop(lineHeight);
        float[] cuts = new float[lines.size() - 1];
        for (int i = 1; i < lines.size(); i++) {
            cuts[i - 1] = top + i * lineHeight;
        }
        return cuts;
    }
    // How far the icon square reaches past height(), per side. Cached here rather than
    // recomputed in paintOutset() because that runs on the damage path (every invalidate()
    // and every partial-repaint cull test), while this depends only on the icon box and
    // height(), and height() can only change through layoutBox, which always calls onLayout.
    private float iconOverhang;

    /** A label with no text yet, for one that {@link #setText} fills in later. */
    public Label() {
        this(I18nString.EMPTY);
    }

    /** A label showing a fixed string; see the {@link I18nString} constructor for localized text. */
    public Label(String text) {
        this(I18nString.literal(Objects.requireNonNull(text, "text")));
    }

    /** The widget this label names, or {@code null}; see {@link #setLabelFor(Widget)}. */
    private Widget<?> labelFor;

    /** A label whose text follows the UI language; see {@link I18nString}. */
    public Label(I18nString text) {
        this.text = Objects.requireNonNull(text, "text");
    }

    /**
     * The text as it currently reads; see {@link #textSource()} for the key behind it. A label that
     * names a control ({@link #setLabelFor}) reads its access letter's {@code &} mark out of it:
     * "&amp;Name" reads "Name". Any other label shows its text as written, an ampersand included.
     */
    public String text() {
        return styled != null ? styled.text() : shown().text();
    }

    /** The text read for its access letter where it names a control, and as written otherwise. */
    private limn.i18n.internal.AccessMarks.Parsed shown() {
        String raw = text.get();
        return labelFor != null && styled == null ? marked.of(raw) : unmarked.of(raw);
    }

    /**
     * Alt and the letter bring the keyboard to the control this label names; a label whose control
     * can take none has no letter, so the key goes on to the menu bar.
     */
    private char accessLetter() {
        return accessLetterFocus() == null ? 0 : shown().letter();
    }

    /**
     * Where the letter brings the keyboard: the control this label names, or, for a composite
     * that takes none itself (a date picker, a range slider, an expander), its first part that
     * does, as a Windows dialog's label reaches the next control in tab order.
     */
    private @Nullable Widget<?> accessLetterFocus() {
        return labelFor == null ? null : firstFocusable(labelFor);
    }

    private void accessLetterPressed() {
        Widget<?> target = accessLetterFocus();
        if (target != null) {
            limn.scene.internal.SceneAccess.focusByUser(target); // the user's key, said as USER
        }
    }

    /** Depth first, the first focusable, visible, enabled widget of a subtree, or {@code null}. */
    private static @Nullable Widget<?> firstFocusable(Widget<?> widget) {
        if (!widget.isVisible() || !widget.isEnabled()) {
            return null;
        }
        if (widget.isFocusable()) {
            return widget;
        }
        for (Widget<?> child : widget.children()) {
            Widget<?> found = firstFocusable(child);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** The localizable value this label holds, which a language change re-resolves. */
    public I18nString textSource() {
        return text;
    }

    /**
     * Makes this label the accessible name of another widget, the way a form's caption names the
     * field it sits beside. UI thread only.
     *
     * <p>Nothing is inferred from where the two sit: a caption beside a field names it only when
     * this is called, because proximity is a layout accident and a tree built from it says
     * confident wrong things. One widget at a time; calling it again moves the link, and passing
     * {@code null} removes it.
     *
     * <p>The named widget takes this label's text as its name and carries a {@code LABELLED_BY}
     * relation back to it, so a client may read either. Changing this label's text renames what it
     * labels, because the text is read at publish rather than copied here.
     *
     * @param target the widget this label names, or {@code null} to remove the link
     * @return this label, for chaining
     */
    public Label setLabelFor(@Nullable Widget<?> target) {
        Ui.checkUiThread();
        if (labelFor == target) {
            return this;
        }
        if (labelFor != null) {
            labelFor.setAccessibleLabelledBy(null);
        }
        boolean marks = (labelFor != null) != (target != null);
        labelFor = target;
        if (target != null) {
            target.setAccessibleLabelledBy(this);
        }
        if (marks) {
            // Whether the text is read for a mark changed, and so may what it shows.
            markNeedsLayoutInPlace();
            notifyChange(Change.of(Change.Aspect.NAME, Change.Origin.CODE));
        }
        return this;
    }

    /** The widget this label names, or {@code null}; see {@link #setLabelFor(Widget)}. */
    public @Nullable Widget<?> labelFor() {
        return labelFor;
    }

    /** The widget this label describes, or {@code null}; see {@link #setDescriptionFor(Widget)}. */
    private Widget<?> descriptionFor;

    /**
     * Makes this label the accessible description of another widget, the way the message beneath
     * a field says why the field is invalid. UI thread only.
     *
     * <p>The same rule as {@link #setLabelFor}: a message that merely sits under a field describes
     * nothing until this is called, one widget at a time, and {@code null} removes the link. The
     * described widget takes this label's text as its description, read at publish so a message
     * that changes follows, and carries a {@code DESCRIBED_BY} relation back to this label; a
     * reader then speaks the message after the field's name and state rather than finding it as a
     * sentence somewhere else on the screen.
     *
     * <p>A label may name one widget and describe another at once; a caption and a message are
     * two different labels in a form, and this is what keeps them from having to be the same one.
     *
     * @param target the widget this label describes, or {@code null} to remove the link
     * @return this label, for chaining
     */
    public Label setDescriptionFor(@Nullable Widget<?> target) {
        Ui.checkUiThread();
        if (descriptionFor == target) {
            return this;
        }
        if (descriptionFor != null) {
            descriptionFor.setAccessibleDescribedBy(null);
        }
        descriptionFor = target;
        if (target != null) {
            target.setAccessibleDescribedBy(this);
        }
        return this;
    }

    /** The widget this label describes, or {@code null}; see {@link #setDescriptionFor(Widget)}. */
    public @Nullable Widget<?> descriptionFor() {
        return descriptionFor;
    }

    @Override
    protected I18nString accessibleLabelText() {
        // The words a control takes as its name, its access letter's mark taken out.
        return labelFor == null || styled != null ? text : marked.shownAsText(shown(), text);
    }

    /**
     * The chord of the access letter this label gives the control it names, only while the letter
     * would reach it: a caption kept hidden as a field's name, or one in a collapsed or disabled
     * section, is skipped by the scene, and a reader told "Alt+N" would press a key that does
     * nothing.
     */
    @Override
    protected @Nullable String accessibleLabelAccessKey() {
        if (accessLetter() == 0 || !answersItsLetter()) {
            return null;
        }
        return marked.binding();
    }

    /**
     * Whether Alt and the letter reach this label: it and every widget above it visible and
     * enabled, read through the scene's own test so that the rule it applies when it looks for
     * the owner of a letter and the one this label publishes by cannot drift apart.
     */
    private boolean answersItsLetter() {
        return limn.scene.internal.SceneAccess.inReach(this);
    }

    /**
     * What a label is to an assistive technology: static text, or a heading when its typographic
     * role is {@link Role#TITLE}, named by the whole paragraph it holds.
     *
     * <p>The role is decided on {@link #role()} alone and never on the font actually drawn with:
     * {@link #setFont} pins a face as a size escape hatch and says nothing about what the text
     * means, so a title drawn at fourteen points is still the title. The name is {@link #text}
     * handed over by reference, which is what keeps a damaged frame that changed nothing free;
     * it is never the painted lines, because an ellipsis and a wrap are how the text fits a box
     * and a reader must hear what the box cut off. An empty text still publishes, so a status
     * label that empties between messages keeps its identity and an icon-only label keeps the
     * tooltip the walk then names it by. The one relation declared is the half nothing else can
     * supply: the walk writes {@code LABELLED_BY} onto the widget this label names, and only this
     * label knows to point back.
     */
    @Override
    protected void onAccessibility(Accessibility a) {
        a.role(role == Role.TITLE ? Accessible.Role.HEADING : Accessible.Role.LABEL);
        if (labelFor != null) {
            // The text as shown, its access letter's mark taken out. The letter's chord goes to
            // the control it names, which is where the keyboard goes; this static node offers no
            // verb to carry it.
            a.name(shown().text(), marked.witness(), Accessible.NameFrom.CONTENT);
        } else {
            a.name(text, Accessible.NameFrom.CONTENT);
        }
        if (labelFor != null) {
            a.relation(Accessible.Relation.LABEL_FOR, labelFor);
        }
    }

    /** Replaces the text with a fixed string. Repaints without a layout pass when the box is unchanged. */
    public Label setText(String newText) {
        Ui.checkUiThread();
        Objects.requireNonNull(newText, "newText");
        // Compared before wrapping: a status label re-set every frame must not allocate
        // a literal per update just to discover nothing changed.
        if (styled == null && text.isLiteral() && text.get().equals(newText)) {
            return this;
        }
        return setText(I18nString.literal(newText));
    }

    /** Replaces the text with a value that follows the UI language. UI thread only. */
    public Label setText(I18nString newText) {
        Ui.checkUiThread();
        Objects.requireNonNull(newText, "newText");
        if (styled == null && text.equals(newText)) {
            return this; // unchanged: no layout, no damage (status labels re-set often)
        }
        if (styled != null) {
            // From styled text back to plain: the box is another's, so the fast path below, which
            // compares plain widths, cannot speak for it.
            styled = null;
            styledLayout = null;
            styledNatural = null;
            this.text = newText;
            markNeedsLayoutInPlace();
            notifyChange(Change.of(Change.Aspect.NAME, Change.Origin.CODE));
            return this;
        }
        // When the new text occupies exactly the same box, and line breaking cannot change (no
        // wrap), a local repaint is enough and no layout runs at all. Otherwise the layout below
        // is the in-place one, which repaints what the new width moved and not the window.
        // width() > 0 because the fast path rebuilds the line against the CURRENT box:
        // before the first layout pass there is no box, and ellipsizing against zero
        // would cache a lone ellipsis for a label that is about to be measured properly.
        if (lineLimit() == 1 && scene() != null && width() > 0) {
            SizeTokens t = Theme.of(this).tokensFor(this);
            Font f = effectiveFont(t);
            TextRuler ruler = textRuler();
            // Compared as SHAPED widths, because that is the number onMeasure would produce.
            // Asking measure() instead would be a second opinion on the same question, and the
            // one case where the two disagree — a face that kerns across a cluster seam — is a
            // box called unchanged that the paint then overflows.
            float was = paragraph(ruler, f).metrics().width();
            this.text = newText;
            if (paragraph(ruler, f).metrics().width() == was) {
                // Skipping the layout pass means skipping onLayout, and onLayout is what
                // fills `lines`, which is the ONLY thing onPaint draws. Without this the
                // label repaints the string it no longer holds, forever, and the defect
                // hits exactly the case this fast path exists for: a counter whose digits
                // are the same width every tick.
                buildLine(ruler, f, textWidth(t, f));
                invalidate();
                notifyChange(Change.of(Change.Aspect.NAME, Change.Origin.CODE));
                return this;
            }
        } else {
            this.text = newText;
        }
        // Not a full layout: a label that changed width moves nothing outside the nearest ancestor
        // whose size survives it, and repainting the window for a status line that ticks is what
        // this avoids.
        markNeedsLayoutInPlace();
        notifyChange(Change.of(Change.Aspect.NAME, Change.Origin.CODE));
        return this;
    }

    /**
     * Replaces the text with styled text: pieces in their own weight, colour, size or lines,
     * paragraphs with their own alignment and indents, numbered and bulleted lists. UI thread only.
     *
     * <p>Everything the label does with plain text it does with this: the font, role, tone and
     * colour are what a piece that sets none of its own is drawn in, and a piece styled in a
     * {@link Tone} is drawn in the tone's colour in this label's palette; {@link #setWrap} and
     * {@link #setMaxLines} break it, and the ellipsis ends what is cut; {@link HAlign} aligns a
     * paragraph that sets no alignment of its own; a printed page is cut between its lines. A
     * disabled label draws every piece in the disabled colour.
     *
     * <p>Without wrap or a line limit the label shows one line: its first paragraph, cut as
     * {@link #setOverflow} says, as plain text holding a line break shows its first line. Lines
     * kept whole, as a block of code wants them, are wrap on in a parent that sets no width limit,
     * such as a {@link ScrollView} scrolled sideways: the label then breaks only where a paragraph
     * ends.
     *
     * <p>A reader hears its plain text, each list item led by its marker; the styles are not read.
     * {@link #text()} answers the plain text without markers. A text built from translated strings
     * follows the language. An access letter is not read from styled text.
     *
     * @param newText the styled text
     * @return this label, for chaining
     */
    public Label setText(StyledText newText) {
        Ui.checkUiThread();
        Objects.requireNonNull(newText, "newText");
        if (newText.equals(styled)) {
            return this;
        }
        boolean wasStyled = styled != null;
        styled = newText;
        styledLayout = null;
        styledNatural = null;
        styledReaderEpoch = -1;
        String read = styledReaderText(newText);
        boolean renamed = !wasStyled || !read.equals(text.get());
        this.text = I18nString.literal(read);
        markNeedsLayoutInPlace();
        // A change of style alone renames nothing: a reader is told of a new name only when what
        // it hears moved. An ink of the application's own may have no value equality, so a status
        // rebuilt with it is never equal.
        if (renamed) {
            notifyChange(Change.of(Change.Aspect.NAME, Change.Origin.CODE));
        }
        return this;
    }

    /** The styled text's reader text in the language now, read again only when the language moved. */
    private String styledReaderText(StyledText value) {
        long epoch = I18n.epoch();
        if (styledReaderEpoch != epoch) {
            styledReader = value.readerText();
            styledReaderEpoch = epoch;
        }
        return styledReader;
    }

    /** @return the styled text this label shows, or {@code null} when it shows plain text */
    public @Nullable StyledText styledText() {
        return styled;
    }

    /**
     * The styled text laid out at {@code width}, made again only when what it was made from moved:
     * the width, the line limit, the ellipsis, the font, the alignment or the direction, the text
     * as it reads in the language now, or the ruler's faces.
     */
    private StyledLayout styledLayout(StyledText value, Font f, float width, int limit, boolean ellipsis) {
        StyledBase base = new StyledBase(f, styledAlignment(), neutralBase());
        // The language's epoch stands for the text as it reads: a text built from translated
        // strings reads anew only when it moves, and a new text drops both layouts.
        long epoch = I18n.epoch();
        TextRuler ruler = textRuler();
        StyledLayout natural = styledNatural;
        boolean naturalHolds = natural != null && limit == styledNaturalLimit
                && ellipsis == styledNaturalEllipsis && base.equals(styledNaturalBase)
                && epoch == styledNaturalEpoch && natural.isCurrent(ruler);
        // A layout of this text over this base, shaped as the ruler shapes now: another width or
        // limit breaks its lines again and keeps its shaping, most of a layout's cost.
        StyledLayout shapedAlready = natural != null && base.equals(styledNaturalBase)
                && epoch == styledNaturalEpoch && natural.isCurrent(ruler) ? natural
                : styledLayout != null && base.equals(styledBase) && epoch == styledEpoch
                        && styledLayout.isCurrent(ruler) ? styledLayout : null;
        if (width == StyledLayout.UNBOUNDED) {
            if (!naturalHolds) {
                natural = shapedAlready != null ? shapedAlready.relaid(width, limit, ellipsis, ruler)
                        : lay(value, base, width, limit, ellipsis, ruler);
                styledNatural = natural;
                styledNaturalLimit = limit;
                styledNaturalEllipsis = ellipsis;
                styledNaturalBase = base;
                styledNaturalEpoch = epoch;
            }
            return natural;
        }
        // Laid out at least as wide as it measured unbroken, nothing would break or be cut that
        // was not: the measure's layout serves, and the text is not shaped a second time.
        if (naturalHolds && !natural.isTruncated() && natural.width() <= width) {
            // Held as the laid-out layout too: the baseline, the page cuts and the paint read it.
            styledLayout = natural;
            styledWidth = width;
            styledLimit = limit;
            styledEllipsis = ellipsis;
            styledBase = base;
            styledEpoch = epoch;
            return natural;
        }
        StyledLayout held = styledLayout;
        if (held == null || Float.compare(width, styledWidth) != 0 || limit != styledLimit
                || ellipsis != styledEllipsis || !base.equals(styledBase) || epoch != styledEpoch
                || !held.isCurrent(ruler)) {
            held = shapedAlready != null ? shapedAlready.relaid(width, limit, ellipsis, ruler)
                    : lay(value, base, width, limit, ellipsis, ruler);
            styledLayout = held;
            styledWidth = width;
            styledLimit = limit;
            styledEllipsis = ellipsis;
            styledBase = base;
            styledEpoch = epoch;
        }
        return held;
    }

    /** What a styled layout is laid out over, besides the label's ink: a change of any part lays it out again. */
    private record StyledBase(Font font, limn.graphics.ParagraphStyle.Alignment alignment,
                              ShapedText.Direction whenNeutral) {
    }

    private static StyledLayout lay(StyledText value, StyledBase base, float width, int limit, boolean ellipsis,
                                    TextRuler ruler) {
        return StyledLayout.builder(value, base.font(), LABEL_INK).alignment(base.alignment())
                .direction(base.whenNeutral()).maxWidth(width).maxLines(limit).ellipsis(ellipsis).build(ruler);
    }

    /** {@link #hAlign} as the base alignment of a styled paragraph, read in this label's direction. */
    private limn.graphics.ParagraphStyle.Alignment styledAlignment() {
        boolean rtl = isRightToLeft();
        return switch (hAlign) {
            case START -> limn.graphics.ParagraphStyle.Alignment.START;
            case CENTER -> limn.graphics.ParagraphStyle.Alignment.CENTER;
            case END -> limn.graphics.ParagraphStyle.Alignment.END;
            case LEFT -> rtl ? limn.graphics.ParagraphStyle.Alignment.END : limn.graphics.ParagraphStyle.Alignment.START;
            case RIGHT -> rtl ? limn.graphics.ParagraphStyle.Alignment.START : limn.graphics.ParagraphStyle.Alignment.END;
        };
    }

    /** The top of the styled block, placed by {@link #vAlign} below an icon on top. */
    private float styledTop(StyledLayout laid) {
        SizeTokens t = Theme.of(this).tokensFor(this);
        Font f = effectiveFont(t);
        float above = iconAbove(t, f);
        float content = laid.height() + above;
        float top = switch (vAlign) {
            case TOP -> 0;
            case CENTER -> (height() - content) / 2;
            case BOTTOM -> height() - content;
        };
        return top + (iconPosition == IconPosition.TOP ? above : 0);
    }

    /**
     * The paragraph as one shaped line: the value every geometry question here is asked of.
     * Re-shaped only when {@link ShapedText#matches} says the held one is no longer the answer,
     * which is the whole invalidation test — the text, the font, the paragraph direction, and the
     * ruler epoch that moves when a face is evicted or the default family changes.
     *
     * <p>The base is resolved here, once, and handed to both halves of that test: asking whether
     * the held value is current and shaping a replacement have to be asking about the same
     * direction, or the check passes for a value the shape call would not have produced.
     */
    private ShapedText paragraph(TextRuler ruler, Font f) {
        String value = shown().text();
        ShapedText.Direction base = ShapedText.Direction.of(value, neutralBase());
        if (paragraph == null || !paragraph.matches(value, f, base, ruler)) {
            paragraph = ruler.shape(value, f, base);
        }
        return paragraph;
    }


    /** Room the text itself gets: the box less the icon and its gap. */
    private float textWidth(SizeTokens t, Font f) {
        return Math.max(0, width() - iconAcross(t, f));
    }

    /** Whether the icon stands beside the text, at its start or its end, rather than above or below. */
    private boolean iconBeside() {
        return iconPosition == IconPosition.START || iconPosition == IconPosition.END;
    }

    /** The width the icon and its gap take from the text: none above or below it. */
    private float iconAcross(SizeTokens t, Font f) {
        return icon == null || !iconBeside() ? 0 : iconBox(t, f) + t.gapIcon();
    }

    /** The height the icon and its gap add to the text above or below it: none beside it. */
    private float iconAbove(SizeTokens t, Font f) {
        return icon == null || iconBeside() ? 0 : iconBox(t, f) + t.gapIcon();
    }

    /**
     * The single line a non-wrapping label paints. Shared with {@link #onLayout()} rather
     * than repeated: the two have to agree on the ellipsis, or a text set through the
     * repaint-only path would break differently from the same text after a layout.
     */
    private void buildLine(TextRuler ruler, Font f, float textWidth) {
        lines.clear();
        ShapedText shown = paragraph(ruler, f);
        if (overflow == Overflow.ELLIPSIS && shown.metrics().width() > textWidth) {
            shown = ruler.ellipsize(shown, textWidth);
        }
        lines.add(shown);
    }

    /**
     * Pins an explicit font, overriding both the {@link Role} and the size step:
     * the escape hatch, and the only thing that beats them. While it is set, the icon
     * box falls back to the font-derived formula, so an explicitly 14 pt label inside
     * an XLARGE subtree does not get a 24 pt icon. {@code null} restores the role.
     */
    public Label setFont(@Nullable Font newFont) {
        Ui.checkUiThread();
        if (Objects.equals(font, newFont)) {
            return this;
        }
        this.font = newFont;
        memoBase = null;
        markNeedsLayout();
        return this;
    }

    /** The typographic role this label draws with. */
    public Role role() {
        return role;
    }

    /**
     * Selects the typographic token; the resolved step decides its size. Ignored while
     * an explicit {@link #setFont} is in force.
     */
    public Label setRole(Role newRole) {
        Ui.checkUiThread();
        Objects.requireNonNull(newRole, "newRole");
        if (role == newRole) {
            return this;
        }
        this.role = newRole;
        memoBase = null;
        markNeedsLayout();
        return this;
    }

    /**
     * Pins the text colour; {@code null} restores the theme's, resolved at paint time. A pinned
     * colour is the palette of the moment it was read and stays when the palette changes; a text
     * that should follow it says what it means with {@link #setTone} instead.
     */
    public Label setColor(@Nullable Color newColor) {
        Ui.checkUiThread();
        this.color = newColor;
        invalidate();
        return this;
    }

    /**
     * Draws the text in one of the palette's colours, said by what it means: {@link Tone#DANGER}
     * for a line that reports a failure, {@link Tone#SUCCESS} for one that confirms. The colour is
     * asked of the theme on every paint, so a change of palette re-colours the text with no code of
     * the application's, which a colour read once and passed to {@link #setColor} does not do. An
     * explicit {@link #setColor} still wins over the tone, and a disabled label is drawn disabled
     * whatever its tone. UI thread only.
     *
     * @param newTone the tone, or {@code null} for none: the theme's text colour, or its muted one
     *                while {@link #setMuted} says so
     * @return this label
     */
    public Label setTone(@Nullable Tone newTone) {
        Ui.checkUiThread();
        if (tone == newTone) {
            return this;
        }
        this.tone = newTone;
        invalidate();
        return this;
    }

    /** The tone this label draws its text in, or {@code null}; see {@link #setTone}. */
    public @Nullable Tone tone() {
        return tone;
    }

    /**
     * Uses the theme's muted text color, resolved at paint time; unlike an
     * explicit {@link #setColor}, it follows runtime theme switches. A {@link #setTone tone} wins
     * over it.
     */
    public Label setMuted(boolean newMuted) {
        Ui.checkUiThread();
        this.muted = newMuted;
        invalidate();
        return this;
    }

    /** Bold weight on top of the effective font; follows runtime theme switches. */
    public Label setStrong(boolean newStrong) {
        Ui.checkUiThread();
        if (strong == newStrong) {
            return this;
        }
        this.strong = newStrong;
        memoBase = null;
        markNeedsLayout();
        return this;
    }

    /** Italic style on top of the effective font; follows runtime theme switches. */
    public Label setItalic(boolean newItalic) {
        Ui.checkUiThread();
        if (emphasis == newItalic) {
            return this;
        }
        this.emphasis = newItalic;
        memoBase = null;
        markNeedsLayout();
        return this;
    }

    /**
     * What happens to text that does not fit: on the one line of a label that does not
     * {@linkplain #setWrap wrap}, and on the last line of one given {@linkplain #setMaxLines more
     * lines}, where {@link Overflow#ELLIPSIS} ends that line with an ellipsis when more text
     * remains and {@link Overflow#CLIP} lets the rest run on and cuts it at the box's edge.
     */
    public Label setOverflow(Overflow newOverflow) {
        Ui.checkUiThread();
        this.overflow = newOverflow;
        markNeedsLayout();
        return this;
    }

    /** Alignment of the text block inside the laid-out box. */
    public Label setAlign(HAlign horizontal, VAlign vertical) {
        Ui.checkUiThread();
        this.hAlign = horizontal;
        this.vAlign = vertical;
        invalidate();
        return this;
    }

    /**
     * Breaks text across lines at the opportunities {@link BreakIterator} reports for the
     * {@linkplain I18n#locale() UI language}, greedily; a run that offers no opportunity at all
     * — a word longer than the box, or a script this locale has no rule for — is cut at the last
     * cluster that fits. The measured height then depends on the width constraint. As many lines
     * as the text needs, unless {@link #setMaxLines} sets a limit above one. Without wrap the label
     * shows one line, even when the text holds line breaks. UI thread only.
     */
    public Label setWrap(boolean newWrap) {
        Ui.checkUiThread();
        this.wrap = newWrap;
        markNeedsLayout();
        return this;
    }

    /**
     * Lets the text break across up to {@code lines} lines, at the same opportunities and by the
     * same walk as {@link #setWrap wrap}, and ends the last of them with a measured ellipsis when
     * more text remains (or lets it run on to the box's edge, under {@link Overflow#CLIP}). 1, the
     * default, leaves the label as {@code setWrap} has it: one line without wrap, as many as the
     * text needs with it. Above 1 the limit holds whether or not wrap is on, so a title of two lines
     * says {@code setMaxLines(2)} and nothing else. UI thread only.
     *
     * <p>The lines are counted, not fitted: a label given less height than its lines take is
     * clipped, as a wrapped one is. A reader still hears the whole text, which is the label's name
     * however it is cut.
     *
     * @param lines the most lines, 1 or more
     * @return this label
     * @throws IllegalArgumentException when {@code lines} is below 1
     */
    public Label setMaxLines(int lines) {
        Ui.checkUiThread();
        if (lines < 1) {
            throw new IllegalArgumentException("a label shows one line at the least, got " + lines);
        }
        if (maxLines == lines) {
            return this;
        }
        maxLines = lines;
        // In place, as a change of text is: the label's height changes and nothing outside the
        // nearest ancestor whose size survives it moves.
        markNeedsLayoutInPlace();
        return this;
    }

    /** @return the most lines the text breaks across; see {@link #setMaxLines(int)} */
    public int maxLines() {
        return maxLines;
    }

    /**
     * The lines the text may take: the set limit above one, and otherwise one line, or as many as
     * the text needs while {@link #setWrap wrap} is on, which is what a label did before it had a
     * limit and what every label that never sets one still does.
     */
    private int lineLimit() {
        return maxLines > 1 ? maxLines : wrap ? Integer.MAX_VALUE : 1;
    }

    /**
     * Sets a leading icon, tinted to the text color, drawn as authored whichever way this label
     * reads. {@code null} clears it. <em>Leading</em> is the side reading starts on: the left edge
     * left to right, the right edge right to left.
     */
    public Label setIcon(limn.graphics.@Nullable Icon newIcon) {
        return setIcon(newIcon, limn.graphics.Icon.Mirroring.NEVER);
    }

    /**
     * Sets a leading icon and says whether its glyph turns around when the interface does. The
     * icon's <em>position</em> is leading either way and is this label's decision; whether the
     * drawing inside that square is a back arrow (which turns around) or a logo, a download arrow
     * or a photograph (which must not) is knowable only at the call that placed it, which is why
     * it is a parameter here and not a table anywhere.
     *
     * @param newIcon   the icon, or {@code null} to clear it
     * @param mirroring {@link limn.graphics.Icon.Mirroring#NEVER} unless this glyph is
     *                  directional; a wrong {@code NEVER} is one arrow pointing the wrong way,
     *                  and a wrong {@code IN_RTL} is a flipped brand mark
     */
    public Label setIcon(limn.graphics.@Nullable Icon newIcon, limn.graphics.Icon.Mirroring mirroring) {
        Ui.checkUiThread();
        Objects.requireNonNull(mirroring, "mirroring");
        if (icon == newIcon && iconMirroring == mirroring) {
            return this;
        }
        this.icon = newIcon;
        this.iconMirroring = mirroring;
        // In place, as a change of text is: an icon that comes or goes changes this label's width
        // and nothing outside the nearest ancestor whose size survives it, and a line of state
        // under a field that gains its glyph with its message would otherwise repaint the window.
        markNeedsLayoutInPlace();
        notifyChange(Change.of(Change.Aspect.NAME, Change.Origin.CODE));
        return this;
    }

    /**
     * Where the icon stands against the text: before it (the default), after it, above or below.
     * UI thread only.
     *
     * @param position where the icon stands
     * @return this label, for chaining
     */
    public Label setIconPosition(IconPosition position) {
        Ui.checkUiThread();
        Objects.requireNonNull(position, "position");
        if (iconPosition == position) {
            return this;
        }
        iconPosition = position;
        markNeedsLayoutInPlace();
        return this;
    }

    /** @return where the icon stands against the text */
    public IconPosition iconPosition() {
        return iconPosition;
    }

    /**
     * The font actually drawn with, {@code ==}-stable across passes so the backend's
     * identity-keyed glyph cache hits. Takes the row rather than resolving it so a
     * measure and the paint that follows can never disagree about the step.
     */
    private Font effectiveFont(SizeTokens t) {
        Font base = font != null ? font : switch (role) {
            case BODY -> t.body();
            case LABEL -> t.label();
            case TITLE -> t.title();
        };
        if (base == memoBase) {
            return memoDerived;
        }
        Font derived = base;
        if (strong) {
            derived = derived.bold();
        }
        if (emphasis) {
            derived = derived.italic();
        }
        memoBase = base;
        memoDerived = derived;
        return derived;
    }

    /**
     * The icon square. Plain body text takes the tabled box, which is even at every step
     * so the icon centres on the pixel grid; an explicit {@link #setFont} (or a role with
     * no box of its own) falls back to the formula that box was derived from, so the icon
     * tracks the text it labels instead of the step. Icon glyphs carry no
     * ascender/descender slack, hence the optical bump.
     *
     * <p>Both branches can exceed the line box, and are allowed to: the difference is paid as
     * an overhang, never as a taller row (see the class note). Only the width still counts
     * the full square, because there it displaces text rather than the row above.
     */
    private float iconBox(SizeTokens t, Font f) {
        return font == null && role == Role.BODY
                ? t.iconBox()
                : textRuler().measure("Hg", f).height() + Strokes.ICON_OPTICAL_BUMP;
    }

    /** Top of the first line's box, the one anchor paint and {@link #baselineOffset} share. */
    private float textTop(float lineHeight) {
        // Before the first layout the list is empty; every later pass leaves at least one
        // line in it, so the clamp only guards a baseline read on an unlaid-out Label.
        SizeTokens t = Theme.of(this).tokensFor(this);
        float above = iconAbove(t, effectiveFont(t));
        float contentHeight = Math.max(1, lines.size()) * lineHeight + above;
        float top = switch (vAlign) {
            case TOP -> 0;
            case CENTER -> (height() - contentHeight) / 2;
            case BOTTOM -> height() - contentHeight;
        };
        return top + (iconPosition == IconPosition.TOP ? above : 0);
    }

    @Override
    protected float baselineOffset() {
        SizeTokens t = Theme.of(this).tokensFor(this);
        if (styled != null && styledLayout != null) {
            return styledTop(styledLayout) + styledLayout.firstBaseline();
        }
        TextMetrics metrics = textRuler().measure("Hg", effectiveFont(t));
        return textTop(metrics.lineHeight()) + metrics.ascent();
    }

    /**
     * The icon's optical bump, the only ink a Label puts outside its bounds. Undeclared,
     * partial rendering would both under-damage the bump on {@link #invalidate()} and cull the
     * Label out of a repaint pass that covers only the overhanging sliver, either way leaving
     * a stale crescent of the old glyph on screen.
     */
    @Override
    protected float paintOutset() {
        return iconOverhang;
    }

    /** @return the lines as they will be painted (post-ellipsis/wrap) */
    List<String> displayedLines() {
        return lines.stream().map(ShapedText::text).toList();
    }

    /** @return the lines as shaped for the paint, for a test that asks where a glyph lands */
    List<ShapedText> shapedLines() {
        return List.copyOf(lines);
    }

    /** Test seam: the font a pass would draw with, resolved exactly the way a pass does. */
    Font resolvedFont() {
        return effectiveFont(Theme.of(this).tokensFor(this));
    }

    @Override
    protected Size onMeasure(Constraints constraints) {
        SizeTokens t = Theme.of(this).tokensFor(this);
        TextRuler ruler = textRuler();
        Font f = effectiveFont(t);
        TextMetrics line = ruler.measure("Hg", f);
        float iconSpace = iconAcross(t, f);
        // Above or below the text, the icon's square and gap are part of the height, and the
        // label is at least as wide as the square.
        float above = iconAbove(t, f);
        float iconWidth = above > 0 ? iconBox(t, f) : 0;
        // The row is the line box whether or not there is an icon. The icon square is
        // deliberately larger and overhangs (class note); letting it drive the height here is
        // what made a mixed form column ragged.
        int limit = lineLimit();
        if (styled != null) {
            float room = constraints.maxWidth();
            float wrapAt = limit == 1 || room == Constraints.UNBOUNDED_LIMIT ? StyledLayout.UNBOUNDED
                    : Math.max(1, room - iconSpace);
            StyledLayout laid = styledLayout(styled, f, wrapAt, limit, overflow == Overflow.ELLIPSIS);
            return constraints.constrain(Math.max(iconWidth, laid.width() + iconSpace), laid.height() + above);
        }
        if (limit == 1) {
            float width = paragraph(ruler, f).metrics().width() + iconSpace;
            return constraints.constrain(Math.max(iconWidth, width), line.lineHeight() + above);
        }
        List<ShapedText> wrapped = new ArrayList<>();
        float widest = wrapText(paragraph(ruler, f), constraints.maxWidth() - iconSpace,
                ruler, wrapped, limit, overflow == Overflow.ELLIPSIS);
        // wrapText always emits at least one line (empty text included), so the line count is
        // the whole height: no floor, which is what kept the icon out of the wrap branch too.
        return constraints.constrain(Math.max(iconWidth, widest + iconSpace),
                wrapped.size() * line.lineHeight() + above);
    }

    @Override
    protected void onLayout() {
        SizeTokens t = Theme.of(this).tokensFor(this);
        TextRuler ruler = textRuler();
        Font f = effectiveFont(t);
        float iconBox = icon == null ? 0 : iconBox(t, f);
        // Recorded for paintOutset: the square is centred on height(), so it reaches this far
        // past both edges. Negative when the box fits (a stretched Label, or a wrapped one);
        // clamped, since an outset is a distance and never shrinks the damage rect. Above or
        // below the text the square is inside the box.
        iconOverhang = iconBeside() ? Math.max(0, (iconBox - height()) / 2) : 0;
        float textWidth = textWidth(t, f);
        int limit = lineLimit();
        if (styled != null) {
            lines.clear();
            styledLayout(styled, f, Math.max(1, textWidth), limit, overflow == Overflow.ELLIPSIS);
            String read = styledReaderText(styled);
            if (!read.equals(text.get())) {
                // The language moved under a text built from translated strings: what a reader
                // hears follows it.
                text = I18nString.literal(read);
                notifyChange(Change.of(Change.Aspect.NAME, Change.Origin.CODE));
            }
            return;
        }
        if (limit > 1) {
            lines.clear();
            wrapText(paragraph(ruler, f), textWidth, ruler, lines, limit, overflow == Overflow.ELLIPSIS);
            return;
        }
        buildLine(ruler, f, textWidth);
    }

    @Override
    protected void onPaint(Canvas canvas) {
        Theme theme = Theme.of(this);
        SizeTokens t = theme.tokensFor(this);
        Font f = effectiveFont(t);
        Color ink = !isEnabled() ? theme.disabledText()
                : color != null ? color
                : tone != null ? tone.colorIn(theme)
                : muted ? theme.textMuted() : theme.text();
        TextRuler ruler = textRuler();
        TextMetrics metrics = ruler.measure("Hg", f);
        float lineHeight = metrics.lineHeight();
        float top = textTop(lineHeight);
        // Resolved ONCE for the whole pass. The icon's side, the text region's left edge and the
        // alignment offset inside that region are three answers to one question, and two
        // resolutions that disagreed inside one paint would draw the text under the icon.
        boolean rtl = isRightToLeft();
        float iconBox = icon == null ? 0 : iconBox(t, f);
        float iconSpace = iconAcross(t, f);
        // Physical left edge of the text region. A START gutter is on the side reading starts
        // on, so left to right the text starts past it, and right to left the gutter is at the
        // far end and the text region already begins at the box's own left edge; an END gutter
        // is the other way round. Only one of the two moves, and it is the icon.
        boolean iconAtLeft = iconPosition == IconPosition.START ? !rtl : iconPosition == IconPosition.END && rtl;
        float textLeft = iconAtLeft ? iconSpace : 0;
        if (icon != null) {
            float iconTop;
            float iconLeft;
            if (iconBeside()) {
                iconTop = (height() - iconBox) / 2; // negative: the bump overhangs
                // The icon's edge written as a coordinate: the left edge or the far one less the square.
                iconLeft = iconAtLeft ? 0 : width() - iconBox;
            } else {
                float textHeight = styled != null && styledLayout != null ? styledLayout.height()
                        : Math.max(1, lines.size()) * lineHeight;
                float textTopNow = styled != null && styledLayout != null ? styledTop(styledLayout) : top;
                iconTop = iconPosition == IconPosition.TOP ? textTopNow - t.gapIcon() - iconBox
                        : textTopNow + textHeight + t.gapIcon();
                float free = width() - iconBox;
                iconLeft = switch (hAlign) {
                    case START -> rtl ? free : 0;
                    case CENTER -> free / 2;
                    case END -> rtl ? 0 : free;
                    case LEFT -> 0;
                    case RIGHT -> free;
                };
            }
            // Painted BEFORE the text clip is installed, under a clip of its own: the text clip
            // is the box, and nesting inside it would shave exactly the overhang paintOutset()
            // promises to repaint. The icon's clip is its own square: vertically it lets the
            // bump through, horizontally it still stops at width(), so a Label squeezed
            // narrower than its icon cannot smear the glyph across its neighbour.
            // In a finally: Icon is an interface an application implements, so this is the one
            // place in a Label where foreign code paints.
            canvas.save();
            try {
                canvas.clipRect(0, iconTop, width(), iconBox);
                // The flag says what the icon MEANS and the axis says which way this label reads;
                // neither alone is the answer, and the flip itself is Icon.paint's, about the
                // square it was just handed.
                icon.paint(canvas, iconLeft, iconTop, iconBox, ink, theme.isDark(),
                        iconMirroring == limn.graphics.Icon.Mirroring.IN_RTL && rtl);
            } finally {
                canvas.restore();
            }
        }
        // Always clip: even ELLIPSIS can exceed the box (a widget narrower
        // than the ellipsis itself), and text must never bleed on neighbors.
        canvas.save();
        canvas.clipRect(0, 0, width(), height());
        // A magnitude, not an x: the icon claims the same room from either end, so this is the
        // same number in both directions and only the edge it is measured from moved.
        float textWidth = Math.max(0, width() - iconSpace);
        if (styled != null) {
            StyledLayout laid = styledLayout(styled, f, Math.max(1, textWidth), lineLimit(),
                    overflow == Overflow.ELLIPSIS);
            boolean enabled = isEnabled();
            Color own = ink;
            // A piece's ink in this label's palette: the label's own colour where it set none, a
            // tone as this label's theme has it, and when off every glyph in the disabled text
            // colour over every background in the disabled fill, as a disabled button is drawn.
            java.util.function.Function<limn.graphics.Ink, limn.graphics.Paint> palette = given ->
                    given == LABEL_INK ? own
                    : given instanceof Tone toned ? toned.colorIn(theme)
                    : given.paint();
            Color disabledFill = theme.disabledFill();
            laid.paint(canvas, textLeft, styledTop(laid), textWidth,
                    enabled ? palette : given -> own,
                    enabled ? palette : given -> disabledFill);
            canvas.restore();
            return;
        }
        float baseline = top + metrics.ascent();
        // The access letter's line and place in it: the lines are the shown text in order, wrapped
        // or not, so each is found after the one before. An ellipsized line is not found, and a
        // letter cut off is not marked.
        limn.i18n.internal.AccessMarks.Parsed shown = shown();
        int letterAt = AccessLetters.shownIn(this) ? shown.index() : -1;
        int searchFrom = 0;
        for (int i = 0; i < lines.size(); i++) {
            ShapedText line = lines.get(i);
            // The one place a paint may shape. A line held since the last layout can outlive the
            // ruler that produced it — a face evicted, the default family switched — and drawing
            // it then hands the backend glyph ids naming a face that is gone. Stale is not broken
            // (the backend falls back to the characters), but the check is one comparison and
            // removes the whole class, and no relayout is owed for a change that only re-resolved
            // a face to the same metrics.
            // The direction asked about is the line's own: the wrap pass decided it and a
            // change of direction re-wraps, so a line that survived to here was shaped for the
            // direction the paragraph still reads in.
            if (!line.matches(line.text(), f, line.baseDirection(), ruler)) {
                line = ruler.shape(line.text(), f, line.baseDirection());
                lines.set(i, line);
            }
            // The offset of this line inside the text region, added to the region's own left
            // edge. START and END are logical — where reading starts and where it ends — so they
            // trade places when the paragraph does; CENTER is a centre either way and is the one
            // arm that is the same number in both directions.
            // Each arm takes the width off the value about to be drawn, which is what deleted the
            // per-line, per-frame ruler.measure that used to sit here.
            float x = textLeft + switch (hAlign) {
                case START -> rtl ? textWidth - line.metrics().width() : 0;
                case CENTER -> (textWidth - line.metrics().width()) / 2;
                case END -> rtl ? 0 : textWidth - line.metrics().width();
                // The two physical arms, which is why they are arms and not a branch on rtl:
                // a side of the region is one expression, and the direction never reaches it.
                case LEFT -> 0;
                case RIGHT -> textWidth - line.metrics().width();
            };
            canvas.drawText(line, x, baseline, ink);
            if (letterAt >= 0) {
                int at = shown.text().indexOf(line.text(), searchFrom);
                if (at >= 0) {
                    searchFrom = at + line.text().length();
                    if (letterAt >= at && letterAt < searchFrom) {
                        MenuInk.underlineMnemonic(canvas, line, letterAt - at, x, baseline, ink);
                    }
                }
            }
            baseline += lineHeight;
        }
        canvas.restore();
    }


    /**
     * Greedy line breaking over one shaping of the paragraph, at the opportunities
     * {@link BreakIterator} reports for the {@linkplain I18n#locale() UI language}.
     *
     * <p><b>The locale is the UI language and not {@code ROOT}.</b> Line breaking is
     * locale-sensitive by definition, and the JDK's Thai dictionary is reachable only through a
     * Thai locale: twelve characters of Thai offer two break opportunities under {@code th} and
     * none at all under {@code en}. A Thai UI is exactly when Thai text is on screen, and the string being
     * broken came from an {@code I18nString} resolved under this same locale, so the text and the
     * rule that breaks it change together. CJK needs no locale at all — every ideograph is an
     * opportunity in every locale — which is what retires the old per-code-point hard break as
     * the only thing that could wrap unspaced text.
     *
     * <p><b>A segment that is nothing but whitespace emits no line.</b> Every break opportunity a
     * line has to end at is trimmed, so a segment whose trim empties it carried no ink at all;
     * emitting it would paint a blank row, push every real line down by one, and make
     * {@code onMeasure} report a height one row too tall. Leading whitespace is the case that
     * bites &mdash; {@code " abcdefgh ij"} has an opportunity at index 1 and the segment before it
     * is the lone space &mdash; and it is the case the pre-shaping algorithm handled by accident,
     * because {@code split(" ", -1)} dropped the empty tokens it produced.
     *
     * <p>Always emits at least one line, empty text included; {@code onMeasure} takes the height
     * from the count and has no floor of its own. That floor is why the skip above needs a partner
     * at the end of the walk: a paragraph of pure whitespace skips every segment it has and would
     * otherwise emit nothing.
     *
     * <p><b>Every emitted line is shaped at the PARAGRAPH's base direction</b>, taken from
     * {@code paragraph} because this is static and has no widget to ask. A line re-deriving its
     * own base by the first-strong rule would let a line of digits and punctuation inside a
     * right-to-left paragraph come out left to right and disagree with the paragraph that decided
     * where it broke &mdash; and the drawn width would then be a fraction of a point off the
     * width the break was measured against.
     *
     * @param paragraph the whole text as one shaped line; its
     *                  {@linkplain ShapedText#baseDirection() base} is every emitted line's base
     * @param maxWidth  room per line; {@link Constraints#UNBOUNDED_LIMIT} or non-positive emits
     *                  the paragraph unbroken
     * @param ruler     the ruler that shaped {@code paragraph} and re-shapes each emitted line
     * @param out       destination for the shaped lines, appended in order
     * @return the widest emitted line's width, in logical points
     */
    static float wrapText(ShapedText paragraph, float maxWidth, TextRuler ruler,
            List<ShapedText> out) {
        return wrapText(paragraph, maxWidth, ruler, out, Integer.MAX_VALUE, false);
    }

    /**
     * {@link #wrapText(ShapedText, float, TextRuler, List)} that stops at {@code maxLines} lines.
     *
     * <p><b>The last line is the rest of the text, not the next row of the walk.</b> It runs from
     * where the walk stood to the end of its paragraph, unbroken, and is cut there as a line that
     * does not wrap is: with an ellipsis measured into the width when {@code ellipsis} is set, and
     * otherwise left whole for the paint's clip to cut at the box's edge. So one line under this
     * rule is exactly the label that never wraps, and the limit is the same rule a line further
     * down. A line break in the text after the last line is more text too, and puts an ellipsis on
     * a last line that fits.
     *
     * @param maxLines the most lines to emit, 1 or more
     * @param ellipsis whether a cut last line ends with an ellipsis
     * @return the widest emitted line's width, in logical points
     */
    static float wrapText(ShapedText paragraph, float maxWidth, TextRuler ruler,
            List<ShapedText> out, int maxLines, boolean ellipsis) {
        String text = paragraph.text();
        if (text.indexOf('\n') < 0 && text.indexOf('\r') < 0 && text.indexOf('\u2028') < 0
                && text.indexOf('\u2029') < 0) {
            return wrapParagraph(paragraph, maxWidth, ruler, out, maxLines, false, ellipsis);
        }
        // A line break in the text is a line on screen: each piece between two is wrapped on its
        // own, at the whole text's base direction, and an empty one is a blank line. Wrapped as
        // one paragraph, a break that fitted the width was shaped as nothing and the two lines
        // ran together.
        float widest = 0;
        String[] pieces = text.split("\r\n|[\n\r\u2028\u2029]", -1);
        int emitted = 0;
        for (int i = 0; i < pieces.length && emitted < maxLines; i++) {
            ShapedText shaped = ruler.shape(pieces[i], paragraph.font(), paragraph.baseDirection());
            int before = out.size();
            widest = Math.max(widest, wrapParagraph(shaped, maxWidth, ruler, out, maxLines - emitted,
                    i < pieces.length - 1, ellipsis));
            emitted += out.size() - before;
        }
        return widest;
    }

    /**
     * {@link #wrapText} for a paragraph with no line break in it, emitting {@code room} lines at
     * most; {@code moreAfter} says that text follows this paragraph, so a last line that ends it
     * still has more after it.
     */
    private static float wrapParagraph(ShapedText paragraph, float maxWidth, TextRuler ruler,
            List<ShapedText> out, int room, boolean moreAfter, boolean ellipsis) {
        String text = paragraph.text();
        ShapedText.Direction base = paragraph.baseDirection();
        int length = text.length();
        if (maxWidth == Constraints.UNBOUNDED_LIMIT || maxWidth <= 0) {
            ShapedText line = room == 1 && moreAfter && ellipsis
                    ? ruler.ellipsize(paragraph, maxWidth) : paragraph;
            out.add(line);
            return line.metrics().width();
        }
        BreakIterator breaks = LocaleServices.lineBreaks(I18n.locale());
        breaks.setText(text);
        float widest = 0;
        int start = 0;
        // The count this call added, not out.size(): out is appended to, and a caller that passes a
        // list with something already in it would otherwise lose the empty-line floor below.
        int emitted = 0;
        do {
            if (emitted == room - 1) {
                // The last line the limit allows: the rest of the paragraph, cut as one line is.
                int cut = LineBreaks.trimEnd(text, start, length);
                if (cut == start) {
                    break; // nothing but whitespace is left, and the floor below speaks for it
                }
                ShapedText rest = start == 0 && cut == length
                        ? paragraph
                        : ruler.shape(text.substring(start, cut), paragraph.font(), base);
                if (ellipsis && (moreAfter || rest.metrics().width() > maxWidth)) {
                    rest = ruler.ellipsize(rest, maxWidth);
                }
                out.add(rest);
                emitted++;
                widest = Math.max(widest, Math.min(maxWidth, rest.metrics().width()));
                break;
            }
            // The break step itself — the hard cut, the last acceptable opportunity, the
            // trailing whitespace hanging past the margin, the cluster fallback for an
            // unbreakable word — is LineBreaks.rowEnd, shared with TextArea's soft wrap so the
            // two widgets cannot come to break the same paragraph differently.
            int end = LineBreaks.rowEnd(paragraph, breaks, start, maxWidth);
            int cut = LineBreaks.trimEnd(text, start, end);
            if (cut == start && end > start) {
                // The whole segment trimmed away: it was whitespace and nothing else, so there is
                // no line here to draw. Emitting one would be a blank row with a real lineHeight in
                // it — every following line pushed down, and a measured height one row too tall.
                // Advance past it exactly as a drawn segment does and take the next.
                start = end;
                continue;
            }
            // Each emitted line is re-shaped from the trimmed range. advanceTo is a budget and
            // not a promise about a substring: joining forms change at the cut, a ligature that
            // spanned it is gone, and so is the kerning at the seam. The paragraph shaping
            // decides WHERE; the line shaping decides what is drawn, at the paragraph's base.
            ShapedText line = start == 0 && cut == length
                    ? paragraph                        // it all fits: nothing to re-shape
                    : ruler.shape(text.substring(start, cut), paragraph.font(), base);
            out.add(line);
            emitted++;
            widest = Math.max(widest, line.metrics().width());
            // end, NOT cut: advancing to the trimmed end would re-offer the whitespace that
            // caused the break as the next line's leading run, and the walk would not move.
            start = end;
        } while (start < length);
        if (emitted == 0) {
            // Every segment was whitespace, which is a paragraph of whitespace: one empty line, the
            // same answer this returned before the skip existed and the one onMeasure's height
            // depends on. Width 0, because an empty line has none — and still shaped at the
            // paragraph's base, because a held line's direction is asked about later even when
            // there is no ink in it to see.
            ShapedText empty = ruler.shape("", paragraph.font(), base);
            // A blank line that is the last the limit allows, with text after it, is still a cut.
            out.add(room == 1 && moreAfter && ellipsis ? ruler.ellipsize(empty, maxWidth) : empty);
        }
        return widest;
    }

}
