package limn.components;

import limn.concurrent.Ui;

import limn.scene.Scene;
import limn.scene.SystemPreferences;
import limn.scene.Widget;

import limn.animation.Easing;
import limn.graphics.Color;
import limn.graphics.Font;
import limn.graphics.Fonts;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import java.util.function.Function;
import limn.internal.lang.Checks;
import org.jspecify.annotations.Nullable;

/**
 * Central design tokens: colors, corner radii, typography and spacing.
 * Components read <em>everything</em> from the theme: zero hardcoded colors
 * in widgets. Ships with a set of built-in palettes (see {@link #builtins()}):
 * {@link #light()}/{@link #dark()}, the project's own {@link #limn()} and
 * {@link #limnLight()}, plus
 * ones drawn from familiar editor palettes (Darkling, Draculite, Nordic,
 * Arch&nbsp;Dark, Onyx&nbsp;Dark, Monoko&nbsp;Pro, Grovebox&nbsp;Dark, Solaris light/dark,
 * Octo&nbsp;Light, High&nbsp;contrast).
 *
 * <p><b>Switching one is one call:</b> {@link #apply() theme.apply()}, which makes the palette
 * current and repaints every window, the colour each clears to included, and switches to the
 * palette's font once that font's faces are in memory. A widget reads the palette it paints with
 * through {@link #of(Widget)}, never through a field.
 *
 * <p><b>An application can build its own.</b> {@link #builder(String, boolean)} starts from
 * a working palette and {@link #toBuilder()} starts from this one, so a palette of your own
 * costs only the tones that make it yours; {@link Token} enumerates them so that
 * code treating them alike does not have to name all of them.
 *
 * <p>What a palette carries is <b>colour, plus one metric</b>: {@link #cornerScale}, how
 * round the corners are. Spacing and typography stay process-wide and identical in every
 * palette; see {@link #tokens} for why that boundary falls exactly where it does, and why
 * a radius is the one metric allowed across it. A palette also answers one number it does not
 * choose, {@link #focusRingReach}: how far the focus ring reaches past a control, which is what
 * every layout declares by default for the children it does not clip.
 */
public final class Theme {

    /**
     * The largest {@link #cornerScale} a palette may ask for. Past this every control in
     * the toolkit is already a pill (a radius beyond half the shorter side is capped when
     * it is drawn), so a higher number would change nothing and only look like it might.
     */
    public static final float MAX_CORNER_SCALE = 4;

    // ------------------------------------------------------------ identity
    /** Human-readable name, the label a theme picker shows. */
    private final String name;
    /** Whether this is a dark palette (lets callers group/pick a sensible default). */
    private final boolean dark;

    // ------------------------------------------------------------- palette
    private final Color background;
    private final Color surface;
    private final Color surfaceRaised;
    private final Color primary;
    private final Color primaryHover;
    private final Color primaryPressed;
    private final Color onPrimary;
    private final Color text;
    private final Color textMuted;
    private final Color outline;
    private final Color focusRing;
    private final Color disabledFill;
    private final Color disabledText;
    /**
     * The veil an in-scene modal dialog paints over everything beneath it, <b>alpha
     * included</b>: the one tone in a palette whose alpha carries meaning. It is painted
     * once, over the whole scene, and the card sits on top of it.
     *
     * <p>Between transparent and opaque, and neither end is usable: at alpha 0 nothing
     * behind the card dims and there is no sign the rest of the window has stopped
     * accepting input, and at alpha 1 the content behind the card is gone rather than
     * blocked. {@code ThemeContrastTest} holds every shipped palette between those.
     *
     * <p><b>A window blocked by a <em>native</em> modal is dimmed by the scene, not by
     * this.</b> That veil lives a layer below, where no palette can be seen at all, so
     * moving this tone does not move it and the two are only ever approximately alike.
     */
    private final Color scrim;

    // ------------------------------------------------------- semantic states
    /** Error / destructive (red). */
    private final Color danger;
    /** Success / valid (green). */
    private final Color success;
    /** Warning / caution (amber). */
    private final Color warning;
    /** Informational / neutral accent (blue). */
    private final Color info;

    // ----------------------------------------------------------------- shape
    /**
     * How round the corners are, as a multiplier on every radius in the size table: 0 for
     * square, 1 for the shipped ramp, above 1 for softer, and far enough above for a pill
     * (a radius past half the shorter side is capped when it is drawn).
     *
     * <p><b>The one metric a palette carries</b>, and it is here rather than in the size
     * table because it is the only one <em>nothing measures from</em>: not one
     * {@code onMeasure}, {@code onLayout}, {@code baselineOffset} or {@code paintOutset} in
     * this toolkit reads a radius, so a change of shape is a repaint exactly like a change
     * of colour. {@code ThemeShapeTest} asserts that, and it is what the whole design rests
     * on; see {@link #tokens}.
     */
    private final float cornerScale;

    // -------------------------------------------------------- preferred type
    /**
     * The typeface family this palette asks for, or {@link Font#DEFAULT_FAMILY}: the value it
     * carries when a palette expresses no preference, and the one every built-in carries.
     *
     * <p><b>A declaration, not a resolution.</b> Nothing here reads a font file or checks that
     * the family exists; a palette is a value and stays one. What acts on it is
     * {@link #applyFontFamily()}, which {@link #apply()} calls: it hands the name to
     * {@link Fonts#setDefaultFamilyWhenResident}, which reads the family's regular and bold
     * faces on a worker and switches the UI font once they are in memory. The fallback lives
     * behind that: a family the backend cannot resolve, including every family on a machine
     * that does not have it installed, is switched to all the same and renders in the toolkit's
     * embedded Roboto. Naming a font that only exists on the designer's laptop therefore
     * degrades to the shipped face rather than to tofu or to an exception.
     *
     * <p><b>Why this is a name and not a {@link Font} on the size rows.</b> Type is measured
     * from, and a palette switch relays out nothing; see {@link #tokens}. Baking the family
     * into the five rows would change every text measurement in every live window with no
     * relayout anywhere. {@code Font.DEFAULT_FAMILY} is resolved late, by the backend, and
     * {@code Fonts} already notifies its listeners so that scenes re-lay-out; routing a
     * palette's type preference through that mechanism is the only shape that does not need a
     * theme-change listener this repository does not have.
     */
    private final String fontFamily;

    // ---------------------------------------------------------- typography
    // Rebased: NOT constant variables (Font.of is a method call), so nothing was ever
    // inlined from them and rebasing costs no compatibility. It buys object identity
    // (assertSame(theme.body, theme.tokens(MEDIUM).body())) and collapses 13 palettes'
    // 13 distinct Font instances into one, so the backend's identity-keyed font memo
    // carries one entry for one logical face instead of 13.
    private final Font body = SizeTokens.MEDIUM.body();
    private final Font label = SizeTokens.MEDIUM.label();
    private final Font title = SizeTokens.MEDIUM.title();

    // ------------------------------------------------------------- spacing
    // JLS 4.12.4 constant variables: a final primitive with a constant initializer is a
    // constant variable even as an INSTANCE field, and JLS 13.1 resolves every reference to it
    // at compile time (verified with javap: theme.spacingLarge compiles to `ldc 20.0f` with the
    // receiver null-checked and popped). Rebasing these onto SizeTokens.MEDIUM would turn every
    // read into a getfield, so they stay literals ON PURPOSE. The static initializer at the foot
    // of this file checks them against SizeTokens.MEDIUM, so drift is impossible rather than
    // unlikely.
    //
    // Spacing is safe to inline where a radius was not: a constant cannot follow cornerScale, so
    // the three radius fields that used to sit here were silently the wrong number on any palette
    // with a shape of its own. They are gone; tokens(step).radiusSmall() and its two siblings
    // are the only way to read a radius, and they follow the scale.
    public final float spacingSmall = 6;
    public final float spacingMedium = 12;
    public final float spacingLarge = 20;

    // ----------------------------------------------------------- animation
    // Default timing for widget state transitions, in seconds. Shared across
    // themes; components feed these into Transition.duration(...).
    /** Default timing curve for state transitions. */
    public final Easing animEasing = Easing.EASE_OUT;
    /** Hover fade in/out (buttons, tabs, combo, rows). */
    public final double animHover = 0.12;
    /** Focus-ring fade in/out. */
    public final double animFocus = 0.14;
    /**
     * Generic show/hide and value fades: the progress bar, a chart's entry animation, and the
     * check and dot marks. Deliberately not the scrollbar, which declares its own four durations
     * because its reveal is asymmetric (it appears fast and leaves slowly, after a hold), and
     * no single token can say that.
     */
    public final double animFade = 0.18;
    /** Selected-tab indicator slide (TabbedPane). */
    public final double animTab = 0.22;
    /** An {@link Expander} opening and closing: its arrow turning and its content sliding out. */
    public final double animExpand = 0.2;
    /** Whole-window show/hide fade (native dialogs, popups, floating windows). */
    public final double animWindow = 0.16;

    /**
     * The five size rows this palette answers with, built once. At {@link #cornerScale} 1
     * this <em>is</em> the process-wide table, so identity (and the backend's font memo)
     * are exactly what they were before a palette could have a shape.
     */
    private final SizeTokens[] rows;

    /** The shadow of each {@link Elevation}, by its ordinal. */
    private final ElevationShadow[] elevation;

    private Theme(String name, boolean dark, float cornerScale, String fontFamily,
                  Color background, Color surface, Color surfaceRaised,
                  Color primary, Color primaryHover, Color primaryPressed, Color onPrimary,
                  Color text, Color textMuted, Color outline, Color focusRing,
                  Color disabledFill, Color disabledText, Color scrim,
                  Color danger, Color success, Color warning, Color info) {
        this.name = name;
        this.dark = dark;
        this.cornerScale = cornerScale;
        this.fontFamily = fontFamily;
        this.rows = SizeTokens.tableWithCornerScale(cornerScale);
        this.background = background;
        this.surface = surface;
        this.surfaceRaised = surfaceRaised;
        this.primary = primary;
        this.primaryHover = primaryHover;
        this.primaryPressed = primaryPressed;
        this.onPrimary = onPrimary;
        this.text = text;
        this.textMuted = textMuted;
        this.outline = outline;
        this.focusRing = focusRing;
        this.disabledFill = disabledFill;
        this.disabledText = disabledText;
        this.scrim = scrim;
        this.danger = danger;
        this.success = success;
        this.warning = warning;
        this.info = info;
        this.elevation = defaultElevation(dark);
    }

