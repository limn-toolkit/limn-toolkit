package limn.backend.lwjgl;

import limn.graphics.CanvasSurface;
import limn.graphics.Color;
import limn.graphics.Image;
import limn.math.Mat4;
import limn.math.Vec3;
import limn.math.Vec4;
import limn.render3d.Camera;
import limn.render3d.GpuMesh;
import limn.render3d.Material;
import limn.render3d.Primitives;
import limn.render3d.RenderTarget;
import limn.testing.HeadlessUi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The backend's own context for pictures off screen, let go of at every sign that the machine was
 * away (a sleep, a step of the clock) and made again at the next picture: the picture after is
 * drawn as before, and letting go destroys the context rather than dropping it. Dropped, every
 * wake left a whole context behind on macOS, about 300 kB of the GPU's memory in two regions.
 */
class OffscreenContextTest {

    private FontStore fonts;
    private HeadlessUi ui;
    private OffscreenContext context;

    @BeforeEach
    void open() {
        HeadlessGl.assumeAvailable();
        ui = new HeadlessUi();
        fonts = new FontStore();
        context = new OffscreenContext(fonts, false);
    }

    @AfterEach
    void close() {
        if (context != null) {
            context.dispose();
        }
        HeadlessGl.restoreCurrent();
        if (fonts != null) {
            fonts.close();
        }
        if (ui != null) {
            ui.close();
        }
    }

    private Image picture() {
        Image image = context.paint(64, 64, 1, c -> c.fillRoundRect(4, 4, 56, 56, 8, Color.rgb(0x2060E0)));
        assertNotNull(image, () -> "no picture: " + context.failure());
        return image;
    }

    @Test
    void aPictureAfterTheContextWasLetGoIsDrawnAsBefore() {
        Image before = picture();
        // On ANGLE this class's own context is on a window of ANGLE's display, as a window of the
        // application's would be: said to have no window open, the context would end the display
        // under it, and every test after this one would draw on nothing.
        boolean windowOpen = HeadlessGl.isEs();
        for (int i = 0; i < 3; i++) {
            context.forgetLost(windowOpen);
            Image after = picture();
            assertTrue(Arrays.equals(before.pixels(), after.pixels()), "the same picture, round " + i);
        }
    }

    /** What a window draws on when the property forces it, a process that opens none draws on too. */
    @Test
    void forcedOntoAppleSoftwareRendererItDrawsOnThat() {
        onAppleSoftwareRenderer(() -> {
            Image image = picture();
            assertTrue(context.describe().contains("Apple Software Renderer"), context.describe());
            int middle = 4 * (32 * 64 + 32);
            assertArrayEquals(new byte[] {0x20, 0x60, (byte) 0xE0, (byte) 0xFF},
                    Arrays.copyOfRange(image.pixels(), middle, middle + 4), "and what it draws is the picture");
        });
    }

    /**
     * A picture drawn at its own size comes out as it was, where the renderer interpolates a texture
     * coordinate far off the texel's centre: 16 levels of 255 at this size, 52 at twice it, over a
     * picture whose neighbouring pixels differ by all 255.
     */
    @Test
    void aPictureDrawnAtItsOwnSizeIsExactOnAppleSoftwareRenderer() {
        onAppleSoftwareRenderer(() -> {
            int width = 1920;
            int height = 1080;
            byte[] noise = new byte[width * height * 4];
            java.util.Random random = new java.util.Random(3);
            for (int i = 0; i < noise.length; i++) {
                noise[i] = (byte) (i % 4 == 3 || random.nextBoolean() ? 255 : 0);
            }
            Image source = new Image(width, height, noise);
            Image drawn = context.paint(width, height, 1, c -> c.drawImage(source, 0, 0, width, height));
            assertNotNull(drawn, () -> "no picture: " + context.failure());
            assertEquals(-1, Arrays.mismatch(noise, drawn.pixels()), "the first byte that is not the picture's");
        });
    }

