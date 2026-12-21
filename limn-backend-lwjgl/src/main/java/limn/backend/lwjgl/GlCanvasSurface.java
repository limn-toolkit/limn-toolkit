package limn.backend.lwjgl;

import limn.backend.RenderStats;
import limn.concurrent.Ui;
import limn.graphics.Canvas;
import limn.graphics.CanvasSurface;
import limn.graphics.Color;
import limn.internal.lang.Checks;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.function.Consumer;

import static org.lwjgl.opengl.GL33C.GL_CLAMP_TO_EDGE;
import static org.lwjgl.opengl.GL33C.GL_COLOR_ATTACHMENT0;
import static org.lwjgl.opengl.GL33C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL33C.GL_DEPTH24_STENCIL8;
import static org.lwjgl.opengl.GL33C.GL_DEPTH_STENCIL_ATTACHMENT;
import static org.lwjgl.opengl.GL33C.GL_DRAW_FRAMEBUFFER;
import static org.lwjgl.opengl.GL33C.GL_DRAW_FRAMEBUFFER_BINDING;
import static org.lwjgl.opengl.GL33C.GL_FRAMEBUFFER;
import static org.lwjgl.opengl.GL33C.GL_FRAMEBUFFER_COMPLETE;
import static org.lwjgl.opengl.GL33C.GL_LINEAR;
import static org.lwjgl.opengl.GL33C.GL_MAX_RENDERBUFFER_SIZE;
import static org.lwjgl.opengl.GL33C.GL_MAX_TEXTURE_SIZE;
import static org.lwjgl.opengl.GL33C.GL_PACK_ALIGNMENT;
import static org.lwjgl.opengl.GL33C.GL_READ_FRAMEBUFFER;
import static org.lwjgl.opengl.GL33C.GL_READ_FRAMEBUFFER_BINDING;
import static org.lwjgl.opengl.GL33C.GL_RENDERBUFFER;
import static org.lwjgl.opengl.GL33C.GL_RGBA;
import static org.lwjgl.opengl.GL33C.GL_RGBA8;
import static org.lwjgl.opengl.GL33C.GL_SCISSOR_TEST;
import static org.lwjgl.opengl.GL33C.GL_TEXTURE0;
import static org.lwjgl.opengl.GL33C.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL33C.GL_UNPACK_ALIGNMENT;
import static org.lwjgl.opengl.GL33C.GL_UNPACK_ROW_LENGTH;
import static org.lwjgl.opengl.GL33C.GL_UNSIGNED_BYTE;
import static org.lwjgl.opengl.GL33C.GL_VIEWPORT;

/**
 * The backend's {@link CanvasSurface}: an RGBA8 texture with a framebuffer around it, which the
 * canvas draws into as {@link GlOffscreen} draws a picture and {@link GlCanvas#drawSurface}
 * samples as it samples a video surface's converted picture.
 *
 * <p>The texture is the one store of the picture: {@link #paint} renders into it, {@link
 * #writePixels} replaces its texels and {@link #readPixels} reads them, all in the device's own
 * layout (premultiplied, bottom-up), which is why none of the three converts anything. The depth
 * and stencil buffer the canvas needs for path fills is made by the first paint and not before, so
 * a surface that only ever receives pixels (a compositor's copy of another process's frames) holds
 * four bytes a pixel and not eight.
 *
 * <p>Where a read through a pack buffer is the faster one ({@link PackBufferRead}: ANGLE over
 * Metal), {@link #readPixels} goes through one the surface keeps from its first read, four more
 * bytes a pixel, and stays synchronous: mapping the buffer waits for the read.
 *
 * <p>Which context it lives in, and when that context is current, is its
 * {@link CanvasSurfaceHome}'s to say; every method that touches the device asks it first.
 */
final class GlCanvasSurface implements CanvasSurface {

    private final CanvasSurfaceHome home;
    private int width;
    private int height;
    private int texture;
    private int framebuffer;
    private int depthStencil;
    /** The pack buffer {@link #readPixels} goes through where that is the faster read, or 0. */
    private int packBuffer;
    /** The device refused the pack buffer or its mapping once: this surface reads directly. */
    private boolean packBufferRefused;
    private boolean picture;
    /** The scale of the picture the canvas left, or 0 where there is none whole to draw over. */
    private float paintedScale;
    private boolean disposed;
    /** A painter of this surface is running, and nothing else may use the surface meanwhile. */
    private boolean painting;