    /** The same palette with other shadows: what a builder that was given some ends with. */
    private Theme(Theme base, ElevationShadow[] elevation) {
        this.name = base.name;
        this.dark = base.dark;
        this.cornerScale = base.cornerScale;
        this.fontFamily = base.fontFamily;
        this.rows = base.rows;
        this.background = base.background;
        this.surface = base.surface;
        this.surfaceRaised = base.surfaceRaised;
        this.primary = base.primary;
        this.primaryHover = base.primaryHover;
        this.primaryPressed = base.primaryPressed;
        this.onPrimary = base.onPrimary;
        this.text = base.text;
        this.textMuted = base.textMuted;
        this.outline = base.outline;
        this.focusRing = base.focusRing;
        this.disabledFill = base.disabledFill;
        this.disabledText = base.disabledText;
        this.scrim = base.scrim;
        this.danger = base.danger;
        this.success = base.success;
        this.warning = base.warning;
        this.info = base.info;
        this.elevation = elevation.clone();
    }

    /**
     * The shadows a palette has when it names none, by level: tight and faint for a raised
     * surface, wider for one that covers, widest for a dialog. Twice as dark in a dark palette,
     * where a shadow has little to darken and the surface's lighter tone does most of the work.
     */
    private static ElevationShadow[] defaultElevation(boolean dark) {
        float key = dark ? 0.28f : 0.14f;
        float ambient = dark ? 0.14f : 0.12f;
        return new ElevationShadow[] {
                ElevationShadow.NONE,
                new ElevationShadow(1, 2, key, 2, ambient),
                new ElevationShadow(8, 16, key, 2, ambient),
                new ElevationShadow(14, 28, dark ? 0.28f : 0.24f, 8, 0.20f),
        };
    }

    /**
     * The shadow this palette gives a surface lifted to a level.
     *
     * @param level the level
     * @return its shadow; {@link ElevationShadow#NONE} for {@link Elevation#FLAT}
     */
    public ElevationShadow elevation(Elevation level) {
        return elevation[Objects.requireNonNull(level, "level").ordinal()];
    }

    /**
     * Draws the shadow of a surface lifted to a level, under where the surface will be painted:
     * call it before the surface's own fill. A widget that does adds
     * {@code elevation(level).reach()} to its {@code paintOutset()}, so a repaint covers what the
     * shadow touches.
     *
     * @param canvas the canvas
     * @param shape  the surface's outline
     * @param level  how far it is lifted
     */
    public void drawElevation(limn.graphics.Canvas canvas, limn.graphics.RoundRect shape, Elevation level) {
        if (contrast) {
            return; // a contrast palette lifts nothing by a shadow: its surfaces have edges
        }
        for (limn.graphics.Shadow layer : elevation(level).layers()) {
            canvas.drawShadow(shape, layer);
        }
    }

    // Default semantic state colors, by mode: readable on any light/dark surface.
    // (Per-theme fidelity can override, but these generic tones fit every palette.)
    private static final Color DANGER_D = Color.rgb(0xF7768E);
    private static final Color DANGER_L = Color.rgb(0xC62828);
    private static final Color SUCCESS_D = Color.rgb(0x9ECE6A);
    private static final Color SUCCESS_L = Color.rgb(0x2E7D32);
    private static final Color WARNING_D = Color.rgb(0xE0AF68);
    private static final Color WARNING_L = Color.rgb(0xB26A00);
    private static final Color INFO_D = Color.rgb(0x7AA2F7);
    private static final Color INFO_L = Color.rgb(0x1565C0);

    /**
     * The veil of every palette that does not spell out its own. Black rather than tinted,
     * because a veil is meant to say "not this part" and a hue says something else as well;
     * and 140/255 rather than a round 0.55 because a palette is written down in eight bits
     * per channel, so a tone off that grid could not be saved and read back unchanged.
     */
    private static final Color SCRIM_DEFAULT = Color.rgba(0x000000, 140 / 255f);

    /**
     * Builds a theme from its core tones, deriving the hover/pressed accent, the disabled
     * pair and the semantic four, so each palette only spells out what makes it distinct.
     * All args are 0xRRGGBB.
     *
     * <p>Routed through {@link Builder} rather than through the constructor, so the
     * derivations an application reaches for are the same expressions the eleven palettes
     * below were built from. A change to one is a visible change to all of them.
     */
    private static Builder make(String name, boolean dark,
                                int background, int surface, int surfaceRaised,
                                int primary, int onPrimary,
                                int text, int textMuted, int outline, int focusRing) {
        return builder(name, dark)
                .background(Color.rgb(background))
                .surface(Color.rgb(surface))
                .surfaceRaised(Color.rgb(surfaceRaised))
                .primary(Color.rgb(primary))
                .onPrimary(Color.rgb(onPrimary))
                .text(Color.rgb(text))
                .textMuted(Color.rgb(textMuted))
                .outline(Color.rgb(outline))
                .focusRing(Color.rgb(focusRing))
                .deriveAccentStates()
                .deriveDisabled()
                .deriveSemanticStates();
    }

    // ---- the two originals keep their exact, hand-tuned accent ramp ----------
    private static final Theme LIGHT = new Theme("Light", false, 1f, Font.DEFAULT_FAMILY,
            Color.rgb(0xEEF0F4), Color.rgb(0xFFFFFF), Color.rgb(0xEDF0F6),
            Color.rgb(0x2960CE), Color.rgb(0x4373D4), Color.rgb(0x214DA5), Color.WHITE,
            Color.rgb(0x1B2333), Color.rgb(0x5B6675), Color.rgb(0xB0B8C4), Color.rgb(0x173675),
            Color.rgb(0xDDE2EA), Color.rgb(0x9AA3B0), SCRIM_DEFAULT,
            DANGER_L, Color.rgb(0x2E7C32), Color.rgb(0x9F5E00), INFO_L);

    private static final Theme DARK = new Theme("Dark", true, 1f, Font.DEFAULT_FAMILY,
            Color.rgb(0x14181F), Color.rgb(0x1D242F), Color.rgb(0x27303D),
            Color.rgb(0x4C8DFF), Color.rgb(0x6BA1FF), Color.rgb(0x4F7CCA), Color.rgb(0x0B1220),
            Color.rgb(0xE8ECF2), Color.rgb(0x8D97A8), Color.rgb(0x495361), Color.rgb(0xB2CEFF),
            Color.rgb(0x232A35), Color.rgb(0x5C6674), SCRIM_DEFAULT,
            DANGER_D, SUCCESS_D, WARNING_D, INFO_D);

    // ---- the project's own palette -------------------------------------------
    // Every tone was solved for a target contrast ratio against the tone beneath it
    // rather than picked by eye, and ThemeContrastTest asserts each of those targets.
    // Two of them are counter-intuitive enough to state, because both were reached by
    // trying the obvious thing first and watching it fail:
    //
    //  * The accent is light (a vivid violet) and carries DARK label ink, not white.
    //    A violet deep enough for white ink cannot also clear 4.5:1 against a canvas
    //    this dark, so the light-accent/dark-ink pairing is the only one that works
    //    here; do not "fix" onPrimary to white.
    //  * That leaves the accent almost no room to darken, so this palette spells out
    //    its own hover/pressed ramp instead of calling make(). make() darkens pressed
    //    20% toward black, which drops the dark label under 4.5:1; pressing the button
    //    would make its own text harder to read. Moving LIMN onto make() reintroduces
    //    exactly that, and the test will say so.
    private static final Theme LIMN = new Theme("Limn", true, 1f, Font.DEFAULT_FAMILY,
            Color.rgb(0x120D19), Color.rgb(0x362C45), Color.rgb(0x483D59),
            Color.rgb(0xAF7AFF), Color.rgb(0xC8A3FF), Color.rgb(0x9752FF), Color.rgb(0x0C0616),
            Color.rgb(0xF5F1FB), Color.rgb(0xB8ADC8), Color.rgb(0x695783), Color.rgb(0xE0CCFF),
            Color.rgb(0x2D2539), Color.rgb(0x78747F), SCRIM_DEFAULT,
            // danger and info are lifted off the shared dark tones: those two clear 4.5:1
            // on the canvas and on surface, but not on surfaceRaised, which is where the
            // popovers and dialogs that carry error text actually sit.
            Color.rgb(0xF990A3), SUCCESS_D, WARNING_D, Color.rgb(0x8BAEF8));

    // The light companion, solved the same way and mirrored where mirroring works. Three
    // places where the mirror is not literal, all of them load-bearing:
    //
    //  * The ink flips. Here the accent is deep and its label is WHITE, so the state that
    //    binds is hover (which lightens) rather than pressed (which darkens): the exact
    //    opposite of LIMN, and the reason both palettes assert the whole ramp instead of
    //    just the resting accent.
    //  * The focus ring goes DARKER than the accent, not lighter. A ring lighter than a deep
    //    accent cannot also clear 3:1 against a near-white card; that constraint has no
    //    solution, so the ring is nearly black.
    //  * Elevation is expressed in L*, not in contrast ratio. A 1.46:1 step (what LIMN uses
    //    between its canvas and its cards) is unreachable from a light canvas at all: it
    //    would need a luminance above 1.0. The steps here are perceptual and deliberately
    //    smaller than a strict mirror, which would land the card in mid-lavender and stop it
    //    reading as a card.
    //
    // The canvas is pure white, which fixes the two surfaces above it: L* 100 leaves a card
    // no more than L* 95 and a popover no more than L* 89 if each is to lift off the one
    // below by the 5 L* the suite asserts. Tinting them violet rather than grey is what keeps
    // the elevation from reading as dirt.
    private static final Theme LIMN_LIGHT = new Theme("Limn Light", false, 1f, Font.DEFAULT_FAMILY,
            Color.WHITE, Color.rgb(0xF1ECFD), Color.rgb(0xE2D8FA),
            Color.rgb(0x6D00E0), Color.rgb(0x7F16F5), Color.rgb(0x5600B0), Color.WHITE,
            Color.rgb(0x170A2E), Color.rgb(0x4F3A78), Color.rgb(0xAC97D9), Color.rgb(0x26005C),
            Color.rgb(0xF0ECF8), Color.rgb(0x9A8FB0), SCRIM_DEFAULT,
            // Deepened off the shared light tones for the same reason LIMN lifts two of the
            // dark ones: they clear 4.5:1 on the canvas but not on surfaceRaised, which in a
            // light palette is the darkest surface and the one dialogs sit on.
            Color.rgb(0xAB0019), Color.rgb(0x0F6530), Color.rgb(0x875000), Color.rgb(0x135CB0));