    /** A rectangle written into a surface, byte for byte, where the processor does the drawing too. */
    @Test
    void aRectangleWrittenIsExactOnAppleSoftwareRenderer() {
        onAppleSoftwareRenderer(() -> {
            int width = 321;
            int height = 123;
            java.util.Random random = new java.util.Random(7);
            byte[] expected = new byte[width * height * 4];
            byte[] next = new byte[expected.length];
            random.nextBytes(expected);
            random.nextBytes(next);
            CanvasSurface surface = context.surfaces().create(width, height);
            assertTrue(context.describe().contains("Apple Software Renderer"), context.describe());
            ByteBuffer pixels = ByteBuffer.allocateDirect(expected.length);
            surface.writePixels(pixels.put(0, expected));
            pixels.put(0, next);
            int[][] rects = {{40, 30, 101, 37}, {0, 0, 1, 1}, {width - 1, height - 1, 1, 1}, {0, 50, width, 3},
                {width - 7, 0, 7, height}};
            for (int[] r : rects) {
                surface.writePixels(pixels, r[0], r[1], r[2], r[3]);
                for (int row = height - r[1] - r[3]; row < height - r[1]; row++) {
                    int from = (row * width + r[0]) * 4;
                    System.arraycopy(next, from, expected, from, r[2] * 4);
                }
            }
            ByteBuffer read = ByteBuffer.allocateDirect(expected.length);
            surface.readPixels(read);
            assertEquals(-1, read.mismatch(ByteBuffer.wrap(expected)), "the first byte that is neither's");
            surface.dispose();
        });
    }

    /**
     * A picture that reaches past the part drawn again comes out whole in that part: the renderer
     * lost one half of it along the part's diagonal, or all of it, in these rectangles among others.
     */
    @Test
    void aPartDrawnAgainIsWholeOnAppleSoftwareRenderer() {
        int[][] parts = {{0, 595, 1019, 447}, {45, 728, 475, 180}, {433, 728, 453, 180}, {189, 618, 218, 110},
            {307, 175, 587, 212}, {795, 54, 56, 701}, {607, 747, 45, 51}};
        assertPartsAreTheWholes(parts, (c, picture) -> c.drawSurface(picture, 0, 0, 1280, 720));
    }

    /** The same for a layer, whose own picture is the size of the part: what is drawn in it reaches past that. */
    @Test
    void aPartOfALayerDrawnAgainIsWholeOnAppleSoftwareRenderer() {
        int[][] parts = new int[60][];
        java.util.Random random = new java.util.Random(11);
        for (int i = 0; i < parts.length; i++) {
            int x = random.nextInt(1900);
            int y = random.nextInt(1060);
            parts[i] = new int[] {x, y, 10 + random.nextInt(1910 - x), 10 + random.nextInt(1070 - y)};
        }
        assertPartsAreTheWholes(parts, (c, picture) -> {
            c.saveLayer(0, 0, 1280, 720, 0.9f);
            c.drawSurface(picture, 0, 0, 1280, 720);
            c.restore();
            c.save();
            c.translate(640, 360);
            c.rotate(0.3f);
            c.translate(-640, -360);
            c.drawSurface(picture, 20, 20, 600, 300);
            c.restore();
        });
    }

    /**
     * A mesh that reaches past the view fills it: a floor looked at from above, and a room from
     * inside, whose walls cross the eye's own plane. Every view has the mesh at every pixel.
     */
    @Test
    void aMeshPastItsViewIsWholeOnAppleSoftwareRenderer() {
        onAppleSoftwareRenderer(() -> {
            LwjglGraphics3D provider = new LwjglGraphics3D();
            int width = 240;
            int height = 180;
            CanvasSurface surface = context.surfaces().create(width, height);
            assertTrue(context.describe().contains("Apple Software Renderer"), context.describe());
            ByteBuffer drawn = ByteBuffer.allocateDirect(width * height * 4);
            java.util.Random random = new java.util.Random(4);
            for (int view = 0; view < 120; view++) {
                boolean room = view % 2 == 1;
                Vec3 eye = new Vec3(random.nextFloat() * 6 - 3, 1 + random.nextFloat() * 4,
                        random.nextFloat() * 6 - 3);
                double turn = random.nextDouble() * 2 * Math.PI;
                Vec3 ahead = new Vec3((float) Math.cos(turn), 0, (float) Math.sin(turn));
                Camera camera = new Camera().eye(eye);
                if (room) {
                    camera.target(eye.add(ahead.mul(5)).add(new Vec3(0, random.nextFloat() * 6 - 3, 0)));
                } else {
                    camera.target(new Vec3(eye.x(), 0, eye.z())).up(ahead);
                }
                surface.paint(1, c -> {
                    GpuMesh mesh = provider.upload(room
                            ? Primitives.cube(20) : Primitives.plane(200, 200));
                    RenderTarget target = provider.createTarget(width, height, 1);
                    provider.render(target, camera, pass -> {
                        pass.clear(1, 0, 1, 1);
                        pass.draw(mesh, Material.Unlit.of(0, 1, 0),
                                Mat4.IDENTITY);
                    });
                    c.drawSurface(target, 0, 0, width, height);
                });
                surface.readPixels(drawn);
                int missing = 0;
                for (int at = 0; at < drawn.capacity(); at += 4) {
                    missing += (drawn.get(at) & 0xff) > 40 ? 1 : 0;
                }
                assertEquals(0, missing, "pixels without the " + (room ? "room" : "floor") + " in view " + view);
            }
            surface.dispose();
        });
    }

