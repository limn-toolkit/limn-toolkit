package limn.demo.site;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;
import limn.components.Label;
import limn.demo.site.SurfaceExample.Part;
import limn.graphics.Canvas;
import limn.graphics.CanvasSurface;
import limn.graphics.CanvasSurfaces;
import limn.graphics.Rect;
import limn.scene.FrameDamage;
import limn.scene.Scene;
import limn.scene.Widget;
import limn.scene.layout.Column;
import limn.testing.HeadlessUi;
import limn.testing.NoopCanvas;
import limn.testing.TestRulers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the canvas surfaces guide says its examples do: the points are drawn when they change and not
 * at every frame, a screen is drawn when it asks and its shared picture takes the parts that changed
 * in their places, a view sends the device those parts, and a scene inside another is drawn once a
 * change. The surface here keeps bytes and draws nothing; the pixels are the backend's own tests'.
 */
class SurfaceExampleTest {

    private HeadlessUi ui;
    private final List<Bytes> made = new ArrayList<>();
    private final CanvasSurfaces.Provider provider = (w, h) -> {
        Bytes surface = new Bytes(w, h);
        made.add(surface);
        return surface;
    };

    @BeforeEach
    void install() {
        ui = new HeadlessUi();
        CanvasSurfaces.install(provider);
    }

    @AfterEach
    void uninstall() {
        CanvasSurfaces.uninstall(provider);
        ui.close();
    }

    private static Scene window(Widget<?> root) {
        Scene scene = new Scene(root);
        scene.setTextRuler(TestRulers.FIXED);
        return scene;
    }

    private static void frame(Scene scene) {
        scene.renderFrame(new NoopCanvas(400, 300), false, Float.NaN, 1);
    }

    @Test
    void thePointsAreDrawnWhenTheyChangeAndAfterTheContextWasLost() {
        SurfaceExample.Points points = new SurfaceExample.Points();
        Scene scene = window(points);
        frame(scene);
        Bytes picture = made.get(0);
        assertEquals(1, picture.drawn);
        points.invalidate();
        frame(scene);
        assertEquals(1, picture.drawn, "another frame of the same points draws the picture it has");
        points.setValues(new float[] {0.2f, 0.8f});
        frame(scene);
        assertEquals(2, picture.drawn);
        picture.full = false;
        points.invalidate();
        frame(scene);
        assertEquals(3, picture.drawn, "a lost graphics context takes the picture");
    }

    @Test
    void aScreenIsDrawnWhenItAsksAndItsSharedPictureIsTheSurfaces() {
        Label clock = new Label("09:41");
        Column root = new Column();
        root.add(clock);
        root.add(new Label("Another line"));
        Scene scene = window(root);
        ByteBuffer shared = ByteBuffer.allocateDirect(400 * 300 * 4);
        List<List<Part>> told = new ArrayList<>();
        SurfaceExample.Screen screen = new SurfaceExample.Screen(scene, 400, 300, 2, shared, told::add);
        ui.pumpUntil(() -> told.size() == 1);
        Bytes surface = made.get(0);
        assertEquals(List.of(new Part(0, 0, 400, 300)), told.get(0), "the first frame is the whole screen");
        assertArrayEquals(surface.copy(), bytes(shared));
        assertFalse(scene.isFrameRequested(), "a screen that stands still asks for nothing");

        byte[] before = bytes(shared);
        clock.setText("09:42");
        ui.pumpUntil(() -> told.size() == 2);
        assertTrue(told.get(1).stream().allMatch(p -> p.width() * p.height() < 400 * 300), told.get(1).toString());
        // The fake gives every picture other bytes everywhere, so what was copied, and where, shows.
        byte[] expected = before.clone();
        byte[] now = surface.copy();
        for (int y = 0; y < 300; y++) {
            for (int x = 0; x < 400; x++) {
                int px = x;
                int py = y;
                if (told.get(1).stream().anyMatch(p -> px >= p.x() && px < p.x() + p.width()
                        && py >= p.y() && py < p.y() + p.height())) {
                    int at = ((299 - y) * 400 + x) * 4;
                    System.arraycopy(now, at, expected, at, 4);
                }
            }
        }
        assertArrayEquals(expected, bytes(shared));
        clock.setText("09:43");
        screen.close();
        assertFalse(surface.hasPicture());
    }