    // ---- FlatLaf / IntelliJ-inspired palettes (name,dark, bg,surface,raised,
    //      primary,onPrimary, text,textMuted,outline,focusRing) ----------------
    private static final Theme DARCULA = make("Darkling", true,
            0x2B2B2B, 0x3C3F41, 0x4D5153, 0x8AA1CB, 0x000000, 0xFFFFFF, 0xC4C4C4, 0x6A6C6D, 0xD9E2F0)
            .danger(Color.rgb(0xFAB0BD))
            .success(Color.rgb(0xA5D174))
            .warning(Color.rgb(0xE6BD83))
            .info(Color.rgb(0xAAC4FA)).build();
    private static final Theme DRACULA = make("Draculite", true,
            0x282A36, 0x343746, 0x44475A, 0xBD93F9, 0x000000, 0xF8F8F2, 0xADB6D0, 0x616474, 0xEFE6FE)
            .danger(Color.rgb(0xF99CAD))
            .info(Color.rgb(0x96B6F9)).build();
    private static final Theme NORD = make("Nordic", true,
            0x2E3440, 0x3B4252, 0x475061, 0x88C0D0, 0x000000, 0xFEFFFF, 0xBBC2CE, 0x677080, 0xFFFFFF)
            .danger(Color.rgb(0xFAACBA))
            .success(Color.rgb(0xA1CF6E))
            .warning(Color.rgb(0xE4BB7E))
            .info(Color.rgb(0xA7C1FA)).build();
    private static final Theme ARC_DARK = make("Arch Dark", true,
            0x2B2E37, 0x383C4A, 0x444955, 0x5898E3, 0x000000, 0xF3F5F7, 0xB4B8BC, 0x656A74, 0xBCD6F4)
            .danger(Color.rgb(0xF99EAF))
            .info(Color.rgb(0x99B7F9)).build();
    private static final Theme ONE_DARK = make("Onyx Dark", true,
            0x282C34, 0x353943, 0x424854, 0x61AFEF, 0x000000, 0xEEF0F2, 0xB2B6BC, 0x616670, 0xDEEFFC)
            .danger(Color.rgb(0xF99BAC))
            .info(Color.rgb(0x96B6F9)).build();
    private static final Theme MONOKAI_PRO = make("Monoko Pro", true,
            0x2D2A2E, 0x39363A, 0x464346, 0xFFD866, 0x2D2A2E, 0xFCFCFA, 0xB0B0B0, 0x656365, 0xB59948)
            .danger(Color.rgb(0xF992A5))
            .info(Color.rgb(0x8DB0F8)).build();
    private static final Theme GRUVBOX_DARK = make("Grovebox Dark", true,
            0x282828, 0x363433, 0x44403E, 0xFE8019, 0x000000, 0xF2E8CD, 0xB5AAA0, 0x66605C, 0xFDE3A5)
            .danger(Color.rgb(0xF88CA0))
            .info(Color.rgb(0x88ABF8)).build();
    private static final Theme SOLARIZED_LIGHT = make("Solaris Light", false,
            0xFDF6E3, 0xE9E3D1, 0xDAD3C0, 0x1D6AA1, 0xFFFFFF, 0x293336, 0x555D5D, 0xA7A193, 0x113B5B)
            .danger(Color.rgb(0xB02424))
            .success(Color.rgb(0x26682A))
            .warning(Color.rgb(0x854F00))
            .info(Color.rgb(0x135BAC)).build();
    private static final Theme SOLARIZED_DARK = make("Solaris Dark", true,
            0x002B36, 0x0C3A46, 0x0D4A5A, 0x3D98D7, 0x000000, 0xE5E9E9, 0xA5B2B7, 0x366976, 0xA5D8D3)
            .danger(Color.rgb(0xF992A5))
            .info(Color.rgb(0x8DB0F8)).build();
    private static final Theme GITHUB_LIGHT = make("Octo Light", false,
            0xFFFFFF, 0xECEEF0, 0xDCE0E4, 0x0963CE, 0xFFFFFF, 0x1F2328, 0x5D646D, 0xA5AAB0, 0x053876)
            .danger(Color.rgb(0xBE2626))
            .success(Color.rgb(0x2A712D))
            .warning(Color.rgb(0x905500))
            .info(Color.rgb(0x1462BB)).build();
    // The heavier veil is not decoration. This canvas is already black, so darkening it
    // does nothing at all; what the scrim actually dims here is the white text on it, and
    // the shared 55% leaves that text bright enough to keep competing with the card.
    private static final Theme HIGH_CONTRAST = make("High Contrast", true,
            0x000000, 0x121212, 0x1F1F1F, 0xFFD500, 0x000000, 0xFFFFFF, 0xD0D0D0, 0x8C8C8C, 0x21A5D2)
            .scrim(Color.rgba(0x000000, 204 / 255f)).build();

    private static final List<Theme> BUILTINS = List.of(
            LIGHT, DARK, LIMN, LIMN_LIGHT, DARCULA, DRACULA, NORD, ARC_DARK, ONE_DARK, MONOKAI_PRO,
            GRUVBOX_DARK, SOLARIZED_LIGHT, SOLARIZED_DARK, GITHUB_LIGHT, HIGH_CONTRAST);

    private static volatile Theme current = DARK;

    /**
     * Listeners notified when the palette changes. No scene is one of them: scenes hear the
     * change through {@code SceneBackground} (see {@link #setCurrent}). Mirrors
     * {@link Fonts#observeChanges}.
     */
    private static final limn.concurrent.internal.ChangeListeners LISTENERS = new limn.concurrent.internal.ChangeListeners();

    /** The built-in light palette. */
    public static Theme light() {
        return LIGHT;
    }

    /** The built-in dark palette. */
    public static Theme dark() {
        return DARK;
    }

    /**
     * The project's own palette: a deep violet canvas with a vivid violet accent, tuned so
     * that body text, muted text, the accent's own label and the focus ring each clear
     * WCAG&nbsp;AA on the surface they land on.
     */
    public static Theme limn() {
        return LIMN;
    }

    /** The light companion to {@link #limn()}, held to the same contrast targets. */
    public static Theme limnLight() {
        return LIMN_LIGHT;
    }

    /**
     * The name a picker shows, in the UI language; {@link #name} stays the
     * identifier. Only the descriptive palettes translate ({@code Light},
     * {@code Dark}, {@code High Contrast}); the rest are the names of the palettes
     * they came from and read the same everywhere.
     */
    public limn.i18n.I18nString displayName() {
        return ThemeStrings.of(this);
    }

    /** Every palette that ships with the toolkit, in presentation order. */
    public static List<Theme> builtins() {
        return BUILTINS;
    }

    /** @return the process-wide active theme */
    public static Theme current() {
        return current;
    }

    /**
     * The palette {@code widget} paints with: the one resolver every component reads its colours
     * through. A widget answers the process-wide {@link #current()}, except a widget printed in a
     * {@code limn.print.Document}, which answers the document's palette; the point of asking
     * through the widget is that a palette per subtree can be added behind this call, as the
     * locale, the direction and the control size already resolve per subtree, without any
     * component changing. A static on this class rather than a method on
     * {@code Widget}, because {@code limn.scene} names no {@code limn.components} type.
     *
     * <p><b>While the system asks for more contrast</b> ({@link SystemPreferences#increaseContrast()}),
     * a widget on screen answers the contrast palette of {@link #current()} instead: the user's
     * own colours where the platform gives a palette (a Windows contrast theme), and otherwise
     * {@code current()} strengthened, with text at 7:1 and every edge, ring and accent at 4.5:1 on
     * its surfaces. {@link #current()} is unchanged, and {@link #followSystemContrast(boolean)}
     * refuses it. A printed page keeps its document's palette. Whoever reads colours out of this
     * palette to keep them hears the contrast palette come, go or change through
     * {@link #observeChanges}, as it hears a switch of {@code current()}.
     *
     * @param widget the widget about to paint
     * @return the palette it paints with
     */
    public static Theme of(Widget<?> widget) {
        Objects.requireNonNull(widget, "widget");
        limn.scene.Scene scene = widget.scene();
        if (scene != null && limn.scene.internal.SceneAccess.printPalette(scene) instanceof Theme paper) {
            // A printed page's scene paints with the document's palette.
            return paper;
        }
        return followSystemContrast ? forSystemContrast(current) : current;
    }

    // ------------------------------------------------------------- the system's contrast

    /** Whether {@link #of} follows the system's request for more contrast; see there. */
    private static volatile boolean followSystemContrast = true;

    /**
     * Whether the palette every widget paints with follows the system's request for more
     * contrast: {@code true} unless an application said otherwise. With {@code false} an
     * application keeps its palette while the user has asked for more contrast, which leaves it
     * to bring its own contrast mode: following the platform's colour and contrast settings is
     * what EN 301 549 clause 11.7 asks of software. Every window repaints, and the
     * {@link #observeChanges} listeners are told. UI thread.
     *
     * @param follow whether to follow
     */
    public static void followSystemContrast(boolean follow) {
        limn.concurrent.Ui.checkUiThread();
        if (followSystemContrast == follow) {
            return;
        }
        followSystemContrast = follow;
        limn.scene.internal.SceneBackground.changed();
        contrastTold = contrastInForce();
        LISTENERS.fire();
    }