    /** Draws each part, in pixels, again over a frame of another colour, and compares it with the whole frame. */
    private void assertPartsAreTheWholes(int[][] parts,
                                         java.util.function.BiConsumer<limn.graphics.Canvas, CanvasSurface> scene) {
        onAppleSoftwareRenderer(() -> {
            int width = 1920;
            int height = 1080;
            float scale = 1.5f;
            CanvasSurface picture = context.surfaces().create(width, height);
            CanvasSurface surface = context.surfaces().create(width, height);
            assertTrue(context.describe().contains("Apple Software Renderer"), context.describe());
            picture.paint(scale, c -> c.fillRect(0, 0, 1280, 720, Color.rgb(0x2060E0)));
            java.util.function.Consumer<limn.graphics.Canvas> whole = c -> {
                c.fillRect(0, 0, 1280, 720, Color.WHITE);
                scene.accept(c, picture);
            };
            ByteBuffer expected = ByteBuffer.allocateDirect(width * height * 4);
            ByteBuffer drawn = ByteBuffer.allocateDirect(width * height * 4);
            surface.paint(scale, whole);
            surface.readPixels(expected);
            for (int[] r : parts) {
                surface.paint(scale, c -> c.fillRect(0, 0, 1280, 720, Color.rgb(0xFF00FF)));
                surface.repaint(scale, (c, age) -> {
                    c.damageScissorHint(r[0] / scale, r[1] / scale, r[2] / scale, r[3] / scale);
                    c.clipRect(r[0] / scale, r[1] / scale, r[2] / scale, r[3] / scale);
                    whole.accept(c);
                });
                surface.readPixels(drawn);
                int wrong = 0;
                for (int y = r[1]; y < r[1] + r[3]; y++) {
                    for (int at = ((height - 1 - y) * width + r[0]) * 4, end = at + r[2] * 4; at < end; at++) {
                        wrong += Math.abs((drawn.get(at) & 0xff) - (expected.get(at) & 0xff)) > 1 ? 1 : 0;
                    }
                }
                assertEquals(0, wrong, "bytes that are not the whole frame's in " + Arrays.toString(r));
            }
            picture.dispose();
            surface.dispose();
        });
    }

    private static void onAppleSoftwareRenderer(Runnable test) {
        Assumptions.assumeTrue(System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("mac"),
                "the property is macOS's");
        Assumptions.assumeFalse(HeadlessGl.isEs(), "a process on ANGLE has no way back to the system's OpenGL");
        String was = System.getProperty(MacSoftwareGl.PROPERTY);
        System.setProperty(MacSoftwareGl.PROPERTY, "true");
        try {
            test.run();
        } finally {
            if (was == null) {
                System.clearProperty(MacSoftwareGl.PROPERTY);
            } else {
                System.setProperty(MacSoftwareGl.PROPERTY, was);
            }
        }
    }

    @Test
    void lettingTheContextGoLeavesNoneOfItsMemoryBehind() throws Exception {
        Assumptions.assumeTrue(System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("mac"),
                "the GPU's regions are read with vmmap, on macOS");
        for (int i = 0; i < 10; i++) {
            picture();
            context.forgetLost(HeadlessGl.isEs());
        }
        int before = gpuRegions();
        for (int i = 0; i < 60; i++) {
            picture();
            context.forgetLost(HeadlessGl.isEs());
        }
        int after = gpuRegions();
        // Dropped without being destroyed, each context left two regions: 120 here.
        assertTrue(after - before < 20, "GPU regions " + before + " -> " + after + " over 60 contexts let go");
    }

    /** The count of the process's IOAccelerator (graphics) regions, vmmap's last column. */
    private static int gpuRegions() throws Exception {
        Process vm = new ProcessBuilder("vmmap", "--summary", Long.toString(ProcessHandle.current().pid()))
                .redirectErrorStream(true).start();
        for (String line : new String(vm.getInputStream().readAllBytes()).split("\n")) {
            if (line.startsWith("IOAccelerator (graphics)")) {
                String[] columns = line.trim().split("\\s+");
                return Integer.parseInt(columns[columns.length - 1]);
            }
        }
        Assumptions.abort("vmmap shows no IOAccelerator (graphics) region");
        return 0;
    }
}
