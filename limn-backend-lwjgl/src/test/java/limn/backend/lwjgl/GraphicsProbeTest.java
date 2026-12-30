package limn.backend.lwjgl;

import limn.backend.GraphicsInfo;
import limn.backend.Platform;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.glfw.GLFW.GLFW_API_UNAVAILABLE;
import static org.lwjgl.glfw.GLFW.GLFW_FORMAT_UNAVAILABLE;
import static org.lwjgl.glfw.GLFW.GLFW_OUT_OF_MEMORY;
import static org.lwjgl.glfw.GLFW.GLFW_PLATFORM_ERROR;
import static org.lwjgl.glfw.GLFW.GLFW_VERSION_UNAVAILABLE;

/**
 * The report is only worth printing if it is populated: a probe that asks the
 * wrong enum, or runs without the context current, returns blanks and zeroes
 * that read like a real answer. These pin the shape against a live context.
 *
 * <p>Deliberately no assertion that a capability gate is <em>present</em>. Their
 * absence is what the report exists to reveal, so a machine missing one must
 * still build green.
 */
class GraphicsProbeTest {

    @Test
    void reportsTheContextItIsGiven() {
        HeadlessGl.assumeWindow();
        GraphicsInfo info = GraphicsProbe.read(HeadlessGl.window(), HeadlessGl.createdVia());

        assertNull(info.failure(), "a live context is not a failure");
        assertTrue(info.available());
        assertFalse(info.vendor().isBlank(), "vendor");
        assertFalse(info.renderer().isBlank(), "renderer");
        assertFalse(info.version().isBlank(), "version");
        assertFalse(info.shadingLanguage().isBlank(), "shading language");
        assertTrue(info.maxSamples() >= 1, "a context accepts at least one sample per pixel");
        assertFalse(info.extensions().isEmpty(), "no GL 3.3 context advertises zero extensions");
    }

    /**
     * The window is created with the same hints {@code LwjglWindow} uses, and
     * what comes back is the context that was <em>granted</em>, not the one that
     * was asked for: a driver may hand out more than 3.3, and macOS does. That
     * difference is the reason the report reads the window back instead of
     * restating the hints.
     */
    @Test
    void namesTheGrantedProfileAndNotTheRequestedOne() {
        HeadlessGl.assumeWindow();
        GraphicsInfo info = GraphicsProbe.read(HeadlessGl.window(), HeadlessGl.createdVia());

        if (HeadlessGl.isEs()) {
            // ANGLE's context (ADR 003): ES has no profiles, and 3.0 is the floor asked for.
            assertTrue(info.api().startsWith("OpenGL ES 3."), "client API: " + info.api());
            assertTrue(((org.lwjgl.opengles.GLESCapabilities) HeadlessGl.capabilities()).GLES30,
                    "the ES path's floor is 3.0");
        } else {
            assertTrue(info.api().startsWith("OpenGL "), "client API: " + info.api());
            assertTrue(info.api().endsWith(" core"), "profile: " + info.api());
            assertTrue(((org.lwjgl.opengl.GLCapabilities) HeadlessGl.capabilities()).OpenGL33,
                    "the toolkit's floor is GL 3.3");
        }
        assertFalse(info.contextApi().isBlank(), "context creation API");
        assertNotEquals("unknown", info.windowPlatform(), "window platform");
    }

    /**
     * A context the backend made itself, on a window GLFW made with no context, is described by the
     * context and by how the backend made it: GLFW's attributes for such a window are all zero, and
     * reading them reported "OpenGL, from a context GLFW did not create" made by "the application's
     * own" on every machine, ANGLE's included, which the ANGLE workflow's check for "ANGLE on
     * Direct3D 11" then failed on.
     */
    @Test
    void describesAContextTheBackendMadeFromTheContextAndHowItWasMade() {
        HeadlessGl.assumeWindow();
        GraphicsInfo info = GraphicsProbe.read(HeadlessGl.window(), "EGL, ANGLE on Direct3D 11 (fallback)");

        assertEquals("EGL, ANGLE on Direct3D 11 (fallback)", info.contextApi());
        if (HeadlessGl.isEs()) {
            assertTrue(info.api().startsWith("OpenGL ES 3."), "client API: " + info.api());
        } else {
            assertTrue(info.api().matches("OpenGL [34]\\.\\d+ core"), "client API: " + info.api());
        }
    }