    /**
     * What makes {@link #of} lay a contrast palette over {@link #current()}: whether it does, and
     * the system's colours it is made of, {@code null} for the strengthened copy.
     */
    private record ContrastInForce(boolean laid, SystemPreferences.@Nullable ContrastColors colours) {
        static final ContrastInForce NONE = new ContrastInForce(false, null);
    }

    /** @return what {@link #of} lays over {@link #current()} now */
    private static ContrastInForce contrastInForce() {
        SystemPreferences preferences = SystemPreferences.current();
        return followSystemContrast && preferences.increaseContrast() && !current.contrast
                ? new ContrastInForce(true, preferences.contrastColors()) : ContrastInForce.NONE;
    }

    /**
     * What {@link #of} laid over {@link #current()} when the listeners were last told, read
     * against the system's next report; {@code null} until the first listener subscribes. UI thread.
     */
    private static @Nullable ContrastInForce contrastTold;

    /** The watch on the system's preferences, made with the first listener; held for the process. */
    private static limn.concurrent.@Nullable Subscription contrastWatch;

    /**
     * Has the system's reports reach the listeners, once the first one subscribes: a report that
     * changes what {@link #of} lays over {@link #current()} (the request for more contrast turned
     * on or off, a Windows contrast theme's colours changed while it is followed) tells them once;
     * one that leaves it as it was (the appearance, less motion, a request refused or made of a
     * palette that is already a contrast one) tells them nothing. Made here rather than as the
     * class loads, since a palette may be made, and this class loaded, on a worker, where
     * subscribing would throw.
     */
    private static void watchSystemContrast() {
        if (contrastWatch != null) {
            return;
        }
        contrastTold = contrastInForce();
        contrastWatch = SystemPreferences.observeChanges(() -> {
            ContrastInForce now = contrastInForce();
            if (!now.equals(contrastTold)) {
                contrastTold = now;
                LISTENERS.fire();
            }
        });
    }

    /** @return whether the palette follows the system's request for more contrast */
    public static boolean followsSystemContrast() {
        return followSystemContrast;
    }

    /**
     * Whether this is a contrast palette: one made for a user who asked the system for more
     * contrast, or the shipped High Contrast. A component draws a few things otherwise in one: no
     * shadow, every control with its edge, an opaque backdrop.
     *
     * @return whether it is
     */
    public boolean contrast() {
        return contrast;
    }

    /**
     * Set once, before the palette is handed out: by {@link #asContrast} and for the shipped High
     * Contrast. Not part of {@link #equals}: a palette read back from a file is the same palette.
     */
    private boolean contrast;

    /** The last contrast palette made, for the base and the system colours it was made from. */
    private record ContrastMade(Theme base, SystemPreferences.@Nullable ContrastColors colours, Theme palette) {
    }

    private static volatile @Nullable ContrastMade contrastMade;

    /** {@code base}, or its contrast palette while the system asks for more contrast. Allocates nothing once made. */
    private static Theme forSystemContrast(Theme base) {
        SystemPreferences preferences = SystemPreferences.current();
        if (!preferences.increaseContrast() || base.contrast) {
            return base;
        }
        SystemPreferences.ContrastColors colours = preferences.contrastColors();
        ContrastMade made = contrastMade;
        if (made != null && made.base == base && Objects.equals(made.colours, colours)) {
            return made.palette;
        }
        Theme palette = colours != null ? fromSystemColours(base, colours) : strengthened(base);
        contrastMade = new ContrastMade(base, colours, palette);
        return palette;
    }

    /**
     * The palette made of the user's own colours: every surface the window's colour, all text and
     * every edge the window's text, the selection and the accent the highlight pair, links and the
     * focus ring the link colour, anything disabled the disabled colour. The semantic tones take
     * the text colour, since the palette has none: their meaning comes from their icon or word.
     * Used as given: the user chose these, and every pair clears what it needs in the themes
     * Windows ships.
     */
    static Theme fromSystemColours(Theme base, SystemPreferences.ContrastColors c) {
        boolean dark = c.window().relativeLuminance() < 0.18;
        Theme made = new Builder(dark ? DARK : LIGHT)
                .name(base.name + " (system contrast)").dark(dark)
                .cornerScale(base.cornerScale).fontFamily(base.fontFamily)
                .background(c.window()).surface(c.window()).surfaceRaised(c.window())
                .text(c.windowText()).textMuted(c.windowText()).outline(c.windowText())
                .focusRing(c.link())
                .primary(c.highlight()).primaryHover(c.highlight()).primaryPressed(c.highlight())
                .onPrimary(c.highlightText())
                .disabledFill(c.window()).disabledText(c.disabledText())
                .danger(c.windowText()).success(c.windowText()).warning(c.windowText()).info(c.windowText())
                .scrim(Color.rgba(dark ? 0x000000 : 0xFFFFFF, 204 / 255f))
                .build();
        return asContrast(made);
    }

    /**
     * {@code base} strengthened, as macOS and GNOME strengthen their own widgets when more
     * contrast is asked for: the same light or dark and the same accent, text and muted text moved
     * toward black or white until 7:1 on every surface, and the outline, the focus ring, the accent
     * and the semantic tones moved toward that text until 4.5:1, an accent fill's text taking
     * whichever of the canvas or the text reads better on it.
     */
    static Theme strengthened(Theme base) {
        Color[] grounds = {base.background, base.surface, base.surfaceRaised};
        Color text = readableToward(base.text, base.dark ? Color.WHITE : Color.BLACK, 7.0, grounds);
        Color primary = readableToward(base.primary, text, TEXT_CONTRAST, grounds);
        Color onPrimary = Color.contrastRatio(base.onPrimary, primary) >= Color.contrastRatio(base.background, primary)
                ? base.onPrimary : base.background;
        Theme made = base.toBuilder()
                .name(base.name + " (more contrast)")
                .text(text).textMuted(text)
                .outline(readableToward(base.outline, text, TEXT_CONTRAST, grounds))
                .focusRing(readableToward(base.focusRing, text, TEXT_CONTRAST, grounds))
                .primary(primary).onPrimary(onPrimary).deriveAccentStates()
                .danger(readableToward(base.danger, text, TEXT_CONTRAST, grounds))
                .success(readableToward(base.success, text, TEXT_CONTRAST, grounds))
                .warning(readableToward(base.warning, text, TEXT_CONTRAST, grounds))
                .info(readableToward(base.info, text, TEXT_CONTRAST, grounds))
                .build();
        return asContrast(made);
    }

    private static Theme asContrast(Theme palette) {
        palette.contrast = true;
        return palette;
    }

    /**
     * Switches to this palette and shows it: makes it current at once, which repaints every
     * window ({@link #setCurrent}), and switches the UI font to its {@link #fontFamily} once that
     * family's faces are in memory ({@link #applyFontFamily}). The call a theme picker or a
     * settings screen makes, and the one to make before the first window opens, so that the
     * first frame is already in this palette's colours. UI thread.
     *
     * <p><b>The colours now, the font once it is resident.</b> A palette is a repaint and never
     * a re-measure, so its colours are in force from the next frame. Its font is a relayout, and
     * a family the operating system supplies may first need its regular and bold faces read from
     * disk, tens of megabytes for a CJK face. That read happens on a worker and the switch is made
     * on the UI thread when it lands, so no frame of a theme picker reads a font file; until then
     * text stays in the family it was in. A family that needs no read, the toolkit's own face
     * (which every built-in palette names) or one whose faces are already in memory, switches on
     * the UI thread's next turn, which for a call made from an input handler comes before the
     * next frame is drawn. A palette whose family is already the default switches nothing and
     * lays nothing out again.
     *
     * <p><b>The later choice wins.</b> A font switch this call is still waiting to make is
     * overtaken by the next {@code apply} or {@link #applyFontFamily}, and by
     * {@link Fonts#setDefaultFamily} or {@link Fonts#setDefaultFamilyWhenResident}, and then
     * switches nothing, so a picker stepped through palettes ends on the last one's font and a
     * family never lands after the user has moved on, including when the later palette names the
     * toolkit's own face.
     *
     * <p><b>When the font has to be in force as the call returns</b>, as for a capture or a test
     * that draws next, or an application whose first frame must already be in the palette's
     * font, follow this with {@code Fonts.setDefaultFamily(theme.fontFamily())}: it switches at
     * once and overtakes the switch this call is waiting to make, and the faces are then read on
     * the UI thread by the first measure that needs them. Waiting on the returned stage before
     * drawing works too, where the UI thread is free to run until it completes.
     *
     * <p>With a runtime and no backend, as under a headless test's, nothing can be read and the
     * font switches on the runtime's next turn: a test that measures in the palette's font drains
     * the runtime first, or switches synchronously as above. Without a runtime this throws, as
     * the palette switch always has.
     *
     * <p>Every scene whose application chose no background with {@link Scene#setBackground}
     * clears to this palette's {@link #background()} from its next frame on, in every window,
     * those opened later included. One that chose a colour keeps it: a scene that clears to
     * transparent does so to let the desktop through, which is not a palette's decision to
     * overrule.
     *
     * <pre>{@code Theme.limnLight().apply();}</pre>
     *
     * @return the stage {@link Fonts#setDefaultFamilyWhenResident} answers: completed on the UI
     *         thread, on a later turn and never inside this call, with {@code true} once this
     *         palette's family is the default family, or {@code false} when a later choice
     *         overtook it; it does not complete if the backend shuts down first. The palette has
     *         switched before the call returns, whatever the stage answers
     * @throws IllegalStateException off the UI thread, or when no {@code UiRuntime} is installed
     */
    public CompletionStage<Boolean> apply() {
        Ui.checkUiThread();
        setCurrent(this);
        return applyFontFamily();
    }

