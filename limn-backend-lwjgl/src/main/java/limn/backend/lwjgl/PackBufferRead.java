package limn.backend.lwjgl;

import limn.backend.Platform;

import static org.lwjgl.opengl.GL33C.GL_MAP_READ_BIT;
import static org.lwjgl.opengl.GL33C.GL_PIXEL_PACK_BUFFER;
import static org.lwjgl.opengl.GL33C.GL_RGBA;
import static org.lwjgl.opengl.GL33C.GL_STREAM_READ;
import static org.lwjgl.opengl.GL33C.GL_UNSIGNED_BYTE;

/**
 * A framebuffer read into the processor's memory by way of a pack buffer: {@code glReadPixels}
 * into the buffer, the buffer mapped, its bytes taken from the mapping. As synchronous as a read
 * into the caller's memory, because the mapping waits until the device has written the buffer.
 *
 * <p>Where, and why only there: on ANGLE over Metal a read into the caller's memory took 10 ms at
 * 1920 x 1080 and 35 ms at 3840 x 2160, and this one 0.5 ms and 1.7 ms (an Apple M5 Max,
 * 2026-12-12). On that Mac's own OpenGL the two were within a millisecond of each other, and on
 * Linux, on Windows and on ANGLE over Direct3D 11 this one is unmeasured, so everywhere but ANGLE
 * on macOS the read stays the direct one.
 *
 * <p>The buffer is its user's ({@link GlCanvasSurface}, {@link GlOffscreen.Target}), four bytes a
 * pixel kept beside the framebuffer it reads, and so is what to do when the device refuses.
 */
final class PackBufferRead {

    /** Null leaves it to the device; a test sets it to take either read on the device it has. */
    static Boolean forced;

    private PackBufferRead() {
    }

    /** Whether a read here goes through a pack buffer. */
    static boolean wanted() {
        Boolean asked = forced;
        return asked != null ? asked
                : Gl.api() == GlesGl.INSTANCE && Platform.current().os() == Platform.Os.MACOS;
    }

    /**
     * Reads {@code width} by {@code height} pixels of the framebuffer bound for reading, from
     * {@code x}, {@code y} counted from its bottom left corner, into the start of {@code buffer},
     * as RGBA bytes with the pack alignment already set, and maps it. The buffer's store is made
     * first when {@code storeBytes} is above 0, and holds at least what is read. Answers the
     * mapping's address, or 0 when the device refuses; either way {@link #end} follows, in a
     * {@code finally}.
     */
    static long begin(int buffer, long storeBytes, int x, int y, int width, int height) {
        Gl.glBindBuffer(GL_PIXEL_PACK_BUFFER, buffer);
        if (storeBytes > 0) {
            Gl.glBufferData(GL_PIXEL_PACK_BUFFER, storeBytes, GL_STREAM_READ);
        }
        Gl.glReadPixels(x, y, width, height, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
        return Gl.nglMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, (long) width * height * 4, GL_MAP_READ_BIT);
    }

    /**
     * Unmaps and unbinds what {@link #begin} mapped and left bound. False when there was no
     * mapping or the device lost the buffer's contents while it was mapped: what was taken from it
     * is not to be trusted, and the errors the refusal left are taken here so that no later check
     * finds them.
     */
    static boolean end(long mapped) {
        boolean whole = false;
        try {
            whole = mapped != 0 && Gl.glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
        } finally {
            // Bound, it would turn the pointer of every other read of this context into an offset.
            Gl.glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        }
        if (!whole) {
            for (int i = 0; i < 16 && Gl.glGetError() != 0; i++) {
                // each one read is one forgotten
            }
        }
        return whole;
    }
}
