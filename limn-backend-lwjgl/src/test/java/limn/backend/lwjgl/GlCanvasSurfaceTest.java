package limn.backend.lwjgl;

import limn.backend.spi.OffscreenPainter;
import limn.components.BackdropPanel;
import limn.components.Elevation;
import limn.components.Label;
import limn.components.ProgressBar;
import limn.components.ScrollView;
import limn.components.Surface;
import limn.concurrent.Ui;
import limn.graphics.BlendMode;
import limn.graphics.Canvas;
import limn.graphics.CanvasSurface;
import limn.graphics.Color;
import limn.graphics.Fonts;
import limn.graphics.Gradient;
import limn.graphics.Image;
import limn.graphics.Images;
import limn.graphics.Rect;
import limn.math.Vec2;
import limn.scene.Constraints;
import limn.scene.FrameDamage;
import limn.scene.Insets;
import limn.scene.Scene;
import limn.scene.Size;
import limn.scene.Widget;
import limn.scene.layout.Column;
import limn.scene.layout.Opacity;
import limn.scene.layout.Padding;
import limn.scene.layout.Row;
import limn.scene.layout.SizedBox;
import limn.scene.layout.Stack;
import limn.testing.HeadlessUi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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
    void aRectangleReadsTheBytesTheWholeReadGivesForIt() {
        frame(f -> {
            for (boolean buffered : new boolean[] {false, true}) {
                PackBufferRead.forced = buffered;
                CanvasSurface surface = create(W, H);
                ByteBuffer target = MemoryUtil.memCalloc(W * H * 4 + 8);
                try {
                    surface.paint(1, SCENE);
                    // The rectangle first: the pack buffer it makes must hold the whole read after it.
                    int[][] rects = {{5, 3, 17, 11}, {0, 0, 1, 1}, {W - 1, H - 1, 1, 1}, {0, 0, W, H}, {W - 9, 0, 9, H}};
                    byte[][] parts = new byte[rects.length][];
                    for (int i = 0; i < rects.length; i++) {
                        int[] r = rects[i];
                        surface.readPixels(target.position(4), r[0], r[1], r[2], r[3]);
                        assertEquals(4, target.position(), "the position stays");
                        parts[i] = new byte[r[2] * r[3] * 4];
                        target.get(4, parts[i]);
                    }
                    byte[] whole = read(surface);
                    for (int i = 0; i < rects.length; i++) {
                        int[] r = rects[i];
                        for (int row = 0; row < r[3]; row++) {
                            int from = ((H - r[1] - r[3] + row) * W + r[0]) * 4;
                            assertArrayEquals(Arrays.copyOfRange(whole, from, from + r[2] * 4),
                                    Arrays.copyOfRange(parts[i], row * r[2] * 4, (row + 1) * r[2] * 4),
                                    "rectangle " + i + ", row " + row + ", pack buffer " + buffered);
                        }
                    }
                    assertEquals(W * H * (buffered ? 12L : 8L), ((GlCanvasSurface) surface).stats().textureBytes(),
                            "the pack buffer served every one of them, and was not refused on the way");
                    target.position(0);
                    int[][] refused = {{-1, 0, 2, 2}, {0, -1, 2, 2}, {0, 0, 0, 2}, {0, 0, 2, 0}, {W - 1, 0, 2, 1},
                        {0, H - 1, 1, 2}, {1, 0, Integer.MAX_VALUE, 1}};
                    for (int[] r : refused) {
                        assertThrows(IllegalArgumentException.class,
                                () -> surface.readPixels(target, r[0], r[1], r[2], r[3]), Arrays.toString(r));
                    }
                    assertThrows(IllegalArgumentException.class,
                            () -> surface.readPixels(target.limit(15), 0, 0, 2, 2), "too small");
                    assertThrows(IllegalArgumentException.class,
                            () -> surface.readPixels(ByteBuffer.allocate(16), 0, 0, 2, 2), "not direct");
                } finally {
                    PackBufferRead.forced = null;
                    MemoryUtil.memFree(target.clear());
                    surface.dispose();
                }
            }
        });
    }

    /**
     * A rectangle written out of a whole picture: the surface holds that picture's bytes inside it
     * and its own outside, at every edge and down to one pixel, from a direct buffer and a heap one.
     */
    @Test
    void aRectangleWrittenLeavesTheRestOfThePicture() {
        byte[] noise = new byte[W * H * 4];
        new Random(5).nextBytes(noise);
        int[][] rects = {{5, 3, 17, 11}, {0, 0, 1, 1}, {W - 1, 0, 1, 1}, {0, H - 1, 1, 1}, {W - 1, H - 1, 1, 1},
            {31, 20, 1, 1}, {0, 7, W, 5}, {9, 0, 4, H}, {0, 4, 3, 9}, {W - 3, 4, 3, 9}, {4, 0, 9, 3},
            {4, H - 3, 9, 3}, {0, 0, W, H}};
        frame(f -> {
            CanvasSurface surface = create(W, H);
            // Exactly to the picture's end: the last rectangles would read past a buffer misaddressed.
            ByteBuffer direct = MemoryUtil.memAlloc(W * H * 4 + 12);
            ByteBuffer heap = ByteBuffer.allocate(W * H * 4 + 12);
            try {
                for (ByteBuffer source : List.of(direct, heap)) {
                    source.put(12, noise).position(12);
                    for (int[] r : rects) {
                        surface.paint(1, SCENE);
                        byte[] expected = read(surface);
                        for (int row = H - r[1] - r[3]; row < H - r[1]; row++) {
                            int from = (row * W + r[0]) * 4;
                            System.arraycopy(noise, from, expected, from, r[2] * 4);
                        }
                        surface.writePixels(source, r[0], r[1], r[2], r[3]);
                        String what = Arrays.toString(r) + ", direct " + source.isDirect();
                        assertEquals(null, compare(expected, read(surface), 0, true), what);
                        assertEquals(12, source.position(), "the position stays, " + what);
                        assertEquals(0, Gl.glGetInteger(GL33C.GL_UNPACK_ROW_LENGTH), "for the next upload, " + what);
                    }
                }
            } finally {
                MemoryUtil.memFree(direct.clear());
                surface.dispose();
            }
        });
    }

    @Test
    void aRectangleIsWrittenOnlyIntoAPictureThatHoldsIt() {
        frame(f -> {
            CanvasSurface surface = create(W, H);
            ByteBuffer source = MemoryUtil.memCalloc(W * H * 4);
            try {
                assertThrows(IllegalStateException.class, () -> surface.writePixels(source, 0, 0, 2, 2), "new");
                assertFalse(surface.hasPicture(), "and it made none");
                surface.paint(1, SCENE);
                byte[] before = read(surface);
                int[][] refused = {{-1, 0, 2, 2}, {0, -1, 2, 2}, {0, 0, 0, 2}, {0, 0, 2, 0}, {W - 1, 0, 2, 1},
                    {0, H - 1, 1, 2}, {1, 0, Integer.MAX_VALUE, 1}};
                for (int[] r : refused) {
                    assertThrows(IllegalArgumentException.class,
                            () -> surface.writePixels(source, r[0], r[1], r[2], r[3]), Arrays.toString(r));
                }
                source.limit(W * H * 4 - 1);
                assertThrows(IllegalArgumentException.class, () -> surface.writePixels(source, 0, 0, 2, 2),
                        "less than the whole picture, whatever the rectangle takes");
                source.clear();
                assertArrayEquals(before, read(surface), "a write refused changes nothing");

                int texture = ((GlCanvasSurface) surface).texture();
                window.surfaceHome().contextLost();
                Gl.glDeleteTextures(texture); // the test's context is not lost: let the old one go here
                assertThrows(IllegalStateException.class, () -> surface.writePixels(source, 0, 0, 2, 2), "lost");
                surface.writePixels(source);
                surface.writePixels(source, 0, 0, 2, 2);
                surface.resize(W, H - 1);
                assertThrows(IllegalStateException.class, () -> surface.writePixels(source, 0, 0, 2, 2), "resized");
                surface.dispose();
                assertThrows(IllegalStateException.class, () -> surface.writePixels(source, 0, 0, 2, 2), "disposed");
            } finally {
                MemoryUtil.memFree(source.clear());
                surface.dispose();
            }
        });
    }

    /** Drawn, written and drawn again in one frame, the first draw shows the picture it was asked with. */
    @Test
    void aRectangleWrittenInAFrameDoesNotReachTheDrawsBeforeIt() {
        CanvasSurface[] made = new CanvasSurface[1];
        ByteBuffer white = MemoryUtil.memAlloc(8 * 8 * 4);
        MemoryUtil.memSet(white, 0xFF);
        try {
            frame(f -> {
                CanvasSurface surface = made[0] = create(8, 8);
                surface.paint(1, c -> c.fillRect(0, 0, 8, 8, Color.BLACK));
                f.drawSurface(surface, 0, 0, 8, 8);
                surface.writePixels(white, 2, 1, 3, 4);
                f.drawSurface(surface, 16, 0, 8, 8);
            });
            byte[] drawn = framePixels();
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    int at = ((H - 1 - y) * W + x) * 4;
                    boolean written = x >= 2 && x < 5 && y >= 1 && y < 5;
                    assertEquals(0, drawn[at] & 0xff, "before the write, " + x + "," + y);
                    assertEquals(written ? 255 : 0, drawn[at + 16 * 4] & 0xff, "after it, " + x + "," + y);
                }
            }
        } finally {
            MemoryUtil.memFree(white);
            frame(f -> made[0].dispose());
        }
    }

    /** A small screen that moves: text, two bars, one of them behind glass, and a ring over it all. */
    private static final class Screen {
        static final int WIDTH = 240;
        static final int HEIGHT = 160;

        private final Label title = new Label("Channel 12");
        private final Label note = new Label("live");
        private final Label faded = new Label("soon");
        private final Label onGlass = new Label("now");
        private final ProgressBar bar = new ProgressBar();
        // Part of what moves lies behind the glass: the panel shows it well past its own box.
        private final ProgressBar behind = new ProgressBar();
        private final AtomicLong nanos = new AtomicLong();
        private final Random random = new Random(11);
        private Rect ring = new Rect(10, 10, 40, 16);
        final Scene scene;

        Screen() {
            Stack pane = new Stack();
            pane.add(new Padding(new Insets(8, 0, 0, 0), new SizedBox(90, 6, behind)));
            pane.add(new Padding(new Insets(0, 0, 0, 30), BackdropPanel.frosted(Insets.all(4), onGlass)));
            Column column = new Column();
            column.gap(5.3f);
            column.add(new SizedBox(100, 14, title));
            column.add(new SizedBox(90, 6, bar));
            column.add(new SizedBox(40, 14, note));
            column.add(pane);
            column.add(new Opacity(new SizedBox(40, 14, faded)).setOpacity(0.55f));
            scene = new Scene(new Padding(new Insets(3.4f, 0, 0, 5.7f), column), nanos::get);
            scene.setFrontPainter(c -> c.fillRoundRect(ring.x(), ring.y(), ring.width(), ring.height(), 5,
                    Color.rgba(0xFFFFFF, 0.3f)));
        }

        /** One change picked at random, or none, and the clock a frame further. */
        void turn() {
            switch (random.nextInt(8)) {
                case 0 -> title.setText("Channel " + random.nextInt(1000));
                case 1 -> note.setText("n" + random.nextInt(100));
                case 2 -> onGlass.setText("g" + random.nextInt(100));
                case 3 -> bar.setProgress(random.nextFloat());
                case 4 -> behind.setProgress(random.nextFloat());
                case 5 -> faded.setText("f" + random.nextInt(100));
                case 6 -> {
                    damageRing();
                    ring = new Rect(random.nextInt(70), random.nextInt(50), 40, 16);
                    damageRing();
                }
                default -> { }
            }
            nanos.addAndGet(33_000_000L);
        }

        /** A unit past it on every side, where its antialiased edge reaches. */
        private void damageRing() {
            scene.damage(new Rect(ring.x() - 1, ring.y() - 1, ring.width() + 2, ring.height() + 2));
        }

        /** The scene drawn whole into {@code surface}, every time. */
        void whole(CanvasSurface surface, float scale) {
            surface.paint(scale, c -> scene.renderFrame(c, false, Float.NaN, 0));
        }

        /** What changed of it, drawn over the last picture. */
        void changed(CanvasSurface surface, float scale) {
            surface.repaint(scale, (c, age) -> scene.renderFrame(c, false, Float.NaN, age));
        }
    }

    /**
     * What a stream does: a copy of the picture outside the device, kept in step by reading only the
     * rectangles each frame says it changed, is the whole picture read after every frame. Drawn
     * whole, and drawn over the last picture. To a level of a channel where the processor draws:
     * there two whole paints of one unchanged scene are already that far apart now and then.
     */
    @Test
    void aCopyKeptByTheFramesDamageIsThePicture() {
        int w = Screen.WIDTH;
        int h = Screen.HEIGHT;
        for (boolean over : new boolean[] {false, true}) {
            for (float scale : new float[] {1, 1.5f, 2}) {
                frame(f -> {
                    Screen screen = new Screen();
                    CanvasSurface surface = create(w, h);
                    ByteBuffer part = MemoryUtil.memAlloc(surface.byteSize());
                    byte[] copy = new byte[surface.byteSize()];
                    int narrow = 0;
                    try {
                        for (int i = 0; i < 120; i++) {
                            screen.turn();
                            if (over) {
                                screen.changed(surface, scale);
                            } else {
                                screen.whole(surface, scale);
                            }
                            FrameDamage damage = screen.scene.lastFrameDamage();
                            List<Rect> changed = damage.whole() ? List.of(new Rect(0, 0, w / scale, h / scale))
                                    : damage.rects();
                            narrow += damage.whole() ? 0 : 1;
                            for (Rect r : changed) {
                                int x = Math.round(r.x() * scale);
                                int y = Math.round(r.y() * scale);
                                int wide = Math.round(r.right() * scale) - x;
                                int high = Math.round(r.bottom() * scale) - y;
                                surface.readPixels(part, x, y, wide, high);
                                for (int row = 0; row < high; row++) {
                                    part.get(row * wide * 4, copy, ((h - y - high + row) * w + x) * 4, wide * 4);
                                }
                            }
                            assertEquals(null, compare(read(surface), copy, HeadlessGl.isSoftware() ? 1 : 0, false),
                                    "frame " + i + " at scale " + scale + ", over the last " + over + ", " + damage);
                        }
                        assertTrue(narrow > 100, "most frames changed less than everything: " + narrow);
                    } finally {
                        MemoryUtil.memFree(part);
                        surface.dispose();
                    }
                });
            }
        }
    }

    /**
     * Drawn over its last picture, a scene shows what it shows drawn whole, after every change and
     * after hundreds of them: one level of a channel apart at most, since an edge cut by a changed
     * rectangle is interpolated over other triangles, and no further apart as they add up. A
     * processor that rasterizes is coarser there: over 12 000 changes, 5 levels and a few channels.
     */
    @Test
    void aSceneDrawnOverItsLastPictureIsTheSceneDrawnWhole() {
        for (float scale : new float[] {1, 1.25f, 1.5f, 1.75f, 2}) {
            frame(f -> {
                Screen screen = new Screen();
                CanvasSurface surface = create(Screen.WIDTH, Screen.HEIGHT);
                CanvasSurface whole = create(Screen.WIDTH, Screen.HEIGHT);
                int narrow = 0;
                for (int i = 0; i < 300; i++) {
                    screen.turn();
                    screen.changed(surface, scale);
                    narrow += screen.scene.lastFrameDamage().whole() ? 0 : 1;
                    // The same frame again, whole: a re-present moves nothing and spends no damage.
                    whole.paint(scale, c -> screen.scene.renderFrame(c, true, Float.NaN, 0));
                    byte[] expected = read(whole);
                    byte[] actual = read(surface);
                    String frame = "frame " + i + " at scale " + scale + ", " + screen.scene.lastFrameDamage();
                    assertEquals(null, compare(expected, actual, HeadlessGl.isSoftware() ? 8 : 1, false), frame);
                    int apart = 0;
                    for (int at = 0; at < expected.length; at++) {
                        apart += Math.abs((expected[at] & 0xff) - (actual[at] & 0xff)) > 1 ? 1 : 0;
                    }
                    assertTrue(apart < 100, apart + " channels more than a level apart, " + frame);
                }
                assertTrue(narrow > 280, "and it was drawn in parts: " + narrow);
                surface.dispose();
                whole.dispose();
            });
        }
    }

    /**
     * Shows another scene: drawn into a surface from this widget's paint, when that scene asks for
     * it. What it asks for is noted between frames: a paint runs once for each rectangle the frame
     * repaints, and a scene where something moves has asked for its next frame by the second.
     */
    private static final class Showing extends Widget<Showing> {
        private final Screen shown;
        private final CanvasSurface surface;
        private boolean wanted;
        private int paints;
        private int drawn;

        Showing(Screen shown, CanvasSurface surface) {
            this.shown = shown;
            this.surface = surface;
            shown.scene.onFrameRequested(() -> Ui.post(() -> {
                wanted = true;
                invalidate();
            }));
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(Screen.WIDTH, Screen.HEIGHT);
        }

        @Override
        protected void onPaint(Canvas canvas) {
            paints++;
            if (wanted || !surface.hasPicture()) {
                wanted = false;
                shown.changed(surface, 1);
                drawn++;
            }
            canvas.drawSurface(surface, 0, 0, width(), height());
        }
    }

    /**
     * A scene drawn from inside the paint of another, as a window that shows a screen without
     * reading it back does, is the scene drawn by itself; and the one around it, painted in parts
     * with surfaces drawn in the middle of them, is itself painted whole.
     */
    @Test
    void aSceneDrawnFromAnothersPaintIsTheSceneDrawnByItself() {
        int high = Screen.HEIGHT + 40;
        frame(f -> {
            CanvasSurface shownSurface = create(Screen.WIDTH, Screen.HEIGHT);
            CanvasSurface aloneSurface = create(Screen.WIDTH, Screen.HEIGHT);
            CanvasSurface surface = create(Screen.WIDTH, high);
            CanvasSurface whole = create(Screen.WIDTH, high);
            Screen shown = new Screen();
            Screen alone = new Screen(); // the same changes, from the same seed
            Showing showing = new Showing(shown, shownSurface);
            Label clock = new Label("0");
            Column column = new Column();
            column.add(new SizedBox(60, 14, clock));
            column.add(new SizedBox(Screen.WIDTH, Screen.HEIGHT, showing));
            Scene outer = new Scene(column);
            int narrow = 0;
            for (int i = 0; i < 200; i++) {
                shown.turn();
                alone.turn();
                clock.setText("" + i);
                ui.runtime().drain();
                surface.repaint(1, (c, age) -> outer.renderFrame(c, false, Float.NaN, age));
                narrow += outer.lastFrameDamage().whole() ? 0 : 1;
                if (alone.scene.isFrameRequested()) {
                    alone.changed(aloneSurface, 1);
                }
                whole.paint(1, c -> outer.renderFrame(c, true, Float.NaN, 0));
                assertArrayEquals(read(aloneSurface), read(shownSurface), "the scene shown, frame " + i);
                assertEquals(alone.scene.lastFrameDamage(), shown.scene.lastFrameDamage(), "frame " + i);
                assertEquals(null, compare(read(whole), read(surface), HeadlessGl.isSoftware() ? 8 : 1, false),
                        "the one around it, frame " + i);
            }
            assertTrue(narrow > 180, "the outer scene was painted in parts: " + narrow);
            assertTrue(showing.drawn > 100 && showing.drawn < showing.paints,
                    showing.drawn + " drawn in " + showing.paints + " paints");
            for (CanvasSurface each : List.of(shownSurface, aloneSurface, surface, whole)) {
                each.dispose();
            }
        });
    }

    /** A tile that counts a ring in what it paints, and says where it is while it paints. */
    private static final class Tile extends Widget<Tile> {
        private final List<Rect> ringed;
        private boolean chosen;

        Tile(List<Rect> ringed) {
            this.ringed = ringed;
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(40, 30);
        }

        @Override
        protected float paintOutset() {
            return 12;
        }

        @Override
        protected void onPaint(Canvas canvas) {
            canvas.fillRoundRect(0, 0, width(), height(), 6, Color.rgba(0x3060A0, 0.7f));
            if (chosen) {
                Vec2 at = canvas.transform().transformPoint(new Vec2(0, 0));
                ringed.add(new Rect(at.x(), at.y(), width(), height()));
            }
        }
    }

    /**
     * A ring around the chosen tile, over its neighbours, known only once the tile paints: noted
     * then and drawn by the front painter, it is in the frame's damage and in every part repainted
     * with nothing declared but the tile's outset.
     */
    @Test
    void aMarkNotedByItsWidgetAndDrawnInFrontNeedsNoDamageOfItsOwn() {
        for (float scale : new float[] {1, 1.5f, 2}) {
            frame(f -> {
                int w = Screen.WIDTH;
                int h = Screen.HEIGHT;
                CanvasSurface surface = create(w, h);
                CanvasSurface whole = create(w, h);
                List<Rect> ringed = new ArrayList<>();
                List<Tile> tiles = new ArrayList<>();
                Column column = new Column();
                column.gap(4);
                for (int i = 0; i < 2; i++) {
                    Row row = new Row();
                    row.gap(4);
                    for (int k = 0; k < 3; k++) {
                        tiles.add(new Tile(ringed));
                        row.add(tiles.get(tiles.size() - 1));
                    }
                    column.add(row);
                }
                float[] glow = {0.1f};
                Scene scene = new Scene(new Padding(Insets.all(20 / scale), column));
                scene.setFrontPainter(c -> {
                    for (Rect r : ringed) {
                        c.drawRoundRect(r.x() - 5, r.y() - 5, r.width() + 10, r.height() + 10, 10, 3, Color.WHITE);
                        c.drawRoundRect(r.x() - 9, r.y() - 9, r.width() + 18, r.height() + 18, 14, 5,
                                Color.rgba(0xFFFFFF, glow[0]));
                    }
                    ringed.clear();
                });
                Tile chosen = tiles.get(0);
                chosen.chosen = true;
                Random random = new Random(3);
                byte[] before = null;
                for (int i = 0; i < 150; i++) {
                    switch (random.nextInt(3)) {
                        case 0 -> {
                            chosen.chosen = false;
                            chosen.invalidate();
                            chosen = tiles.get(random.nextInt(6));
                            chosen.chosen = true;
                            chosen.invalidate();
                        }
                        case 1 -> {
                            glow[0] = random.nextFloat() / 2;
                            chosen.invalidate();
                        }
                        default -> tiles.get(random.nextInt(6)).invalidate();
                    }
                    surface.repaint(scale, (c, age) -> scene.renderFrame(c, false, Float.NaN, age));
                    FrameDamage damage = scene.lastFrameDamage();
                    byte[] now = read(surface);
                    whole.paint(scale, c -> scene.renderFrame(c, true, Float.NaN, 0));
                    String frame = "frame " + i + " at scale " + scale + ", " + damage;
                    assertEquals(null, compare(read(whole), now, HeadlessGl.isSoftware() ? 8 : 1, false), frame);
                    assertEquals(i == 0, damage.whole(), frame);
                    for (int at = 0; i > 0 && at < now.length; at++) {
                        if (now[at] != before[at]) {
                            float x = (at / 4 % w + 0.5f) / scale;
                            float y = (h - 1 - at / 4 / w + 0.5f) / scale;
                            assertTrue(damage.rects().stream().anyMatch(r -> x > r.x() && x < r.right()
                                    && y > r.y() && y < r.bottom()), "changed at " + x + ", " + y + ", " + frame);
                        }
                    }
                    before = now;
                }
                surface.dispose();
                whole.dispose();
            });
        }
    }

    private static Row lifted(Elevation level) {
        Row row = new Row();
        row.gap(16);
        for (int i = 0; i < 3; i++) {
            row.add(new Surface(new SizedBox(34, 20)).setElevation(level));
        }
        return row;
    }

    /**
     * Something repainting under a row of lifted surfaces, inside their shadows and past the row:
     * the shadows are drawn there again, with nothing declared on the row.
     */
    @Test
    void aRepaintInTheShadowsOfARowsSurfacesDrawsThemAgain() {
        for (Elevation level : Elevation.values()) {
            for (float scale : new float[] {1, 1.5f}) {
                frame(f -> {
                    int w = Screen.WIDTH;
                    int h = Screen.HEIGHT;
                    CanvasSurface surface = create(w, h);
                    CanvasSurface whole = create(w, h);
                    SizedBox under = new SizedBox(90, 12);
                    Column column = new Column();
                    column.gap(8);
                    column.add(lifted(level));
                    column.add(under);
                    Scene scene = new Scene(new Padding(Insets.all(10), column));
                    scene.setBackground(Color.WHITE);
                    for (int i = 0; i < 2; i++) {
                        under.invalidate();
                        surface.repaint(scale, (c, age) -> scene.renderFrame(c, false, Float.NaN, age));
                    }
                    assertFalse(scene.lastFrameDamage().whole(), "only what is under the row was repainted");
                    whole.paint(scale, c -> scene.renderFrame(c, true, Float.NaN, 0));
                    assertEquals(null, compare(read(whole), read(surface), HeadlessGl.isSoftware() ? 8 : 1, false),
                            level + " at scale " + scale);
                    surface.dispose();
                    whole.dispose();
                });
            }
        }
    }

    /** A row scrolled just out of a view is drawn while its surfaces' shadows still show in it. */
    @Test
    void aRowScrolledOutOfAViewStillCastsItsSurfacesShadowsIntoIt() {
        frame(f -> {
            byte[][] pictures = new byte[2][];
            for (int i = 0; i < 2; i++) {
                Row row = lifted(Elevation.MODAL);
                if (i == 1) {
                    row.paintOverflow(60); // what had to be declared, past any reach of the level's
                }
                Column column = new Column();
                column.add(row);
                column.add(new SizedBox(100, 400));
                ScrollView view = new ScrollView(column);
                Scene scene = new Scene(view);
                scene.setBackground(Color.WHITE);
                CanvasSurface surface = create(Screen.WIDTH, Screen.HEIGHT);
                surface.paint(1, c -> scene.renderFrame(c, false, Float.NaN, 0));
                view.scrollTo(0, 20 + 5); // the row's height, and past the ring's reach
                surface.paint(1, c -> scene.renderFrame(c, false, Float.NaN, 0));
                pictures[i] = read(surface);
                surface.dispose();
            }
            assertTrue(pictures[1][4 * (Screen.WIDTH * (Screen.HEIGHT - 1) + 20)] != (byte) 255,
                    "the shadow shows at the top of the view, or the test proves nothing");
            assertArrayEquals(pictures[1], pictures[0]);
        });
    }

    @Test
    void aRepaintKeepsWhatItDoesNotDrawOver() {
        frame(f -> {
            CanvasSurface surface = create(W, H);
            surface.paint(1, SCENE);
            byte[] before = read(surface);
            surface.repaint(1, (c, age) -> { });
            assertArrayEquals(before, read(surface), "nothing drawn, nothing changed");
            surface.repaint(1, (c, age) -> c.fillRect(10, 20, 8, 4, Color.rgb(0x00FF00)));
            byte[] after = read(surface);
            for (int at = 0; at < after.length; at += 4) {
                int x = at / 4 % W;
                int y = H - 1 - at / 4 / W;
                boolean drawn = x >= 11 && x < 17 && y >= 21 && y < 23;
                boolean near = x >= 9 && x < 19 && y >= 19 && y < 25;
                for (int c = 0; c < 4 && (drawn || !near); c++) { // its antialiased edge is either's
                    int expected = drawn ? (c == 1 || c == 3 ? 0xFF : 0) : before[at + c] & 0xFF;
                    assertEquals(expected, after[at + c] & 0xFF, "channel " + c + " of " + x + "," + y);
                }
            }
            surface.paint(1, c -> { });
            assertArrayEquals(new byte[W * H * 4], read(surface), "and a paint keeps nothing");
            surface.dispose();
        });
    }

    @Test
    void aRepainterIsToldWhenThereIsNoPictureToDrawOver() {
        CanvasSurface[] made = new CanvasSurface[1];
        List<Integer> ages = new ArrayList<>();
        CanvasSurface.Repainter painter = (c, age) -> {
            ages.add(age);
            if (age == 0) {
                c.fillRect(0, 0, 4, 4, Color.WHITE);
            }
        };
        frame(f -> {
            CanvasSurface surface = made[0] = create(W, H);
            repaints(surface, 1, painter, ages, 0, "a new surface");
            repaints(surface, 1, painter, ages, 1, "its own last picture");
            surface.paint(1, SCENE);
            repaints(surface, 1, painter, ages, 1, "a picture painted whole");
            repaints(surface, 2, painter, ages, 0, "another scale");
            repaints(surface, 2, painter, ages, 1, "the same one again");
            ByteBuffer pixels = MemoryUtil.memCalloc(W * H * 4);
            surface.writePixels(pixels);
            repaints(surface, 2, painter, ages, 0, "pixels from elsewhere");
            surface.writePixels(pixels, 3, 3, 1, 1);
            MemoryUtil.memFree(pixels);
            repaints(surface, 2, painter, ages, 0, "one pixel from elsewhere");

            assertThrows(IllegalArgumentException.class, () -> surface.repaint(0, painter), "no scale");
            repaints(surface, 2, painter, ages, 1, "a call refused drew nothing");
            for (boolean over : new boolean[] {true, false}) {
                assertThrows(ArithmeticException.class, () -> {
                    if (over) {
                        surface.repaint(2, (c, age) -> {
                            c.fillRect(0, 0, W, H, Color.BLACK);
                            throw new ArithmeticException();
                        });
                    } else {
                        surface.paint(2, c -> {
                            throw new ArithmeticException();
                        });
                    }
                });
                repaints(surface, 2, painter, ages, 0, "half a picture, over the last " + over);
                assertEquals(0, read(surface)[(W - 1) * 4 + 3], "and nothing of it is left");
            }
            surface.resize(W / 2, H);
            repaints(surface, 2, painter, ages, 0, "another size");
            int texture = ((GlCanvasSurface) surface).texture();
            window.surfaceHome().contextLost();
            Gl.glDeleteTextures(texture); // the test's context is not lost: let the old one go here
            repaints(surface, 2, painter, ages, 0, "a lost context");
        });
        frame(f -> repaints(made[0], 2, painter, ages, 1, "another frame of the window, the same picture"));
        frame(f -> made[0].dispose());
        assertThrows(IllegalStateException.class, () -> made[0].repaint(1, painter), "disposed");
    }

    private static void repaints(CanvasSurface surface, float scale, CanvasSurface.Repainter painter,
                                 List<Integer> ages, int expected, String after) {
        ages.clear();
        surface.repaint(scale, painter);
        assertEquals(List.of(expected), ages, after);
        assertTrue(surface.hasPicture());
    }

    /** A glyph whose face is still loading: the second call heals the whole picture, so it starts over. */
    @Test
    void aRepaintThatWaitedForAFaceStartsFromNothing() {
        frame(f -> {
            CanvasSurface surface = create(W, H);
            surface.repaint(1, (c, age) -> c.fillRect(0, 0, W, H, Color.WHITE));
            List<Integer> ages = new ArrayList<>();
            surface.repaint(1, (c, age) -> {
                ages.add(age);
                c.drawText("\u65E5", 10, 30, limn.graphics.Font.of(20), Color.BLACK);
            });
            assertEquals(List.of(1, 0), ages);
            assertEquals(0, read(surface)[3], "the white of the picture before went with the boxes");
            surface.dispose();
        });
    }

    /**
     * A text whose face is missing, with the packages that carry the faces on the class path and
     * without: the frame says what changed both times. Drawn again for the faces that came, it is
     * the whole scene, which they lay out again; with none to come it is not drawn again, since the
     * second frame would find nothing left to tell.
     */
    @Test
    void aFrameWhoseTextAskedForAFaceSaysWhatItChanged() {
        for (boolean shipped : new boolean[] {true, false}) {
            if (!shipped) {
                fonts.close();
                fonts = new FontStore();
                fonts.heavyFallbacks = () -> new FontStore.HeavyFallbacks(null, List.of(), null);
                window.dispose();
                window = new GlCanvas(fonts);
            }
            fonts.setCatalogChangedNotifier(() -> Fonts.installCatalog(fonts::families)); // the backend's
            frame(f -> {
                CanvasSurface surface = create(Screen.WIDTH, Screen.HEIGHT);
                Screen screen = new Screen();
                screen.whole(surface, 1);
                screen.changed(surface, 1);
                assertTrue(screen.scene.lastFrameDamage().isEmpty(), "settled");
                byte[] before = read(surface);

                int[] frames = {0};
                screen.note.setText("\u65E5");
                surface.repaint(1, (c, age) -> {
                    frames[0]++;
                    screen.scene.renderFrame(c, false, Float.NaN, age);
                });

                FrameDamage damage = screen.scene.lastFrameDamage();
                assertFalse(Arrays.equals(before, read(surface)), "the picture changed, shipped " + shipped);
                assertFalse(damage.isEmpty(), "and the scene says so, shipped " + shipped);
                assertEquals(shipped ? 2 : 1, frames[0], "drawings, shipped " + shipped);
                assertEquals(shipped, damage.whole(), damage + ", shipped " + shipped);
                surface.dispose();
            });
        }
    }

    /** A read-only buffer is an address like any other to the driver, which would write to it. */
    @Test
    void itReadsIntoNoReadOnlyBuffer() {
        frame(f -> {
            CanvasSurface surface = create(W, H);
            surface.paint(1, c -> c.fillRect(0, 0, W, H, Color.WHITE));
            ByteBuffer own = ByteBuffer.allocateDirect(W * H * 4);
            ByteBuffer readOnly = own.asReadOnlyBuffer();
            assertThrows(IllegalArgumentException.class, () -> surface.readPixels(readOnly));
            assertThrows(IllegalArgumentException.class, () -> surface.readPixels(readOnly, 0, 0, 1, 1));
            assertEquals(0, own.get(0), "nothing was written through it");
            surface.readPixels(own);
            ByteBuffer wholeReadOnly = own.asReadOnlyBuffer();
            surface.writePixels(wholeReadOnly); // written from, one is as good as any
            surface.writePixels(wholeReadOnly, 1, 1, 2, 2);
            surface.dispose();
        });
    }

    /** A painter that throws its own surface away, or changes it under itself, is told no. */
    @Test
    void itsOwnPainterMayOnlyDrawOnTheCanvasItIsGiven() {
        frame(f -> {
            CanvasSurface surface = create(W, H);
            CanvasSurface other = create(8, 8);
            ByteBuffer pixels = ByteBuffer.allocateDirect(W * H * 4);
            List<Runnable> refused = List.of(
                    () -> surface.paint(1, c -> { }),
                    () -> surface.repaint(1, (c, age) -> { }),
                    () -> surface.readPixels(pixels),
                    () -> surface.readPixels(pixels, 0, 0, 1, 1),
                    () -> surface.writePixels(pixels),
                    () -> surface.writePixels(pixels, 0, 0, 1, 1),
                    () -> surface.resize(W / 2, H),
                    surface::dispose);
            int[] told = {0};
            for (int round = 0; round < 2; round++) { // with no picture yet, and over one
                surface.paint(1, c -> {
                    c.fillRect(0, 0, W, H, Color.WHITE);
                    for (Runnable use : refused) {
                        IllegalStateException no = assertThrows(IllegalStateException.class, use::run);
                        assertTrue(no.getMessage().contains("being painted"), no.getMessage());
                        told[0]++;
                    }
                    // Through another surface's painter it is the same surface still.
                    other.paint(1, d -> assertThrows(IllegalStateException.class, surface::dispose));
                });
            }
            assertEquals(2 * refused.size(), told[0]);
            assertEquals(W, surface.widthPx());
            byte[] whole = read(surface);
            assertEquals(0xFF, whole[0] & 0xff, "the picture is the painter's, whole");
            assertEquals(0xFF, whole[whole.length - 1] & 0xff);
            int[] age = {-1};
            surface.repaint(1, (c, a) -> age[0] = a);
            assertEquals(1, age[0], "and the next repaint draws over it");
            surface.dispose(); // and outside the painter all of it works again
            other.dispose();
        });
    }

    /** Sampling the texture being drawn into is undefined: some devices scroll it and others tear it. */
    @Test
    void itIsNotDrawnIntoItself() {
        frame(f -> {
            CanvasSurface surface = create(W, H);
            surface.paint(1, SCENE);
            byte[] before = read(surface);
            surface.repaint(1, (c, age) -> c.drawSurface(surface, 7, 0, W, H));
            assertArrayEquals(before, read(surface), "nothing was drawn");
            surface.paint(1, c -> c.drawSurface(surface, 0, 0, W, H));
            assertEquals(0, read(surface)[3], "nor over nothing");
            surface.dispose();
        });
    }

    /** The calls of the profile in use, {@code instead} answering those it wants to before the device does. */
    private static void withGl(java.util.function.BiFunction<String, Object[], Object> instead, Runnable body) {
        GlApi real = Gl.api();
        Gl.use((GlApi) java.lang.reflect.Proxy.newProxyInstance(GlApi.class.getClassLoader(),
                new Class<?>[] {GlApi.class}, (proxy, method, args) -> {
                    Object answer = instead.apply(method.getName(), args);
                    if (answer != null) {
                        return answer == SKIPPED ? null : answer;
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (java.lang.reflect.InvocationTargetException thrown) {
                        throw thrown.getCause();
                    }
                }));
        try {
            body.run();
        } finally {
            Gl.use(real);
        }
    }

    /** A {@link #withGl} call that is not made and answers nothing. */
    private static final Object SKIPPED = new Object();

    private static int glError() {
        int last = 0;
        for (int i = 0; i < 16; i++) {
            int error = Gl.glGetError();
            if (error == 0) {
                break;
            }
            last = error;
        }
        return last;
    }

    /** No memory for the buffer a path fill needs: the paint says so, and the surface goes on working. */
    @Test
    void aRefusedDepthBufferIsNotKept() {
        for (boolean pack : new boolean[] {true, false}) {
            PackBufferRead.forced = pack;
            try {
                frame(f -> {
                    CanvasSurface surface = create(W, H);
                    ByteBuffer pixels = ByteBuffer.allocateDirect(W * H * 4);
                    pixels.put(0, new byte[] {11, 11, 11, 11});
                    surface.writePixels(pixels);
                    assertEquals(11, read(surface)[0]);

                    withGl((call, args) -> call.equals("glRenderbufferStorage") ? SKIPPED : null,
                            () -> assertThrows(IllegalStateException.class, () -> surface.paint(1, c -> { })));
                    glError();

                    pixels.put(0, new byte[] {99, 99, 99, 99});
                    surface.writePixels(pixels);
                    assertEquals(99, read(surface)[0], "the new pixels and not the read before's, pack " + pack);
                    surface.paint(1, c -> c.fillRect(0, 0, W, H, Color.WHITE));
                    assertEquals(0xFF, read(surface)[0] & 0xff, "and a paint with memory again draws, pack " + pack);
                    assertEquals(0, glError());
                    surface.dispose();
                });
            } finally {
                PackBufferRead.forced = null;
            }
        }
    }

    /** The device will not map the pack buffer: the read goes the other way and gives the picture. */
    @Test
    void aRefusedPackBufferLeavesADirectRead() {
        frame(f -> {
            CanvasSurface surface = create(W, H);
            surface.paint(1, SCENE);
            try {
                PackBufferRead.forced = false;
                byte[] direct = read(surface);
                long without = ((GlCanvasSurface) surface).stats().textureBytes();
                PackBufferRead.forced = true;
                withGl((call, args) -> call.equals("nglMapBufferRange") ? 0L : null,
                        () -> assertArrayEquals(direct, read(surface)));
                assertArrayEquals(direct, read(surface), "and the next one too");
                assertEquals(without, ((GlCanvasSurface) surface).stats().textureBytes(), "with no buffer kept");
            } finally {
                PackBufferRead.forced = null;
                surface.dispose();
            }
        });
    }

    /** A size past the device's limit is refused where it is asked for, and costs no picture. */
    @Test
    void aSizeTheDeviceCannotHoldIsRefusedAtOnce() {
        int largest = Math.min(Gl.glGetInteger(GL33C.GL_MAX_TEXTURE_SIZE),
                Gl.glGetInteger(GL33C.GL_MAX_RENDERBUFFER_SIZE));
        frame(f -> {
            int surfaces = window.surfaceHome().count();
            assertThrows(IllegalArgumentException.class, () -> create(largest + 1, 1));
            assertEquals(surfaces, window.surfaceHome().count(), "and none is kept");
            CanvasSurface surface = create(W, H);
            surface.paint(1, c -> c.fillRect(0, 0, W, H, Color.WHITE));
            assertThrows(IllegalArgumentException.class, () -> surface.resize(1, largest + 1));
            assertTrue(surface.hasPicture(), "the picture stays");
            assertEquals(W, surface.widthPx());
            assertEquals(0xFF, read(surface)[0] & 0xff);
            surface.resize(largest, 1);
            assertEquals(largest, surface.widthPx());
            surface.dispose();
        });
    }

    /** Half of a first picture is no picture, to {@code hasPicture} and to a read alike. */
    @Test
    void aFirstPainterThatThrowsLeavesNothingBehind() {
        frame(f -> {
            CanvasSurface surface = create(W, H);
            assertThrows(ArithmeticException.class, () -> surface.paint(1, c -> {
                c.fillRect(0, 0, W, H, Color.WHITE);
                throw new ArithmeticException();
            }));
            assertFalse(surface.hasPicture());
            assertEquals(0, read(surface)[3], "reads transparent");
            surface.paint(1, c -> c.fillRect(0, 0, W, H, Color.WHITE)); // its painter is over, thrown or not
            assertEquals(0xFF, read(surface)[3] & 0xff);
            surface.dispose();
        });
    }

    /** A face that lands while a surface inside is painted was missing from the one outside too. */
    @Test
    void aFaceThatLandsInAPictureInsideHealsTheOneOutside() {
        frame(f -> {
            CanvasSurface outer = create(W, H);
            CanvasSurface inner = create(W, H);
            Consumer<Canvas> text = c -> c.drawText("\u65E5", 10, 30, limn.graphics.Font.of(20), Color.BLACK);
            int[] drawings = {0};
            outer.paint(1, c -> {
                drawings[0]++;
                text.accept(c);
                inner.paint(1, d -> d.fillRect(0, 0, 4, 4, Color.WHITE));
            });
            byte[] first = read(outer);
            assertEquals(2, drawings[0]);
            outer.paint(1, text);
            assertArrayEquals(read(outer), first, "no box is left in it");
            outer.dispose();
            inner.dispose();
        });
    }

    /** A canvas that drew a surface since deleted binds that name no more. */
    @Test
    void aCanvasForgetsTheSurfaceItDrewLast() {
        OffscreenContext own = new OffscreenContext(fonts, false);
        try {
            CanvasSurface drawn = own.surfaces().create(16, 16);
            CanvasSurface over = own.surfaces().create(32, 32);
            drawn.paint(1, c -> c.fillRect(0, 0, 16, 16, Color.WHITE));
            over.paint(1, c -> c.drawSurface(drawn, 0, 0, 16, 16));
            glError();
            drawn.dispose();
            over.paint(1, c -> c.fillCircle(16, 16, 8, Color.BLACK));
            assertEquals(0, glError());
        } finally {
            own.dispose();
            HeadlessGl.restoreCurrent();
        }
    }

    /** The window's canvas losing its context takes the surfaces' pictures; letting it go takes them all. */
    @Test
    void theSurfacesGoWithTheirCanvas() {
        GlCanvas other = new GlCanvas(fonts);
        CanvasSurface[] made = new CanvasSurface[1];
        Runnable paint = () -> {
            Gl.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, frameFbo);
            other.beginFrame(W, H, 1);
            try {
                if (made[0] == null) {
                    made[0] = create(8, 8);
                }
                made[0].paint(1, c -> c.fillRect(0, 0, 8, 8, Color.WHITE));
            } finally {
                other.endFrame();
            }
        };
        paint.run();
        int texture = ((GlCanvasSurface) made[0]).texture();
        other.contextLost();
        assertFalse(made[0].hasPicture(), "its device memory is gone");
        Gl.glDeleteTextures(texture); // the test's context is not
        paint.run();
        assertTrue(made[0].hasPicture(), "and the same surface is painted again");
        other.dispose();
        assertFalse(made[0].hasPicture());
        assertEquals(0, made[0].widthPx(), "disposed with the canvas");
    }

    /** A surface of the backend's own context is no use inside a window's frame. */
    @Test
    void aSurfaceOfTheOwnContextIsNotUsedInAWindowsFrame() {
        OffscreenContext own = new OffscreenContext(fonts, false);
        try {
            CanvasSurface surface = own.surfaces().create(8, 8);
            surface.paint(1, c -> c.fillRect(0, 0, 8, 8, Color.WHITE));
            HeadlessGl.restoreCurrent();
            frame(f -> {
                assertThrows(IllegalStateException.class, () -> surface.paint(1, c -> { }));
                f.drawSurface(surface, 0, 0, W, H); // logged, and nothing drawn
            });
            for (byte b : framePixels()) {
                assertEquals(0, b, "another context's texture name is not sampled here");
            }
            own.forgetLost(true);
            assertFalse(surface.hasPicture(), "its context was let go of");
        } finally {
            own.dispose();
            HeadlessGl.restoreCurrent();
        }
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
