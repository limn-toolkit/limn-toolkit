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
 *   <li><b>Pixels from elsewhere.</b> {@link #writePixels(ByteBuffer)} replaces the picture with
 *       frames from any source that produces RGBA (another process, a camera, a software renderer)
 *       without an {@link Image} and a texture made for each, and
 *       {@link #writePixels(ByteBuffer, int, int, int, int)} only the part of it that changed.</li>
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
 * <p>While a surface's painter runs, the surface is the painter's canvas and nothing else: every method
 * here that touches the device throws, and drawing the surface, into itself or through a picture
 * painted meanwhile, draws nothing. Other surfaces may be painted and drawn from inside it. To move
 * what a surface shows, paint it again or keep two and draw one into the other.
 *
 * <p>A lost graphics context takes the picture with it: {@link #hasPicture()} answers
 * false and drawing the surface draws nothing until the next {@link #paint} or
 * {@link #writePixels(ByteBuffer)}, which make the device memory again at the same size.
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
     * <p>A {@link limn.scene.Scene} is drawn here whole, with a {@code bufferAge} of 0
     * ({@code scene.renderFrame(canvas, false, Float.NaN, 0)}): the canvas starts transparent, and a
     * frame told it holds an earlier picture repaints only what changed on top of nothing. To draw
     * only what changed, see {@link #repaint}.
     *
     * @param scale   pixels to a unit: the canvas is {@code widthPx() / scale} units wide
     * @param painter draws it; the canvas is valid only during the call. It may be called a second
     *                time, at most once while a backend runs, for the reason {@link Images#render}
     *                gives
     * @throws IllegalArgumentException if {@code scale} is not a finite number above 0
     * @throws IllegalStateException    off the UI thread, where this surface's context is not the
     *                                  one current (see the type's description), from inside this
     *                                  surface's own painter, or after {@link #dispose()}
     */
    void paint(float scale, Consumer<Canvas> painter);

    /** Draws over the picture a {@link CanvasSurface} holds, or from nothing when it holds none. */
    @FunctionalInterface
    interface Repainter {

        /**
         * @param canvas    the surface's canvas, valid only during the call
         * @param bufferAge 1 when the canvas holds the picture the last {@link CanvasSurface#repaint}
         *                  or {@link CanvasSurface#paint} left, to be changed where it changed; 0
         *                  when it starts transparent and everything is to be drawn. What
         *                  {@link limn.scene.Scene#renderFrame(Canvas, boolean, float, int)} takes
         *                  under the same name
         */
        void paint(Canvas canvas, int bufferAge);
    }

    /**
     * Changes the picture instead of replacing it: {@code painter} draws over the last one, and what
     * it does not draw over stays. For a scene drawn again and again, which then draws only what
     * changed, as it does in a window:
     *
     * <pre>{@code
     * surface.repaint(scale, (canvas, age) -> scene.renderFrame(canvas, false, Float.NaN, age));
     * }</pre>
     *
     * <p>{@code painter} is told whether there is a picture to draw over, and has to heed it: there
     * is none the first time, at another scale than the last, after {@link #resize}, a lost context
     * or either {@code writePixels}, and after a painter that threw, whose picture is half of one.
     * It may be called a second time, as {@link #paint}'s may, and then starts from nothing.
     *
     * <p><b>The picture must be the scene's last frame.</b> A scene also drawn elsewhere since, into
     * another surface or a picture, has spent there what it knew to have changed: give it 0 for
     * that frame. What the application draws around the scene belongs inside it, behind its widgets
     * as the root's own painting or over them as its
     * {@linkplain limn.scene.Scene#setFrontPainter front painter}, with {@link limn.scene.Scene#damage}
     * for the place it left and the one it takes, each grown by a unit for its antialiased edge:
     * drawn on this canvas beside the scene, a translucent ring would lie over its own last copy.
     *
     * <p>The picture is the one {@link #paint} would draw, but for single levels of 255 in a channel
     * at some pixels of an antialiased edge or a wide gradient that a changed rectangle cuts, and a
     * few levels where the processor does the drawing, where a lone pixel was once seen 13 away for
     * one frame. They do not add up over frames. Where the picture must be exact, every so often or
     * before it is kept, {@link #paint} it.
     *
     * <p>A larger difference, gone at the next {@link #paint}, is a widget that paints farther
     * outside its box than its {@code paintOutset()} says: it was skipped where it thought it had
     * nothing to draw.
     *
     * @param scale   pixels to a unit, as {@link #paint} takes it
     * @param painter draws what is to change
     * @throws IllegalArgumentException as {@link #paint} throws it
     * @throws IllegalStateException    as {@link #paint} throws it
     */
    void repaint(float scale, Repainter painter);

    /**
     * Copies the picture into {@code target}, in the layout the type's description gives, from
     * {@code target}'s position on; the position does not move. Synchronous: it waits for the
     * device to finish what was drawn, so the whole picture is in {@code target} when this
     * returns, and another process told about it afterwards never sees half of one.
     *
     * <p>A surface with no picture yet reads as transparent, one whose first painter threw included.
     *
     * @param target a direct buffer that can be written to, a file's mapped for writing included,
     *               with at least {@link #byteSize()} bytes remaining
     * @throws IllegalArgumentException if {@code target} is not direct, is read-only or is too small
     * @throws IllegalStateException    as {@link #paint} throws it
     */
    void readPixels(ByteBuffer target);

    /**
     * Copies one rectangle of the picture into {@code target}, for a caller that keeps the rest from
     * an earlier read: what {@link limn.scene.Scene#lastFrameDamage()} says a frame changed, say.
     * The bytes are those {@link #readPixels(ByteBuffer)} gives for the same pixels, in the same
     * layout, with the rectangle's rows packed one after another and bottom-up: {@code target}'s
     * first row is the rectangle's bottom row. Synchronous as that one is.
     *
     * <p>The rectangle is in device pixels, counted from the picture's <b>top</b> left corner as the
     * canvas counts, so a rectangle in the canvas's units is multiplied by the scale it was painted
     * with and nothing is turned over.
     *
     * @param target a direct buffer that can be written to, with at least {@code width * height * 4}
     *               bytes remaining; they go in from its position on, which does not move
     * @param x      the rectangle's left edge
     * @param y      its top edge
     * @param width  its width, above 0
     * @param height its height, above 0
     * @throws IllegalArgumentException if {@code target} is not direct, is read-only or is too small,
     *                                  or the rectangle is empty or reaches outside the picture
     * @throws IllegalStateException    as {@link #paint} throws it
     */
    void readPixels(ByteBuffer target, int x, int y, int width, int height);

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

    /**
     * Replaces one rectangle of the picture and keeps the rest as it is, for a picture made
     * elsewhere that says where it changed: what another process's
     * {@link limn.scene.Scene#lastFrameDamage()} told, say.
     *
     * <p>{@code source} is <b>the whole picture</b>, in the layout {@link #writePixels(ByteBuffer)}
     * takes, and only the rectangle's bytes are read from it, from where they lie when it is
     * direct. That is not what {@link #readPixels(ByteBuffer, int, int, int, int)} gives, whose rows
     * are packed one after another: those go into their place in a whole picture first. The bytes
     * outside the rectangle are not looked at, so whether they are the surface's own is the
     * caller's to know; where a picture in between was never written, write the whole one.
     *
     * <p>It is for the small change of a large picture. A rectangle of a large part of it can cost as
     * much as the whole, or more: some drivers have a faster way for a whole picture.
     *
     * <p>The rectangle is in device pixels, counted from the picture's <b>top</b> left corner, as
     * {@code readPixels} counts it.
     *
     * @param source at least {@link #byteSize()} bytes remaining; the picture starts at its
     *               position, which does not move
     * @param x      the rectangle's left edge
     * @param y      its top edge
     * @param width  its width, above 0
     * @param height its height, above 0
     * @throws IllegalArgumentException if {@code source} is too small, or the rectangle is empty or
     *                                  reaches outside the picture
     * @throws IllegalStateException    if there is no picture to keep the rest of
     *                                  ({@link #hasPicture()} answers false), and as {@link #paint}
     *                                  throws it
     */
    void writePixels(ByteBuffer source, int x, int y, int width, int height);

    /** @return {@code widthPx() * heightPx() * 4}: the bytes one picture takes, either way */
    int byteSize();

    /**
     * @return whether the surface holds a picture: false on a new surface, after
     *         {@link #dispose()}, and after a lost context, until the next {@link #paint} or
     *         {@link #writePixels(ByteBuffer)}. Drawing a surface without one draws nothing.
     */
    boolean hasPicture();

    /**
     * Changes the size, which takes the picture with it ({@link #hasPicture()} answers false
     * until the next {@link #paint} or {@link #writePixels(ByteBuffer)}); a call with the size it
     * has does nothing. Runs where the other methods run.
     *
     * @throws IllegalArgumentException if either size is not above 0, or the device refuses it; the
     *                                  surface keeps its size and its picture
     * @throws IllegalStateException    as {@link #paint} throws it
     */
    @Override
    void resize(int widthPx, int heightPx);

    /**
     * Releases the device memory. Where the other methods run, which for a surface of a window
     * means from inside one of its frames: a widget letting go of one as it is detached hands it
     * to {@link limn.scene.Scene#disposeLater} instead. Idempotent; afterwards
     * {@link #hasPicture()} answers false, {@link #widthPx()}, {@link #heightPx()} and
     * {@link #byteSize()} answer 0, drawing the surface draws nothing, and every other method throws.
     *
     * @throws IllegalStateException from inside this surface's own painter, and where its context is
     *                               not the one current
     */
    @Override
    void dispose();
}