    /** @return this palette's {@code name} */
    public String name() {
        return name;
    }

    /** @return whether this is a dark palette */
    public boolean isDark() {
        return dark;
    }

    /** @return this palette's {@code background} */
    public Color background() {
        return background;
    }

    /** @return this palette's {@code surface} */
    public Color surface() {
        return surface;
    }

    /** @return this palette's {@code surfaceRaised} */
    public Color surfaceRaised() {
        return surfaceRaised;
    }

    /**
     * The empty part of a track (a slider's rail, a progress bar's groove): the text's ink, faint.
     * Not a surface tone: a track sits on whatever surface holds it, and in a light palette the
     * raised surface is the canvas's own tone, so a rail painted with it vanished on a page.
     */
    Color track() {
        Color made = track;
        if (made == null) {
            // Made once: a slider paints this every frame, and a frame of a form allocates
            // almost nothing (FullFrameAllocationTest). A race makes the same value twice.
            made = text.withAlpha(0.14f);
            track = made;
        }
        return made;
    }

    /** {@link #track()}, made on first use. */
    private Color track;

    /** @return this palette's {@code primary} */
    public Color primary() {
        return primary;
    }

    /**
     * The accent as body-size text: {@link #primary()} where it already reads as text on every
     * surface, and otherwise primary moved toward {@link #text()} in steps of one hundredth only
     * until it clears 4.5:1 on {@link #background()}, {@link #surface()} and
     * {@link #surfaceRaised()}. Derived, not a token of the theme file, so a palette of your own
     * gets it without a key to set, and a primary that passes is returned as it is.
     *
     * <p>It is the colour a {@linkplain Button.Style#TERTIARY tertiary} button writes its caption
     * in and {@link Tone#ACCENT} draws text in. A fill keeps {@link #primary()}: the bar there is
     * 3:1 for a filled shape, which primary is solved for, and text on a fill is
     * {@link #onPrimary()}. Moving toward the text colour keeps the accent's hue and gives up some
     * of its saturation: lighter in a dark palette and darker in a light one.
     *
     * @return the accent, adjusted only as far as text needs
     */
    public Color primaryText() {
        Color made = primaryText;
        if (made == null) {
            // Made once per palette, for the reason track() is: a frame of text in the accent
            // must not allocate. A race makes the same value twice.
            made = readableToward(primary, text, TEXT_CONTRAST, background, surface, surfaceRaised);
            primaryText = made;
        }
        return made;
    }

    /** {@link #primaryText()}, made on first use. */
    private Color primaryText;

    /** Body text's bar, WCAG 2.1's 4.5:1, which {@link #primaryText()} is moved until it clears. */
    private static final double TEXT_CONTRAST = 4.5;

    /** Non-text contrast, WCAG 2.1 1.4.11's 3:1, which {@link #controlBorder()} is moved until it clears. */
    private static final double NON_TEXT_CONTRAST = 3.0;

    /**
     * The edge that identifies a control: a field's box, a check box, a radio button, a secondary
     * button, a segmented control's track, a slider's rail, a scroll bar's thumb, a split pane's
     * divider. {@link #outline()} where it already clears 3:1 on {@link #background()},
     * {@link #surface()} and {@link #surfaceRaised()}, and otherwise outline moved toward
     * {@link #text()} in steps of one hundredth only until it does: WCAG 2.1 1.4.11 asks 3:1 of
     * what identifies a control and its states. Derived, not a token of the theme file,
     * as {@link #primaryText()} is.
     *
     * <p>{@link #outline()} stays the colour of what groups or divides without being a control (a
     * card's edge, a divider between rows, a table's header rules, a popup's edge), which 1.4.11
     * asks nothing of, and which every shipped palette draws at about 2:1 so that it stays quiet.
     *
     * @return the outline, darkened in a light palette or lightened in a dark one only as far as a
     *         control's edge needs
     */
    public Color controlBorder() {
        Color made = controlBorder;
        if (made == null) {
            // Made once per palette: every field paints it every frame.
            made = readableToward(outline, text, NON_TEXT_CONTRAST, background, surface, surfaceRaised);
            controlBorder = made;
        }
        return made;
    }

    /** {@link #controlBorder()}, made on first use. */
    private Color controlBorder;

    /**
     * {@code colour} moved toward {@code target} in steps of one hundredth until it clears
     * {@code bar} on each of {@code grounds}; {@code target} itself if no step does.
     */
    private static Color readableToward(Color colour, Color target, double bar, Color... grounds) {
        for (int step = 0; step <= 100; step++) {
            Color candidate = colour.lerp(target, step / 100f);
            boolean clears = true;
            for (Color ground : grounds) {
                if (Color.contrastRatio(candidate, ground) < bar) {
                    clears = false;
                    break;
                }
            }
            if (clears) {
                return candidate;
            }
        }
        return target;
    }

    /** @return this palette's {@code primaryHover} */
    public Color primaryHover() {
        return primaryHover;
    }

    /** @return this palette's {@code primaryPressed} */
    public Color primaryPressed() {
        return primaryPressed;
    }

    /** @return this palette's {@code onPrimary} */
    public Color onPrimary() {
        return onPrimary;
    }

    /** @return this palette's {@code text} */
    public Color text() {
        return text;
    }

    /** @return this palette's {@code textMuted} */
    public Color textMuted() {
        return textMuted;
    }

    /** @return this palette's {@code outline} */
    public Color outline() {
        return outline;
    }

    /** @return this palette's {@code focusRing} */
    public Color focusRing() {
        return focusRing;
    }

    /** @return this palette's {@code disabledFill} */
    public Color disabledFill() {
        return disabledFill;
    }

    /** @return this palette's {@code disabledText} */
    public Color disabledText() {
        return disabledText;
    }

    /** @return this palette's {@code scrim} */
    public Color scrim() {
        return scrim;
    }

    /** @return this palette's {@code danger} */
    public Color danger() {
        return danger;
    }

    /** @return this palette's {@code success} */
    public Color success() {
        return success;
    }

    /** @return this palette's {@code warning} */
    public Color warning() {
        return warning;
    }

    /** @return this palette's {@code info} */
    public Color info() {
        return info;
    }

    /** @return this palette's {@code cornerScale} */
    public float cornerScale() {
        return cornerScale;
    }

    /**
     * How far past a control's box the focus ring drawn under this palette reaches, in logical
     * points: the widest ring in the toolkit, a {@link Strokes#FOCUS_RING} pen centred
     * {@link Strokes#FOCUS_GAP_BUTTON} outside a button's edge, which is
     * {@link Strokes#FOCUS_RING_OUTSET}, 3 points.
     *
     * <p><b>It is what a layout declares for its children unless it is told another number.</b> A
     * row, a column, a padding and every other layout that does not clip lets what its children
     * draw outside themselves show outside it too, and partial rendering knows that only if the
     * layout says so: a repaint pass skips a subtree whose box, grown by what its root declares it
     * paints outside itself, misses the pass. So each layout declares this reach, and a control
     * whose ring touches the layout's edge keeps the ring when only the band just outside the
     * layout repaints, a neighbour's hover or a caret beside it. A child that declares a farther
     * reach of its own is counted without the layout saying anything; one that cannot is what the
     * layout's {@code paintOverflow} is for.
     *
     * <p>The same number for every palette, because the ring's pen and gap are locked rather than
     * tabled and no palette chooses them, so neither the builder nor the saved format carries it.
     * It is asked of the palette, through {@link #of(Widget)}, so that the layouts follow the theme
     * in effect for them rather than a constant of their own. Nothing measures from it: it moves
     * which pixels a frame repaints and never a box, so, like the corner scale, it costs a palette
     * switch no relayout.
     *
     * @return the reach in logical points
     */
    public float focusRingReach() {
        return Strokes.FOCUS_RING_OUTSET;
    }

    /** @return this palette's {@code fontFamily} */
    public String fontFamily() {
        return fontFamily;
    }

    /** @return this palette's {@code body} */
    public Font body() {
        return body;
    }

    /** @return this palette's {@code label} */
    public Font label() {
        return label;
    }

    /** @return this palette's {@code title} */
    public Font title() {
        return title;
    }

    // ---------------------------------------------------------- size tokens

    /**
     * Metric tokens for a size step. The returned row (and the {@link Font}s inside it)
     * are stable for the life of this palette, so {@code ==} holds and the backend's
     * identity-keyed font memo keeps hitting. Never build tokens per call, and never call
     * {@code Font.withSize} to derive a step's font.
     *
     * <p>Every metric here is <b>palette-independent except the corner radii</b>, which
     * follow {@link #cornerScale}. At the default scale this returns the process-wide row
     * itself, so a palette without a shape of its own is indistinguishable from what shipped
     * before shape existed.
     *
     * <p><b>Why the radii are allowed out and nothing else is.</b> No scene re-measures on
     * {@link #setCurrent} -- each repaints, and none measures again (see there) -- so a palette
     * that could change a metric something <em>measures</em> from would
     * change every measurement in every window with no relayout behind it. A radius is the one
     * metric nothing measures from: no {@code onMeasure}, {@code onLayout},
     * {@code baselineOffset} or {@code paintOutset} in this toolkit reads one, which
     * {@code ThemeShapeTest} asserts by measuring a tree at two shapes and demanding the same
     * numbers. Break that and shape stops being safe, not just the test.
     *
     * <p>Two further traps stand in the way of any metric that <em>is</em> measured from. The
     * six float token fields above are inlined at their call sites (JLS 13.1), so a
     * per-palette value cannot reach a field read at all, which is exactly why the three
     * radius fields are deprecated rather than made to follow the scale. And the nine
     * token-backed fields read the static MEDIUM row, so they would be invisible to every
     * unmigrated call site. If per-palette <em>type or spacing</em> is ever wanted, both
     * prerequisites are required: something has to answer {@link #observeChanges} with a
     * {@code relayout()} for every live scene, which is a decision about what every palette
     * switch costs, and those fields have to be initialized from {@code this.tokens(MEDIUM)} in
     * the constructor.
     */
    public final SizeTokens tokens(limn.scene.ControlSize size) {
        return rows[Objects.requireNonNull(size, "size").ordinal()];
    }

