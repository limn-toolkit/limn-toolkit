package limn.backend.lwjgl;

import limn.graphics.Canvas;
import limn.graphics.Color;
import limn.graphics.Image;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.function.Consumer;

import static org.lwjgl.opengl.GL33C.GL_COLOR_ATTACHMENT0;
import static org.lwjgl.opengl.GL33C.GL_DEPTH24_STENCIL8;
import static org.lwjgl.opengl.GL33C.GL_DEPTH_STENCIL_ATTACHMENT;
import static org.lwjgl.opengl.GL33C.GL_FRAMEBUFFER;
import static org.lwjgl.opengl.GL33C.GL_FRAMEBUFFER_COMPLETE;
import static org.lwjgl.opengl.GL33C.GL_MAX_RENDERBUFFER_SIZE;
import static org.lwjgl.opengl.GL33C.GL_MAX_TEXTURE_SIZE;
import static org.lwjgl.opengl.GL33C.GL_NEAREST;
import static org.lwjgl.opengl.GL33C.GL_PACK_ALIGNMENT;
import static org.lwjgl.opengl.GL33C.GL_RENDERBUFFER;
import static org.lwjgl.opengl.GL33C.GL_RGBA;
import static org.lwjgl.opengl.GL33C.GL_RGBA8;
import static org.lwjgl.opengl.GL33C.GL_TEXTURE0;
import static org.lwjgl.opengl.GL33C.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL33C.GL_TEXTURE_MAG_FILTER;
import static org.lwjgl.opengl.GL33C.GL_TEXTURE_MIN_FILTER;
import static org.lwjgl.opengl.GL33C.GL_UNSIGNED_BYTE;

/**
 * A picture drawn off any window, with a canvas of its own in the context current now, so that a
 * window's canvas, its layers and its atlas are left as they were: what the backend's
 * {@link limn.backend.spi.OffscreenPainter} draws with. Inside a frame the frame's canvas draws what
 * it queued first, and afterwards finds its framebuffer, its viewport and itself as the current
 * canvas again; each of its draws sets the rest of the state it draws under.
 */
final class GlOffscreen {

    private GlOffscreen() {
    }

    /**
     * Draws {@code painter} into a transparent framebuffer {@code width} by {@code height} pixels,
     * on a canvas of {@code scale} pixels to its unit, reads it back and answers it with straight
     * alpha, top-down; null when the device refuses the size.
     */
    static @Nullable Image paint(FontStore fonts, int width, int height, float scale, Consumer<Canvas> painter) {
        GlCanvas once = new GlCanvas(fonts);
        try {
            return paint(once, width, height, scale, painter);
        } finally {
            once.dispose();
        }
    }

    /**
     * Inside a frame, in the frame's own context with its canvas's {@linkplain GlCanvas#offscreen()
     * offscreen canvas}; outside one, with a canvas made for the call in the context current now.
     */
    static @Nullable Image paintHere(FontStore fonts, int width, int height, float scale, Consumer<Canvas> painter) {
        GlCanvas frame = GlCanvas.current();
        return frame != null ? paint(frame.offscreen(), width, height, scale, painter)
                : paint(fonts, width, height, scale, painter);
    }

    /**
     * {@link #paint(FontStore, int, int, float, Consumer)} with {@code canvas}, a canvas of this
     * context kept for it ({@link GlCanvas#offscreen()}), which is left as it is for the next.
     */
    static @Nullable Image paint(GlCanvas canvas, int width, int height, float scale, Consumer<Canvas> painter) {
        if (width <= 0 || height <= 0 || !(scale > 0)) {
            return null;
        }
        GlCanvas outer = GlCanvas.current();
        if (outer != null) {
            outer.flushForOffscreen(); // what the frame queued is drawn into its own target first
        }
        int drawFbo = Gl.glGetInteger(org.lwjgl.opengl.GL33C.GL_DRAW_FRAMEBUFFER_BINDING);
        int readFbo = Gl.glGetInteger(org.lwjgl.opengl.GL33C.GL_READ_FRAMEBUFFER_BINDING);
        int[] viewport = new int[4];
        Gl.glGetIntegerv(org.lwjgl.opengl.GL33C.GL_VIEWPORT, viewport);
        try {
            return draw(canvas, width, height, scale, painter);
        } finally {
            Gl.glBindFramebuffer(org.lwjgl.opengl.GL33C.GL_DRAW_FRAMEBUFFER, drawFbo);
            Gl.glBindFramebuffer(org.lwjgl.opengl.GL33C.GL_READ_FRAMEBUFFER, readFbo);
            Gl.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            GlCanvas.resumeCurrent(outer);
        }
    }

