package limn.backend.lwjgl;

import limn.backend.Platform;
import limn.backend.spi.OffscreenPainter;
import limn.graphics.CanvasSurface;
import limn.graphics.Color;
import limn.graphics.Image;
import limn.graphics.Images;
import limn.testing.HeadlessUi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * A frame handed from one process to another through a file both map, as an application hands its
 * frames to a compositor: the other process ({@link CanvasSurfaceProducer}) paints a
 * {@link CanvasSurface} with its backend's own context and reads it into the file; this one writes
 * the file's bytes into a surface of a window's context, draws it, and reads the window back.
 *
 * <p>Two things are asked: that the picture is the one {@link Images#render} and
 * {@link limn.graphics.Canvas#drawImage} show of the same drawing, and that hundreds of frames,
 * each one colour all over, arrive whole, never two of them mixed.
 */
class CanvasSurfaceHandoffTest {

    @TempDir
    Path directory;

    private FontStore fonts;
    private HeadlessUi ui;
    private OffscreenPainter painter;
    private GlCanvas window;
    private int frameTexture;
    private int frameFbo;
    private int width;
    private int height;
    private final int[] viewport = new int[4];

    @BeforeEach
    void openContext() {
        HeadlessGl.assumeAvailable();
        ui = new HeadlessUi();
        fonts = new FontStore();
        painter = (w, h, k, p) -> GlOffscreen.paintHere(fonts, w, h, k, p);
        OffscreenPainter.install(painter);
        window = new GlCanvas(fonts);
        Gl.glGetIntegerv(GL33C.GL_VIEWPORT, viewport);
    }

    @AfterEach
    void closeContext() {
        if (frameFbo != 0) {
            Gl.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, 0);
            Gl.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            Gl.glDeleteFramebuffers(frameFbo);
            Gl.glDeleteTextures(frameTexture);
        }
        if (window != null) {
            window.dispose();
        }
        if (painter != null) {
            OffscreenPainter.uninstall(painter);
        }
        if (fonts != null) {
            fonts.close();
        }
        if (ui != null) {
            ui.close();
        }
    }

    private void windowOfSize(int w, int h) {
        width = w;
        height = h;
        frameTexture = Gl.glGenTextures();
        Gl.glBindTexture(GL33C.GL_TEXTURE_2D, frameTexture);
        Gl.glTexImage2D(GL33C.GL_TEXTURE_2D, 0, GL33C.GL_RGBA8, w, h, 0, GL33C.GL_RGBA, GL33C.GL_UNSIGNED_BYTE,
                (ByteBuffer) null);
        frameFbo = Gl.glGenFramebuffers();
        Gl.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, frameFbo);
        Gl.glFramebufferTexture2D(GL33C.GL_FRAMEBUFFER, GL33C.GL_COLOR_ATTACHMENT0, GL33C.GL_TEXTURE_2D,
                frameTexture, 0);
    }

    private void frame(Consumer<GlCanvas> body) {
        Gl.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, frameFbo);
        Gl.glViewport(0, 0, width, height);
        window.beginFrame(width, height, 1);
        try {
            window.clear(Color.TRANSPARENT);
            body.accept(window);
        } finally {
            window.endFrame();
        }
    }

    private byte[] framePixels() {
        ByteBuffer read = MemoryUtil.memAlloc(width * height * 4);
        try {
            Gl.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, frameFbo);
            Gl.glPixelStorei(GL33C.GL_PACK_ALIGNMENT, 1);
            Gl.glReadPixels(0, 0, width, height, GL33C.GL_RGBA, GL33C.GL_UNSIGNED_BYTE, read);
            byte[] bytes = new byte[width * height * 4];
            read.get(0, bytes);
            return bytes;
        } finally {
            MemoryUtil.memFree(read);
        }
    }

    private Process producer(Path file, String mode, int count) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        if (Platform.current().isMacOs()) {
            command.add("-XstartOnFirstThread");
        }
        command.add("-Dlimn.macos.agent=true");
        String angle = System.getProperty("limn.backend.angle");
        if (angle != null) {
            command.add("-Dlimn.backend.angle=" + angle);
        }
        if (HeadlessGl.isSoftware()) {
            command.add("-Dlimn.backend.macSoftwareGl=true"); // two renderers would not draw one picture
        }
        command.add("-XX:ErrorFile=" + directory.resolve("hs_err_pid%p.log"));
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(CanvasSurfaceProducer.class.getName());
        command.add(file.toString());
        command.add(mode);
        command.add(width + "x" + height);
        command.add(Integer.toString(count));
        return new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(directory.resolve("producer.log").toFile()).start();
    }

    private String producerLog() throws Exception {
        return Files.readString(directory.resolve("producer.log"),
                java.nio.charset.Charset.forName(System.getProperty("native.encoding", "UTF-8")));
    }

    /** Waits for frame {@code k}, or fails with the producer's log; skips where it has no context. */
    private void awaitFrame(MappedByteBuffer file, Process child, int k) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
        while ((int) CanvasSurfaceProducer.INT.getAcquire(file, CanvasSurfaceProducer.PUBLISHED) < k) {
            if (!child.isAlive()) {
                String log = producerLog();
                Assumptions.assumeFalse(log.contains("no picture can be drawn off screen"),
                        () -> "no context in the producer here:\n" + log);
                fail("the producer ended before frame " + k + ":\n" + log);
            }
            if (System.nanoTime() > deadline) {
                child.destroyForcibly();
                fail("no frame " + k + " in 90 s:\n" + producerLog());
            }
            Thread.onSpinWait();
        }
    }

    private void finish(Process child) throws Exception {
        assertTrue(child.waitFor(60, TimeUnit.SECONDS), "the producer never finished:\n" + producerLog());
        assertEquals(0, child.exitValue(), producerLog());
        assertTrue(producerLog().contains("OK"), producerLog());
    }

    @Test
    void aFrameFromAnotherProcessShowsThePictureTheImageShows() throws Exception {
        windowOfSize(160, 120);
        Path path = directory.resolve("frames.rgba");
        MappedByteBuffer file = CanvasSurfaceProducer.map(path, width, height);
        Process child = producer(path, "scene", 1);
        awaitFrame(file, child, 1);
        CanvasSurface[] surface = new CanvasSurface[1];
        frame(f -> {
            surface[0] = f.surfaceHome().create(width, height);
            surface[0].writePixels(CanvasSurfaceProducer.slot(file, 1, width, height));
            f.drawSurface(surface[0], 0, 0, width, height);
        });
        byte[] viaSurface = framePixels();
        CanvasSurfaceProducer.INT.setRelease(file, CanvasSurfaceProducer.TAKEN, 1);
        finish(child);
        Image[] image = new Image[1];
        frame(f -> image[0] = Images.render(width, height, 1, CanvasSurfaceProducer.scene(width, height)));
        frame(f -> f.drawImage(image[0], 0, 0, width, height));
        byte[] viaImage = framePixels();
        frame(f -> surface[0].dispose());
        int opaqueOrClear = 0;
        for (int i = 0; i < viaImage.length; i++) {
            int expected = viaImage[i] & 0xff;
            int actual = viaSurface[i] & 0xff;
            int alpha = viaImage[i - i % 4 + 3] & 0xff;
            boolean exact = alpha == 0 || alpha == 255;
            if (exact && i % 4 == 3) {
                opaqueOrClear++;
            }
            // The image went through a division by alpha and back on the processor: a translucent
            // pixel may come out one code off. An opaque or clear one may not.
            if (Math.abs(expected - actual) > (exact ? 0 : 1)) {
                fail("pixel " + (i / 4 % width) + "," + (i / 4 / width) + " channel " + i % 4 + " (alpha " + alpha
                        + "): the image shows " + expected + ", the frame from the other process " + actual);
            }
        }
        assertTrue(opaqueOrClear > 0 && opaqueOrClear < width * height, "the scene has both kinds of pixel");
    }

    @Test
    void hundredsOfFramesFromAnotherProcessArriveWholeNeverMixed() throws Exception {
        windowOfSize(128, 96);
        int count = 300;
        Path path = directory.resolve("frames.rgba");
        MappedByteBuffer file = CanvasSurfaceProducer.map(path, width, height);
        Process child = producer(path, "frames", count);
        CanvasSurface[] surface = new CanvasSurface[1];
        frame(f -> surface[0] = f.surfaceHome().create(width, height));
        try {
            for (int k = 1; k <= count; k++) {
                awaitFrame(file, child, k);
                ByteBuffer slot = CanvasSurfaceProducer.slot(file, k, width, height);
                int expected = CanvasSurfaceProducer.colour(k);
                checkWhole(k, expected, "in the file", slot::get);
                frame(f -> {
                    surface[0].writePixels(slot);
                    f.drawSurface(surface[0], 0, 0, width, height);
                });
                byte[] shown = framePixels();
                checkWhole(k, expected, "on the window", i -> shown[i]);
                CanvasSurfaceProducer.INT.setRelease(file, CanvasSurfaceProducer.TAKEN, k);
            }
        } finally {
            frame(f -> surface[0].dispose());
        }
        finish(child);
    }

    private interface Bytes {
        byte get(int index);
    }

    private void checkWhole(int k, int rgb, String where, Bytes pixels) {
        for (int p = 0; p < width * height; p++) {
            int r = pixels.get(p * 4) & 0xff;
            int g = pixels.get(p * 4 + 1) & 0xff;
            int b = pixels.get(p * 4 + 2) & 0xff;
            int a = pixels.get(p * 4 + 3) & 0xff;
            if (r != (rgb >> 16 & 0xff) || g != (rgb >> 8 & 0xff) || b != (rgb & 0xff) || a != 255) {
                fail("frame " + k + " " + where + ": pixel " + p % width + "," + p / width + " is " + r + "," + g + ","
                        + b + "," + a + ", not frame " + k + "'s " + (rgb >> 16 & 0xff) + "," + (rgb >> 8 & 0xff) + ","
                        + (rgb & 0xff) + ",255");
            }
        }
    }
}