    /** Tokens for the step resolved on {@code widget}, the one line components call. */
    public final SizeTokens tokensFor(limn.scene.Widget<?> widget) {
        return tokens(widget.controlSize());
    }

    /**
     * Switches the process-wide palette, repaints every scene and tells whoever is listening, and
     * does not change the font. A theme picker, a settings screen and a switch between light and
     * dark want {@link #apply}, which is this plus the font. This alone is the call for a colour
     * well that switches the palette on every frame of a drag, where asking for the font again on
     * every frame is not wanted: such a screen asks with {@link #applyFontFamily} only on the
     * frames where the family moved. UI thread, when a user-interface runtime is installed.
     *
     * <p><b>Every scene repaints, without being handed over.</b> A scene subscribes to the change
     * as it subscribes to the four measurement axes, through {@code limn.scene.internal}, since
     * {@code Scene} is {@code limn.scene}, the layer this package is built on, and names no type
     * of this one. Its clear colour follows too, unless its application chose one with
     * {@link Scene#setBackground}. Until 2026-10-18 the scenes were the caller's to repaint, one
     * by one, and the clear colour was copied out of the palette when a scene was built: a window
     * opened after a switch, or never handed to {@link #apply}, drew this palette's widgets on the
     * previous palette's canvas.
     *
     * <p>The answer is a <b>repaint and not a re-measure</b>, and that is the restriction that
     * keeps a palette switch cheap enough for a colour well to make one on every frame of a drag.
     * A palette carries colours and corner
     * radii, and nothing in this toolkit measures from a radius -- no {@code onMeasure},
     * {@code onLayout}, {@code baselineOffset} or {@code paintOutset} reads one, which
     * {@code ThemeShapeTest} asserts by measuring a tree at two shapes and demanding the same
     * numbers. A palette's type preference is not carried here either: it reaches the tree
     * through {@link #applyFontFamily}, which is {@link Fonts}' axis and does relayout.
     */
    public static void setCurrent(Theme theme) {
        current = Objects.requireNonNull(theme, "theme");
        limn.scene.internal.SceneBackground.changed();
        contrastTold = contrastInForce();
        LISTENERS.fire();
    }

    /**
     * Subscribes to palette changes: the fifth process-wide axis, with the same handle the other
     * four hand back.
     *
     * <p>A listener runs when the palette widgets paint with may have changed: when
     * {@link #setCurrent} (or {@link #apply}) switches {@link #current()}, when
     * {@link #followSystemContrast} changes, and when the system's request for more contrast
     * changes the contrast palette {@link #of} lays over {@code current()}: turned on or off, or a
     * Windows contrast theme's colours changed while it is followed. Once for each such change;
     * a change of the system's preferences that leaves {@link #of}'s answer as it was (the
     * appearance, less motion, a request the application refused or made while {@code current()}
     * is itself a contrast palette) runs nothing. Until 2026-10-25 only the first two were told,
     * so a colour read out of the palette and kept stayed in the old one when the user turned
     * contrast on.
     *
     * @param listener what to run when the palette changes
     * @return a handle that unsubscribes; cancelling it twice is a no-op. UI thread
     */
    public static limn.concurrent.Subscription observeChanges(Runnable listener) {
        limn.concurrent.Subscription subscription = LISTENERS.observe(listener);
        watchSystemContrast();
        return subscription;
    }

    /**
     * Has {@link Font#DEFAULT_FAMILY} resolve to this palette's {@link #fontFamily} once that
     * family's regular and bold faces are in memory: the act that makes a palette's type
     * preference visible, and the font half of {@link #apply}. It is
     * {@link Fonts#setDefaultFamilyWhenResident} with this palette's family, so the faces are
     * read on a worker and the frame that shows the new font reads no file for them; an italic
     * face, not read ahead, is still read where it is first drawn. Nothing changes inside this
     * call.
     *
     * <p>Separate from {@link #setCurrent} on purpose, and the separation is the contract:
     * switching a palette is a repaint, while switching a font is a relayout of every scene and,
     * the first time a family is named, a read of its faces. This call keeps that read off the UI
     * thread, but it still costs a stage, a post and a lookup in the backend's faces each time,
     * and a relayout whenever the family moves. Folding it into {@code setCurrent} would put
     * those into every palette change, including the ones a colour well makes on every frame of
     * a drag; such a screen calls {@code setCurrent} on each frame and this only when the
     * family moved.
     *
     * <p>A palette that expresses no preference carries {@code Font.DEFAULT_FAMILY}, so calling
     * this for one restores the toolkit's own face rather than leaving the previous palette's
     * choice in place, and overtakes a switch an earlier palette or a font picker is still
     * waiting to make: the later choice wins, as {@code Fonts.setDefaultFamilyWhenResident}
     * says. For a family that is already the default, with nothing waiting, it switches nothing
     * and notifies no listener, so nothing is laid out again. Both directions are therefore safe
     * to call unconditionally.
     *
     * <p>For a switch that has to be in force when the call returns, as a capture or a test that
     * draws next needs, call {@code Fonts.setDefaultFamily(theme.fontFamily())} instead: it
     * switches at once, and the first measure in the new family reads its faces on the UI
     * thread, inside that frame. With a runtime and no backend, nothing can be read and this
     * switches on the runtime's next turn.
     *
     * <p>UI thread.
     *
     * @return a stage completed on the UI thread, on a later turn and never inside this call,
     *         with {@code true} once this palette's family is the default family, or
     *         {@code false} when a later choice overtook it; it does not complete if the backend
     *         shuts down first
     * @throws IllegalStateException off the UI thread, or when no {@code UiRuntime} is installed
     */
    public CompletionStage<Boolean> applyFontFamily() {
        Ui.checkUiThread();
        return Fonts.setDefaultFamilyWhenResident(fontFamily);
    }

    // ------------------------------------------------------- building a palette

    /**
     * A palette of this application's own, seeded from the built-in {@link #light()} or
     * {@link #dark()} so that every tone is already a working one and only what makes the
     * palette distinct has to be spelled out.
     *
     * <pre>{@code
     * Theme mine = Theme.builder("Ocean", true)
     *         .background(Color.rgb(0x0B1A24))
     *         .surface(Color.rgb(0x11242F))
     *         .surfaceRaised(Color.rgb(0x1A3340))
     *         .primary(Color.rgb(0x4FD1C5))
     *         .onPrimary(Color.rgb(0x04141A))
     *         .deriveAccentStates()
     *         .deriveDisabled()
     *         .build();
     * mine.apply();
     * }</pre>
     *
     * @param name the palette's identifier and its fallback display text; see
     *             {@link Builder#name}, which explains why a name shared with a built-in
     *             is a name to avoid
     * @param dark whether the palette is dark, which decides the seed <em>and</em> which
     *             tones the {@code derive} methods produce
     */
    public static Builder builder(String name, boolean dark) {
        return new Builder(dark ? DARK : LIGHT).name(name).dark(dark);
    }

    /**
     * This palette's tones, in a builder: the form to start from when an application
     * wants a built-in with two things changed rather than a palette of its own.
     *
     * <p>The theme is unaffected: a {@code Theme} is immutable and the builder holds a
     * copy.
     */
    public Builder toBuilder() {
        return new Builder(this);
    }

    /**
     * Every colour a palette is made of, as values, so that code which has to
     * treat every tone alike (a serializer, an editor, a contrast report) enumerates them
     * instead of naming them all and getting all but one right.
     *
     * <p>The order is the one a palette is reasoned about in: the surfaces it is built
     * on, then the accent, then the ink, then the states, then the semantic four. It is
     * stable, and a serialized palette's key order follows it.
     *
     * <p>A 1.x minor release may add constants to this enum: a {@code switch} over it needs a
     * {@code default} branch.
     */
    public enum Token {
        /** {@link Theme#background}: the canvas a window clears to. */
        BACKGROUND("background", t -> t.background, b -> b.background, Builder::background),
        /** {@link Theme#surface}: a card, a field, a panel on the canvas. */
        SURFACE("surface", t -> t.surface, b -> b.surface, Builder::surface),
        /** {@link Theme#surfaceRaised}: a popover, a menu, a dialog above a surface. */
        SURFACE_RAISED("surfaceRaised", t -> t.surfaceRaised, b -> b.surfaceRaised,
                Builder::surfaceRaised),
        /** {@link Theme#primary}: the accent, at rest. */
        PRIMARY("primary", t -> t.primary, b -> b.primary, Builder::primary),
        /** {@link Theme#primaryHover}: the accent under the pointer. */
        PRIMARY_HOVER("primaryHover", t -> t.primaryHover, b -> b.primaryHover,
                Builder::primaryHover),
        /** {@link Theme#primaryPressed}: the accent while held. */
        PRIMARY_PRESSED("primaryPressed", t -> t.primaryPressed, b -> b.primaryPressed,
                Builder::primaryPressed),
        /** {@link Theme#onPrimary}: the label on an accent fill. */
        ON_PRIMARY("onPrimary", t -> t.onPrimary, b -> b.onPrimary, Builder::onPrimary),
        /** {@link Theme#text}: body ink. */
        TEXT("text", t -> t.text, b -> b.text, Builder::text),
        /** {@link Theme#textMuted}: secondary ink; still body text, still 4.5:1. */
        TEXT_MUTED("textMuted", t -> t.textMuted, b -> b.textMuted, Builder::textMuted),
        /** {@link Theme#outline}: borders and separators. */
        OUTLINE("outline", t -> t.outline, b -> b.outline, Builder::outline),
        /** {@link Theme#focusRing}: the ring around the focused control. */
        FOCUS_RING("focusRing", t -> t.focusRing, b -> b.focusRing, Builder::focusRing),
        /** {@link Theme#disabledFill}: the fill of a control that cannot be used. */
        DISABLED_FILL("disabledFill", t -> t.disabledFill, b -> b.disabledFill,
                Builder::disabledFill),
        /** {@link Theme#disabledText}: its label. */
        DISABLED_TEXT("disabledText", t -> t.disabledText, b -> b.disabledText,
                Builder::disabledText),
        /** {@link Theme#scrim}: the veil under a modal, and the one tone with an alpha. */
        SCRIM("scrim", t -> t.scrim, b -> b.scrim, Builder::scrim),
        /** {@link Theme#danger}: error and destructive. */
        DANGER("danger", t -> t.danger, b -> b.danger, Builder::danger),
        /** {@link Theme#success}: success and valid. */
        SUCCESS("success", t -> t.success, b -> b.success, Builder::success),
        /** {@link Theme#warning}: warning and caution. */
        WARNING("warning", t -> t.warning, b -> b.warning, Builder::warning),
        /** {@link Theme#info}: informational. */
        INFO("info", t -> t.info, b -> b.info, Builder::info);

