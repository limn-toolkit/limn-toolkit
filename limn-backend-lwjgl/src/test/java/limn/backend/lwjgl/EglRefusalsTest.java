package limn.backend.lwjgl;

import org.junit.jupiter.api.Test;
import org.lwjgl.egl.EGL10;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which refusals of EGL for a window's context reach the log: the first, one with another error
 * than the last, and the first after the call went through again, so that a context refused at
 * every frame leaves one line and not one a frame. A lost context is left to the watch that makes
 * it again.
 */
class EglRefusalsTest {

    private static final int EGL_CONTEXT_LOST = 0x300E;

    @Test
    void aRefusalRepeatedAtEveryFrameIsSaidOnce() {
        EglContext.Refusals refusals = new EglContext.Refusals();
        assertTrue(refusals.worthSaying(EGL10.EGL_BAD_ACCESS), "the first");
        assertFalse(refusals.worthSaying(EGL10.EGL_BAD_ACCESS), "the same at the next frame");
        assertFalse(refusals.worthSaying(EGL10.EGL_BAD_ACCESS));
    }

    @Test
    void anotherErrorIsSaidAndSoIsTheFirstRefusalAfterTheCallWentThrough() {
        EglContext.Refusals refusals = new EglContext.Refusals();
        assertTrue(refusals.worthSaying(EGL10.EGL_BAD_ACCESS));
        assertTrue(refusals.worthSaying(EGL10.EGL_BAD_SURFACE), "another reason");
        assertFalse(refusals.worthSaying(EGL10.EGL_BAD_SURFACE));
        refusals.wentThrough();
        assertTrue(refusals.worthSaying(EGL10.EGL_BAD_SURFACE), "refused again after working");
    }

    @Test
    void aLostContextIsLeftToTheWatchThatMakesItAgain() {
        EglContext.Refusals refusals = new EglContext.Refusals();
        assertFalse(refusals.worthSaying(EGL_CONTEXT_LOST));
        assertFalse(refusals.worthSaying(EGL_CONTEXT_LOST));
        assertTrue(refusals.worthSaying(EGL10.EGL_BAD_ACCESS), "a refusal of another kind is said");
    }
}
