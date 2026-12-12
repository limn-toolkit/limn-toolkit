package limn.backend.lwjgl;

import limn.backend.spi.OffscreenPainter;
import limn.graphics.BlendMode;
import limn.graphics.Canvas;
import limn.graphics.CanvasSurface;
import limn.graphics.Color;
import limn.graphics.Gradient;
import limn.graphics.Image;
import limn.graphics.Images;
import limn.testing.HeadlessUi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link GlCanvasSurface} on a real device, in a window's context (a canvas drawing a frame into a
 * framebuffer of the test's): what the canvas paints into it is what {@link Images#render} would
 * have drawn, its bytes come out and go in in the device's layout, drawn again they show the same
 * picture as the {@link Image} of the same drawing, and it refuses to be used where its context is
 * not the current one.
 */
class GlCanvasSurfaceTest {

    private static final int W = 64;
    private static final int H = 48;

    private FontStore fonts;
    private HeadlessUi ui;
    private OffscreenPainter painter;
    private GlCanvas window;
    private int frameTexture;
    private int frameFbo;
    private final int[] viewport = new int[4];

    /** A scene with every kind of pixel: opaque, clear, and translucent over translucent. */
    private static final Consumer<Canvas> SCENE = c -> {
        c.fillRect(0, 0, W, H, Color.rgba(0x3366CC, 0.5f));
        c.fillCircle(20, 24, 14, Color.rgb(0xCC2020));
        c.fillCircle(44, 24, 14, Color.rgba(0xFF8019, 0.6f));
        c.fillRect(4, 4, 56, 6, Gradient.linear(4, 0, 60, 0, Color.rgba(0x00FF00, 0.2f), Color.rgb(0x0000FF)));
        c.setBlendMode(BlendMode.DESTINATION_OUT);
        c.fillCircle(32, 40, 5, Color.BLACK);
    };