    GlCanvasSurface(CanvasSurfaceHome home, int width, int height) {
        this.home = home;
        checkSize(width, height);
        this.width = width;
        this.height = height;
    }

    @Override
    public int widthPx() {
        return disposed ? 0 : width;
    }

    @Override
    public int heightPx() {
        return disposed ? 0 : height;
    }

    @Override
    public int byteSize() {
        return widthPx() * heightPx() * 4;
    }

    @Override
    public boolean hasPicture() {
        return picture && !disposed;
    }

    @Override
    public void paint(float scale, Consumer<Canvas> painter) {
        Objects.requireNonNull(painter, "painter");
        paint(scale, false, (canvas, bufferAge) -> painter.accept(canvas));
    }

    @Override
    public void repaint(float scale, Repainter painter) {
        Objects.requireNonNull(painter, "painter");
        paint(scale, true, painter);
    }

    private void paint(float scale, boolean overTheLast, Repainter painter) {
        if (!(scale > 0) || !Float.isFinite(scale)) {
            throw new IllegalArgumentException("a canvas surface is painted at a scale above 0: " + scale);
        }
        enter();
        allocate(true);
        boolean keep = overTheLast && picture && paintedScale == scale;
        paintedScale = 0; // a painter that throws leaves half a picture, which nothing draws over
        boolean drawn = false;
        painting = true;
        try {
            int faces = home.fonts().landings();
            draw(scale, keep, painter);
            // The first text of a process may ask for faces still loading in the background, which
            // a window heals at its next frame and a kept picture would keep as boxes: Images.render's
            // rule, and the same once-per-backend cost. Counted rather than asked of settleNow, since
            // a picture drawn inside this painter may have been the one that settled them.
            home.fonts().settleNow();
            if (home.fonts().landings() != faces) {
                draw(scale, false, painter); // from nothing: the boxes may lie where nothing else changed
            }
            drawn = true;
        } finally {
            painting = false;
            if (!drawn && !picture) {
                deleteGl(); // half of a first picture: a surface without one reads as transparent
            }
        }
        picture = true;
        paintedScale = scale;
    }

    @Override
    public void readPixels(ByteBuffer target) {
        checkTarget(target);
        checkRemaining(target);
        enter();
        read(target, 0, 0, width, height);
    }

    @Override
    public void readPixels(ByteBuffer target, int x, int y, int w, int h) {
        checkTarget(target);
        enter(); // before the rectangle: a disposed surface has no size to hold it against
        checkRectangle(x, y, w, h);
        int bytes = w * h * 4; // no more than the whole picture's, which fits
        if (target.remaining() < bytes) {
            throw new IllegalArgumentException("a rectangle of " + w + " x " + h + " pixels takes " + bytes
                    + " bytes; the buffer has " + target.remaining() + " remaining");
        }
        read(target, x, height - y - h, w, h);
    }

    private static void checkTarget(ByteBuffer target) {
        Objects.requireNonNull(target, "target");
        if (!target.isDirect()) {
            throw new IllegalArgumentException("a canvas surface reads into a direct buffer, not a heap one");
        }
        if (target.isReadOnly()) {
            // The driver writes to the address whatever the buffer says, and into a file mapped for
            // reading that ends the process.
            throw new IllegalArgumentException("a canvas surface cannot read into a read-only buffer");
        }
    }

    /** Reads a rectangle counted from the bottom left corner, as the device does; this context is current. */
    private void read(ByteBuffer target, int x, int y, int w, int h) {
        allocate(false);
        GlCanvas frame = GlCanvas.current();
        if (frame != null) {
            frame.flushForOffscreen(); // nothing queued may be left behind a read of this context
        }
        int readFbo = Gl.glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        try {
            Gl.glBindFramebuffer(GL_READ_FRAMEBUFFER, framebuffer);
            Gl.glPixelStorei(GL_PACK_ALIGNMENT, 1);
            if (!(!packBufferRefused && PackBufferRead.surfaceWanted() && readThroughPackBuffer(target, x, y, w, h))) {
                // Synchronous by the call's own definition: with no pack buffer bound it returns
                // with every byte in client memory, which is what lets the caller tell another
                // process.
                Gl.glReadPixels(x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE, target);
            }
        } finally {
            Gl.glBindFramebuffer(GL_READ_FRAMEBUFFER, readFbo);
        }
    }

