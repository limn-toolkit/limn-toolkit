package limn.demo.site;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import limn.components.Theme;
import limn.concurrent.Subscription;
import limn.concurrent.Ui;
import limn.graphics.Canvas;
import limn.graphics.CanvasSurface;
import limn.graphics.CanvasSurfaces;
import limn.graphics.Color;
import limn.graphics.Rect;
import limn.scene.Constraints;
import limn.scene.FrameDamage;
import limn.scene.Scene;
import limn.scene.Size;
import limn.scene.Widget;

/**
 * The worked examples of the canvas surfaces guide: a costly drawing kept as a picture, a screen in
 * no window drawn when it asks and handed out by the part that changed, a widget that shows such
 * pictures, and one that shows another scene. Compiled by {@code ./gradlew check}, and run by
 * {@code SurfaceExampleTest}.
 */
public final class SurfaceExample {

    private SurfaceExample() {
    }

    // #region guide:surface-kept
    /** Many thousands of points, drawn when they change and shown as one rectangle in between. */
    static final class Points extends Widget<Points> {
        private float[] values = {};
        private Color drawnIn;          // null when the picture is out of date
        private CanvasSurface picture;

        void setValues(float[] newValues) {
            values = newValues;
            drawnIn = null;
            invalidate();
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(480, 270);
        }

        @Override
        protected void onPaint(Canvas canvas) {
            float scale = canvas.contentScale();
            int widthPx = Math.max(1, Math.round(width() * scale));
            int heightPx = Math.max(1, Math.round(height() * scale));
            if (picture == null) {
                picture = CanvasSurfaces.create(widthPx, heightPx);
            }
            picture.resize(widthPx, heightPx);  // does nothing at the size it has
            Color ink = Theme.of(this).primary();
            if (!ink.equals(drawnIn) || !picture.hasPicture()) {
                drawnIn = ink;
                picture.paint(scale, inner -> drawPoints(inner, ink));
            }
            canvas.drawSurface(picture, 0, 0, width(), height());
        }

        private void drawPoints(Canvas canvas, Color ink) {
            for (int i = 0; i < values.length; i++) {
                canvas.fillCircle(width() * i / values.length, height() * (1 - values[i]), 1.5f, ink);
            }
        }

        @Override
        protected void onDetached() {
            scene().disposeLater(picture);      // at the next frame, where its memory can be freed
            picture = null;
            drawnIn = null;
        }
    }
    // #endregion

    // #region guide:surface-part
    /** A rectangle of a picture in whole pixels, from its top left corner. */
    record Part(int x, int y, int width, int height) {

        /** What a frame changed, for a picture of this size drawn at {@code scale}. */
        static List<Part> of(FrameDamage damage, float scale, int widthPx, int heightPx) {
            if (damage.whole()) {
                return List.of(new Part(0, 0, widthPx, heightPx));
            }
            List<Part> parts = new ArrayList<>();
            for (Rect rect : damage.rects()) {
                int x = Math.round(rect.x() * scale);
                int y = Math.round(rect.y() * scale);
                parts.add(new Part(x, y, Math.round(rect.right() * scale) - x,
                        Math.round(rect.bottom() * scale) - y));
            }
            return parts;
        }
    }
    // #endregion

    // #region guide:surface-screen
    /** A screen in no window, and its picture in {@code shared}, kept in step with it. */
    static final class Screen {
        private static final int FRAME_MILLIS = 33;

        private final Scene scene;
        private final float scale;
        private final CanvasSurface surface;
        private final ByteBuffer shared;        // the whole picture: a file mapped into memory, say
        private final ByteBuffer read;
        private final Consumer<List<Part>> changed;
        private Subscription next;

        Screen(Scene scene, int widthPx, int heightPx, float scale, ByteBuffer shared,
               Consumer<List<Part>> changed) {
            this.scene = scene;
            this.scale = scale;
            this.shared = shared;
            this.changed = changed;
            surface = CanvasSurfaces.create(widthPx, heightPx);
            read = ByteBuffer.allocateDirect(surface.byteSize());
            // Told once when anything asks for a frame, and at once for the first. It only takes
            // note: the frame is drawn later, at the pace chosen here.
            scene.onFrameRequested(() -> next = Ui.postDelayed(this::draw, FRAME_MILLIS));
        }

