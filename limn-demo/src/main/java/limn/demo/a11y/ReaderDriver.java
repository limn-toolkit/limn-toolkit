package limn.demo.a11y;

import limn.backend.Backend;
import limn.backend.NativeWindow;
import limn.backend.WindowConfig;
import limn.backend.lwjgl.LwjglBackend;
import limn.components.DisplayMode;
import limn.concurrent.Ui;
import limn.demo.DocumentationDay;
import limn.demo.a11y.AccessibilityGallery.Built;
import limn.demo.a11y.AccessibilityGallery.Entry;
import limn.demo.a11y.AccessibilityGallery.Step;
import limn.scene.Insets;
import limn.scene.Scene;
import limn.scene.Widget;
import limn.scene.layout.Padding;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import limn.backend.spi.WindowPeer;

/**
 * The one reader driver: opens a single accessibility-gallery entry in a window of
 * its own, puts the keyboard in the widget the entry names, sends the entry's reader script
 * through the scene's key path on a timer, prints a line for every step, and exits.
 *
 * <pre>
 * limn-demo --reader &lt;id&gt; [--exit-after ms] [--presentation in-scene|native] [--locale tag]
 *           [--real-keys] [--first-step ms] [--step ms] [--tail ms]
 * </pre>
 *
 * <p>What it pins, so every guest on every day hears the same run: the documentation day
 * (2026-09-09, {@link DocumentationDay}) on every date widget, and the language, pt-BR unless
 * {@code --locale} names another, because that is the guests' reader language — test goldens and
 * site captures stay English, and are not taken here. {@code --presentation} asks every surface
 * that can float above the page to open in the scene or as a window of its own; without it the
 * entry's own presentation stands, which for the closed date picker is the native window.
 *
 * <p>What it prints: a header line naming the script, the entry, the language, the day and the
 * presentation; {@code --- focus <widget>} once the keyboard is placed, which is on the scene's
 * first frame, the one that lays the entry out; and
 * {@code --- step N KEYS - label focus=<widget>} after each step is sent. A recipe waits for the
 * {@code --- step N } prefix, which is what {@code --scene tree-reader} printed.
 *
 * <p>{@code --real-keys} sends nothing: at each step's time it prints {@code --- press N KEYS} for
 * something outside the process to press on the real keyboard, and the step line
 * {@value #REAL_KEY_MILLIS} ms later. A step sent through the scene reaches the widget and never the
 * reader, and a reader that decides by the last key it saw — Orca after a Space — can only be
 * measured with a key it saw.
 *
 * <p>What it does not do: walk the tree it publishes. A client pass is a separate run with a
 * restarted demo, so nothing in this process asks the platform what it was told.
 * The first step waits {@value #FIRST_STEP_MILLIS} ms, time for a reader to settle on the new
 * window, and the others follow {@value #STEP_MILLIS} ms apart so each announcement is finished
 * before the next event; the window is brought forward before every step, because a reader speaks
 * the window in front and whatever launched this keeps taking the foreground back.
 *
 * <p>{@code --first-step}, {@code --step} and {@code --tail} give the three waits of a run in
 * milliseconds, for a recipe that has measured how long its reader takes: one that is read from
 * its log has said everything well inside a second of the key, and most of a run at the waits
 * above is spent idle. Without them a run keeps those waits, which are the ones a reader that is
 * listened to as it speaks needs. Under {@code --real-keys} the time between two steps has to be
 * longer than {@value #REAL_KEY_MILLIS} ms, or a step's line would be printed after the next key
 * was asked for.
 */
public final class ReaderDriver {

    /** The language a reader run speaks unless told otherwise: the guests'. */
    public static final Locale READER_LOCALE = Locale.forLanguageTag("pt-BR");

    /** When the first step is sent, after the window is shown, unless {@code --first-step} says. */
    public static final long FIRST_STEP_MILLIS = 5000;

    /** The time between two steps, unless {@code --step} says. */
    public static final long STEP_MILLIS = 3000;

    /**
     * How long the window stays after the last step when {@code --exit-after} is not given, unless
     * {@code --tail} says.
     */
    public static final long TAIL_MILLIS = 5000;

    /** Under {@code --real-keys}, how long after asking for a key the step line is printed. */
    public static final long REAL_KEY_MILLIS = 900;

    /** The window's title, which a client matches and a reader speaks. */
    public static final String WINDOW_TITLE = "Limn accessibility gallery";

    private static final int WIDTH = 800;
    private static final int HEIGHT = 640;

    private ReaderDriver() {
    }