    /**
     * Reads a rectangle of the framebuffer bound for reading into the pack buffer, whose store holds
     * the whole picture whatever the first read asked for, and copies that out to {@code target}
     * ({@link PackBufferRead}). False when the device refused the buffer, the mapping, or lost the
     * buffer's contents while it was mapped; the caller then reads directly, and so does every
     * later read of this surface.
     */
    private boolean readThroughPackBuffer(ByteBuffer target, int x, int y, int w, int h) {
        boolean made = packBuffer == 0;
        if (made) {
            packBuffer = Gl.glGenBuffers();
        }
        long mapped = 0;
        boolean whole = false;
        try {
            mapped = PackBufferRead.begin(packBuffer, made ? byteSize() : 0, x, y, w, h);
            if (mapped != 0) {
                MemoryUtil.memCopy(mapped, MemoryUtil.memAddress(target), (long) w * h * 4);
            }
        } finally {
            whole = PackBufferRead.end(mapped);
        }
        if (!whole) {
            Gl.glDeleteBuffers(packBuffer);
            packBuffer = 0;
            packBufferRefused = true;
        }
        return whole;
    }

    @Override
    public void writePixels(ByteBuffer source) {
        Objects.requireNonNull(source, "source");
        checkRemaining(source);
        enter();
        allocate(false);
        write(source, 0, 0, width, height);
        picture = true;
    }

    @Override
    public void writePixels(ByteBuffer source, int x, int y, int w, int h) {
        Objects.requireNonNull(source, "source");
        enter(); // before the checks: a disposed surface has no size to hold them against
        checkRectangle(x, y, w, h);
        checkRemaining(source);
        if (!picture) {
            throw new IllegalStateException("a canvas surface with no picture has nothing to keep around a rectangle"
                    + " of pixels: write the whole picture first");
        }
        write(source, x, height - y - h, w, h);
    }

    /**
     * Sends a rectangle, counted from the bottom left corner, of the whole picture that starts at
     * {@code source}'s position; this context is current and the texture is there.
     */
    private void write(ByteBuffer source, int x, int y, int w, int h) {
        GlCanvas frame = GlCanvas.current();
        if (frame != null) {
            // A draw of this surface may still be queued from earlier in the frame: it is drawn
            // with the picture it was queued with, and the batch forgets which texture is bound.
            frame.flushBeforeDeletingTexture();
        }
        Gl.glActiveTexture(GL_TEXTURE0);
        Gl.glBindTexture(GL_TEXTURE_2D, texture);
        Gl.glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        int first = source.position() + (y * width + x) * 4; // within the picture, which fits
        if (!source.isDirect()) {
            // A heap buffer has no address the driver can read: the rectangle is staged once, here,
            // and the caller who cares about the copy hands over a direct one.
            ByteBuffer staged = MemoryUtil.memAlloc(w * h * 4);
            try {
                for (int row = 0; row < h; row++) {
                    staged.put(row * w * 4, source, first + row * width * 4, w * 4);
                }
                Gl.glTexSubImage2D(GL_TEXTURE_2D, 0, x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE, staged);
            } finally {
                MemoryUtil.memFree(staged);
            }
        } else if (w == width) {
            Gl.nglTexSubImage2D(GL_TEXTURE_2D, 0, x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE,
                    MemoryUtil.memAddress(source, first));
        } else {
            Gl.glPixelStorei(GL_UNPACK_ROW_LENGTH, width);
            try {
                Gl.nglTexSubImage2D(GL_TEXTURE_2D, 0, x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE,
                        MemoryUtil.memAddress(source, first));
            } finally {
                // Every other uploader in this backend assumes the row length is 0.
                Gl.glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
            }
        }
        paintedScale = 0; // somebody else's pixels: no scene's last frame
    }

    @Override
    public void resize(int widthPx, int heightPx) {
        checkSize(widthPx, heightPx);
        Ui.checkUiThread();
        Checks.notDisposed(disposed, "this canvas surface");
        if (widthPx == width && heightPx == height) {
            return;
        }
        enter();
        checkDevice(widthPx, heightPx); // before the picture goes
        deleteGl();
        width = widthPx;
        height = heightPx;
        picture = false;
    }

