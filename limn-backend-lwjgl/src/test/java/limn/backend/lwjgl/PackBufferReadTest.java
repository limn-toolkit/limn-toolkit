package limn.backend.lwjgl;

import limn.backend.Platform;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where a framebuffer is read through a pack buffer: only where it was measured to be the faster read. */
class PackBufferReadTest {

    @Test
    void aPictureDrawnOffScreenReadsThroughAPackBufferOnAnglesContextsOnBothSystems() {
        assertTrue(PackBufferRead.pictureWantedOn(true, Platform.Os.MACOS), "ANGLE over Metal");
        assertTrue(PackBufferRead.pictureWantedOn(true, Platform.Os.WINDOWS), "ANGLE over Direct3D 11");
    }

    /** Over Direct3D 11 the runs did not agree that the buffer bought a surface anything. */
    @Test
    void aSurfaceReadsThroughAPackBufferOverMetalAlone() {
        assertTrue(PackBufferRead.surfaceWantedOn(true, Platform.Os.MACOS), "ANGLE over Metal");
        assertFalse(PackBufferRead.surfaceWantedOn(true, Platform.Os.WINDOWS), "ANGLE over Direct3D 11");
    }

    @Test
    void aSystemsOwnOpenGlReadsDirectlyEverywhere() {
        for (Platform.Os os : Platform.Os.values()) {
            assertFalse(PackBufferRead.pictureWantedOn(false, os), "a picture on desktop OpenGL on " + os);
            assertFalse(PackBufferRead.surfaceWantedOn(false, os), "a surface on desktop OpenGL on " + os);
        }
    }

    /** No ANGLE is made there, and nothing was measured: were one made, it would read as before. */
    @Test
    void whereNothingWasMeasuredTheReadStaysTheDirectOne() {
        assertFalse(PackBufferRead.pictureWantedOn(true, Platform.Os.LINUX));
        assertFalse(PackBufferRead.surfaceWantedOn(true, Platform.Os.LINUX));
    }
}