    private static @Nullable Image draw(GlCanvas canvas, int width, int height, float scale,
                                        Consumer<Canvas> painter) {
        Target target = canvas.offscreenTarget;
        if (target == null || target.width != width || target.height != height) {
            target = Target.make(width, height);
            if (target == null) {
                return null;
            }
        }
        long sizeKey = (long) width << 32 | height;
        // A large picture is kept once its size comes again: a picture drawn once at that size
        // pays nothing to hold, and one drawn every frame (a server's, or another process's frame
        // drawn this way) stops making and deleting a framebuffer each time, which at 3840 x 2160
        // was a third of an empty picture's time on a Mac (2026-12-11).
        boolean keep = keptPixels > 0 && ((long) width * height <= keptPixels || canvas.lastOffscreenSize == sizeKey);
        canvas.lastOffscreenSize = sizeKey;
        if (keep && target != canvas.offscreenTarget) {
            if (canvas.offscreenTarget != null) {
                canvas.offscreenTarget.delete();
            }
            canvas.offscreenTarget = target;
        }
        ByteBuffer pixels = null;
        try {
            Gl.glBindFramebuffer(GL_FRAMEBUFFER, target.framebuffer);
            Gl.glViewport(0, 0, width, height);
            canvas.beginFrame(width, height, scale);
            canvas.clear(Color.TRANSPARENT); // colour and stencil: a target kept from the last picture
            try {
                painter.accept(canvas);
            } finally {
                canvas.endFrame();
            }
            Gl.glPixelStorei(GL_PACK_ALIGNMENT, 1);
            // Where that is the faster read, through the target's pack buffer, converted straight
            // out of its mapping; elsewhere, or when the device refuses, into memory of this call.
            byte[] rgba = PackBufferRead.pictureWanted() ? target.readThroughPackBuffer() : null;
            if (rgba == null) {
                pixels = MemoryUtil.memAlloc(width * height * 4);
                Gl.glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
                rgba = straightTopDown(pixels, width, height);
            }
            return new Image(width, height, rgba);
        } finally {
            if (pixels != null) {
                MemoryUtil.memFree(pixels);
            }
            if (!keep) {
                target.delete();
                if (canvas.offscreenTarget == target) {
                    canvas.offscreenTarget = null;
                }
            }
        }
    }

    /**
     * {@code UNPREMULTIPLY[a << 8 | c]}: the straight value of premultiplied channel {@code c} under
     * alpha {@code a}, {@code min(255, round(c * 255 / a))}, rounded as the division it replaces
     * rounded. 64 KiB, made once: a table read where every translucent channel paid a division.
     */
    private static final byte[] UNPREMULTIPLY = new byte[256 * 256];

    static {
        for (int a = 1; a < 256; a++) {
            for (int c = 0; c < 256; c++) {
                UNPREMULTIPLY[a << 8 | c] = (byte) Math.min(255, (c * 255 + a / 2) / a);
            }
        }
    }

    /**
     * Pixels read bottom-up and premultiplied as an image's: top-down with straight alpha. Each row
     * is moved whole, which is most of a picture since most pixels are opaque or clear and the same
     * either way; only the rest are put back to straight alpha, by table. A clear pixel's colour is
     * zeroed, whatever a blend rule left in it.
     */
    static byte[] straightTopDown(ByteBuffer read, int width, int height) {
        byte[] rgba = new byte[width * height * 4];
        int row = width * 4;
        for (int y = 0; y < height; y++) {
            int to = y * row;
            read.get((height - 1 - y) * row, rgba, to, row);
            for (int i = to, end = to + row; i < end; i += 4) {
                int a = rgba[i + 3] & 0xff;
                if (a == 255) {
                    continue;
                }
                if (a == 0) {
                    rgba[i] = 0;
                    rgba[i + 1] = 0;
                    rgba[i + 2] = 0;
                    continue;
                }
                int table = a << 8;
                rgba[i] = UNPREMULTIPLY[table | rgba[i] & 0xff];
                rgba[i + 1] = UNPREMULTIPLY[table | rgba[i + 1] & 0xff];
                rgba[i + 2] = UNPREMULTIPLY[table | rgba[i + 2] & 0xff];
            }
        }
        return rgba;
    }