    @Override
    public void dispose() {
        if (disposed) {
            return;
        }
        Ui.checkUiThread();
        checkNotPainting();
        if (texture != 0) {
            enter();
        }
        release();
    }

    /** Lets go of the device memory with this surface's context current, and of the surface. */
    void release() {
        deleteGl();
        picture = false;
        disposed = true;
        home.forget(this);
    }

    /** Forgets the device names without a GL call: the context they lived in is gone. */
    void contextLost() {
        texture = 0;
        framebuffer = 0;
        depthStencil = 0;
        packBuffer = 0;
        packBufferRefused = false;
        picture = false;
    }

    /** The texture the composite samples, or 0 before the first paint or write. */
    int texture() {
        return texture;
    }

    CanvasSurfaceHome home() {
        return home;
    }

    RenderStats stats() {
        if (texture == 0) {
            return RenderStats.EMPTY;
        }
        long pixels = (long) width * height;
        return new RenderStats(1, pixels * (4 + (depthStencil != 0 ? 4 : 0) + (packBuffer != 0 ? 4 : 0)));
    }

    private void enter() {
        Ui.checkUiThread();
        Checks.notDisposed(disposed, "this canvas surface");
        checkNotPainting();
        home.enter();
    }

    private void checkNotPainting() {
        if (painting) {
            throw new IllegalStateException("this canvas surface is being painted: its painter may draw on the canvas it"
                    + " is given and use other surfaces, not this one");
        }
    }

    /** @return whether its painter is running, when it may not be drawn either */
    boolean painting() {
        return painting;
    }