        private final String key;
        private final Function<Theme, Color> reader;
        private final Function<Builder, Color> pending;
        private final BiFunction<Builder, Color, Builder> writer;

        Token(String key, Function<Theme, Color> reader, Function<Builder, Color> pending,
              BiFunction<Builder, Color, Builder> writer) {
            this.key = key;
            this.reader = reader;
            this.pending = pending;
            this.writer = writer;
        }

        /**
         * The stable identifier, spelled exactly like the {@link Theme} field it names:
         * what a serialized palette writes and what an editor keys its rows by. Unlike
         * {@link #name()}, it is API: renaming it would orphan every saved palette.
         */
        public String key() {
            return key;
        }

        /** This tone, read off {@code theme}. */
        public Color read(Theme theme) {
            return reader.apply(Objects.requireNonNull(theme, "theme"));
        }

        /** This tone, as {@code builder} currently holds it, before any {@code build()}. */
        public Color read(Builder builder) {
            return pending.apply(Objects.requireNonNull(builder, "builder"));
        }

        /** Sets this tone on {@code builder}, and returns that builder for chaining. */
        public Builder write(Builder builder, Color color) {
            return writer.apply(Objects.requireNonNull(builder, "builder"), color);
        }

        /** @return the token whose {@link #key()} is {@code key}, or {@code null} if none is */
        public static @Nullable Token byKey(String key) {
            for (Token token : values()) {
                if (token.key.equals(key)) {
                    return token;
                }
            }
            return null;
        }
    }

    /**
     * Collects the colours of a palette and builds one. Not thread-safe and not
     * meant to be: build the palette, then hand the {@link Theme} around.
     *
     * <p><b>Colours only.</b> Spacing, radii and typography are not per-palette and cannot
     * be made so from here; they come from the process-wide {@link SizeTokens} table, and
     * {@link Theme#tokens} explains at length why. A palette changes what the toolkit looks
     * like, never how big it is.
     *
     * <p>The three {@code derive} methods are the same expressions the built-in palettes
     * were built from, and each reads the tones set <em>before</em> it: set the accent
     * first, then {@link #deriveAccentStates()}. Call them in any order relative to each
     * other; call them again after changing an input, or the derived tone stays where the
     * previous input put it.
     *
     * <p><b>Every tone is snapped to eight bits per channel</b> on the way in, so what
     * {@link #get} answers is what {@link #build()} produces. That is the precision a hex
     * value, a colour field and a monitor all share, and it is what makes a palette
     * exactly representable: a tone that could not be written down would come back
     * different from a file it had just been saved to, and two palettes that render
     * identically would compare unequal. A colour handed in at higher precision (anything
     * interpolated, which is most derived tones) is rounded, by at most 1/255.
     *
     * <p><b>Every tone but {@link #scrim} is opaque.</b> Each other setter drops the alpha of the
     * colour it is handed, so a translucent colour sets the opaque colour beneath it, and
     * {@link #get} answers it so. A palette's tones are painted at full strength or faded by the
     * widget that paints them, and a fade replaces the alpha by some widgets and multiplies it by
     * others, so a translucent tone would have been one ring on a button and another on a list.
     * The scrim keeps its alpha, which is the depth of the veil it is.
     */
    public static final class Builder {

        private String name;
        private boolean dark;
        private float cornerScale;
        private String fontFamily;
        private Color background;
        private Color surface;
        private Color surfaceRaised;
        private Color primary;
        private Color primaryHover;
        private Color primaryPressed;
        private Color onPrimary;
        private Color text;
        private Color textMuted;
        private Color outline;
        private Color focusRing;
        private Color disabledFill;
        private Color disabledText;
        private Color scrim;
        private Color danger;
        private Color success;
        private Color warning;
        private Color info;

        private ElevationShadow[] elevation;

        private Builder(Theme base) {
            this.elevation = base.elevation.clone();
            this.name = base.name;
            this.dark = base.dark;
            this.cornerScale = base.cornerScale;
            this.fontFamily = base.fontFamily;
            for (Token token : Token.values()) {
                token.write(this, token.read(base));
            }
        }

        /**
         * The palette's identifier: {@link Theme#name}, which is also what
         * {@link Theme#displayName()} falls back to.
         *
         * <p><b>Avoid a built-in's name.</b> Display names are looked up by this string,
         * so a palette called {@code "Nordic"} is shown under the built-in Nordic's
         * translation in every language that has one. Anything else stands as written,
         * since nothing could translate it.
         */
        public Builder name(String value) {
            this.name = Objects.requireNonNull(value, "name");
            return this;
        }

        /**
         * Whether the palette is dark. It is not decoration: it decides which tones
         * {@link #deriveAccentStates()} and {@link #deriveSemanticStates()} produce, and
         * applications group and default on it. Changing it does <em>not</em> re-derive
         * anything already derived.
         */
        public Builder dark(boolean value) {
            this.dark = value;
            return this;
        }

        /**
         * How round the corners are; see {@link Theme#cornerScale}. Clamped to
         * {@code [0, MAX_CORNER_SCALE]}; 1 is the shipped ramp.
         *
         * @throws IllegalArgumentException if {@code value} is not a finite number, which is
         *                                  what a text field hands over when it is empty
         */
        public Builder cornerScale(float value) {
            Checks.finite(value, "cornerScale");
            this.cornerScale = Math.max(0f, Math.min(MAX_CORNER_SCALE, value));
            return this;
        }

        /** The shape, as set so far. */
        public float cornerScale() {
            return cornerScale;
        }

        /**
         * The typeface family this palette asks for; see {@link Theme#fontFamily}.
         * {@code null} or blank means no preference and stores {@link Font#DEFAULT_FAMILY},
         * which is what the built-ins carry.
         *
         * <p>The name is <b>not</b> validated against the installed faces, and deliberately: a
         * palette is a value that outlives the machine it was authored on, so a family this
         * machine happens not to have is a legitimate thing to write down. It is switched to
         * when the palette is applied (see {@link Theme#applyFontFamily()}) and then renders in
         * the embedded face, rather than being rejected here, which would make a palette
         * unloadable on the wrong laptop.
         */
        public Builder fontFamily(@Nullable String value) {
            this.fontFamily = value == null || value.isBlank() ? Font.DEFAULT_FAMILY : value;
            return this;
        }

        /** The typeface family, as set so far. */
        public String fontFamily() {
            return fontFamily;
        }

        /** @see Theme#background */
        public Builder background(Color value) {
            this.background = opaque(Objects.requireNonNull(value, "background"));
            return this;
        }

        /** @see Theme#surface */
        public Builder surface(Color value) {
            this.surface = opaque(Objects.requireNonNull(value, "surface"));
            return this;
        }

        /** @see Theme#surfaceRaised */
        public Builder surfaceRaised(Color value) {
            this.surfaceRaised = opaque(Objects.requireNonNull(value, "surfaceRaised"));
            return this;
        }

        /** The accent at rest; {@link #deriveAccentStates()} turns it into the ramp. */
        public Builder primary(Color value) {
            this.primary = opaque(Objects.requireNonNull(value, "primary"));
            return this;
        }

        /** @see Theme#primaryHover */
        public Builder primaryHover(Color value) {
            this.primaryHover = opaque(Objects.requireNonNull(value, "primaryHover"));
            return this;
        }

        /** @see Theme#primaryPressed */
        public Builder primaryPressed(Color value) {
            this.primaryPressed = opaque(Objects.requireNonNull(value, "primaryPressed"));
            return this;
        }

        /** @see Theme#onPrimary */
        public Builder onPrimary(Color value) {
            this.onPrimary = opaque(Objects.requireNonNull(value, "onPrimary"));
            return this;
        }

        /** @see Theme#text */
        public Builder text(Color value) {
            this.text = opaque(Objects.requireNonNull(value, "text"));
            return this;
        }

        /** @see Theme#textMuted */
        public Builder textMuted(Color value) {
            this.textMuted = opaque(Objects.requireNonNull(value, "textMuted"));
            return this;
        }

        /** @see Theme#outline */
        public Builder outline(Color value) {
            this.outline = opaque(Objects.requireNonNull(value, "outline"));
            return this;
        }

        /** @see Theme#focusRing */
        public Builder focusRing(Color value) {
            this.focusRing = opaque(Objects.requireNonNull(value, "focusRing"));
            return this;
        }

        /** @see Theme#disabledFill */
        public Builder disabledFill(Color value) {
            this.disabledFill = opaque(Objects.requireNonNull(value, "disabledFill"));
            return this;
        }

        /** @see Theme#disabledText */
        public Builder disabledText(Color value) {
            this.disabledText = opaque(Objects.requireNonNull(value, "disabledText"));
            return this;
        }

        /**
         * The modal veil; see {@link Theme#scrim}. The <b>only</b> tone whose alpha is
         * kept: every other setter drops it. Passing an opaque colour here is the way to
         * make a modal hide what it blocks instead of dimming it.
         */
        public Builder scrim(Color value) {
            this.scrim = snap(Objects.requireNonNull(value, "scrim"));
            return this;
        }

