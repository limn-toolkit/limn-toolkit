package limn.backend.lwjgl;

import limn.backend.Platform;
import limn.backend.WindowConfig;
import limn.concurrent.Ui;
import limn.testfixtures.ChildOutput;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A window is put on screen with its first frame and not before. One born on screen stood there
 * empty for as long as the application took to build its scene and reach the loop, and for that long
 * it answered nothing the desktop sent it: NVDA, asking the window that had come to the front what
 * it was, waited on it for 0.6 to 1.1 s and its watchdog gave up at half a second (Windows 11,
 * 2026-12-22, six starts in twenty-one; none in nine with the window kept back).
 *
 * <p><b>Run in a JVM of its own</b>, as every test that holds a real window is: a backend installs
 * the toolkit's services process-wide and terminates GLFW when it closes. The child prints what each
 * window answered at each moment, and the lines are what is asserted.
 */
class WindowAppearsWithItsFirstFrameTest {

    /** What the child exits with when this machine cannot open a window at all. */
    private static final int NO_DISPLAY = 3;

    @TempDir
    Path directory;

    @Test
    void aWindowIsOnScreenOnlyOnceItsFirstFrameIsDrawn() throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        if (Platform.current().isMacOs()) {
            command.add("-XstartOnFirstThread"); // Cocoa windows exist on the first thread only
        }
        command.add("-XX:ErrorFile=" + directory.resolve("hs_err_pid%p.log"));
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(Child.class.getName());
        // To a file rather than a pipe, so a child that hangs cannot hang the read as well.
        Path log = directory.resolve("child.log");
        Process child = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        boolean finished = child.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            child.destroyForcibly().waitFor();
        }
        String output = ChildOutput.read(log);
        assertTrue(finished, "the child never finished:\n" + output);
        Assumptions.assumeFalse(child.exitValue() == NO_DISPLAY,
                () -> "no window can be opened here:\n" + output);
        assertEquals(0, child.exitValue(), output);

        // Before the loop: the application has shown them, and the desktop has none of them.
        assertTrue(output.contains("before the loop: drawn visible=true onScreen=false"), output);
        assertTrue(output.contains("before the loop: undrawn visible=true onScreen=false"), output);
        assertTrue(output.contains("before the loop: shown visible=true onScreen=false"), output);
        assertTrue(output.contains("before the loop: kept visible=false onScreen=false"), output);
        assertTrue(output.contains("before the loop: taken visible=false onScreen=false"), output);

        // The first frame is drawn with the window still kept back, and the next with it on screen.
        assertTrue(output.contains("frame 1 of drawn: onScreen=false"), output);
        assertTrue(output.contains("frame 2 of drawn: onScreen=true"), output);
        assertTrue(output.contains("frame 1 of shown: onScreen=false"), output);
        assertTrue(output.contains("frame 2 of shown: onScreen=true"), output);

        // A first frame that threw is not waited for twice: the window is on screen for the next.
        assertTrue(output.contains("frame 1 of broken: onScreen=false"), output);
        assertTrue(output.contains("frame 2 of broken: onScreen=true"), output);

        // Settled: what was shown is on screen, the window nobody draws in included, and what was
        // never shown, or hidden before its first frame, is not.
        assertTrue(output.contains("settled: drawn visible=true onScreen=true"), output);
        assertTrue(output.contains("settled: undrawn visible=true onScreen=true"), output);
        assertTrue(output.contains("settled: shown visible=true onScreen=true"), output);
        assertTrue(output.contains("settled: kept visible=false onScreen=false"), output);
        assertTrue(output.contains("settled: taken visible=false onScreen=false"), output);

        // Hidden and shown again, a window something was drawn in comes back at once, and so does
        // one that was drawn hidden for a while and is shown late.
        assertTrue(output.contains("hidden again: drawn visible=false onScreen=false"), output);
        assertTrue(output.contains("shown again: drawn visible=true onScreen=true"), output);
        assertTrue(output.contains("shown late: kept visible=true onScreen=true"), output);

        // And the desktop is still there for a window opened after all of that: on Wayland a
        // frame presented by a hidden window ended the connection, which the windows already open
        // did not show and the next one to be made did.
        assertTrue(output.contains("opened afterwards: late visible=true onScreen=true"), output);
        assertTrue(output.contains("loop ended"), output);
    }

    /** The child: six windows, each asked what it is before the loop, at its frames and afterwards, and one more. */
    static final class Child {

        private static final Map<String, LwjglWindow> WINDOWS = new LinkedHashMap<>();
        private static final Map<String, Integer> FRAMES = new LinkedHashMap<>();

        public static void main(String[] args) {
            LwjglBackend backend;
            try {
                backend = new LwjglBackend();
            } catch (RuntimeException | LinkageError noDisplay) {
                System.out.println("no backend: " + noDisplay);
                System.exit(NO_DISPLAY);
                return;
            }
            try (backend) {
                // Shown, since that is what is tested, but not seen: fully transparent and taking
                // no focus.
                open(backend, "drawn", true, true);       // starts shown, and something draws in it
                open(backend, "undrawn", true, false);    // starts shown, and nothing ever draws in it
                open(backend, "shown", false, true).show();   // starts hidden, shown before the loop
                open(backend, "kept", false, true);       // starts hidden and is never shown
                open(backend, "taken", true, true).hide();    // starts shown, hidden before its frame
                open(backend, "broken", true, true);      // starts shown, and its first frame throws
                report("before the loop");
                whenOnScreen("drawn", () -> Ui.postDelayed(() -> settled(backend), 300));
                backend.runEventLoop();
            }
            System.out.println("loop ended");
        }

        private static LwjglWindow open(LwjglBackend backend, String name, boolean visible, boolean drawn) {
            LwjglWindow window = (LwjglWindow) backend.createWindow(
                    WindowConfig.of(name, 160, 90).visible(visible).focusOnShow(false));
            window.setOpacity(0f);
            if (drawn) {
                window.setFrameCallback((renderer, frame) -> {
                    int count = FRAMES.merge(name, 1, Integer::sum);
                    if (count <= 2) {
                        System.out.println("frame " + count + " of " + name + ": onScreen=" + window.isOnScreen());
                    }
                    if (count == 1 && name.equals("broken")) {
                        throw new IllegalStateException("the first frame of a window whose drawing fails");
                    }
                });
            }
            WINDOWS.put(name, window);
            return window;
        }

        private static void report(String moment) {
            WINDOWS.forEach((name, window) -> System.out.println(moment + ": " + name
                    + " visible=" + window.isVisible() + " onScreen=" + window.isOnScreen()));
        }

        /** Runs {@code then} once the desktop has the window on screen, however long this machine takes. */
        private static void whenOnScreen(String name, Runnable then) {
            if (WINDOWS.get(name).isOnScreen()) {
                then.run();
            } else {
                Ui.postDelayed(() -> whenOnScreen(name, then), 10);
            }
        }

        private static void settled(LwjglBackend backend) {
            report("settled");
            LwjglWindow drawn = WINDOWS.get("drawn");
            drawn.hide();
            System.out.println("hidden again: drawn visible=" + drawn.isVisible() + " onScreen=" + drawn.isOnScreen());
            drawn.show();
            System.out.println("shown again: drawn visible=" + drawn.isVisible() + " onScreen=" + drawn.isOnScreen());
            WINDOWS.get("kept").show(); // drawn hidden since the loop began
            open(backend, "late", true, true);
            whenOnScreen("late", () -> whenOnScreen("kept", () -> {
                LwjglWindow kept = WINDOWS.get("kept");
                LwjglWindow late = WINDOWS.get("late");
                System.out.println("shown late: kept visible=" + kept.isVisible() + " onScreen=" + kept.isOnScreen());
                System.out.println("opened afterwards: late visible=" + late.isVisible()
                        + " onScreen=" + late.isOnScreen());
                WINDOWS.values().forEach(LwjglWindow::requestClose);
            }));
        }
    }
}