    @Test
    void aViewSendsTheWholePictureOnceAndThenTheParts() {
        ByteBuffer shared = ByteBuffer.allocateDirect(40 * 30 * 4);
        fill(shared, 1);
        SurfaceExample.PictureView view = new SurfaceExample.PictureView(shared, 40, 30);
        Scene scene = window(view);
        frame(scene);
        Bytes surface = made.get(0);
        assertEquals(List.of("whole"), surface.written);
        fill(shared, 2);
        view.changed(List.of(new Part(3, 4, 5, 6), new Part(0, 0, 2, 2)));
        frame(scene);
        assertEquals(List.of("whole", "3,4 5x6", "0,0 2x2"), surface.written);
        view.invalidate();
        frame(scene);
        assertEquals(3, surface.written.size(), "nothing new, nothing sent");
        for (int i = 0; i < 40; i++) {
            view.changed(List.of(new Part(i, 0, 1, 1)));
        }
        frame(scene);
        assertEquals("0,0 40x30", surface.written.get(3), "too many parts waiting are the whole picture");
    }

    @Test
    void aSceneInsideAnotherIsDrawnOnceAChangeHoweverOftenItsViewIsPainted() {
        Label text = new Label("One");
        Scene shown = window(text);
        SurfaceExample.SceneView view = new SurfaceExample.SceneView(shown, 400, 300);
        Scene scene = window(view);
        frame(scene);
        Bytes surface = made.get(0);
        ui.pumpUntil(() -> scene.isFrameRequested());   // the note the first request posted
        frame(scene);
        int settled = surface.drawn;
        view.invalidate();
        frame(scene);
        assertEquals(settled, surface.drawn, "the picture it has is drawn again");
        text.setText("Two");
        ui.pumpUntil(() -> scene.isFrameRequested());
        frame(scene);
        assertEquals(settled + 1, surface.drawn);
    }

    @Test
    void aPartIsARectangleOfWholePixels() {
        FrameDamage damage = new FrameDamage(false, List.of(new Rect(10, 20, 30.5f, 8)));
        assertEquals(List.of(new Part(20, 40, 61, 16)), Part.of(damage, 2, 400, 300));
        assertEquals(List.of(), Part.of(FrameDamage.NOTHING, 2, 400, 300));
    }

    private static void fill(ByteBuffer buffer, int seed) {
        byte[] bytes = new byte[buffer.capacity()];
        new Random(seed).nextBytes(bytes);
        buffer.put(0, bytes);
    }

    private static byte[] bytes(ByteBuffer buffer) {
        byte[] bytes = new byte[buffer.capacity()];
        buffer.get(0, bytes);
        return bytes;
    }

    /** A surface whose every drawing is new bytes all over, bottom row first as a device's are. */
    private static final class Bytes implements CanvasSurface {
        private final List<String> written = new ArrayList<>();
        private final int width;
        private final int height;
        private final ByteBuffer pixels;
        private boolean full;
        private int drawn;

        Bytes(int width, int height) {
            this.width = width;
            this.height = height;
            pixels = ByteBuffer.allocateDirect(width * height * 4);
        }

        byte[] copy() {
            return bytes(pixels);
        }

        @Override
        public void paint(float scale, Consumer<Canvas> painter) {
            painter.accept(new NoopCanvas(width / scale, height / scale));
            fill(pixels, ++drawn);
            full = true;
        }

        @Override
        public void repaint(float scale, Repainter painter) {
            int age = full ? 1 : 0;
            paint(scale, canvas -> painter.paint(canvas, age));
        }

        @Override
        public void readPixels(ByteBuffer target) {
            readPixels(target, 0, 0, width, height);
        }

        @Override
        public void readPixels(ByteBuffer target, int x, int y, int w, int h) {
            for (int row = 0; row < h; row++) {
                target.put(target.position() + row * w * 4, pixels, ((height - y - h + row) * width + x) * 4, w * 4);
            }
        }

        @Override
        public void writePixels(ByteBuffer source) {
            written.add("whole");
            full = true;
        }

        @Override
        public void writePixels(ByteBuffer source, int x, int y, int w, int h) {
            written.add(x + "," + y + " " + w + "x" + h);
        }

        @Override
        public int byteSize() {
            return width * height * 4;
        }

        @Override
        public boolean hasPicture() {
            return full;
        }

        @Override
        public int widthPx() {
            return width;
        }

        @Override
        public int heightPx() {
            return height;
        }

        @Override
        public void resize(int widthPx, int heightPx) {
            assertEquals(width, widthPx);
            assertEquals(height, heightPx);
        }

        @Override
        public void dispose() {
            full = false;
        }
    }
}
