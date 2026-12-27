package limn.backend.lwjgl;

import limn.backend.NativeWindow;
import limn.backend.Platform;
import limn.backend.WindowConfig;
import limn.concurrent.Ui;
import limn.graphics.CanvasSurface;
import limn.graphics.CanvasSurfaces;
import limn.graphics.Color;
import limn.testfixtures.ChildOutput;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.egl.EGL14;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * The backend's own context for pictures off screen lives beside the windows' contexts, in either
 * order: a canvas surface made outside every frame while a window is open is drawn and the window
 * goes on drawing, and a window opened after such a surface draws with its own context.
 *
 * <p>On X11 the two were of two kinds, a window's through EGL and the hidden one's through GLX, and
 * a thread holds one kind at a time: with a window open the first surface ended the process (an X
 * error, {@code BadAccess} on {@code X_GLXMakeCurrent}), and a window opened after a surface never
 * had its context current, its frames going to the hidden one's.
 *
 * <p>Run in a JVM of its own, for the reasons {@link ClosedWindowTest} gives, and because the
 * failure is the end of the process.
 */
class OffscreenBesideWindowsTest {

    private static final int NO_DISPLAY = 3;

    @TempDir
    Path directory;

    @Test
    void aSurfaceMadeOutsideAFrameWithAWindowOpenIsDrawnAndTheWindowGoesOnDrawing() throws Exception {
        String output = child("window-first");
        assertTrue(output.contains("the window draws with its own context"), output);
        assertTrue(output.contains("a surface is drawn with the window open"), output);
        assertTrue(output.contains("the window draws with its own context after the surface"), output);
        assertTrue(output.contains("loop ended"), output);
    }

    @Test
    void aWindowOpenedAfterASurfaceMadeOutsideAFrameDrawsWithItsOwnContext() throws Exception {
        String output = child("surface-first");
        assertTrue(output.contains("a surface is drawn before the window"), output);
        assertTrue(output.contains("the window draws with its own context"), output);
        assertTrue(output.contains("a surface is drawn with the window open"), output);
        assertTrue(output.contains("the window draws with its own context after the surface"), output);
        assertTrue(output.contains("loop ended"), output);
    }

    private String child(String order) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        if (Platform.current().isMacOs()) {
            command.add("-XstartOnFirstThread");
        }
        command.add("-XX:ErrorFile=" + directory.resolve("hs_err_pid%p.log"));
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(Child.class.getName());
        command.add(order);
        Path log = directory.resolve("child.log");
        Process child = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean finished = child.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            child.destroyForcibly().waitFor();
        }
        String output = ChildOutput.read(log);
        assertTrue(finished, "the child never finished:\n" + output);
        Assumptions.assumeFalse(child.exitValue() == NO_DISPLAY, () -> "no window can be opened here:\n" + output);
        assertEquals(0, child.exitValue(), output);
        return output;
    }

    static final class Child {
        public static void main(String[] args) {
            boolean surfaceFirst = args[0].equals("surface-first");
            LwjglBackend backend;
            try {
                backend = new LwjglBackend();
            } catch (RuntimeException | LinkageError noDisplay) {
                System.out.println("no backend: " + noDisplay);
                System.exit(NO_DISPLAY);
                return;
            }
            try (backend) {
                if (surfaceFirst) {
                    System.out.println(surfaceDrawn() ? "a surface is drawn before the window"
                            : "a surface is NOT drawn before the window");
                }
                NativeWindow window = backend.createWindow(WindowConfig.of("beside", 160, 90).focusOnShow(false));
                window.setOpacity(0f); // shown, as tested, and not seen
                window.show();
                Ui.postDelayed(() -> {
                    System.out.println(drawsWithItsOwn((LwjglWindow) window) ? "the window draws with its own context"
                            : "the window does NOT draw with its own context");
                    System.out.println(surfaceDrawn() ? "a surface is drawn with the window open"
                            : "a surface is NOT drawn with the window open");
                }, 200);
                Ui.postDelayed(() -> { // frames of the window's have passed since the surface
                    System.out.println(drawsWithItsOwn((LwjglWindow) window)
                            ? "the window draws with its own context after the surface"
                            : "the window does NOT draw with its own context after the surface");
                    window.requestClose();
                }, 500);
                backend.runEventLoop();
            }
            System.out.println("loop ended");
        }

        /** A canvas surface made outside every frame, painted and read back. */
        private static boolean surfaceDrawn() {
            CanvasSurface surface = CanvasSurfaces.create(64, 64);
            try {
                surface.paint(1, canvas -> canvas.fillRect(0, 0, 64, 64, Color.rgb(0x2060E0)));
                ByteBuffer pixels = ByteBuffer.allocateDirect(surface.byteSize());
                surface.readPixels(pixels);
                return (pixels.get(0) & 0xFF) == 0x20 && (pixels.get(1) & 0xFF) == 0x60
                        && (pixels.get(2) & 0xFF) == 0xE0 && (pixels.get(3) & 0xFF) == 0xFF;
            } finally {
                surface.dispose();
            }
        }

        /**
         * Whether the window's context draws, and is the one that drew: where the backend made it
         * through EGL, on Linux, EGL has a context current on the thread after the window made its
         * own so. A make-current refused left none, and the pixel was the hidden window's.
         */
        private static boolean drawsWithItsOwn(LwjglWindow window) {
            boolean draws = window.contextDraws();
            boolean ownEgl = Platform.current().os() == Platform.Os.LINUX && window.contextRemakeable();
            return draws && (!ownEgl || EGL14.eglGetCurrentContext() != NULL);
        }
    }
}