    /**
     * The backend installs a GLFW error callback, and the window-creation failure
     * message reads the error back with {@code glfwGetError} afterwards. If a
     * callback consumed the error, that message would degrade to "no error
     * reported" on exactly the machines it exists to diagnose.
     */
    @Test
    void anInstalledErrorCallbackDoesNotSwallowTheError() {
        HeadlessGl.assumeWindow();
        org.lwjgl.glfw.GLFWErrorCallback silent =
                org.lwjgl.glfw.GLFWErrorCallback.create((code, description) -> {
                });
        // glfwSetErrorCallback, and not silent.set(): that one answers the callback it was called
        // on, so "previous" was this test's own, put back in the finally and then freed.
        org.lwjgl.glfw.GLFWErrorCallback previous = org.lwjgl.glfw.GLFW.glfwSetErrorCallback(silent);
        try {
            GraphicsProbe.lastError(); // clear anything an earlier test left behind
            org.lwjgl.glfw.GLFW.glfwDefaultWindowHints();
            org.lwjgl.glfw.GLFW.glfwWindowHint(org.lwjgl.glfw.GLFW.GLFW_VISIBLE,
                    org.lwjgl.glfw.GLFW.GLFW_FALSE);
            // No driver grants OpenGL 9.9: a request nothing can satisfy, which is
            // the shape of the failure on a machine with no usable GL.
            org.lwjgl.glfw.GLFW.glfwWindowHint(org.lwjgl.glfw.GLFW.GLFW_CONTEXT_VERSION_MAJOR, 9);
            org.lwjgl.glfw.GLFW.glfwWindowHint(org.lwjgl.glfw.GLFW.GLFW_CONTEXT_VERSION_MINOR, 9);
            long doomed = org.lwjgl.glfw.GLFW.glfwCreateWindow(16, 16, "unsatisfiable", 0L, 0L);
            assertEquals(0L, doomed, "GL 9.9 must not be granted");

            assertNotEquals("no error reported", GraphicsProbe.lastError(),
                    "glfwGetError must still carry the reason with a callback installed");
        } finally {
            org.lwjgl.glfw.GLFW.glfwDefaultWindowHints();
            // Put back whatever was there, and nothing where nothing was. The callback of this
            // test, left installed and then freed, was called by the next error of any test in the
            // process: on Linux that was a NullPointerException out of the native call that raised
            // the error, in a test far from this one, and on macOS it ended the process.
            org.lwjgl.glfw.GLFW.glfwSetErrorCallback(previous);
            silent.free();
        }
        // And an error after it finds what it found before it: the same request again, which
        // calls whatever callback the library holds.
        org.lwjgl.glfw.GLFW.glfwWindowHint(org.lwjgl.glfw.GLFW.GLFW_VISIBLE,
                org.lwjgl.glfw.GLFW.GLFW_FALSE);
        org.lwjgl.glfw.GLFW.glfwWindowHint(org.lwjgl.glfw.GLFW.GLFW_CONTEXT_VERSION_MAJOR, 9);
        org.lwjgl.glfw.GLFW.glfwWindowHint(org.lwjgl.glfw.GLFW.GLFW_CONTEXT_VERSION_MINOR, 9);
        try {
            assertEquals(0L, org.lwjgl.glfw.GLFW.glfwCreateWindow(16, 16, "unsatisfiable", 0L, 0L),
                    "an error after this test reaches a callback that is still there, or none");
        } finally {
            org.lwjgl.glfw.GLFW.glfwDefaultWindowHints();
            GraphicsProbe.lastError(); // and leaves no error behind for the next test to read
        }
    }

    @Test
    void aReportWithoutAContextCarriesOnlyWhatIsKnowableWithoutOne() {
        GraphicsInfo info = GraphicsInfo.unavailable("Wayland", "3.4.0", "no driver");

        assertFalse(info.available());
        assertEquals("Wayland", info.windowPlatform());
        assertEquals("", info.renderer());
        assertEquals(0, info.maxSamples());
        assertTrue(info.extensions().isEmpty());
    }

    /**
     * A Windows machine with no OpenGL 3.3 driver is told where one comes from, whichever of the
     * three refusals GLFW's WGL path raises for it; the Compatibility Pack is named by both of the
     * identifiers a person can install it with.
     */
    @Test
    void aWindowsContextRefusalNamesTheDriverAndTheCompatibilityPack() {
        for (int code : new int[] {GLFW_API_UNAVAILABLE, GLFW_VERSION_UNAVAILABLE, GLFW_FORMAT_UNAVAILABLE}) {
            String advice = GraphicsProbe.contextAdvice(Platform.Os.WINDOWS, code);
            assertTrue(advice.startsWith("; this Windows machine has no OpenGL 3.3 driver"), advice);
            assertTrue(advice.contains(GraphicsProbe.COMPATIBILITY_PACK_STORE_ID), advice);
            assertTrue(advice.contains("winget install " + GraphicsProbe.COMPATIBILITY_PACK_WINGET_ID), advice);
        }
    }

    /**
     * Nothing is advised where the advice would be wrong: another kind of failure on Windows, or a
     * refusal anywhere else, where the Compatibility Pack does not exist and the fixes differ.
     */
    @Test
    void noAdviceForOtherFailuresOrOtherPlatforms() {
        assertEquals("", GraphicsProbe.contextAdvice(Platform.Os.WINDOWS, GLFW_PLATFORM_ERROR));
        assertEquals("", GraphicsProbe.contextAdvice(Platform.Os.WINDOWS, GLFW_OUT_OF_MEMORY));
        for (Platform.Os os : Platform.Os.values()) {
            if (os != Platform.Os.WINDOWS) {
                assertEquals("", GraphicsProbe.contextAdvice(os, GLFW_VERSION_UNAVAILABLE), os.name());
            }
        }
    }

    @Test
    void aRendererOnTheCpuIsToldApartFromAGpuByItsName() {
        // Verbatim GL_RENDERER strings: what the canvas decides its draw path by.
        for (String software : new String[] {"Apple Software Renderer",
                "llvmpipe (LLVM 17.0.6, 256 bits)", "softpipe", "Mesa X11 swrast",
                "GDI Generic", "D3D12 (Microsoft Basic Render Driver)"}) {
            assertTrue(GraphicsProbe.isSoftwareRenderer(software), software);
        }
        for (String gpu : new String[] {"Apple M5 Max", "NVIDIA GeForce RTX 4070/PCIe/SSE2",
                "AMD Radeon RX 7800 XT (radeonsi, navi32, LLVM 17.0.6, DRM 3.54)",
                "Mesa Intel(R) UHD Graphics 620 (KBL GT2)", "D3D12 (Intel(R) Iris(R) Xe Graphics)", ""}) {
            assertFalse(GraphicsProbe.isSoftwareRenderer(gpu), gpu);
        }
        assertFalse(GraphicsProbe.isSoftwareRenderer(null), "no answer");
    }
}