        /** @see Theme#danger */
        public Builder danger(Color value) {
            this.danger = opaque(Objects.requireNonNull(value, "danger"));
            return this;
        }

        /** @see Theme#success */
        public Builder success(Color value) {
            this.success = opaque(Objects.requireNonNull(value, "success"));
            return this;
        }

        /** @see Theme#warning */
        public Builder warning(Color value) {
            this.warning = opaque(Objects.requireNonNull(value, "warning"));
            return this;
        }

        /** @see Theme#info */
        public Builder info(Color value) {
            this.info = opaque(Objects.requireNonNull(value, "info"));
            return this;
        }

        /** This tone, as the builder currently holds it: the read half of {@link #set}. */
        public Color get(Token token) {
            return Objects.requireNonNull(token, "token").read(this);
        }

        /** Sets any tone by token, the form a generic editor or parser uses. */
        public Builder set(Token token, Color value) {
            return Objects.requireNonNull(token, "token").write(this, value);
        }

        /** The palette's name, as set so far. */
        public String name() {
            return name;
        }

        /** Whether the palette is dark, as set so far. */
        public boolean isDark() {
            return dark;
        }

        /**
         * Hover and pressed, from the accent: lightened toward white by 16% dark / 12%
         * light, and darkened toward black by 20%.
         *
         * <p>The darkening is the one to check by eye rather than trust. A light accent
         * carrying dark label ink has almost no room to darken: 20% can drop the label
         * below 4.5:1, so pressing the button makes its own text harder to read. That is
         * why the toolkit's own palette spells its ramp out instead of calling this.
         */
        public Builder deriveAccentStates() {
            primaryHover(primary.lerp(Color.WHITE, dark ? 0.16f : 0.12f));
            return primaryPressed(primary.lerp(Color.BLACK, 0.20f));
        }

        /**
         * The disabled pair, by fading the raised surface and the body ink halfway back
         * into the canvas, a control that reads as absent rather than as a second colour.
         * Reads {@code surfaceRaised}, {@code text} and {@code background}.
         */
        public Builder deriveDisabled() {
            disabledFill(surfaceRaised.lerp(background, 0.5f));
            return disabledText(text.lerp(background, 0.55f));
        }

        /**
         * The semantic four, from the generic tones that read on any surface of this
         * mode. Reads only {@link #dark}.
         *
         * <p>They are deliberately not derived from the accent: red means error in every
         * palette, and a palette whose danger colour follows its brand is a palette where
         * an error looks like a link. Override individually where a tone has to clear
         * 4.5:1 on a surface these generic ones do not.
         */
        public Builder deriveSemanticStates() {
            danger(dark ? DANGER_D : DANGER_L);
            success(dark ? SUCCESS_D : SUCCESS_L);
            warning(dark ? WARNING_D : WARNING_L);
            return info(dark ? INFO_D : INFO_L);
        }

        /**
         * A colour at the precision a palette can be written down in. Rounding per channel
         * rather than truncating keeps the snap symmetric, so a tone already on the grid
         * (every hand-authored one) comes back untouched.
         */
        private static Color snap(Color color) {
            return new Color(round(color.r()), round(color.g()), round(color.b()),
                    round(color.a()));
        }

        /** {@link #snap}, with the alpha dropped: every tone but the scrim. */
        private static Color opaque(Color color) {
            return new Color(round(color.r()), round(color.g()), round(color.b()), 1f);
        }

        private static float round(float channel) {
            return Color.toByte(channel) / 255f;
        }

        /**
         * The palette. Every field is non-null by construction (the builder is seeded from
         * a built-in and every setter null-checks), so this cannot fail. The builder stays
         * usable afterwards and builds a fresh palette each call.
         */
        public Theme build() {
            Theme built = new Theme(name, dark, cornerScale, fontFamily, background, surface, surfaceRaised,
                    primary, primaryHover, primaryPressed, onPrimary,
                    text, textMuted, outline, focusRing, disabledFill, disabledText, scrim,
                    danger, success, warning, info);
            return new Theme(built, elevation);
        }

        /**
         * @param level a level
         * @return the shadow this builder holds for it
         */
        public ElevationShadow elevation(Elevation level) {
            return elevation[Objects.requireNonNull(level, "level").ordinal()];
        }

        /**
         * The shadow of a level. {@link Elevation#FLAT} casts none and cannot be given one: a
         * surface in the plane of its neighbours has nothing to cast it on.
         *
         * @param level  the level
         * @param shadow its shadow; {@link ElevationShadow#NONE} for a palette that says depth
         *               by tone and outline alone
         * @return this builder
         * @throws IllegalArgumentException for a shadow on {@code FLAT}
         */
        public Builder elevation(Elevation level, ElevationShadow shadow) {
            Objects.requireNonNull(level, "level");
            Objects.requireNonNull(shadow, "shadow");
            if (level == Elevation.FLAT && !shadow.isNone()) {
                throw new IllegalArgumentException("a flat surface casts no shadow");
            }
            elevation[level.ordinal()] = shadow;
            return this;
        }
    }

    /**
     * Two palettes are equal when they carry the same name, mode, shape, typeface preference
     * and colours, which is everything a palette is, and everything {@code ThemeFormat} writes.
     * The metrics do not appear here because they are process-wide: only the corner scale and
     * the family name are a palette's to choose, and both are compared.
     *
     * <p>Here so that an editor can ask "has this been changed" and a parser can be held
     * to a round trip. The toolkit itself still compares the active palette by identity.
     */
    @Override
    public boolean equals(@Nullable Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof Theme that) || dark != that.dark || !name.equals(that.name)
                || Float.compare(cornerScale, that.cornerScale) != 0
                || !fontFamily.equals(that.fontFamily)) {
            return false;
        }
        for (Token token : Token.values()) {
            if (!token.read(this).equals(token.read(that))) {
                return false;
            }
        }
        return java.util.Arrays.equals(elevation, that.elevation);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(name, dark, cornerScale, fontFamily);
        for (Token token : Token.values()) {
            result = 31 * result + token.read(this).hashCode();
        }
        return 31 * result + java.util.Arrays.hashCode(elevation);
    }

    /** The palette's name. A theme picker shows {@link #displayName()}, not this. */
    @Override
    public String toString() {
        return name;
    }

    /**
     * How a hover tooltip should look, in the current palette at {@code step}. The toolkit
     * draws tooltips but has no {@link Theme}, so this is installed on {@code Scene} as a
     * supplier and resolved at paint, which is what makes a tooltip follow both a theme
     * switch and a size change with nothing subscribed.
     *
     * <p>The row comes from the <b>palette</b> rather than from the static table, because a
     * tooltip is a surface like any other: reading the table instead leaves it as the one
     * thing on screen keeping square corners while every panel around it rounds.
     */
    static limn.scene.TooltipStyle tooltipStyle(limn.scene.ControlSize step) {
        Theme t = current();
        SizeTokens s = t.tokens(step);
        return new limn.scene.TooltipStyle(t.surfaceRaised, t.outline, t.text,
                s.label(), s.radiusSmall(), s.tooltipPadH(), s.tooltipPadV(),
                t.elevation(Elevation.OVERLAY).layers());
    }

    static {
        // The shipped High Contrast is a contrast palette: no shadows, an edge on every control.
        HIGH_CONTRAST.contrast = true;
    }

    static {
        // The three spacing tokens keep their literal initializers (see the note on inlining
        // above). This is what makes that safe: a divergence between a literal here and the
        // MEDIUM row is a hard failure at class init, not a silent 2pt drift.
        SizeTokens m = SizeTokens.MEDIUM;
        Theme probe = DARK;
        if (probe.spacingSmall != m.spacingSmall()
                || probe.spacingMedium != m.spacingMedium()
                || probe.spacingLarge != m.spacingLarge()) {
            throw new AssertionError(
                    "Theme's inlined MEDIUM literals disagree with SizeTokens.MEDIUM");
        }
        // The toolkit renders hover tooltips but has no Theme; give it the current theme's
        // panel appearance at the step resolved on the hovered anchor (resolved at paint, so
        // it follows both theme switches and size changes).
        limn.scene.Scene.installTooltipStyle(Theme::tooltipStyle);
        // The layouts live in limn.scene, which names no type of this package, and each declares
        // by default how far its children may paint past it: the reach of the focus ring in the
        // palette in effect for it. Resolved per call through of(widget), so a palette resolved
        // per subtree is followed the day there is one, and without allocating, because a repaint
        // pass asks it of every layout it considers. Before this class loads a layout declares
        // LayoutOverflow's own number, which must therefore be this one: otherwise the damage of
        // one tree would change the moment the first control was built, and a test that never
        // touched a palette would measure what no application ever sees.
        if (probe.focusRingReach() != limn.scene.internal.LayoutOverflow.BEFORE_THEME) {
            throw new AssertionError("Theme's focus ring reach disagrees with what a layout "
                    + "declares before the theme loads");
        }
        limn.scene.internal.LayoutOverflow.install(widget -> of(widget).focusRingReach());
        // An Opacity container's fadeTo with no length takes the window animation of the palette in
        // effect for it; before this class loads it takes WindowAnimation's own number, which must be
        // this one.
        if (probe.animWindow != limn.scene.internal.WindowAnimation.BEFORE_THEME) {
            throw new AssertionError("Theme's window animation disagrees with what a fade takes "
                    + "before the theme loads");
        }
        limn.scene.internal.WindowAnimation.install(widget -> of(widget).animWindow);
        // A scene the application gave no background clears to the palette's, asked on every
        // frame through the scene's root; before this class loads it clears to SceneBackground's
        // own colour, which must therefore be the starting palette's, or a window cleared before
        // the first control was built would change colour the moment one was.
        if (!probe.background.equals(limn.scene.internal.SceneBackground.BEFORE_THEME)) {
            throw new AssertionError("Theme's starting background disagrees with what a scene "
                    + "clears to before the theme loads");
        }
        limn.scene.internal.SceneBackground.install(root -> of(root).background);
    }
}