    /**
     * A run's options.
     *
     * @param id              the reader script's id
     * @param exitAfterMillis when to close, or {@code 0} for the last step plus {@link #TAIL_MILLIS}
     * @param presentation    where floating surfaces open, or {@code null} for the entry's own
     * @param locale          the language the entry is built in
     * @param realKeys        whether the keys are pressed from outside rather than sent here
     * @param firstStepMillis when the first step is sent, after the window is shown
     * @param stepMillis      the time between two steps
     * @param tailMillis      how long the window stays after the last step when
     *                        {@code exitAfterMillis} is {@code 0}
     */
    public record Options(String id, long exitAfterMillis, DisplayMode presentation, Locale locale,
                          boolean realKeys, long firstStepMillis, long stepMillis,
                          long tailMillis) {

        /**
         * @param index a step's zero-based index
         * @return when that step is sent, in milliseconds after the window is shown
         */
        public long stepAt(int index) {
            return firstStepMillis + index * stepMillis;
        }

        /**
         * @param steps how many steps the script has
         * @return when the run closes its window, in milliseconds after it is shown:
         *         {@code exitAfterMillis} when one was given, the last step plus the tail otherwise
         */
        public long exitAt(int steps) {
            return exitAfterMillis > 0 ? exitAfterMillis : stepAt(Math.max(0, steps - 1)) + tailMillis;
        }

        /**
         * @param args the command line, {@code --reader <id>} somewhere in it
         * @return the options
         * @throws IllegalArgumentException for a missing value, an unknown option or an unknown id
         */
        public static Options parse(String[] args) {
            String id = null;
            long exitAfter = 0;
            DisplayMode presentation = null;
            Locale locale = READER_LOCALE;
            boolean realKeys = false;
            long firstStep = FIRST_STEP_MILLIS;
            long stepEvery = STEP_MILLIS;
            long tail = TAIL_MILLIS;
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--reader" -> id = valueAt(args, ++i);
                    case "--exit-after" -> exitAfter = Long.parseLong(valueAt(args, ++i));
                    case "--presentation" -> presentation = switch (valueAt(args, ++i)) {
                        case "in-scene" -> DisplayMode.IN_SCENE;
                        case "native" -> DisplayMode.NATIVE_WINDOW;
                        default -> throw new IllegalArgumentException(
                                "--presentation takes in-scene or native, not " + args[i]);
                    };
                    case "--locale" -> locale = Locale.forLanguageTag(valueAt(args, ++i));
                    case "--real-keys" -> realKeys = true;
                    case "--first-step" -> firstStep = waitAt(args, ++i);
                    case "--step" -> stepEvery = waitAt(args, ++i);
                    case "--tail" -> tail = waitAt(args, ++i);
                    default -> throw new IllegalArgumentException("unknown option for a reader "
                            + "run: " + args[i] + "\n" + usage());
                }
            }
            if (id == null) {
                throw new IllegalArgumentException("no --reader id\n" + usage());
            }
            try {
                AccessibilityGallery.readerEntry(id); // refused before a window opens
            } catch (IllegalArgumentException unknown) {
                throw new IllegalArgumentException(unknown.getMessage() + "\n" + usage(), unknown);
            }
            if (realKeys && stepEvery <= REAL_KEY_MILLIS) {
                throw new IllegalArgumentException("--step has to be longer than " + REAL_KEY_MILLIS
                        + " ms under --real-keys, where a step's line is printed that long after "
                        + "its key is asked for, not " + stepEvery + "\n" + usage());
            }
            return new Options(id, exitAfter, presentation, locale, realKeys, firstStep, stepEvery,
                    tail);
        }

        /** A wait's value: a whole number of milliseconds above zero. */
        private static long waitAt(String[] args, int i) {
            String value = valueAt(args, i);
            long millis;
            try {
                millis = Long.parseLong(value);
            } catch (NumberFormatException notANumber) {
                millis = 0;
            }
            if (millis <= 0) {
                throw new IllegalArgumentException(args[i - 1] + " takes milliseconds above zero, "
                        + "not " + value + "\n" + usage());
            }
            return millis;
        }

        private static String valueAt(String[] args, int i) {
            if (i >= args.length) {
                throw new IllegalArgumentException(args[i - 1] + " needs a value\n" + usage());
            }
            return args[i];
        }
    }

    /** @return the command line a reader run takes, with the scripts there are */
    public static String usage() {
        List<String> ids = new ArrayList<>();
        for (Entry entry : AccessibilityGallery.readerEntries()) {
            ids.add(entry.reader().id());
        }
        return "usage: --reader <" + String.join("|", ids) + "> [--exit-after ms] "
                + "[--presentation in-scene|native] [--locale tag] [--real-keys] "
                + "[--first-step ms] [--step ms] [--tail ms]";
    }

    /**
     * The command line of an older spelling, as a reader run's: {@code --scene tree-reader}, the
     * scene the tree's reader runs of 2026-09-13 used, is {@code --reader tree-loading} since
     * 2026-09-15, with every other option kept.
     *
     * @param args a demo command line
     * @return the reader run's command line, or {@code null} when {@code args} names none
     */
    public static String[] readerArguments(String[] args) {
        List<String> out = new ArrayList<>();
        boolean reader = false;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--reader")) {
                reader = true;
                out.add(args[i]);
            } else if (args[i].equals("--scene") && i + 1 < args.length
                    && args[i + 1].equals("tree-reader")) {
                reader = true;
                out.add("--reader");
                out.add(AccessibilityGallery.readerEntry("tree-loading").reader().id());
                i++;
            } else {
                out.add(args[i]);
            }
        }
        return reader ? out.toArray(String[]::new) : null;
    }

    /**
     * The line printed after a step is sent.
     *
     * @param number  the step's one-based number
     * @param step    the step
     * @param focused the widget holding the keyboard afterwards, or {@code null}
     * @return {@code --- step N KEYS - label focus=Widget}
     */
    public static String stepLine(int number, Step step, Widget<?> focused) {
        return "--- step " + number + " " + step.keys() + " - " + step.label() + " focus="
                + (focused == null ? "none" : focused.getClass().getSimpleName());
    }

    /**
     * Runs a reader script in a window, until the run closes it.
     *
     * @param args {@code --reader <id>} and the options above
     */
    public static void main(String[] args) {
        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException refused) {
            System.err.println(refused.getMessage());
            System.exit(2);
            return;
        }
        run(options);
    }

    private static void run(Options options) {
        // Before anything is built, for the reason the demo's --locale is: a widget names itself
        // in the language it was built under.
        limn.i18n.I18n.setLocale(options.locale());
        Entry entry = AccessibilityGallery.readerEntry(options.id());
        List<Step> steps = entry.reader().steps();
        try (Backend backend = new LwjglBackend()) {
            NativeWindow window = backend.createWindow(WindowConfig.of(WINDOW_TITLE, WIDTH, HEIGHT));
            Built built = entry.build();
            if (options.presentation() != null) {
                AccessibilityGallery.present(built.root(), options.presentation());
            }
            DocumentationDay.pin(built.root());
            Scene scene = new Scene(new Padding(Insets.all(16), built.root()));
            scene.bind(window);
            placeKeyboardOnFirstFrame(window, scene, built, System.out::println);
            window.show();
            System.out.println("--- reader " + options.id() + " \"" + entry.name() + "\" steps="
                    + steps.size() + " locale=" + options.locale().toLanguageTag() + " today="
                    + DocumentationDay.CLOCK.instant() + " presentation="
                    + (options.presentation() == null ? "as built" : options.presentation()));
            for (int i = 0; i < steps.size(); i++) {
                Step step = steps.get(i);
                int number = i + 1;
                Ui.postDelayed(() -> {
                    // Real keys go where the desktop sends them, which is a menu's own window
                    // while one is open: asking for the entry's window before each would close
                    // the menu. Before the first, the window is still asked for.
                    if (!options.realKeys() || number == 1) {
                        window.focus();
                    }
                    if (options.realKeys()) {
                        System.out.println("--- press " + number + " " + step.keys());
                        Ui.postDelayed(() -> System.out.println(
                                stepLine(number, step, scene.focusedWidget())), REAL_KEY_MILLIS);
                        return;
                    }
                    step.sendTo(scene);
                    System.out.println(stepLine(number, step, scene.focusedWidget()));
                }, options.stepAt(i));
            }
            long exitAfter = options.exitAt(steps.size());
            Ui.postDelayed(() -> {
                System.out.println("--- exit after " + exitAfter + " ms");
                window.requestClose();
            }, exitAfter);
            backend.runEventLoop();
        }
    }

    /**
     * Runs the entry's own opening and puts the keyboard in the widget it names on the scene's
     * first frame, right after that frame has laid the entry out, and prints the
     * {@code --- focus} line: not on a timer, which a slow start on a guest can beat. Replaces the
     * frame callback {@link Scene#bind} installed with one that still renders the scene.
     *
     * @param window the window the scene is bound to, not yet drawn
     * @param scene  the scene
     * @param built  the entry, built
     * @param out    where the focus line goes
     */
    public static void placeKeyboardOnFirstFrame(NativeWindow window, Scene scene, Built built,
                                                 Consumer<String> out) {
        boolean[] placed = {false};
        WindowPeer.of(window).setFrameCallback((renderer, frame) -> {
            scene.renderFrame(renderer.canvas(), frame);
            if (placed[0]) {
                return;
            }
            placed[0] = true;
            built.afterFirstFrame().run();
            if (built.focus() != null) {
                built.focus().requestFocus();
            }
            out.accept("--- focus " + describe(scene.focusedWidget()));
            window.requestFrame(); // what the opening and the focus changed is drawn next
        });
    }

    private static String describe(Widget<?> widget) {
        return widget == null ? "none" : widget.getClass().getSimpleName();
    }
}