        void close() {
            scene.onFrameRequested(null);
            next.cancel();
            surface.dispose();
        }

        private void draw() {
            surface.repaint(scale, (canvas, age) -> scene.renderFrame(canvas, false, Float.NaN, age));
            List<Part> parts = Part.of(scene.lastFrameDamage(), scale, surface.widthPx(), surface.heightPx());
            parts.forEach(this::copy);
            if (!parts.isEmpty()) {             // the last frame of an animation can change nothing
                changed.accept(parts);
            }
        }

        /** Reads one part, whose rows come packed, into its place in the whole picture. */
        private void copy(Part part) {
            surface.readPixels(read, part.x(), part.y(), part.width(), part.height());
            int stride = surface.widthPx() * 4;
            // Both have their bottom row first.
            int start = (surface.heightPx() - part.y() - part.height()) * stride + part.x() * 4;
            for (int row = 0; row < part.height(); row++) {
                shared.put(start + row * stride, read, row * part.width() * 4, part.width() * 4);
            }
        }
    }
    // #endregion

    // #region guide:surface-view
    /** Shows a picture made elsewhere, sending the device only the parts that changed. */
    static final class PictureView extends Widget<PictureView> {
        private final ByteBuffer shared;
        private final int widthPx;
        private final int heightPx;
        private final List<Part> waiting = new ArrayList<>();
        private CanvasSurface surface;

        PictureView(ByteBuffer shared, int widthPx, int heightPx) {
            this.shared = shared;
            this.widthPx = widthPx;
            this.heightPx = heightPx;
        }

        /** On the UI thread, once the parts are in the picture. */
        void changed(List<Part> parts) {
            waiting.addAll(parts);
            if (waiting.size() > 32) {          // not painted for a while, scrolled out of sight say
                waiting.clear();
                waiting.add(new Part(0, 0, widthPx, heightPx));
            }
            invalidate();
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(widthPx / 2f, heightPx / 2f);
        }

        @Override
        protected void onPaint(Canvas canvas) {
            if (surface == null) {
                surface = CanvasSurfaces.create(widthPx, heightPx);
            }
            if (!surface.hasPicture()) {        // the first time, and after a lost graphics context
                surface.writePixels(shared);
            } else {
                for (Part part : waiting) {
                    surface.writePixels(shared, part.x(), part.y(), part.width(), part.height());
                }
            }
            waiting.clear();
            canvas.drawSurface(surface, 0, 0, width(), height());
        }

        @Override
        protected void onDetached() {
            scene().disposeLater(surface);
            surface = null;
        }
    }
    // #endregion

    // #region guide:surface-inner
    /** Another scene, live, as a picture of any size: a preview, a thumbnail of a screen. */
    static final class SceneView extends Widget<SceneView> {
        private final Scene shown;
        private final int widthPx;
        private final int heightPx;
        private CanvasSurface surface;
        private boolean wanted = true;

        SceneView(Scene shown, int widthPx, int heightPx) {
            this.shown = shown;
            this.widthPx = widthPx;
            this.heightPx = heightPx;
            shown.onFrameRequested(() -> Ui.post(() -> {
                wanted = true;
                invalidate();
            }));
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(widthPx / 4f, heightPx / 4f);
        }

        @Override
        protected void onPaint(Canvas canvas) {
            if (surface == null) {
                surface = CanvasSurfaces.create(widthPx, heightPx);
            }
            // Noted between frames, not asked of the scene here: a paint can run once for each
            // rectangle of its frame, and by the second the scene may want its next one.
            if (wanted || !surface.hasPicture()) {
                wanted = false;
                surface.repaint(2, (inner, age) -> shown.renderFrame(inner, false, Float.NaN, age));
            }
            canvas.drawSurface(surface, 0, 0, width(), height());
        }

        @Override
        protected void onDetached() {
            scene().disposeLater(surface);
            surface = null;
        }
    }
    // #endregion
}
