package limn.graphics;

import java.nio.ByteBuffer;
import java.util.function.Consumer;

/**
 * A picture kept on the device and drawn again in place: the canvas draws into it, the 2D
 * {@link Canvas} composites it with {@link Canvas#drawSurface}, and its pixels come in and go out
 * through a {@link ByteBuffer} with nothing converted on the way. It is the device-side
 * counterpart of {@link Images#render}, for a picture made again and again at one size.
 *
 * <p>Three uses, one shape:
 *
 * <ul>
 *   <li><b>Drawn once, shown many times.</b> Something costly that changes seldom (a chart of
 *       many thousands of points, a large SVG, a panel of shadows) is drawn with {@link #paint}
 *       and composited every frame with {@code drawSurface} at the cost of one rectangle, under
 *       whatever transform, opacity, clip and blend mode the canvas has then.</li>
 *   <li><b>Pixels from elsewhere.</b> {@link #writePixels} replaces the picture with frames from
 *       any source that produces RGBA (another process, a camera, a software renderer) without an
 *       {@link Image} and a texture made for each.</li>
 *   <li><b>Pixels to elsewhere.</b> {@link #readPixels} hands the picture to a buffer of the
 *       caller's, a file mapped into memory included, with no array allocated and nothing
 *       converted on the processor.</li>
 * </ul>
 *
 * <h2>The layout of the bytes</h2>
 *
 * <p>{@link #readPixels} and {@link #writePixels} use one layout, which is the device's own, so
 * that neither direction costs a pass over the picture: <b>RGBA, 8 bits a channel, 4 bytes a
 * pixel, rows packed with no padding, alpha premultiplied, colours sRGB-encoded as a display shows
 * them, and rows bottom-up</b> (the buffer's first row is the picture's bottom row). That is not
 * the layout of an {@link Image}, whose alpha is straight and whose rows are top-down: an image's
 * bytes written here show upside down and too bright where they are translucent. Pixels read from
 * one surface and written to another, in this process or another, show exactly the picture that
 * was drawn.
 *
 * <h2>Which context it belongs to</h2>
 *
 * <p>A surface is device memory of one graphics context, as a {@link limn.video.VideoSurface} is:
 *
 * <ul>
 *   <li>made <b>inside a window's frame</b>, it belongs to that window, and every method that
 *       touches the device runs inside that window's frames, where it may also be drawn;</li>
 *   <li>made <b>outside any frame</b>, it belongs to the backend's own context, the one
 *       {@link Images#render} draws with when no window can, and which a backend without a display
 *       has; its methods then run outside frames, and it is drawn only inside a {@link #paint} of
 *       another surface of that context.</li>
 * </ul>
 *
 * <p>A method called where its surface's context is not current throws, rather than drawing into
 * whatever texture of the same number another context keeps. UI thread throughout.
 *
 * <p>A lost graphics context takes the picture with it: {@link #hasPicture()} answers
 * false and drawing the surface draws nothing until the next {@link #paint} or
 * {@link #writePixels}, which make the device memory again at the same size.
 */
public interface CanvasSurface extends GpuSurface {

    /**
     * Replaces the picture with what {@code painter} draws on a canvas of {@code scale} pixels to
     * its unit, transparent where it draws nothing. The canvas is the backend's, the one
     * {@link Images#render} draws with, so the picture is what a window would show. Nothing is
     * read back: the picture stays on the device.
     *
     * <p>Returns when the drawing has been submitted, not when the device has finished it; a
     * {@link #readPixels} or a draw of the surface waits for it as it must. After the first call,
     * a picture of the same size allocates nothing on the device.
     *
     * @param scale   pixels to a unit: the canvas is {@code widthPx() / scale} units wide
     * @param painter draws it; the canvas is valid only during the call. It may be called a second
     *                time, at most once while a backend runs, for the reason {@link Images#render}
     *                gives
     * @throws IllegalArgumentException if {@code scale} is not a finite number above 0
     * @throws IllegalStateException    off the UI thread, where this surface's context is not the
     *                                  one current (see the type's description), or after
     *                                  {@link #dispose()}
     */
    void paint(float scale, Consumer<Canvas> painter);

    /**
     * Copies the picture into {@code target}, in the layout the type's description gives, from
     * {@code target}'s position on; the position does not move. Synchronous: it waits for the
     * device to finish what was drawn, so the whole picture is in {@code target} when this
     * returns, and another process told about it afterwards never sees half of one.
     *
     * <p>A surface with no picture yet reads as transparent.
     *
     * @param target a direct buffer, a mapped file's included, with at least {@link #byteSize()}
     *               bytes remaining
     * @throws IllegalArgumentException if {@code target} is not direct or is too small
     * @throws IllegalStateException    as {@link #paint} throws it
     */
    void readPixels(ByteBuffer target);

    /**
     * Replaces the picture with {@code source}'s pixels, in the layout the type's description
     * gives, read from {@code source}'s position on; the position does not move. Nothing is
     * converted and nothing is allocated: the bytes go to the device as they are, from where they
     * lie when {@code source} is direct.
     *
     * <p>The surface has no mipmaps: drawn smaller than half its size it is filtered from its full
     * size, which can look a little sharper-edged than an {@link Image} drawn as small.
     *
     * @param source at least {@link #byteSize()} bytes remaining
     * @throws IllegalArgumentException if {@code source} is too small
     * @throws IllegalStateException    as {@link #paint} throws it
     */
    void writePixels(ByteBuffer source);

    /** @return {@code widthPx() * heightPx() * 4}: the bytes one picture takes, either way */
    int byteSize();

    /**
     * @return whether the surface holds a picture: false on a new surface, after
     *         {@link #dispose()}, and after a lost context, until the next {@link #paint} or
     *         {@link #writePixels}. Drawing a surface without one draws nothing.
     */
    boolean hasPicture();

    /**
     * Changes the size, which takes the picture with it ({@link #hasPicture()} answers false
     * until the next {@link #paint} or {@link #writePixels}); a call with the size it has does
     * nothing. Runs where the other methods run.
     *
     * @throws IllegalArgumentException if either size is not above 0, or the device refuses it
     */
    @Override
    void resize(int widthPx, int heightPx);

    /**
     * Releases the device memory. Where the other methods run, which for a surface of a window
     * means from inside one of its frames: a widget letting go of one as it is detached hands it
     * to {@link limn.scene.Scene#disposeLater} instead. Idempotent; afterwards
     * {@link #hasPicture()} answers false, drawing the surface draws nothing, and every other
     * method throws.
     */
    @Override
    void dispose();
}