    @BeforeEach
    void openContext() {
        HeadlessGl.assumeAvailable();
        ui = new HeadlessUi();
        fonts = new FontStore();
        painter = (w, h, k, p) -> GlOffscreen.paintHere(fonts, w, h, k, p);
        OffscreenPainter.install(painter);
        window = new GlCanvas(fonts);
        Gl.glGetIntegerv(GL33C.GL_VIEWPORT, viewport);
        frameTexture = Gl.glGenTextures();
        Gl.glBindTexture(GL33C.GL_TEXTURE_2D, frameTexture);
        Gl.glTexImage2D(GL33C.GL_TEXTURE_2D, 0, GL33C.GL_RGBA8, W, H, 0, GL33C.GL_RGBA, GL33C.GL_UNSIGNED_BYTE,
                (ByteBuffer) null);
        frameFbo = Gl.glGenFramebuffers();
        Gl.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, frameFbo);
        Gl.glFramebufferTexture2D(GL33C.GL_FRAMEBUFFER, GL33C.GL_COLOR_ATTACHMENT0, GL33C.GL_TEXTURE_2D,
                frameTexture, 0);
    }

    @AfterEach
    void closeContext() {
        if (window != null) {
            Gl.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, 0);
            Gl.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            Gl.glDeleteFramebuffers(frameFbo);
            Gl.glDeleteTextures(frameTexture);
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

    /** Runs {@code body} inside a frame of the test's window, drawn into its framebuffer. */
    private void frame(Consumer<GlCanvas> body) {
        Gl.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, frameFbo);
        Gl.glViewport(0, 0, W, H);
        window.beginFrame(W, H, 1);
        try {
            window.clear(Color.TRANSPARENT);
            body.accept(window);
        } finally {
            window.endFrame();
        }
    }

    /** The window's framebuffer as it stands, bottom-up and premultiplied. */
    private byte[] framePixels() {
        ByteBuffer read = MemoryUtil.memAlloc(W * H * 4);
        try {
            Gl.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, frameFbo);
            Gl.glPixelStorei(GL33C.GL_PACK_ALIGNMENT, 1);
            Gl.glReadPixels(0, 0, W, H, GL33C.GL_RGBA, GL33C.GL_UNSIGNED_BYTE, read);
            byte[] bytes = new byte[W * H * 4];
            read.get(0, bytes);
            return bytes;
        } finally {
            MemoryUtil.memFree(read);
        }
    }

    private static byte[] read(CanvasSurface surface) {
        ByteBuffer target = MemoryUtil.memAlloc(surface.byteSize());
        try {
            surface.readPixels(target);
            byte[] bytes = new byte[surface.byteSize()];
            target.get(0, bytes);
            return bytes;
        } finally {
            MemoryUtil.memFree(target);
        }
    }

    /** The largest difference of any channel of any pixel, and where the first such one is. */
    private static String compare(byte[] expected, byte[] actual, int tolerance, boolean exactAtEnds) {
        assertEquals(expected.length, actual.length, "sizes");
        int worst = 0;
        for (int i = 0; i < expected.length; i++) {
            int e = expected[i] & 0xff;
            int a = actual[i] & 0xff;
            int alpha = expected[i - i % 4 + 3] & 0xff;
            int allowed = exactAtEnds && (alpha == 0 || alpha == 255) ? 0 : tolerance;
            int difference = Math.abs(e - a);
            if (difference > allowed) {
                return "byte " + i + " (pixel " + (i / 4 % W) + "," + (i / 4 / W) + " channel " + (i % 4) + ", alpha "
                        + alpha + "): expected " + e + ", was " + a;
            }
            worst = Math.max(worst, difference);
        }
        return null;
    }

    /** {@code image}'s bytes as a surface holds them: premultiplied, bottom-up. */
    private static byte[] deviceLayout(Image image) {
        byte[] straight = image.pixels();
        int w = image.width();
        int h = image.height();
        byte[] device = new byte[straight.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int from = (y * w + x) * 4;
                int to = ((h - 1 - y) * w + x) * 4;
                int a = straight[from + 3] & 0xff;
                for (int c = 0; c < 3; c++) {
                    device[to + c] = (byte) (((straight[from + c] & 0xff) * a + 127) / 255);
                }
                device[to + 3] = (byte) a;
            }
        }
        return device;
    }

    @Test
    void whatIsPaintedIsWhatImagesRenderDrawsInTheDevicesLayout() {
        Image[] image = new Image[1];
        CanvasSurface[] surface = new CanvasSurface[1];
        frame(f -> {
            surface[0] = create(W, H);
            assertFalse(surface[0].hasPicture(), "a new surface has no picture");
            surface[0].paint(1, SCENE);
            assertTrue(surface[0].hasPicture());
            image[0] = Images.render(W, H, 1, SCENE);
        });
        byte[] bytes = new byte[W * H * 4];
        frame(f -> System.arraycopy(read(surface[0]), 0, bytes, 0, bytes.length));
        // The image went through a division by alpha and back: a translucent pixel may be one off.
        String difference = compare(deviceLayout(image[0]), bytes, 1, true);
        assertEquals(null, difference, "the surface's bytes against the image's, premultiplied and bottom-up");
        int bottomRowOfTheHole = ((H - 1 - 40) * W + 32) * 4;
        assertEquals(0, bytes[bottomRowOfTheHole + 3], "the eraser's hole, at its row counted from the bottom");
        frame(f -> surface[0].dispose());
    }

    @Test
    void writtenBytesDrawnAgainShowTheSamePictureAsTheImage() {
        byte[][] viaSurface = new byte[1][];
        byte[][] viaImage = new byte[1][];
        CanvasSurface[] made = new CanvasSurface[2];
        ByteBuffer shared = MemoryUtil.memAlloc(W * H * 4);
        try {
            // One surface paints and is read into a buffer standing for the mapped file; another,
            // as a second process's would, is written from it and drawn.
            frame(f -> {
                made[0] = create(W, H);
                made[0].paint(1, SCENE);
                made[0].readPixels(shared);
                made[1] = create(W, H);
                made[1].writePixels(shared);
                f.drawSurface(made[1], 0, 0, W, H);
            });
            viaSurface[0] = framePixels();
            Image[] image = new Image[1];
            frame(f -> image[0] = Images.render(W, H, 1, SCENE));
            frame(f -> f.drawImage(image[0], 0, 0, W, H));
            viaImage[0] = framePixels();
            assertEquals(null, compare(viaImage[0], viaSurface[0], 1, true),
                    "drawn from written bytes against drawn from the image");
            frame(f -> {
                f.drawSurface(made[0], 0, 0, W, H);
            });
            assertEquals(null, compare(viaSurface[0], framePixels(), 0, false),
                    "the painted surface and the one written from its bytes draw exactly alike");
        } finally {
            MemoryUtil.memFree(shared);
            frame(f -> {
                made[0].dispose();
                made[1].dispose();
            });
        }
    }

    @Test
    void paintingInsideAFrameLeavesTheFrameAsItWas() {
        frame(f -> {
            f.fillRect(0, 0, 16, 16, Color.rgb(0x2050C0)); // queued before
            CanvasSurface surface = create(8, 8);
            surface.paint(1, c -> c.fillRect(0, 0, 8, 8, Color.rgb(0xFF0000)));
            assertSame(f, GlCanvas.current(), "the frame's canvas is the current one again");
            f.fillRect(16, 0, 16, 16, Color.rgb(0x10A070)); // drawn after
            f.drawSurface(surface, 40, 0, 8, 8);
            f.drawSurface(surface, 40, 0, 8, 8);
            surface.dispose(); // what was queued against it is drawn first
        });
        byte[] pixels = framePixels();
        int topRow = H - 1 - 4;
        assertEquals(0x20, pixels[(topRow * W + 4) * 4] & 0xff, "what was queued before is in the frame");
        assertEquals(0x10, pixels[(topRow * W + 20) * 4] & 0xff, "and what was drawn after");
        assertEquals(0xFF, pixels[(topRow * W + 44) * 4] & 0xff, "and the surface, the right way up");
    }

    @Test
    void aNewSurfaceReadsTransparentAndANewSizeDropsThePicture() {
        frame(f -> {
            CanvasSurface surface = create(W, H);
            byte[] bytes = read(surface);
            for (byte b : bytes) {
                assertEquals(0, b, "transparent before any picture");
            }
            surface.paint(1, c -> c.fillRect(0, 0, W, H, Color.WHITE));
            surface.resize(W, H);
            assertTrue(surface.hasPicture(), "the same size keeps it");
            surface.resize(W / 2, H);
            assertFalse(surface.hasPicture(), "another size drops it");
            assertEquals(W / 2 * H * 4, surface.byteSize());
            assertEquals(0, read(surface)[3], "and reads transparent");
            surface.dispose();
            assertEquals(0, surface.widthPx(), "a disposed surface has no size");
            assertFalse(surface.hasPicture());
            surface.dispose(); // idempotent
            assertThrows(IllegalStateException.class, () -> surface.paint(1, c -> { }));
        });
    }

    @Test
    void aReadThroughAPackBufferGivesTheBytesOfTheDirectRead() {
        frame(f -> {
            CanvasSurface surface = create(W, H);
            try {
                surface.paint(1, SCENE);
                PackBufferRead.forced = false;
                byte[] direct = read(surface);
                long without = ((GlCanvasSurface) surface).stats().textureBytes();
                PackBufferRead.forced = true;
                byte[] buffered = read(surface);
                assertEquals(null, compare(direct, buffered, 0, true), "the same bytes, either way");
                assertEquals(without + W * H * 4, ((GlCanvasSurface) surface).stats().textureBytes(),
                        "the pack buffer is counted, four bytes a pixel");
                assertEquals(0, Gl.glGetInteger(GL33C.GL_PIXEL_PACK_BUFFER_BINDING), "and is left unbound");

                // A second picture and a second read through the same buffer: nothing of the first.
                surface.paint(1, c -> c.fillRect(0, 0, W, H, Color.rgb(0x00FF00)));
                byte[] green = read(surface);
                assertEquals(0xFF, green[1] & 0xff, "the new picture");
                assertEquals(0xFF, green[green.length - 3] & 0xff, "to its last pixel");

                // Read into the middle of a larger buffer, the bytes land at its position.
                ByteBuffer larger = MemoryUtil.memCalloc(W * H * 4 + 8);
                try {
                    surface.readPixels(larger.position(8));
                    assertEquals(0, larger.getInt(0), "nothing before the position");
                    assertEquals(0xFF, larger.get(8 + 1) & 0xff, "the picture from the position on");
                } finally {
                    MemoryUtil.memFree(larger);
                }

                // A new size makes a new buffer of that size.
                surface.resize(W / 2, H / 2);
                surface.paint(1, c -> c.fillRect(0, 0, W, H, Color.WHITE));
                byte[] smaller = read(surface);
                assertEquals(W / 2 * (H / 2) * 4, smaller.length);
                assertEquals(0xFF, smaller[smaller.length - 1] & 0xff, "whole at the new size");
            } finally {
                PackBufferRead.forced = null;
                surface.dispose();
            }
        });
    }

    @Test
    void aLostContextDropsThePictureAndTheNextPaintMakesItAgain() {
        frame(f -> {
            CanvasSurface surface = create(8, 8);
            surface.paint(1, c -> c.fillRect(0, 0, 8, 8, Color.WHITE));
            int before = ((GlCanvasSurface) surface).texture();
            window.surfaceHome().contextLost(); // the names are forgotten, as a lost context's are
            assertFalse(surface.hasPicture());
            Gl.glDeleteTextures(before); // the test's context is not lost: let the old ones go here
            surface.paint(1, c -> c.fillRect(0, 0, 8, 8, Color.rgb(0x00FF00)));
            assertTrue(surface.hasPicture());
            assertEquals(0xFF, read(surface)[1] & 0xff, "painted again");
            surface.dispose();
        });
    }

    @Test
    void itIsUsedOnlyWhereItsContextIsCurrent() {
        CanvasSurface[] surface = new CanvasSurface[1];
        frame(f -> surface[0] = create(8, 8));
        IllegalStateException outside = assertThrows(IllegalStateException.class,
                () -> surface[0].paint(1, c -> { }), "outside its window's frames");
        assertTrue(outside.getMessage().contains("inside that window's"), outside.getMessage());
        GlCanvas other = new GlCanvas(fonts);
        try {
            Gl.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, frameFbo);
            other.beginFrame(W, H, 1);
            try {
                ByteBuffer right = MemoryUtil.memAlloc(8 * 8 * 4);
                try {
                    assertThrows(IllegalStateException.class, () -> surface[0].writePixels(right),
                            "in another window's frame");
                } finally {
                    MemoryUtil.memFree(right);
                }
                other.drawSurface(surface[0], 0, 0, 8, 8); // logged, and nothing drawn
            } finally {
                other.endFrame();
            }
        } finally {
            other.dispose();
        }
        frame(f -> {
            ByteBuffer small = MemoryUtil.memAlloc(8 * 8 * 4 - 1);
            ByteBuffer heap = ByteBuffer.allocate(8 * 8 * 4);
            try {
                assertThrows(IllegalArgumentException.class, () -> surface[0].readPixels(small), "too small");
                assertThrows(IllegalArgumentException.class, () -> surface[0].writePixels(small), "too small");
                assertThrows(IllegalArgumentException.class, () -> surface[0].readPixels(heap), "not direct");
                assertThrows(IllegalArgumentException.class, () -> surface[0].paint(0, c -> { }), "no scale");
                heap.put(0, (byte) 0xFF).put(3, (byte) 0xFF);
                surface[0].writePixels(heap); // a heap buffer is written, staged
                assertEquals(0xFF, read(surface[0])[0] & 0xff);
            } finally {
                MemoryUtil.memFree(small);
                surface[0].dispose();
            }
        });
    }

    /** As {@link limn.graphics.CanvasSurfaces#create} answers inside a frame, without a backend installed. */
    private static CanvasSurface create(int width, int height) {
        return GlCanvas.current().surfaceHome().create(width, height);
    }
}
