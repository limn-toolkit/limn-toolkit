package limn.graphics;

import limn.backend.spi.Installed;
import limn.concurrent.Ui;

/**
 * Where a {@link CanvasSurface} is made: a neutral entry point here, the device implementation
 * installed by the backend, as {@link limn.video.VideoSurfaces} is.
 *
 * <pre>{@code
 * protected void onPaint(Canvas canvas) {                        // inside the frame of the window that shows it
 *     if (chart == null) {
 *         chart = CanvasSurfaces.create(1600, 900);
 *     }
 *     if (dataChanged || !chart.hasPicture()) {                  // a lost graphics context takes the picture
 *         dataChanged = false;
 *         chart.paint(2, inner -> drawChart(inner));
 *     }
 *     canvas.drawSurface(chart, 0, 0, 800, 450);                 // every frame
 * }
 * }</pre>
 *
 * <p>When the data changes, the application sets {@code dataChanged} and calls the widget's
 * {@code invalidate()}: a surface made in a window's frame is used only inside that window's frames.
 */
public final class CanvasSurfaces {

    /** Backend-supplied factory, installed at startup. */
    public interface Provider {

        /**
         * Makes a surface in the context the type's description names: the frame's, inside one;
         * the backend's own, outside every frame. Called on the UI thread.
         *
         * @throws IllegalArgumentException if the device refuses the size
         * @throws IllegalStateException    if no context can be had here: none of the frame's, and
         *                                  the backend's own could not be made
         */
        CanvasSurface createSurface(int widthPx, int heightPx);
    }

    private static final Installed<Provider> PROVIDER = new Installed<>(
            "no CanvasSurfaces provider. Is the backend started?");

    private CanvasSurfaces() {
    }

    /** Installs the backend's provider. Called once at startup, before any surface is made. */
    public static void install(Provider newProvider) {
        PROVIDER.install(newProvider);
    }

    /** Removes the provider if it is still {@code expected}, so a late teardown cannot clear a newer one. */
    public static void uninstall(Provider expected) {
        PROVIDER.uninstall(expected);
    }

    /**
     * @return whether a backend that makes surfaces is running. Where it is, a surface can be made
     *         inside every window's frame, and outside them wherever the backend can have a context
     *         of its own. Any thread.
     */
    public static boolean isAvailable() {
        return PROVIDER.isInstalled();
    }

    /**
     * Makes a transparent surface of {@code widthPx} by {@code heightPx} device pixels, with no
     * picture yet. Inside a frame it belongs to the window drawing it; outside every frame, to the
     * backend's own context ({@link CanvasSurface} says what each means). The caller owns it and
     * releases it with {@link CanvasSurface#dispose()}: a surface holds a picture's worth of device
     * memory, twice that once it has been painted into.
     *
     * @throws IllegalArgumentException if either size is not above 0, or the device refuses it
     * @throws IllegalStateException    off the UI thread, with no provider installed, or where no
     *                                  context can be had
     */
    public static CanvasSurface create(int widthPx, int heightPx) {
        if (widthPx <= 0 || heightPx <= 0) {
            throw new IllegalArgumentException("a canvas surface needs a size above 0: " + widthPx + " x " + heightPx);
        }
        Ui.checkUiThread();
        return PROVIDER.require().createSurface(widthPx, heightPx);
    }
}
