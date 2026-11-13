package limn.components;

import limn.accessibility.Accessibility;
import limn.accessibility.Accessible;
import limn.components.internal.a11y.ToggleAccessibility;
import limn.accessibility.ToggleFacet;
import limn.animation.Easing;
import limn.animation.Transition;
import limn.backend.Cursor;
import limn.concurrent.Ui;
import limn.graphics.Canvas;
import limn.graphics.Color;
import limn.graphics.Path2D;
import limn.graphics.ShapedText;
import limn.i18n.I18nString;
import limn.graphics.TextMetrics;
import limn.input.Keys;
import limn.internal.lang.Checks;
import limn.scene.Constraints;
import limn.scene.LayoutDirection;
import limn.scene.Size;
import limn.scene.Change;
import limn.scene.Widget;
import limn.scene.event.KeyEvent;
import limn.scene.event.MouseEvent;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * Toggle with two visual variants: the classic {@code BOX} with a check
 * mark, and the mobile-style {@code SWITCH} whose thumb slides. The check/slide
 * is driven by a shared {@link Transition} (the toolkit's reusable animator),
 * so it only renders while moving. Toggled by click, or Space/Enter when
 * focused. Colours come from the {@link Theme}, extents from the
 * {@link SizeTokens} row resolved on this widget, and every pen from
 * {@link Strokes}.
 *
 * <h2>This row is under the 24 pt pointer target</h2>
 * The row measures {@code max(indicator, lineHeight)} and the indicator wins that max at
 * every step (18 pt at MEDIUM for {@code BOX}, 22 for {@code SWITCH}), which is below the
 * 24 pt target of WCAG 2.2 SC 2.5.8 (AA) on the axis that decides it: a label widens a
 * target, it never heightens it. A toggle's pointer target is exactly the box it paints;
 * there is no hit outset.
 *
 * <p>The standard's own <em>Spacing</em> exception is what an application relies on: an
 * undersized target conforms while a 24 pt circle centred on it clears every neighbour. A
 * lone toggle already satisfies that; a column of them does not until the pitch reaches 24,
 * which is what {@link Tokens#toggleColumnGap(limn.scene.Widget)} gives. Stack toggles on
 * that gap, not a tighter one.
 *
 * <h2>Which way the row reads</h2>
 * The indicator sits on the {@linkplain LayoutDirection leading} edge and the label
 * follows it, so the whole row moves to the other side when the resolved direction is
 * right to left. That move is a <em>translation</em> of the indicator and nothing else: the
 * check mark is a tick, and no platform mirrors a tick. The thumb of a {@code SWITCH} is the one
 * thing inside the indicator that does know a direction, because its two ends are a value axis:
 * OFF is the leading end and ON the trailing one.
 */
public final class Checkbox extends Widget<Checkbox> {

    {
        // Alt and the letter, found by the scene; not API: the letter is written in the text.
        limn.scene.internal.SceneAccess.ownAccessLetter(this, limn.scene.internal.AccessLetterOwner.of(
                this::accessLetter, this::accessLetterFocus, this::accessLetterPressed));
    }

    /**
     * How the flag is drawn and published: a box that takes a check mark, or a switch whose knob
     * slides.
     *
     * <p>A 1.x minor release may add constants to this enum: a {@code switch} over it needs a
     * {@code default} branch.
     */
    public enum Variant { BOX, SWITCH }

    /**
     * The box the check-mark path below was authored against. The path is scaled by
     * {@code indicator / this}, which is exactly {@code 1.0f} wherever the indicator ramp
     * sits on 18, so those steps reproduce the hand-tuned mark bit for bit.
     */
    private static final float CHECK_PATH_BOX = 18;

    private final Variant variant;
    private I18nString text;
    /** The label read for its access letter: "&amp;Notify" shows "Notify", N being the letter. */
    private final AccessLetters.Held marked = new AccessLetters.Held();
    private boolean checked;
    private Consumer<Boolean> onChange;
    /** 0 = unchecked visual, 1 = checked visual; eased toward the state. */
    private final Transition progress =
            new Transition(this, 0).duration(Theme.of(this).animFade).easing(Easing.LINEAR);
    private final Transition hover =
            new Transition(this).duration(Theme.of(this).animHover).easing(Theme.of(this).animEasing);
    private final Transition focusFade =
            new Transition(this).duration(Theme.of(this).animFocus).easing(Theme.of(this).animEasing);
    /**
     * Reused each paint; the 3 points depend only on the corner the indicator was placed at and
     * the box it was drawn in, both of which are resolved by the pass that fills this.
     */
    private final Path2D checkPath = new Path2D();

    /** A check box ({@link Variant#BOX}) with a fixed label. */
    public Checkbox(String text) {
        this(Variant.BOX, text);
    }

    /** A check box ({@link Variant#BOX}) whose label follows the UI language. */
    public Checkbox(I18nString text) {
        this(Variant.BOX, text);
    }

    /** A toggle with a fixed label; see the {@link I18nString} constructor for localized text. */
    public Checkbox(Variant variant, String text) {
        this(variant, I18nString.literal(Objects.requireNonNull(text, "text")));
    }

    /** A checkbox whose label follows the UI language; see {@link I18nString}. */
    public Checkbox(Variant variant, I18nString text) {
        this.variant = variant;
        this.text = Objects.requireNonNull(text, "text");
        setFocusable(true);
        setCursor(Cursor.POINTER);
    }

    /**
     * The application's response to the user toggling the box: a click, Space, Enter or an
     * assistive technology's toggle. Never for {@link #setChecked} or {@link #toggle()}, which
     * are a caller's writes; to hear every flip whatever caused it, {@linkplain #observeChanges
     * watch} the checkbox instead.
     *
     * @param listener the handler, or {@code null} to clear the slot
     * @return this checkbox
     * @throws IllegalStateException if a handler is already registered
     */
    public Checkbox onChange(@Nullable Consumer<Boolean> listener) {
        Ui.checkUiThread();
        this.onChange = Checks.handlerSlot(onChange, listener, "Checkbox.onChange");
        return this;
    }

    @Override
    protected void handleUserChange(Change.Aspect aspect) {
        if (aspect == Change.Aspect.VALUE) {
            if (onChange != null) {
                onChange.accept(checked);
            }
            return;
        }
        super.handleUserChange(aspect);
    }

    /**
     * @return the caption beside the indicator, resolved in this widget's own language. The
     *         accessible tree takes this as the control's name, so a caption that is not
     *         reachable is a control a screen reader cannot announce.
     */
    public String text() {
        return shown().text();
    }

    /** The label in the language in effect, read for its access letter. */
    private limn.i18n.internal.AccessMarks.Parsed shown() {
        return marked.of(text.get());
    }

    private char accessLetter() {
        return shown().letter();
    }

    private limn.scene.Widget<?> accessLetterFocus() {
        return this;
    }

    /** Alt and the letter flip the box and bring the keyboard to it, as on Windows and Linux. */
    private void accessLetterPressed() {
        requestFocus(Change.Origin.USER); // the user's key moved it, and FOCUS says so
        toggleFromUser();
    }

    /**
     * @return the localizable string behind {@link #text()}. The "is it set here" reader, matching
     *         the pair {@link Button} and {@link Label} expose: a name has to be re-resolvable when
     *         the translation epoch or the subtree's language moves, and a private field with no
     *         getter cannot be.
     */
    public I18nString textSource() {
        return text;
    }

    /** @return how the toggle is drawn: a box with a check mark or a switch */
    public Variant variant() {
        return variant;
    }

    /** The current state. */
    public boolean isChecked() {
        return checked;
    }

    /**
     * Sets the state, animating the visual transition. Announces {@code VALUE}/{@code CODE} when
     * it moved, and reaches no handler.
     */
    public Checkbox setChecked(boolean newChecked) {
        Ui.checkUiThread();
        apply(newChecked, Change.Origin.CODE);
        return this;
    }

    /** The one seam every flip goes through; announces only when the state moved. */
    private void apply(boolean value, Change.Origin origin) {
        if (checked == value) {
            return;
        }
        checked = value;
        progress.to(checked ? 1 : 0); // eases (or snaps, when detached/headless)
        invalidate();
        notifyChange(Change.of(Change.Aspect.VALUE, origin));
    }

    /**
     * Flips the state: a {@code CODE} write spelled as a verb, exactly like {@link #setChecked},
     * so it announces {@code VALUE}/{@code CODE} and reaches no handler. It carries no enabled
     * guard for the same reason {@code setChecked} carries none: a write may move a disabled
     * widget's state and always could, and the entry point a gesture or an assistive technology
     * reaches is guarded already. UI thread only.
     */
    public void toggle() {
        Ui.checkUiThread();
        apply(!checked, Change.Origin.CODE);
    }

    /**
     * A menu row flipping the box as a click does, while it is enabled: what a tool bar's "More"
     * menu runs for a box the bar moved into it. Package-private, for {@link ToolBar}.
     */
    void toggleAsUser() {
        if (isEnabled()) {
            toggleFromUser();
        }
    }

    /** A gesture flipping the box: the click, the key and the reader's toggle all land here. */
    private void toggleFromUser() {
        apply(!checked, Change.Origin.USER);
    }

    float animationProgress() {
        return progress.value();
    }

    /** Test seam, like {@link #animationProgress()}: {@code baselineOffset()} is protected. */
    float textBaseline() {
        return baselineOffset();
    }

    /**
     * The painted indicator's width: the box, or the switch track. Deliberately <em>not</em>
     * {@code t.controlHeight()}: a checkbox row is the indicator, not a 32pt control box, so
     * it keeps its sub-24 row at every step.
     */
    private float indicatorWidth(SizeTokens t) {
        return variant == Variant.BOX ? t.indicator() : t.switchTrackW();
    }

    private float indicatorHeight(SizeTokens t) {
        return variant == Variant.BOX ? t.indicator() : t.switchTrackH();
    }

    /**
     * The label as one shaped line: the value the measure pass, the baseline and the paint all
     * ask, so the three cannot answer differently about how wide it is or where its band sits.
     *
     * <p>Shaped in the pass that asks rather than held in a field. The ruler memoizes shaping, so
     * the two or three questions one frame asks cost one shaping between them; a field would need
     * a key carrying the resolved direction, and would hold a zero-width line for the life of any
     * checkbox whose first shaping happened while it was detached from a scene &mdash; a row is
     * routinely measured before it is attached.
     *
     * @param t    the size row resolved for this pass, so two passes cannot shape in two fonts
     * @param base the fallback resolved for this pass; taken as a parameter rather than read here
     *             so that a paint which also reflects the geometry resolves the direction once.
     *             Two resolutions inside one pass could shape the label one way and place it the
     *             other, which is a label drawn over its own indicator.
     */
    private ShapedText labelLine(SizeTokens t) {
        return shapeText(shown().text(), t.body());
    }

    @Override
    protected Size onMeasure(Constraints constraints) {
        Theme theme = Theme.of(this);
        SizeTokens t = theme.tokensFor(this);
        // Sized from the line the paint will draw, so the column this row reserves and the ink
        // that lands in it are one number rather than two answers to the same question.
        TextMetrics metrics = labelLine(t).metrics();
        float width = indicatorWidth(t)
                + (shown().text().isEmpty() ? 0 : t.gapLabel() + metrics.width());
        float height = Math.max(indicatorHeight(t), metrics.lineHeight());
        return constraints.constrain(width, height);
    }

    @Override
    protected void onPaint(Canvas canvas) {
        Theme theme = Theme.of(this);
        SizeTokens t = theme.tokensFor(this);
        // Resolved once for the whole pass and handed down, as the reflection AND as the
        // shaper's fallback. Two resolutions that disagreed inside one paint would put the
        // indicator on one side and the label on top of it.
        ShapedText.Direction neutral = neutralBase();
        boolean rtl = neutral == ShapedText.Direction.RTL;
        float cy = (height() - indicatorHeight(t)) / 2;
        // Physical left edge of the indicator, which is the leading edge of the row: 0 reading
        // left to right, and the far side of the box reading right to left. Every x the two paint
        // helpers use is an offset from this, so mirroring the indicator is one translation of the
        // whole group rather than a reflection of the ink inside it.
        float left = rtl ? width() - indicatorWidth(t) : 0;
        if (variant == Variant.BOX) {
            paintBox(canvas, theme, t, left, cy);
        } else {
            paintSwitch(canvas, theme, t, left, cy, rtl);
        }
        if (!shown().text().isEmpty()) {
            // The row's own direction reaches the shaper as the NEUTRAL FALLBACK and never as an
            // imposition: a Latin label in a right-to-left form still reads left to right, because
            // a strong character outranks the fallback. What the fallback decides is the label
            // with no strong character of its own -- a count, a year, a bare number -- which is
            // the one case the string cannot answer and the surrounding interface can.
            ShapedText line = labelLine(t);
            TextMetrics metrics = line.metrics();
            Color ink = isEnabled() ? theme.text() : theme.disabledText();
            // The label starts where reading starts, one gap past the indicator. Reading right to
            // left that is its right edge, so the x a line is placed against -- always its LEFT
            // edge, in either direction -- is a whole label width further out. The width is this
            // line's own, which is the width onMeasure reserved for it.
            float labelX = rtl
                    ? left - t.gapLabel() - metrics.width()
                    : left + indicatorWidth(t) + t.gapLabel();
            float baseline = textRuler().centredBaseline(t.body(), height());
            canvas.drawText(line, labelX, baseline, ink);
            if (AccessLetters.shownIn(this)) {
                MenuInk.underlineMnemonic(canvas, line, shown().index(), labelX, baseline, ink);
            }
        }
        float focus = focusFade.value();
        if (focus > 0.001f) {
            // A border of the box grown by the gap and the ring, lying wholly outside a clear gap
            // of FOCUS_GAP_INDICATOR: concentric with the box, its corner too, and drawn by the
            // helper the box's own border is drawn by. A centred stroke 1.5pt out put both of the
            // ring's edges on half points, which the renderer moves onto its pixel grid by
            // rounding, the same way at both ends: the ring sat half a pixel off the box, wider on
            // one side than the other, at one density and at two.
            float reach = Strokes.FOCUS_GAP_INDICATOR + Strokes.FOCUS_RING_THIN;
            float corner = variant == Variant.BOX ? t.indicatorFocusRadius()
                    : indicatorHeight(t) / 2 + reach;
            canvas.drawRoundRectBorder(left - reach, cy - reach, indicatorWidth(t) + 2 * reach,
                    indicatorHeight(t) + 2 * reach, corner, Strokes.FOCUS_RING_THIN,
                    theme.focusRing().withAlpha(focus));
        }
    }

    /**
     * The focus ring is the only thing that paints outside the box, and it paints well outside:
     * a {@link Strokes#FOCUS_RING_THIN} pen beyond a clear gap of
     * {@link Strokes#FOCUS_GAP_INDICATOR}, its outer ink 3pt past the indicator. The indicator is flush with the widget's
     * leading edge, with its top and bottom at every step (the row <em>is</em> the indicator), and
     * with the trailing edge when there is no label, so that reach is outside {@code bounds} on all
     * four sides whichever way the row reads. {@link limn.scene.Scene} assumes only 1pt of AA
     * feather, so the fading ring left stale pixels under partial rendering even at a 1pt gap
     * (reach 1.75); the 1.5pt gap widens the gap to 1.5 and the reach with it. Locked, like both
     * quantities it is composed of.
     */
    @Override
    protected float paintOutset() {
        return Strokes.FOCUS_GAP_INDICATOR + Strokes.FOCUS_RING_THIN;
    }

    @Override
    protected float baselineOffset() {
        if (shown().text().isEmpty()) {
            return super.baselineOffset();
        }
        SizeTokens t = Theme.of(this).tokensFor(this);
        return textRuler().centredBaseline(t.body(), height());
    }

    /**
     * The classic box. {@code left} is the indicator's physical left edge, resolved once by the
     * caller; every x here is an offset from it, the check mark included.
     */
    private void paintBox(Canvas canvas, Theme theme, SizeTokens t, float left, float top) {
        float p = progress.value();
        float box = t.indicator();
        Color border = !isEnabled() ? theme.disabledFill()
                : p > 0 ? theme.primary()
                : theme.controlBorder().lerp(theme.primaryHover(), hover.value());
        // Fill fades in with the animation, under the border and no further than its centre
        // line; the border lies inside the box.
        if (p > 0) { // a fill at alpha 0 draws nothing, and building its colour allocated
            Color fill = (isEnabled() ? theme.primary() : theme.disabledFill()).withAlpha(p);
            canvas.fillRoundRectInsideBorder(left, top, box, box, t.indicatorRadius(),
                    Strokes.INDICATOR_BORDER, fill);
        }
        canvas.drawRoundRectBorder(left, top, box, box, t.indicatorRadius(),
                Strokes.INDICATOR_BORDER, border);
        if (p > 0.05f) {
            Color ink = (isEnabled() ? theme.onPrimary() : theme.disabledText()).withAlpha(p);
            // The mark's extent follows the box; its pen does not (Strokes.CHECK_MARK).
            float s = box / CHECK_PATH_BOX;
            checkPath.reset();
            // The tick rides with the box and is never reflected inside it: its short arm stays on
            // the same side of its long one in both directions, which is what every platform draws
            // and what makes this a translation rather than a mirror.
            checkPath.moveTo(left + 4 * s, top + 9.5f * s)
                    .lineTo(left + 7.5f * s, top + 13 * s)
                    .lineTo(left + 14 * s, top + 5.5f * s);
            canvas.drawPath(checkPath, Strokes.CHECK_MARK, ink);
        }
    }

    /**
     * The mobile-style switch. {@code left} is the track's physical left edge and {@code rtl} is
     * the direction the caller resolved, needed here for the one thing in this widget that is a
     * reflection rather than a translation: which end of the track OFF rests at.
     */
    private void paintSwitch(Canvas canvas, Theme theme, SizeTokens t, float left, float top,
                             boolean rtl) {
        float p = progress.value();
        float trackW = t.switchTrackW();
        float trackH = t.switchTrackH();
        Color off = isEnabled() ? theme.surfaceRaised() : theme.disabledFill();
        Color on = isEnabled() ? theme.primary() : theme.disabledFill();
        Color track = off.lerp(on, p);
        // The whole track, not only what the border surrounds: the border fades out as the
        // track fills with the accent, and an ON track has to be the full pill.
        canvas.fillRoundRect(left, top, trackW, trackH, trackH / 2, track);
        canvas.drawRoundRectBorder(left, top, trackW, trackH, trackH / 2, Strokes.BORDER,
                theme.controlBorder().withAlpha(1 - p));
        float inset = t.switchThumbInset();
        float thumbRadius = trackH / 2 - inset;
        // The thumb's travel is a horizontal value axis, so its low end is the leading one: OFF is
        // on the left reading left to right and on the right reading right to left. Only the two
        // ends know a direction; the eased walk between them does not.
        float offX = rtl ? trackW - inset - thumbRadius : inset + thumbRadius;
        float onX = rtl ? inset + thumbRadius : trackW - inset - thumbRadius;
        float thumbX = left + offX + (onX - offX) * p;
        // The OFF thumb must read against the OFF track: surfaceRaised (track) and
        // surface (the old thumb) are near-identical in dark palettes, so the thumb
        // rides on textMuted (a light neutral guaranteed to contrast with the track)
        // and brightens to onPrimary as it slides onto the accent track.
        Color thumb = isEnabled() ? theme.textMuted().lerp(theme.onPrimary(), p) : theme.disabledText();
        canvas.fillCircle(thumbX, top + trackH / 2, thumbRadius, thumb);
    }

    /**
     * What this toggle is to an assistive technology: one {@link Accessible.Role#CHECK_BOX} or
     * {@link Accessible.Role#SWITCH}, by variant, named by the caption it holds, carrying a
     * two-state toggle facet and offering {@link Accessible.Action#TOGGLE}, and nothing else.
     *
     * <p>The name is the held {@link I18nString} handed over by reference, never {@link #text()}:
     * the walk compares the reference, the locale and the translation epoch, so a hover or focus
     * fade that damages this row on every frame concludes that nothing moved without allocating.
     * It is handed over even when the caption is empty, because the walk names a nameless node
     * from its tooltip and describes a named one with it; a caption-less toggle with no tooltip
     * publishes an empty name, which is the application's to fix and not this widget's to invent.
     *
     * <p>The toggle facet reads the {@code checked} field and never the eased visual: the model
     * flips and the handler fires before the animation starts, so a reader asking mid-slide is
     * told what the application already knows. There is no third state, so the facet is on or off
     * and the checked bit follows it. The caption is not a child node: the indicator and its label
     * are one control, and a label node beside it would be announced twice. The box, the focus and
     * scroll-into-view verbs and the enabled, visible, showing, focusable and focused states are
     * the walk's; Space and Enter are the platform's own convention for a toggle, not an
     * accelerator, so no key binding is declared.
     *
     * @param a the node being described
     */
    @Override
    protected void onAccessibility(Accessibility a) {
        a.role(variant == Variant.BOX ? Accessible.Role.CHECK_BOX : Accessible.Role.SWITCH);
        a.name(shown().text(), marked.witness(), Accessible.NameFrom.CONTENT);
        a.accessKey(marked.binding());
        // The TOGGLE shape, written once (ADR 045 §3): the state as the facet, and the verb.
        ToggleAccessibility.describe(a, checked, true);
    }

    /**
     * Performs a toggle an assistive technology asked for, exactly as a click or a Space press
     * does: through the from-the-user seam, so the application's {@link #onChange} handler is
     * notified the same way, and never through {@link #setChecked} or {@link #toggle()}, which
     * are a caller's writes. Any other verb is refused, and so is a toggle while this widget is
     * disabled, because the answer here has to be truthful.
     *
     * <p>The state change that results is what a reader hears: the flip invalidates, the next
     * frame republishes, and the difference raises the checked-state event on this node. No
     * invocation event is raised for a toggle, on any platform.
     *
     * @param action what was asked
     * @param arg    ignored; a toggle carries none
     * @return whether the toggle ran
     */
    @Override
    protected boolean onAccessibilityAction(Accessible.Action action, Accessible.Argument arg) {
        return ToggleAccessibility.perform(toggleHost, action);
    }

    /** The box's mechanisms as the toggle shape drives them. */
    private final class ToggleHost implements ToggleAccessibility.Host {
        @Override
        public boolean canToggle() {
            return isEnabled();
        }

        @Override
        public void toggle() {
            toggleFromUser();
        }
    }

    private final ToggleHost toggleHost = new ToggleHost();

    @Override
    protected void onMouseEvent(MouseEvent event) {
        switch (event.type()) {
            case ENTER -> hover.to(1);
            case EXIT -> hover.to(0);
            case PRESS -> event.consume();
            case CLICK -> {
                if (event.button() == Keys.MOUSE_LEFT) {
                    event.consume();
                    toggleFromUser();
                }
            }
            default -> {
            }
        }
    }

    @Override
    protected void onKeyEvent(KeyEvent event) {
        if ((event.key() == Keys.SPACE || event.key() == Keys.ENTER)
                && event.isPressed() && !event.isRepeat()) {
            event.consume();
            toggleFromUser();
        }
    }

    @Override
    protected void onFocusGained() {
        focusFade.to(1);
    }

    @Override
    protected void onFocusLost() {
        focusFade.to(0);
    }
}
