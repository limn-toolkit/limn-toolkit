package limn.demo.a11y;

import limn.components.DisplayMode;
import limn.demo.a11y.AccessibilityGallery.Step;
import limn.input.Keys;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The reader driver's command line, which the guest recipes are written against, held without a
 * window (the run itself needs a desktop; its steps are {@code ReaderStepsTest}'s).
 */
class ReaderDriverTest {

    @Test
    void aRunSpeaksBrazilianPortugueseUnlessToldOtherwise() {
        ReaderDriver.Options options = ReaderDriver.Options.parse(new String[]{"--reader", "table"});
        assertEquals(Locale.forLanguageTag("pt-BR"), options.locale(),
                "the guests' reader language (decision 65)");
        assertNull(options.presentation(), "the entry's own presentation stands");
        assertEquals(0, options.exitAfterMillis());
        assertEquals(Locale.forLanguageTag("en"), ReaderDriver.Options.parse(
                new String[]{"--reader", "table", "--locale", "en"}).locale());
    }

    @Test
    void theKeysAreSentHereUnlessTheRunPressesThemForReal() {
        assertFalse(ReaderDriver.Options.parse(new String[]{"--reader", "list-multi"}).realKeys(),
                "a step goes through the scene's key path by default");
        assertTrue(ReaderDriver.Options.parse(
                new String[]{"--real-keys", "--reader", "list-multi"}).realKeys(),
                "and is left to the keyboard when a reader must see the key itself");
    }

    @Test
    void thePresentationIsAskedByName() {
        assertEquals(DisplayMode.IN_SCENE, ReaderDriver.Options.parse(new String[]{
                "--presentation", "in-scene", "--reader", "date-picker"}).presentation());
        assertEquals(DisplayMode.NATIVE_WINDOW, ReaderDriver.Options.parse(new String[]{
                "--reader", "date-picker", "--presentation", "native"}).presentation());
        assertThrows(IllegalArgumentException.class, () -> ReaderDriver.Options.parse(
                new String[]{"--reader", "date-picker", "--presentation", "popup"}));
    }

    @Test
    void anUnknownScriptOrOptionIsRefusedWithTheScriptsThereAre() {
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> ReaderDriver.Options.parse(new String[]{"--reader", "tree-reader"}));
        assertTrue(unknown.getMessage().contains("tree-loading"), unknown.getMessage());
        assertThrows(IllegalArgumentException.class, () -> ReaderDriver.Options.parse(
                new String[]{"--reader", "table", "--scene", "table"}));
        assertThrows(IllegalArgumentException.class, () -> ReaderDriver.Options.parse(
                new String[]{"--exit-after", "100"}));
    }

    /** A run nobody gave waits to keeps the ones a reader that is listened to needs. */
    @Test
    void aRunKeepsItsWaitsUnlessTheyAreGiven() {
        ReaderDriver.Options options = ReaderDriver.Options.parse(new String[]{"--reader", "table"});
        assertEquals(ReaderDriver.FIRST_STEP_MILLIS, options.stepAt(0));
        assertEquals(ReaderDriver.FIRST_STEP_MILLIS + 3 * ReaderDriver.STEP_MILLIS, options.stepAt(3));
        assertEquals(ReaderDriver.FIRST_STEP_MILLIS + 8 * ReaderDriver.STEP_MILLIS
                + ReaderDriver.TAIL_MILLIS, options.exitAt(9), "the last of nine steps, plus the tail");
    }

    /** A recipe that measured its reader gives the three waits, and the run is timed by them. */
    @Test
    void theWaitsOfARunCanBeGiven() {
        ReaderDriver.Options options = ReaderDriver.Options.parse(new String[]{"--reader", "table",
                "--real-keys", "--first-step", "2500", "--step", "1500", "--tail", "2000"});
        assertEquals(2500, options.stepAt(0));
        assertEquals(2500 + 8 * 1500, options.stepAt(8));
        assertEquals(2500 + 8 * 1500 + 2000, options.exitAt(9));
        assertEquals(2500 + 2000, options.exitAt(1), "one step: the first wait and the tail");
        assertEquals(62000, ReaderDriver.Options.parse(new String[]{"--reader", "table", "--step",
                "1500", "--exit-after", "62000"}).exitAt(9), "an --exit-after still decides the end");
    }

    /** A wait is milliseconds above zero, and real keys need room for the step's line. */
    @Test
    void aWaitThatCannotBeKeptIsRefused() {
        for (String option : new String[]{"--first-step", "--step", "--tail"}) {
            for (String value : new String[]{"0", "-5", "soon"}) {
                IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                        () -> ReaderDriver.Options.parse(
                                new String[]{"--reader", "table", option, value}));
                assertTrue(refused.getMessage().startsWith(option + " takes milliseconds"),
                        refused.getMessage());
            }
            assertThrows(IllegalArgumentException.class,
                    () -> ReaderDriver.Options.parse(new String[]{"--reader", "table", option}));
        }
        long tooShort = ReaderDriver.REAL_KEY_MILLIS;
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> ReaderDriver.Options.parse(new String[]{"--reader", "table", "--real-keys",
                        "--step", Long.toString(tooShort)}));
        assertTrue(refused.getMessage().startsWith("--step has to be longer than"),
                refused.getMessage());
        assertEquals(tooShort, ReaderDriver.Options.parse(new String[]{"--reader", "table",
                "--step", Long.toString(tooShort)}).stepMillis(),
                "without real keys a step's line is printed at once, so the same wait stands");
    }

    /** The spelling the 2026-09-13 recipes launch is the tree run, every other option kept. */
    @Test
    void theTreeReaderSceneIsTheTreeLoadingRun() {
        assertArrayEquals(new String[]{"--reader", "tree-loading", "--exit-after", "62000"},
                ReaderDriver.readerArguments(new String[]{"--scene", "tree-reader",
                        "--exit-after", "62000"}));
        assertArrayEquals(new String[]{"--reader", "calendar"},
                ReaderDriver.readerArguments(new String[]{"--reader", "calendar"}));
        assertNull(ReaderDriver.readerArguments(new String[]{"--scene", "tree"}));
        assertNull(ReaderDriver.readerArguments(new String[]{}));
    }

    /** A recipe waits for "--- step N " and labels its snapshot with what the step does. */
    @Test
    void aStepLineStartsTheWayTheRecipesWaitForIt() {
        Step step = AccessibilityGallery.readerEntry("tree-loading").reader().steps().get(13);
        String line = ReaderDriver.stepLine(14, step, null);
        assertTrue(line.startsWith("--- step 14 RIGHT - "), line);
        assertTrue(line.endsWith(" focus=none"), line);
        assertEquals("SHIFT+TAB", Step.chord(Keys.TAB, Keys.MOD_SHIFT, "x").keys());
        assertEquals("CMD+A", Step.chord(Keys.A, Step.COMMAND, "x").keys());
        assertEquals("'5'", Step.type('5', "x").keys());
    }
}