    private void draw(float scale, boolean keep, Repainter painter) {
        GlCanvas outer = GlCanvas.current();
        if (outer != null) {
            outer.flushForOffscreen(); // what the frame queued is drawn into its own target first
        }
        // Inside a frame of this context, the frame's own offscreen canvas, as Images.render; a
        // paint inside another surface's paint gets that canvas's in turn, so no canvas is begun
        // twice. Outside every frame, the context's base one.
        GlCanvas canvas = outer != null ? outer.offscreen() : home.baseCanvas();
        int drawFbo = Gl.glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int readFbo = Gl.glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        int[] viewport = new int[4];
        Gl.glGetIntegerv(GL_VIEWPORT, viewport);
        try {
            Gl.glActiveTexture(GL_TEXTURE0);
            Gl.glBindTexture(GL_TEXTURE_2D, 0); // it may be this surface's, about to be drawn into
            Gl.glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            Gl.glViewport(0, 0, width, height);
            canvas.beginFrame(width, height, scale);
            if (!keep) {
                canvas.clear(Color.TRANSPARENT); // colour and stencil: the last picture's are still there
            }
            try {
                painter.paint(canvas, keep ? 1 : 0);
            } finally {
                canvas.endFrame();
            }
        } finally {
            Gl.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFbo);
            Gl.glBindFramebuffer(GL_READ_FRAMEBUFFER, readFbo);
            Gl.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            GlCanvas.resumeCurrent(outer);
        }
    }

    /**
     * Makes the texture and its framebuffer if they are not there (a new surface, a new size, a
     * lost context), cleared to transparent; and the depth and stencil buffer if
     * {@code forDrawing} and it is not there.
     */
    private void allocate(boolean forDrawing) {
        if (texture == 0) {
            checkDevice(width, height); // again: a context made after a lost one may be another device's
            GlCanvas frame = GlCanvas.current();
            if (frame != null) {
                frame.flushForOffscreen();
            }
            int drawFbo = Gl.glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            int readFbo = Gl.glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
            texture = Gl.glGenTextures();
            Gl.glActiveTexture(GL_TEXTURE0);
            Gl.glBindTexture(GL_TEXTURE_2D, texture);
            Gl.glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                    (ByteBuffer) null);
            // Linear and no mip chain, as a video surface: drawn at its own size it is exact, and a
            // chain would cost a regeneration on every write.
            Gl.sample2D(GL_LINEAR, GL_LINEAR, GL_CLAMP_TO_EDGE);
            framebuffer = Gl.glGenFramebuffers();
            Gl.glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            Gl.glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
            boolean complete = Gl.glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
            if (complete) {
                // As GlCanvas.clear: a scissor the frame's last draw left armed must not clip it,
                // and every draw of the canvas arms its own again.
                Gl.glDisable(GL_SCISSOR_TEST);
                Gl.glClearColor(0, 0, 0, 0);
                Gl.glClear(GL_COLOR_BUFFER_BIT); // defined from the start: a read before any picture is transparent
            }
            Gl.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFbo);
            Gl.glBindFramebuffer(GL_READ_FRAMEBUFFER, readFbo);
            if (frame != null) {
                frame.flushBeforeDeletingTexture(); // the batch forgets the texture bound above
            }
            if (!complete) {
                deleteGl();
                throw new IllegalArgumentException("the device refuses a canvas surface of " + width + " x " + height
                        + " pixels");
            }
        }
        if (forDrawing && depthStencil == 0) {
            int drawFbo = Gl.glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            int readFbo = Gl.glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
            depthStencil = Gl.glGenRenderbuffers();
            Gl.glBindRenderbuffer(GL_RENDERBUFFER, depthStencil);
            Gl.glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH24_STENCIL8, width, height);
            Gl.glBindRenderbuffer(GL_RENDERBUFFER, 0);
            Gl.glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            Gl.glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, depthStencil);
            boolean complete = Gl.glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
            if (!complete) {
                // Left attached it would keep the framebuffer incomplete: the next paint would draw
                // nothing and say nothing, and a read would give whatever was read before.
                Gl.glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, 0);
                Gl.glDeleteRenderbuffers(depthStencil);
                depthStencil = 0;
            }
            Gl.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFbo);
            Gl.glBindFramebuffer(GL_READ_FRAMEBUFFER, readFbo);
            if (!complete) {
                throw new IllegalStateException("the device refuses a depth and stencil buffer of " + width + " x "
                        + height + " pixels for a canvas surface");
            }
        }
    }

    private void deleteGl() {
        if (texture == 0) {
            return;
        }
        GlCanvas frame = GlCanvas.current();
        if (frame != null) {
            frame.flushBeforeDeletingTexture(); // a quad queued against this texture is drawn first
        }
        Gl.glDeleteFramebuffers(framebuffer);
        Gl.glDeleteTextures(texture);
        if (depthStencil != 0) {
            Gl.glDeleteRenderbuffers(depthStencil);
        }
        if (packBuffer != 0) {
            Gl.glDeleteBuffers(packBuffer);
        }
        texture = 0;
        framebuffer = 0;
        depthStencil = 0;
        packBuffer = 0;
    }

    private void checkRectangle(int x, int y, int w, int h) {
        if (x < 0 || y < 0 || w <= 0 || h <= 0 || w > width - x || h > height - y) {
            throw new IllegalArgumentException("a rectangle of " + w + " x " + h + " pixels at " + x + ", " + y
                    + " does not lie in a canvas surface of " + width + " x " + height);
        }
    }

    private void checkRemaining(ByteBuffer buffer) {
        if (buffer.remaining() < byteSize()) {
            throw new IllegalArgumentException("a canvas surface of " + width + " x " + height + " pixels takes "
                    + byteSize() + " bytes; the buffer has " + buffer.remaining() + " remaining");
        }
    }

    /** Refuses a size the device cannot hold; this surface's context is current. */
    static void checkDevice(int width, int height) {
        int largest = Math.min(Gl.glGetInteger(GL_MAX_TEXTURE_SIZE), Gl.glGetInteger(GL_MAX_RENDERBUFFER_SIZE));
        if (width > largest || height > largest) {
            throw new IllegalArgumentException("a canvas surface of " + width + " x " + height
                    + " pixels exceeds this device's " + largest + "-pixel limit");
        }
    }

    private static void checkSize(int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("a canvas surface needs a size above 0: " + width + " x " + height);
        }
        if ((long) width * height * 4 > Integer.MAX_VALUE - 8) {
            throw new IllegalArgumentException("a canvas surface of " + width + " x " + height
                    + " pixels does not fit in one buffer of RGBA bytes");
        }
    }
}
