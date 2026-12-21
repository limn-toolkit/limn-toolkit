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
 * <p>Where, and why only there: where it was measured to be the faster read, which is on ANGLE's
 * contexts and not for both readers on both systems. Over Metal a read into the caller's memory
 * took 10 ms at 1920 x 1080 and 35 ms at 3840 x 2160, and this one 0.5 ms and 1.7 ms (an Apple M5
 * Max, 2026-12-12), so there a surface and a picture drawn off screen both read this way. Over
 * Direct3D 11 a picture drawn off screen and read took 3.0 ms and 20 to 22 ms the direct way and
 * 2.4 ms and 8.4 ms this way, five runs agreeing. A surface painted and read was never slower this
 * way and in some runs a millisecond or so faster, in others not at all: 1.1 to 2.8 ms against 1.1
 * to 1.8 ms, and 3.8 to 6.8 ms against 3.9 to 6.0 ms. So there a picture reads this way and a
 * surface directly, which spares it four bytes a pixel for a gain the runs do not agree on (a
 * Windows 11 guest of that Mac, on the virtual machine's display adapter, 2026-12-21; no Windows
 * machine with a graphics card of its own has been measured).
 *
 * <p>A system's own OpenGL reads directly. On that Mac's the two were within a millisecond of each
 * other, and on that Windows guest's this one was the slower, 4.4 to 5.3 ms against 3.1 ms and 16
 * to 20 ms against 12 ms. On Linux it is unmeasured.
 *
 * <p>The buffer is its user's ({@link GlCanvasSurface}, {@link GlOffscreen.Target}), four bytes a
 * pixel kept beside the framebuffer it reads, and so is what to do when the device refuses.
 */
final class PackBufferRead {

    /** Null leaves it to the device; a test sets it to take either read on the device it has. */
    static Boolean forced;

    private PackBufferRead() {
    }

    /** Whether a surface's read here goes through a pack buffer. */
    static boolean surfaceWanted() {
        Boolean asked = forced;
        return asked != null ? asked : surfaceWantedOn(Gl.api() == GlesGl.INSTANCE, Platform.current().os());
    }

    /** Whether the read of a picture drawn off screen here goes through a pack buffer. */
    static boolean pictureWanted() {
        Boolean asked = forced;
        return asked != null ? asked : pictureWantedOn(Gl.api() == GlesGl.INSTANCE, Platform.current().os());
    }

    /**
     * The rule for a surface alone.
     *
     * @param angle whether the context is ANGLE's, which is the only OpenGL ES this backend makes
     * @param os    the system it runs on
     */
    static boolean surfaceWantedOn(boolean angle, Platform.Os os) {
        return angle && os == Platform.Os.MACOS;
    }

    /**
     * The rule for a picture drawn off screen alone.
     *
     * @param angle whether the context is ANGLE's, which is the only OpenGL ES this backend makes
     * @param os    the system it runs on
     */
    static boolean pictureWantedOn(boolean angle, Platform.Os os) {
        return angle && (os == Platform.Os.MACOS || os == Platform.Os.WINDOWS);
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