    /**
     * {@code -Dlimn.backend.keptPicturePixels=<pixels>}: the largest picture, as its width times its
     * height in pixels, whose framebuffer a canvas keeps for the next picture of the same size;
     * 4194304 (2048 x 2048) by default, 0 to keep none. Making a texture, a framebuffer and a depth
     * and stencil buffer for every picture cost a third of a 512-pixel picture's time on a GPU, and
     * a server draws the same size again and again; a kept one holds 8 bytes a pixel, 32 MB at the
     * default's largest (12 and 48 MB where pictures are read through a pack buffer, {@link
     * PackBufferRead}), until a picture of another size replaces it or the backend stops. A
     * picture larger than this has its framebuffer made and let go of, unless the picture before it
     * on the same canvas had its size: then that one is kept as well, since it is being drawn again
     * and again (66 MB at 3840 x 2160).
     */
    static final String KEPT_PROPERTY = "limn.backend.keptPicturePixels";
    /** Read from {@link #KEPT_PROPERTY} once; tests set it. */
    static long keptPixels = keptPixels();

    private static long keptPixels() {
        String value = System.getProperty(KEPT_PROPERTY);
        if (value == null || value.isBlank()) {
            return 2048L * 2048;
        }
        try {
            return Math.max(0, Long.parseLong(value.trim()));
        } catch (NumberFormatException notANumber) {
            return 2048L * 2048;
        }
    }

    /**
     * A picture's framebuffer: its colour texture and its depth and stencil buffer, of one size,
     * and the pack buffer it is read through where that is the faster read, made by the first such
     * read.
     */
    static final class Target {
        final int width;
        final int height;
        final int texture;
        final int framebuffer;
        final int depthStencil;
        private int packBuffer;
        /** The device refused the pack buffer or its mapping once: this target is read directly. */
        private boolean packBufferRefused;

        private Target(int width, int height, int texture, int framebuffer, int depthStencil) {
            this.width = width;
            this.height = height;
            this.texture = texture;
            this.framebuffer = framebuffer;
            this.depthStencil = depthStencil;
        }

        /** @return the target, or null when the device refuses the size */
        static @Nullable Target make(int width, int height) {
            int largest = Math.min(Gl.glGetInteger(GL_MAX_TEXTURE_SIZE), Gl.glGetInteger(GL_MAX_RENDERBUFFER_SIZE));
            if (width > largest || height > largest) {
                return null;
            }
            int texture = Gl.glGenTextures();
            int framebuffer = Gl.glGenFramebuffers();
            int depthStencil = Gl.glGenRenderbuffers();
            Target made = new Target(width, height, texture, framebuffer, depthStencil);
            Gl.glActiveTexture(GL_TEXTURE0);
            Gl.glBindTexture(GL_TEXTURE_2D, texture);
            Gl.glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, (ByteBuffer) null);
            Gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            Gl.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            Gl.glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            Gl.glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
            Gl.glBindRenderbuffer(GL_RENDERBUFFER, depthStencil);
            Gl.glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH24_STENCIL8, width, height);
            Gl.glBindRenderbuffer(GL_RENDERBUFFER, 0);
            Gl.glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, depthStencil);
            if (Gl.glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                made.delete();
                return null;
            }
            return made;
        }

        /**
         * This target, bound for reading, read through its pack buffer and put to straight alpha,
         * top-down, out of the buffer's mapping with no copy between; null when the device
         * refuses, and then on every later read of this target.
         */
        byte @Nullable [] readThroughPackBuffer() {
            if (packBufferRefused) {
                return null;
            }
            int bytes = width * height * 4;
            boolean made = packBuffer == 0;
            if (made) {
                packBuffer = Gl.glGenBuffers();
            }
            long mapped = 0;
            byte[] rgba = null;
            boolean whole = false;
            try {
                mapped = PackBufferRead.begin(packBuffer, made ? bytes : 0, 0, 0, width, height);
                if (mapped != 0) {
                    rgba = straightTopDown(MemoryUtil.memByteBuffer(mapped, bytes), width, height);
                }
            } finally {
                whole = PackBufferRead.end(mapped);
            }
            if (!whole) {
                Gl.glDeleteBuffers(packBuffer);
                packBuffer = 0;
                packBufferRefused = true;
                return null;
            }
            return rgba;
        }

        void delete() {
            Gl.glDeleteFramebuffers(framebuffer);
            Gl.glDeleteTextures(texture);
            Gl.glDeleteRenderbuffers(depthStencil);
            if (packBuffer != 0) {
                Gl.glDeleteBuffers(packBuffer);
                packBuffer = 0;
            }
        }
    }
}
