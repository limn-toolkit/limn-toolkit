package limn.scene;

import limn.i18n.I18n;
import limn.testing.NoopCanvas;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static limn.testing.SceneDriver.drive;

/**
 * {@code windowClosed} unsubscribes the scene from every process-wide change source it
 * subscribed to in its constructor &mdash; all four of them. Three were always removed; the
 * {@link I18n} listener was the omission the direction axis's symmetry review noticed, and a
 * closed scene kept waking for every locale change for as long as the application held it.
 */
class SceneTeardownTest extends SceneTestBase {

    @Test
    void aClosedSceneStopsHearingLocaleChanges() {
        RecordingWindow window = new RecordingWindow();
        Scene scene = new Scene(new FixedBox(10, 10));
        scene.bind(window);

        // Two locales that differ from each other, with the machine's own kept out of the
        // pair: a change to the locale already in force is a documented no-op and would make
        // the positive control observe nothing.
        Locale before = I18n.locale();
        Locale hebrew = Locale.forLanguageTag("he-IL");
        Locale arabic = Locale.forLanguageTag("ar-EG");
        Locale first = before.equals(hebrew) ? arabic : hebrew;
        Locale second = first.equals(hebrew) ? arabic : hebrew;
        try {
            I18n.setLocale(first);
            assertTrue(window.frameRequests > 0,
                    "a live scene hears a locale change, or this test observes nothing");

            drive(scene).windowClosed();
            int atClose = window.frameRequests;
            I18n.setLocale(second);
            assertEquals(atClose, window.frameRequests,
                    "a closed scene must not wake for a language it will never draw");
        } finally {
            I18n.setLocale(before);
        }
    }

    /** The close lets go of the process's axes; what is shown again answers them again. */
    @Test
    void aSceneBoundAgainHearsThemAgain() {
        Scene scene = new Scene(new FixedBox(10, 10));
        scene.bind(new RecordingWindow());
        drive(scene).windowClosed();
        RecordingWindow window = new RecordingWindow();
        scene.bind(window);
        scene.renderFrame(new NoopCanvas(200, 200));
        Locale before = I18n.locale();
        Locale other = Locale.forLanguageTag(before.getLanguage().equals("ar") ? "he-IL" : "ar-EG");
        try {
            int atRest = window.frameRequests;
            I18n.setLocale(other);
            assertTrue(window.frameRequests > atRest, "another language");

            drive(scene).windowClosed();
            int atClose = window.frameRequests;
            I18n.setLocale(before);
            assertEquals(atClose, window.frameRequests, "and not once it has closed again");
        } finally {
            I18n.setLocale(before);
        }
    }
}
