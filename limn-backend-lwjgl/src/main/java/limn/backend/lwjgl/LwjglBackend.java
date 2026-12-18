package limn.backend.lwjgl;

import limn.backend.Backend;
import limn.backend.CrashPhase;
import limn.backend.Crashes;
import limn.backend.Cursor;
import limn.backend.LoopEnd;
import limn.backend.LoopLifetime;
import limn.backend.spi.ModalStack;
import limn.backend.NativeWindow;
import limn.backend.Platform;
import limn.backend.lwjgl.internal.ObjC;
import limn.backend.QuitHandler;
import limn.backend.WindowConfig;
import limn.backend.internal.Ending;
import limn.concurrent.Ui;
import limn.concurrent.UiRuntime;
import limn.internal.lang.Checks;
import limn.sound.AudioClip;
import limn.sound.Sounds;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFWErrorCallback;

import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.glfw.GLFW.GLFW_ANY_PLATFORM;
import static org.lwjgl.glfw.GLFW.GLFW_PLATFORM;
import static org.lwjgl.glfw.GLFW.GLFW_PLATFORM_WAYLAND;
import static org.lwjgl.glfw.GLFW.GLFW_PLATFORM_X11;
import static org.lwjgl.glfw.GLFW.GLFW_ARROW_CURSOR;
import static org.lwjgl.glfw.GLFW.GLFW_CROSSHAIR_CURSOR;
import static org.lwjgl.glfw.GLFW.GLFW_IBEAM_CURSOR;
import static org.lwjgl.glfw.GLFW.GLFW_NOT_ALLOWED_CURSOR;
import static org.lwjgl.glfw.GLFW.GLFW_POINTING_HAND_CURSOR;
import static org.lwjgl.glfw.GLFW.GLFW_RESIZE_ALL_CURSOR;
import static org.lwjgl.glfw.GLFW.GLFW_RESIZE_EW_CURSOR;
import static org.lwjgl.glfw.GLFW.GLFW_RESIZE_NESW_CURSOR;
import static org.lwjgl.glfw.GLFW.GLFW_RESIZE_NS_CURSOR;
import static org.lwjgl.glfw.GLFW.GLFW_RESIZE_NWSE_CURSOR;
import static org.lwjgl.glfw.GLFW.glfwCreateStandardCursor;
import static org.lwjgl.glfw.GLFW.glfwDestroyCursor;
import static org.lwjgl.glfw.GLFW.glfwGetMonitors;
import static org.lwjgl.glfw.GLFW.glfwGetPlatform;
import static org.lwjgl.glfw.GLFW.glfwGetPrimaryMonitor;
import static org.lwjgl.glfw.GLFW.glfwGetVersionString;
import static org.lwjgl.glfw.GLFW.glfwInit;
import static org.lwjgl.glfw.GLFW.glfwInitHint;
import static org.lwjgl.glfw.GLFW.glfwPlatformSupported;
import static org.lwjgl.glfw.GLFW.glfwPollEvents;
import static org.lwjgl.glfw.GLFW.glfwPostEmptyEvent;
import static org.lwjgl.glfw.GLFW.glfwSetErrorCallback;
import static org.lwjgl.glfw.GLFW.glfwTerminate;
import static org.lwjgl.glfw.GLFW.glfwWaitEvents;
import static org.lwjgl.glfw.GLFW.glfwWaitEventsTimeout;
import static org.lwjgl.system.MemoryUtil.NULL;
import limn.backend.spi.WindowPeer;
import limn.backend.spi.TrayHost;
import limn.backend.spi.TrayPeer;
import limn.backend.spi.TrayState;
import limn.backend.lwjgl.a11y.linux.StatusNotifierTray;
import limn.backend.spi.BackendPeer;

/**
 * GLFW + OpenGL 3.3 core implementation of {@link Backend}.
 *
 * <p>Must be constructed on the process main thread (on macOS the JVM needs
 * {@code -XstartOnFirstThread}); that thread becomes the Limn UI thread.
 * The event loop is event-driven: it sleeps in {@code glfwWaitEvents()} (or
 * {@code glfwWaitEventsTimeout()} when a delayed task is scheduled) and is
 * woken by native events or by {@code glfwPostEmptyEvent()} whenever another
 * thread posts through {@link Ui}.
 *
 * <p>Waking is not painting: the loop runs the tasks and then renders only the
 * windows something asked a frame of, so an application whose posted task
 * mutates a widget without invalidating it will not see the change.
 *
 * <p>On macOS a process runs as an agent, with no icon in the Dock, no menu bar of its own and
 * no window that comes in front of what the user is doing, when its package says so
 * ({@code LSUIElement}), and also when it is started with {@code -Dlimn.macos.agent=true} or
 * with the environment variable {@code LIMN_MACOS_AGENT} set to {@code 1} or {@code true}. The
 * last two are for runs whose windows nobody looks at, such as tests, and the variable is
 * inherited: an application started by a process that has it set starts as an agent too.
 */
public final class LwjglBackend implements BackendPeer {

    private static final System.Logger LOG = System.getLogger(LwjglBackend.class.getName());
    private static final double MAX_WAIT_SECONDS = 3600.0;

    private final UiRuntime uiRuntime;
    private final FontStore fontStore;
    private final FontOutlines glyphOutlines;
    private final limn.backend.spi.OffscreenPainter offscreenPainter = this::paintOffscreen;
    private limn.graphics.FontCatalog fontCatalog;
    private limn.graphics.FontLoader fontLoader;
    private final ShapingRuler textRuler;
    private final limn.graphics.ImageDecoder imageDecoder;
    private final limn.graphics.SvgRenderer svgRenderer = new LunaSvgRenderer();
    // Stateless router → the current window's per-context Gl3DContext (owned by its GlCanvas).
    private final LwjglGraphics3D graphics3d = new LwjglGraphics3D();
    // Same shape for video surfaces → the current window's GlVideoContext.
    private final LwjglVideoSurfaces videoSurfaces = new LwjglVideoSurfaces();
    private final limn.graphics.CanvasSurfaces.Provider canvasSurfaces = this::createCanvasSurface;
    private final ModalStack modalStack = new ModalStack();
    private final TinyFdDialogs fileDialogs = new TinyFdDialogs(this);
    private final OpenAlAudio audio = new OpenAlAudio();
    private final AudioFileDecoder audioDecoder = new AudioFileDecoder();
    // The blocked-click alert is just a synthesized tone played through the
    // shared audio engine, the same package applications use for rich sound.
    private final AudioClip blockedClickTone = AudioClip.tone(660f, 0.09f, 0.5f);
    // The GL entry points a window's context resolved, kept for the popups that follow it.
    private final GlCapabilitiesCache<Object> glCapabilities =
            new GlCapabilitiesCache<>(GlCapabilitiesCache.reusesByDefault(Platform.current().os(),
                    System.getProperty(GlCapabilitiesCache.PROPERTY)));
    private final List<LwjglWindow> windows = new ArrayList<>();
    /** Notices contexts lost with the device and makes them again. */
    private final ContextLossWatch lossWatch = new ContextLossWatch();
    // The same windows, the one given the keyboard last first: the order an ending application
    // asks them in (ADR 048 §1.2). A new window opens in front, as it does on every desktop.
    private final List<LwjglWindow> frontToBack = new ArrayList<>();
    private LoopLifetime lifetime = LoopLifetime.UNTIL_LAST_WINDOW;
    // Set when every window agreed to end the application: the loop closes them all, then returns.
    private boolean quitting;
    private final Ending ending = new Ending(new Ending.Host() {
        @Override
        public List<? extends NativeWindow> topLevelFrontToBack() {
            List<LwjglWindow> open = new ArrayList<>();
            for (LwjglWindow window : frontToBack) {
                if (!window.closeRequested() && !owned(window)) {
                    open.add(window);
                }
            }
            return open;
        }

        @Override
        public void endApplication() {
            quitting = true;
            for (LwjglWindow window : windows) {
                window.requestClose();
            }
            wakeLoop();
        }
    });
    // What a platform's signal that a system preference changed does: a new reading, after the poll.
    /** How long the constructor waits for the desktop portal's first answer on Linux. */
    private static final long PORTAL_FIRST_READING_MILLIS = 500;
    private final Runnable preferencesChanged = () -> uiRuntime().post(this::readSystemPreferences);
    private @Nullable WindowsSystemPreferences windowsPreferences;
    private limn.backend.lwjgl.a11y.linux.@Nullable PortalAppearanceWatch portalWatch;
    // What macOS's Quit command does here: the request, after the event that carried it.
    private final Runnable quitCommand = () -> uiRuntime().post(this::requestQuit);
    // Standard cursors are window-independent shared GLFW objects: create each
    // shape once, lazily, and reuse it across every window.
    private final Map<Cursor, Long> cursors = new EnumMap<>(Cursor.class);
    // Read once, from the first window that gets a context: the strings describe
    // the process's driver, not that window, and a window may close before
    // anybody asks. Null until then.
    private limn.backend.GraphicsInfo graphicsInfo;
    private volatile boolean running;
    private volatile boolean terminated;

    /**
     * The error for LWJGL's native libraries not loading, which on the module path has two usual
     * causes that LWJGL's own advice (a library path) does not name. Its natives jars are modules
     * that nothing requires, so they are never resolved unless named. And every platform's natives
     * jar of one LWJGL module declares the same module name, so with the backend's default
     * dependencies, which bring all six platforms, the first jar on the path is the one resolved,
     * whichever platform it is for: on an Apple Silicon Mac it was the Intel Mac's, and the
     * {@code --add-modules} line this error used to advise alone could not help. The module names
     * are this module's own LWJGL requirements with {@code .natives} after them, which is LWJGL's
     * naming.
     */
    static RuntimeException nativesMissing(UnsatisfiedLinkError missing) {
        Module self = LwjglBackend.class.getModule();
        if (!self.isNamed() || self.getDescriptor() == null) {
            return new IllegalStateException("LWJGL's native libraries did not load: "
                    + missing.getMessage(), missing);
        }
        String natives = nativesModules(self.getDescriptor().requires().stream()
                .map(java.lang.module.ModuleDescriptor.Requires::name).toList());
        String loadedFrom = self.getLayer() == null ? null
                : self.getLayer().configuration().findModule("org.lwjgl.natives")
                        .flatMap(resolved -> resolved.reference().location())
                        .map(LwjglBackend::jarName)
                        .orElse(null);
        return new IllegalStateException(modulePathAdvice(missing.getMessage(),
                nativesClassifier(Platform.current()), loadedFrom, natives), missing);
    }

    /**
     * The file name at the end of a module's location, or {@code null} when it has none: read off
     * the text of the address, never through a {@link java.nio.file.Path}, which on Windows refuses
     * the {@code /C:/...} a file address carries and would replace this error with its own.
     */
    static @Nullable String jarName(java.net.URI location) {
        // A jar inside a jar ("jar:file:/app.jar!/") is named by the outer one, the part before
        // its "!/"; anything else by what follows its last slash.
        String text = location.getRawSchemeSpecificPart();
        if (text == null) {
            return null;
        }
        int inner = text.indexOf("!/");
        if (inner >= 0) {
            text = text.substring(0, inner);
        }
        while (text.endsWith("/")) {
            text = text.substring(0, text.length() - 1);
        }
        String name = text.substring(text.lastIndexOf('/') + 1);
        // An address escapes with %XX and never with "+", which a file name may hold as itself.
        return name.isEmpty() ? null : java.net.URLDecoder.decode(name.replace("+", "%2B"),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * What {@link #nativesMissing} says on the module path, as a function of what it found, so
     * that both of its answers can be tested from the class path the tests run on.
     *
     * @param failure    what LWJGL said
     * @param classifier the classifier of this machine's natives jars, or {@code null} when LWJGL
     *                   publishes none this toolkit knows the spelling of
     * @param loadedFrom the file the module {@code org.lwjgl.natives} was resolved from, or
     *                   {@code null} when it was not resolved
     * @param natives    the {@code --add-modules} list that resolves the natives modules
     */
    static String modulePathAdvice(String failure, @Nullable String classifier,
                                   @Nullable String loadedFrom, String natives) {
        String these = classifier == null ? "this machine's natives jars" : "the " + classifier + " jars";
        String recipe = " The packaging guide shows how to resolve one platform's natives with "
                + "Gradle or Maven: https://limn-toolkit.github.io/limn-toolkit/docs/packaging/#natives-for-one-platform";
        if (loadedFrom != null) {
            return "LWJGL's native libraries did not load (" + failure + "). limn.backend.lwjgl "
                    + "is running from the module path, where every platform's natives jar of one "
                    + "LWJGL module declares the same module name, and the first on the path is "
                    + "the one loaded: org.lwjgl.natives came from " + loadedFrom + ", and this "
                    + "machine needs " + these + ". Keep only " + these + " on the module path, "
                    + "or put the natives on the class path." + recipe;
        }
        return "LWJGL's native libraries did not load (" + failure + "). limn.backend.lwjgl is "
                + "running from the module path, where LWJGL's natives jars are modules that "
                + "nothing requires, and so are never loaded. Keep only " + these + " on the "
                + "module path, because every platform's jar of one LWJGL module declares the "
                + "same module name and the first on the path wins, and add: --add-modules "
                + natives + ". Or put the natives on the class path." + recipe;
    }

    /**
     * The classifier LWJGL publishes a platform's natives under, which spells 64-bit Intel with no
     * architecture at all ({@code natives-macos} is the Intel Mac's) and 64-bit ARM as
     * {@code arm64}; {@code null} for a platform that is not one of the six desktop targets.
     */
    static @Nullable String nativesClassifier(Platform platform) {
        String os = switch (platform.os()) {
            case MACOS -> "macos";
            case WINDOWS -> "windows";
            case LINUX -> "linux";
            case OTHER -> null;
        };
        String arch = switch (platform.arch()) {
            case "x86_64" -> "";
            case "aarch64" -> "-arm64";
            default -> null;
        };
        return os == null || arch == null ? null : "natives-" + os + arch;
    }

    /**
     * The natives modules for a list of required module names: each LWJGL module's name with
     * {@code .natives} after it, except the ones LWJGL ships as classes alone. EGL is one: it binds
     * the system's libEGL, and naming a {@code org.lwjgl.egl.natives} that does not exist would turn
     * the advice into a second error.
     */
    static String nativesModules(java.util.List<String> requires) {
        return requires.stream()
                .filter(name -> name.startsWith("org.lwjgl"))
                .filter(name -> !CLASSES_ONLY.contains(name))
                .sorted()
                .map(name -> name + ".natives")
                .collect(java.util.stream.Collectors.joining(","));
    }

    /** LWJGL modules that ship no natives jar. */
    private static final java.util.Set<String> CLASSES_ONLY = java.util.Set.of("org.lwjgl.egl");

    private limn.backend.lwjgl.transfer.@Nullable PlatformClipboard systemClipboard;
    private boolean systemClipboardTried;
    private limn.backend.lwjgl.transfer.@Nullable NativeClipboard nativeClipboard;

    /** @return what {@link #systemClipboard()} stands on, whose connection the system's drags share; or null */
    limn.backend.lwjgl.transfer.@Nullable NativeClipboard nativeClipboard() {
        systemClipboard();
        return nativeClipboard;
    }

    /**
     * The clipboard of this windowing system beyond GLFW's text, opened the first time a window
     * asks. Null where there is none, or where it would not open: the window then hands out
     * GLFW's, which carries text to other programs and keeps the rest within this one.
     * {@code -Dlimn.clipboard=glfw} asks for that outright.
     */
    limn.backend.lwjgl.transfer.@Nullable PlatformClipboard systemClipboard() {
        if (!systemClipboardTried) {
            systemClipboardTried = true;
            if (!"glfw".equals(System.getProperty("limn.clipboard"))) {
                try {
                    limn.backend.lwjgl.transfer.NativeClipboard system = null;
                    if (Platform.current().isWindows()) {
                        system = new limn.backend.lwjgl.transfer.WindowsClipboard();
                    } else if (Platform.current().isMacOs()) {
                        system = new limn.backend.lwjgl.transfer.MacClipboard();
                    } else if (glfwGetPlatform() == GLFW_PLATFORM_WAYLAND) {
                        system = new limn.backend.lwjgl.transfer.WaylandClipboard(
                                org.lwjgl.glfw.GLFWNativeWayland.glfwGetWaylandDisplay());
                    } else if (glfwGetPlatform() == GLFW_PLATFORM_X11) {
                        system = new limn.backend.lwjgl.transfer.X11Clipboard();
                    }
                    if (system != null) {
                        nativeClipboard = system;
                        systemClipboard = new limn.backend.lwjgl.transfer.PlatformClipboard(system, uiRuntime);
                    }
                } catch (Throwable unavailable) {
                    LOG.log(Level.WARNING, "the system clipboard is text only: its native side "
                            + "did not open", unavailable);
                }
            }
        }
        return systemClipboard;
    }

    /**
     * Starts the backend on the calling thread, which becomes the UI thread: loads the native
     * libraries, initializes GLFW and installs the toolkit's services. On macOS the calling thread
     * must be the process's first, which is what {@code -XstartOnFirstThread} arranges.
     *
     * @throws IllegalStateException when the native libraries do not load or GLFW cannot start;
     *                               the message says why and what to try
     */
    public LwjglBackend() {
        this(null);
    }

    /**
     * Starts the backend as {@link #LwjglBackend()} does, for an application with a name.
     *
     * <p>The name is what macOS writes in bold in its menu bar and in the items of the
     * application's menu there, for an application that is not packaged: a packaged one is named
     * by its package, and an unpackaged one given no name here is shown under the name of the
     * program that launched it. It has to be given here because the system reads it once, as
     * the windowing library starts. {@code -Dlimn.application.name} gives it to a launch that
     * calls the other constructor. On every system it is also what {@link #setApplicationName}
     * would set.
     *
     * @param applicationName the application's name, or {@code null} for none
     * @throws IllegalStateException as {@link #LwjglBackend()}
     */
    public LwjglBackend(@org.jspecify.annotations.Nullable String applicationName) {
        String name = applicationName != null ? applicationName : System.getProperty(NAME_PROPERTY);
        if (name != null && !name.isBlank()) {
            this.applicationName = name;
        }
        try {
            LwjglNatives.prepare(); // before the first question below that LWJGL answers
        } catch (UnsatisfiedLinkError missing) {
            throw nativesMissing(missing);
        }
        boolean initialized;
        String headlessMode = System.getProperty(HEADLESS_PROPERTY, "auto").trim().toLowerCase(java.util.Locale.ROOT);
        headless = "true".equals(headlessMode) || ("auto".equals(headlessMode) && headlessByDefault(
                Platform.current().os(), System.getenv("DISPLAY"), System.getenv("WAYLAND_DISPLAY"),
                Platform.current().isWindows() && WindowsSession.isServices()));
        try {
            if (headless) {
                startWithoutDisplay();
            } else {
                selectPlatform();
            }
            if (Platform.current().isMacOs() && !headless) {
                // Before the library builds the system's menus, which read the numbers' locale.
                MacApplication.numbersInTheCLocale();
                MacApplication.followSystemLanguage();
                macAgent = MacApplication.isAgent();
                if (macAgent) {
                    // No bar of the library's and, with it, no making of an ordinary application
                    // out of one whose package says it lives in the tray.
                    glfwInitHint(org.lwjgl.glfw.GLFW.GLFW_COCOA_MENUBAR, org.lwjgl.glfw.GLFW.GLFW_FALSE);
                } else if (this.applicationName != null) {
                    MacApplication.name(this.applicationName);
                }
            }
            // ANGLE's backend is a hint the windowing library reads when it first makes an EGL
            // window, which is only ever a fallback's (ADR 003 §4.3); set before init or never.
            AngleFallback.initHints();
            initialized = glfwInit();
            if (!initialized && !headless && "auto".equals(headlessMode)) {
                // No display the windowing library could reach: started without one, to draw
                // pictures and documents, rather than not at all. A window asked for says why.
                String why = GraphicsProbe.lastError();
                headless = true;
                startWithoutDisplay();
                initialized = glfwInit();
                if (initialized) {
                    LOG.log(Level.WARNING, "started without a display, so no window can be opened: {0}{1}",
                            why, startupAdvice());
                }
            }
        } catch (UnsatisfiedLinkError missing) {
            throw nativesMissing(missing);
        }
        if (!initialized) {
            // GLFW's own description, read back the way the window-creation failure reads it
            // (LwjglWindow): "glfwInit() failed" alone names the call and not the reason, and
            // this is the one line anybody debugging a machine that will not start ever sees.
            throw new IllegalStateException("glfwInit() failed: " + GraphicsProbe.lastError()
                    + startupAdvice());
        }
        // AFTER init, and the only error it can miss is the one above, which is read back into
        // that message instead. Installed earlier it printed the init failure a second time, as
        // a native stack trace through glfwInit — which is what --gl-info looked like it had
        // crashed with on a machine that simply has no display server. Errors from here on have
        // nowhere else to surface, so they keep the callback.
        GLFWErrorCallback.createPrint(System.err).set();
        // A monitor connected or gone can change the rate a window is paced to.
        org.lwjgl.glfw.GLFW.glfwSetMonitorCallback((monitor, event) -> {
            for (LwjglWindow window : windows) {
                window.refreshRateMayHaveChanged();
            }
        });
        lossWatch.forgetOthersWith(() -> {
            if (offscreen != null) {
                offscreen.forgetLost(!windows.isEmpty());
            }
        });
        uiRuntime = UiRuntime.create(this::wakeLoop);
        uiRuntime.bindToCurrentThread();
        loopThread = Thread.currentThread();
        // On Windows a backend with no display is in a service's session, on the system's own
        // platform, whose wait and wake work with no window.
        parksItself = headless && !Platform.current().isWindows();
        if (headless) {
            // A slow task is reported because it holds a frame back, and a backend with no display
            // has no frame to hold: what runs on its UI thread is drawing, which belongs there, and
            // a server drawing a picture per request would log every one.
            uiRuntime.setSlowTaskBudgetMillis(Long.MAX_VALUE);
        }
        if (Platform.current().isMacOs() && !headless) {
            MacQuitCommand.route(quitCommand); // GLFW made its delegate in glfwInit
        }
        if (Platform.current().isMacOs() && !macAgent && !headless
                && !"false".equalsIgnoreCase(System.getProperty("limn.macos.systemMenuBar"))) {
            try {
                macMenuBar = new MacMenuBar(this, uiRuntime::post);
                macMenuBar.sync(); // the minimal bar, in place of the windowing library's own
            } catch (Throwable unavailable) {
                macMenuBar = null;
                LOG.log(Level.WARNING, "the system's menu bar is left as the windowing library made it", unavailable);
            }
        }
        fontStore = new FontStore();
        // A class rather than the measuring lambda it used to be: the ruler now also shapes, and
        // carries the shape memo and the epoch a held ShapedText is invalidated against.
        textRuler = new ShapingRuler(fontStore);
        // Catalog is available immediately with the bundled families. Nothing
        // else loads at startup: the OS enumeration runs on the FIRST listing
        // request (or unknown-family resolve), and the heavy Noto fallbacks
        // (CJK + color emoji) on the FIRST glyph the primary face lacks; the
        // store kicks both in the background and re-installs the catalog via
        // this notifier, so Fonts listeners (relayout, pickers) observe it.
        fontCatalog = fontStore::families;
        fontStore.setCatalogChangedNotifier(() -> limn.graphics.Fonts.installCatalog(fontCatalog));
        // A file the application ships, and the preload behind Fonts.preload and
        // Fonts.setDefaultFamilyWhenResident.
        fontLoader = fontStore.loader();
        imageDecoder = new StbImageDecoder();
        glyphOutlines = new FontOutlines(fontStore);
        // Every service at once, through the one call the SPI names (ADR 046 §5).
        limn.backend.spi.BackendServices.of(uiRuntime, textRuler, fontCatalog, fontLoader, imageDecoder,
                        svgRenderer)
                .graphics3d(graphics3d)
                .videoSurfaces(videoSurfaces)
                .audio(audio, audioDecoder)
                .glyphOutlines(glyphOutlines)
                .offscreenPainter(offscreenPainter)
                .canvasSurfaces(canvasSurfaces)
                .install();
        // Same shape as the font store's background loads: pay the file-dialog
        // library's extract-and-link on a worker now, not on the click that
        // wants a chooser. It buys back milliseconds, not the panel's real
        // startup cost (see TinyFdDialogs.warmNative).
        TinyFdDialogs.warmNative();
        followSystemPreferences();
        LOG.log(Level.INFO, "GLFW {0} initialized; UI thread = ''{1}''",
                glfwGetVersionString(), Thread.currentThread().getName());
    }

    /**
     * Whether the backend starts without a display: {@code true} to start so on any machine,
     * {@code false} never to (a machine with no display then fails to start, as it always did), and
     * {@code auto}, the default, to start so where no display can be had: Linux with neither
     * {@code DISPLAY} nor {@code WAYLAND_DISPLAY}, a Windows service's session, or any machine where
     * the windowing library finds no display to start on. A backend started without one opens no
     * window and no tray, and draws pictures ({@link limn.graphics.Images#render}) and documents with
     * the same canvas a window draws with, on the GPU where the system lets a process without a
     * display reach it and on the processor otherwise.
     */
    public static final String HEADLESS_PROPERTY = "limn.backend.headless";

    /** Whether this backend started without a display. */
    private boolean headless;

    /**
     * Whether a machine is one with no display, by what it says of itself.
     *
     * @param servicesSession on Windows, whether the process runs in session 0, a service's, where
     *                        making a window's OpenGL context ends the process
     */
    static boolean headlessByDefault(Platform.Os os, @Nullable String display, @Nullable String waylandDisplay,
                                     boolean servicesSession) {
        return switch (os) {
            case LINUX -> isUnset(display) && isUnset(waylandDisplay);
            case WINDOWS -> servicesSession;
            default -> false;
        };
    }

    /**
     * Readies the windowing library for a backend without a display: its null platform, whose events
     * and timers work with no display, on Linux and macOS, where its EGL makes a context from Mesa's
     * driver or llvmpipe; on Windows its own platform, whose events work in a service's session, as
     * long as no window is made.
     */
    private static void startWithoutDisplay() {
        if (!Platform.current().isWindows()) {
            glfwInitHint(GLFW_PLATFORM, org.lwjgl.glfw.GLFW.GLFW_PLATFORM_NULL);
        }
    }

    /**
     * The windowing platform to ask GLFW for, which is only a question on Linux.
     *
     * <p>Values: {@code x11}, {@code wayland}, {@code any}. Unset means the default below.
     */
    public static final String PLATFORM_PROPERTY = "limn.backend.platform";

    /**
     * Asks for X11 on Linux while Wayland cannot place a window.
     *
     * <p>One {@code libglfw.so} carries both backends and chooses at run time, so a Wayland session
     * gets Wayland with nothing said, and Wayland has no absolute window positioning at all.
     * {@code glfwGetWindowPos} fails there with {@code GLFW_FEATURE_UNAVAILABLE}, on the first
     * window, before any popup exists; every dropdown, menu cascade and centred dialog is then
     * placed with a number the platform refused to give. Nothing throws. The error callback prints
     * and the application carries on drawing windows in the wrong place, which is the worst way for
     * this to be discovered.
     *
     * <p>X11 is reached through XWayland, which every mainstream compositor ships, and it restores
     * the positioning this toolkit is built on. What it costs is native Wayland integration
     * (fractional scaling, and per-surface colour management later), so this is a stopgap with a
     * real price, not a preference.
     *
     * <p><b>Only where X11 can actually be reached.</b> A misplaced popup beats a window that never
     * opens, and forcing X11 without a server is the second one: {@code glfwInit} fails outright
     * with "X11: The DISPLAY environment variable is missing" and the application does not start.
     * {@code glfwPlatformSupported} is not the question to ask; it answers whether the backend is
     * compiled into this {@code libglfw.so}, which it always is, and says nothing about whether a
     * display exists. {@code DISPLAY} is the signal, and it is the one GLFW itself goes on.
     *
     * <p>{@link #PLATFORM_PROPERTY} overrides all of it: {@code wayland} for an application that
     * wants native Wayland and can live without positioned popups, {@code any} to hand the choice
     * back to GLFW. Nothing here runs off Linux: macOS and Windows have one platform each.
     */
    /**
     * The GLFW platform a {@link #PLATFORM_PROPERTY} value names, or {@code 0} for anything else,
     * including empty, which is the ordinary "not set" and means the default applies.
     *
     * <p>Package-private for the test. A value nobody recognises must not become a platform: a typo
     * that silently selected Wayland would reintroduce exactly the defect this method exists to
     * avoid, and it would do it on the machine of whoever typed it.
     */
    static int platformFor(String requested) {
        return switch (requested) {
            case "x11" -> GLFW_PLATFORM_X11;
            case "wayland" -> GLFW_PLATFORM_WAYLAND;
            case "any" -> GLFW_ANY_PLATFORM;
            default -> 0;
        };
    }

    private static void selectPlatform() {
        String requested = System.getProperty(PLATFORM_PROPERTY, "").trim().toLowerCase(
                java.util.Locale.ROOT);
        int platform = platformFor(requested);
        if (platform != 0) {
            glfwInitHint(GLFW_PLATFORM, platform);
            LOG.log(Level.INFO, "windowing platform: {0} requested through {1}",
                    requested, PLATFORM_PROPERTY);
            return;
        }
        if (!requested.isEmpty()) {
            LOG.log(Level.WARNING, "{0}=''{1}'' is not x11, wayland or any; ignoring it",
                    PLATFORM_PROPERTY, requested);
        }
        if (Platform.current().isMacOs() || Platform.current().isWindows()) {
            return;
        }
        String waylandDisplay = System.getenv("WAYLAND_DISPLAY");
        String display = System.getenv("DISPLAY");
        int chosen = platformForSession(waylandDisplay, display,
                glfwPlatformSupported(GLFW_PLATFORM_WAYLAND), glfwPlatformSupported(GLFW_PLATFORM_X11));
        if (chosen == GLFW_PLATFORM_WAYLAND) {
            glfwInitHint(GLFW_PLATFORM, GLFW_PLATFORM_WAYLAND);
            LOG.log(Level.INFO, "windowing platform: Wayland on WAYLAND_DISPLAY={0} (this session is "
                    + "Wayland; set {1}=x11 to go through XWayland instead)",
                    waylandDisplay, PLATFORM_PROPERTY);
        } else if (chosen == GLFW_PLATFORM_X11) {
            glfwInitHint(GLFW_PLATFORM, GLFW_PLATFORM_X11);
            LOG.log(Level.INFO, "windowing platform: X11 on DISPLAY={0}", display);
        }
    }

    /**
     * Which windowing platform a session asks for, given what its environment says.
     *
     * <p><b>A Wayland session is used as a Wayland session, and this used to be the other way
     * round.</b> The rule was "X11 whenever {@code DISPLAY} is set", chosen so that popups could be
     * given windows of their own at absolute positions, which Wayland does not allow. But XWayland
     * sets {@code DISPLAY} on every Wayland desktop there is, so that rule routed all of them
     * through XWayland — and on Fedora 44 KDE that hangs the application before it ever draws:
     * GLFW's X11 backend waits for a {@code VisibilityNotify} on the window it just mapped, XWayland
     * in rootless mode never sends one, and other events keep arriving, so the wait never sleeps. It
     * spins at 100% of a core, inside {@code glfwCreateWindow} or inside {@code glfwShowWindow} if
     * the window was created hidden — the map is what it waits on, wherever that happens.
     *
     * <p><b>What the old preference bought is already handled elsewhere.</b> It was decided, and
     * implemented, that a popup on a platform with no absolute positioning is drawn inside the
     * window that owns it, which is what {@code NativeWindow#supportsAbsolutePositioning()} is for.
     * So the trade was a graceful degradation against an application that does not start, and it
     * was made before the second half of that was known.
     *
     * <p>Pure and package-private so that the decision can be exercised without a session of any
     * kind; {@link #selectPlatform()} is the part that reads the environment.
     *
     * @param waylandDisplay  {@code WAYLAND_DISPLAY}, or null
     * @param display         {@code DISPLAY}, or null
     * @param waylandSupported whether this GLFW build has the Wayland platform
     * @param x11Supported     whether this GLFW build has the X11 platform
     * @return the GLFW platform constant, or {@code 0} to let GLFW decide for itself
     */
    static int platformForSession(String waylandDisplay, String display,
                                  boolean waylandSupported, boolean x11Supported) {
        if (waylandDisplay != null && !waylandDisplay.isBlank() && waylandSupported) {
            return GLFW_PLATFORM_WAYLAND;
        }
        // No WAYLAND_DISPLAY and a DISPLAY is a genuine X11 session, where X11 is not a fallback
        // but the right answer -- and where popups do get windows of their own.
        if (display != null && !display.isBlank() && x11Supported) {
            return GLFW_PLATFORM_X11;
        }
        return 0;
    }

    /**
     * Set this to {@code true} to make every window report that it cannot be positioned, which
     * puts menus and dropdowns into the owner scene on a platform that would otherwise place
     * them in windows.
     *
     * <p>It exists so the fallback can be <em>looked at</em>. Wayland is the only platform that
     * really needs it, and a presentation that can only be seen on one desktop is one that gets
     * broken on the other three and noticed a release later. With this the demo renders it
     * anywhere, including into a {@code --screenshot}. It changes no behaviour the application
     * chooses and none that a user can reach.
     */
    public static final String FORCE_IN_SCENE_POPUPS_PROPERTY = "limn.backend.inScenePopups";

    /**
     * Whether the platform GLFW actually selected can place and report window positions:
     * everything except Wayland, where the protocol has no such concept and GLFW answers
     * {@code GLFW_FEATURE_UNAVAILABLE} for the whole family of position calls.
     *
     * <p>Read after {@code glfwInit}, from GLFW rather than from what {@link #selectPlatform()}
     * asked for: the hint is a request. A machine with no X server, or one where the property
     * named {@code any}, ends up on Wayland regardless of what was preferred, and a window that
     * answered from the request would promise a position it cannot deliver.
     */
    static boolean canPositionWindows() {
        return !Boolean.getBoolean(FORCE_IN_SCENE_POPUPS_PROPERTY)
                && glfwGetPlatform() != GLFW_PLATFORM_WAYLAND;
    }

    /**
     * Whether the platform GLFW selected carries out what a program asks of its windows beyond
     * their size and state: a window's whole opacity, its icon, a place in the always-on-top band,
     * and the pointer moved by the program. Everything except Wayland, whose protocol gives a
     * client none of the four. There GLFW answers each call with {@code GLFW_FEATURE_UNAVAILABLE}
     * on every compositor, and the error callback prints it with a stack trace, one for each step
     * of a fade: a run that opened one dialog printed twelve on a KDE session (2026-10-25). Where
     * this is false the calls are not made,
     * and what they would have changed does not show: a fade's window opens and closes on time,
     * opaque, and its callbacks run.
     *
     * <p>Read from GLFW after {@code glfwInit}, as {@link #canPositionWindows()} is.
     */
    static boolean honoursWindowRequests() {
        return honoursWindowRequests(glfwGetPlatform());
    }

    /**
     * {@link #honoursWindowRequests()} for a GLFW platform constant. Package-private and pure, for
     * the test.
     */
    static boolean honoursWindowRequests(int platform) {
        return platform != GLFW_PLATFORM_WAYLAND;
    }

    private static String startupAdvice() {
        return startupAdvice(Platform.current().os(), System.getenv("DISPLAY"),
                System.getenv("WAYLAND_DISPLAY"));
    }

    /**
     * What to try after {@code glfwInit} refused, appended to GLFW's own description of what
     * happened.
     *
     * <p>GLFW says what failed and never what to do about it, and neither of the two things that
     * stop it starting is a programming error: a macOS JVM on the wrong thread, and a shell with
     * no desktop session attached to it. The second is the one that reaches a CI log or an SSH
     * transcript, and there {@code GLFW_PLATFORM_UNAVAILABLE} — "Failed to detect any supported
     * platform" — reads like a broken build rather than like a machine that simply has no display
     * server. Naming the two variables it went on turns it back into a fact about the machine.
     *
     * <p>Package-private, and taking the environment rather than reading it, for the test: this is
     * a string nothing in the program consumes, so a wrong one is not a failure anywhere — it is
     * advice that reaches a person exactly once, on the machine where it is already too late.
     *
     * @return advice beginning with its own separator, or an empty string where none applies
     */
    static String startupAdvice(Platform.Os os, String display, String waylandDisplay) {
        if (os == Platform.Os.MACOS) {
            return "; on macOS the JVM must run with -XstartOnFirstThread";
        }
        // Windows selects the one platform it has without consulting either variable, so their
        // absence there is the normal case and says nothing about why GLFW refused.
        if (os == Platform.Os.WINDOWS) {
            return "";
        }
        if (isUnset(display) && isUnset(waylandDisplay)) {
            return "; neither DISPLAY nor WAYLAND_DISPLAY is set, so this machine has no display "
                    + "server and no window can be opened on it (run it under xvfb-run to give it "
                    + "one, as scripts/screenshot.sh does)";
        }
        return "";
    }

    private static boolean isUnset(String variable) {
        return variable == null || variable.isBlank();
    }

    /**
     * The graphics report for a machine where this backend could not be constructed at all, which
     * {@link #graphicsInfo()} cannot answer because there is no instance to ask it of.
     *
     * <p>It carries the one thing that is knowable before {@code glfwInit}: the version string of
     * the GLFW that is loaded, which lists the platforms that {@code libglfw} was BUILT with. On
     * the failure this exists for that is exactly the useful contrast — a library naming Wayland
     * and X11 next to a machine running neither is a headless machine, not a broken library. The
     * platform is reported as none, because failing to select one is what happened.
     *
     * @param failure why the backend could not be constructed; becomes
     *                {@link limn.backend.GraphicsInfo#failure()}
     */
    public static limn.backend.GraphicsInfo startupFailure(String failure) {
        // glfwGetVersionString is one of the handful of GLFW calls documented to work before
        // initialization, and after a failed one. glfwGetPlatform is NOT: asking it here would
        // raise GLFW_NOT_INITIALIZED, printing a second error over the first one.
        return limn.backend.GraphicsInfo.unavailable("none selected", glfwGetVersionString(),
                failure);
    }

    /**
     * Whether the loop is parked inside GLFW's own event wait right now.
     *
     * <p>Written by the loop around its three pump calls and read by {@link #wakeLoop()}. It
     * exists for one caller shape and there is exactly one in the process: code running on the UI
     * thread, from inside a platform callback the pump itself is dispatching, which is not a GLFW
     * event and therefore produces nothing for the pump to return on. A screen reader's request is
     * that shape on macOS, and without this flag every action it performs waits for the user to
     * move the mouse.
     */
    private volatile boolean parkedInPump;

    /**
     * Whether the loop waits on its own instead of in the windowing library: where the backend
     * started without a display on the library's platform of none, whose wait returns at once and
     * whose wake does nothing. Waiting there, the loop turned without end and took a whole processor
     * from a server doing nothing, half of what a container of two allowed it.
     */
    private volatile boolean parksItself;

    /** The thread the loop runs on, which {@link #wakeLoop()} unparks when {@link #parksItself}. */
    private volatile @org.jspecify.annotations.Nullable Thread loopThread;

    /**
     * Wakes the sleeping event loop. Safe from any thread.
     *
     * <p>Unconditionally from a foreign thread, because that is where the race is real: the loop
     * may decide to sleep between the post and this call. From the UI thread only while the loop
     * is parked, and that read cannot race — if it says parked, the caller is re-entrant inside
     * the pump and the wake is exactly what is needed; if it says otherwise, the loop has not yet
     * re-read {@link limn.concurrent.UiRuntime#nanosUntilNextDeadline()}, which answers zero while
     * immediate work is queued, and it will see the work.
     *
     * <p>Waking on every UI-thread post regardless would make each of the toolkit's
     * self-rescheduling timers — the caret blink, the auto-repeat of a spinner and a scroll bar,
     * the media position tick, the tooltip dwell — write a native event from inside a drain the
     * loop is demonstrably already awake for, and each of those exists precisely to let the loop
     * sleep between its own beats.
     */
    void wakeLoop() {
        if (terminated) {
            return;
        }
        if (parkedInPump || !uiRuntime.isUiThread()) {
            if (parksItself) {
                // A permit the next park takes at once: a wake before the loop parks is not lost.
                java.util.concurrent.locks.LockSupport.unpark(loopThread);
            } else {
                glfwPostEmptyEvent();
            }
        }
    }

    @Override
    public UiRuntime uiRuntime() {
        return uiRuntime;
    }

    /** The blocking chooser behind a window's dialogs where no native one is written yet. */
    TinyFdDialogs tinyFd() {
        return fileDialogs;
    }

    /** Shared CPU font registry (glyph textures stay per-window). */
    FontStore fontStore() {
        return fontStore;
    }

    /**
     * The shared GLFW handle for a standard {@code cursor} shape, created lazily
     * and cached (cursors are not window-specific). Returns {@code NULL} when the
     * platform has no such shape; the window then falls back to the arrow. UI
     * thread only (GLFW cursor creation is main-thread).
     */
    long cursorHandle(Cursor cursor) {
        return cursors.computeIfAbsent(cursor, c -> glfwCreateStandardCursor(glfwShape(c)));
    }

    /** The native cursors of image cursors; see {@link ImageCursors}. */
    private final ImageCursors imageCursors = new ImageCursors(new ImageCursors.Natives() {
        @Override
        public long create(limn.graphics.Image image, int hotspotX, int hotspotY) {
            // Pixel data goes on the heap, not the MemoryStack: cursor images are
            // usually tiny, but nothing bounds them. GLFW copies before returning.
            java.nio.ByteBuffer pixels = OffHeap.copyOf(image.pixels());
            try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
                org.lwjgl.glfw.GLFWImage glfwImage = org.lwjgl.glfw.GLFWImage.malloc(stack);
                glfwImage.set(image.width(), image.height(), pixels);
                return org.lwjgl.glfw.GLFW.glfwCreateCursor(glfwImage, hotspotX, hotspotY);
            } finally {
                org.lwjgl.system.MemoryUtil.memFree(pixels);
            }
        }

        @Override
        public void destroy(long handle) {
            glfwDestroyCursor(handle);
        }
    }, this::imageCursorInUse);

    /**
     * The native cursor of one frame of {@code cursor}, 0 for a still one, made from its RGBA
     * pixels on first use and cached. UI thread only.
     */
    long imageCursorHandle(limn.backend.ImageCursor cursor, int frame) {
        return imageCursors.handle(cursor, frame);
    }

    private boolean imageCursorInUse(limn.backend.ImageCursor cursor) {
        for (LwjglWindow window : windows) {
            if (cursor.equals(window.activeImageCursor())) {
                return true;
            }
        }
        return false;
    }

    private static int glfwShape(Cursor cursor) {
        return switch (cursor) {
            case POINTER -> GLFW_POINTING_HAND_CURSOR;
            case TEXT -> GLFW_IBEAM_CURSOR;
            case CROSSHAIR -> GLFW_CROSSHAIR_CURSOR;
            case RESIZE_EW -> GLFW_RESIZE_EW_CURSOR;
            case RESIZE_NS -> GLFW_RESIZE_NS_CURSOR;
            case RESIZE_NESW -> GLFW_RESIZE_NESW_CURSOR;
            case RESIZE_NWSE -> GLFW_RESIZE_NWSE_CURSOR;
            case MOVE -> GLFW_RESIZE_ALL_CURSOR;
            case NOT_ALLOWED -> GLFW_NOT_ALLOWED_CURSOR;
            case DEFAULT -> GLFW_ARROW_CURSOR;
        };
    }

    /** The name {@link #setApplicationName} was given, or null for the default. */
    private volatile String applicationName;

    /** The title of the first window this backend created; the application's name by default. */
    private volatile String firstWindowTitle;

    /**
     * {@inheritDoc}
     *
     * <p>Handed to every window's accessibility bridge as it opens, and to the process's AT-SPI
     * application at once when windows already have one.
     */
    @Override
    public void setApplicationName(String name) {
        this.applicationName = java.util.Objects.requireNonNull(name, "name");
        limn.backend.lwjgl.a11y.Bridges.nameApplication(name);
    }

    /** @return what the desktop should call this application now: the given name, or the default */
    String applicationName() {
        return applicationNameOf(applicationName, firstWindowTitle);
    }

    /**
     * The rule for naming the application, apart from any window: the name an application was
     * given, otherwise its first window's title, otherwise nothing.
     *
     * @param given            the name set, or null
     * @param firstWindowTitle the first window's title, or null before any window
     * @return the name to publish; never null
     */
    static String applicationNameOf(String given, String firstWindowTitle) {
        if (given != null) {
            return given;
        }
        return firstWindowTitle != null ? firstWindowTitle : "";
    }

    @Override
    public boolean canOpenWindows() {
        return !headless;
    }

    @Override
    public WindowPeer createWindow(WindowConfig config) {
        uiRuntime.checkUiThread();
        ensureOpen();
        if (headless) {
            String advice = Platform.current().isLinux() ? startupAdvice() : "";
            throw new IllegalStateException("this backend started without a display, so it opens no window; "
                    + "it draws pictures (Images.render) and documents" + advice
                    + "; -D" + HEADLESS_PROPERTY + "=false makes a machine with no display fail to start instead");
        }
        if (firstWindowTitle == null) {
            // Before the window exists, so the name its own bridge is opened with is already this.
            firstWindowTitle = config.title();
        }
        NativeWindow owner = config.owner();
        if (owner != null && config.hasPositionInOwner()) {
            // A point in the owner's logical points, made a screen position before the window
            // exists: a window's scale is the scale of the monitor it is created on.
            float factor = owner.logicalToScreenFactor();
            config = config.at(owner.screenX() + Math.round(config.ownerX() * factor),
                    owner.screenY() + Math.round(config.ownerY() * factor));
        }
        LwjglWindow window = new LwjglWindow(this, config);
        windows.add(window);
        frontToBack.add(0, window);
        if (owner != null) {
            WindowPeer.of(owner).registerChildPopup(window,
                    config.isPopup() ? WindowPeer.PopupKind.TRANSIENT : WindowPeer.PopupKind.OWNED_WINDOW);
        }
        if (graphicsInfo == null) {
            graphicsInfo = window.readGraphicsInfo();
        }
        return window;
    }

    /**
     * Read from each system's screen (2026-10-10) with a list, a menu, a calendar and an
     * undecorated dialog open: macOS casts a shadow around such a window; Windows 11, GNOME under
     * X11 and KDE under Wayland cast none. Under Wayland only the dialog is a window of its own,
     * the other three being drawn in the owner's scene.
     */
    @Override
    public boolean compositorShadowsPopups() {
        // For measuring a system: -Dlimn.popupShadow=toolkit or =compositor says it either way.
        String forced = System.getProperty("limn.popupShadow");
        if (forced != null) {
            return !forced.equals("toolkit");
        }
        return limn.backend.Platform.current().isMacOs();
    }

    @Override
    public limn.backend.GraphicsInfo graphicsInfo() {
        uiRuntime.checkUiThread();
        return graphicsInfo != null ? graphicsInfo
                : limn.backend.GraphicsInfo.unavailable(GraphicsProbe.platformName(),
                        glfwGetVersionString(),
                        "no window has been created yet, and the strings live on a context");
    }

    // Consecutive loop iterations that contained a crash before the loop gives
    // up and rethrows: a backstop against application code that fails
    // deterministically every iteration (Scene has its own, earlier recovery;
    // this net exists for raw frame callbacks and callback-resident code).
    private static final int CRASH_STREAK_LIMIT = 100;

    /**
     * How often the loop looks again at a covered window with a frame waiting, and at a window
     * whose close waits for a native fullscreen animation to end.
     */
    private static final long COVERED_RECHECK_NANOS = 250_000_000L;

    /** Whether the last sweep left a closed window open until its fullscreen animation ends. */
    private boolean closeWaiting;

    /** Holds the loop to the refresh rate when the vsynced swap does not block. */
    private final FramePacer pacer = FramePacer.real(0);

    @Override
    public LoopEnd runEventLoop() {
        uiRuntime.checkUiThread();
        ensureOpen();
        if (running) {
            throw new IllegalStateException("event loop is already running");
        }
        running = true;
        int crashStreak = 0;
        try {
            while (running) {
                // One pool a turn of the loop, on macOS. The main thread of a Java process has a
                // pool on its stack that nothing drains while the application runs, and the
                // windowing library's poll drains only its own, so whatever AppKit hands back
                // autoreleased to a call made from here lived for ever: asking the application
                // which window has the keyboard, once a turn, kept every window it ever named, and
                // a window closed was never freed. It stayed in the system's overview of windows as
                // an empty frame with its title.
                long pool = openTurnPool();
                try {
                    boolean crashed = false;
                    Throwable lastCrash = null;
                    destroyClosedWindows();
                    if (quitting && windows.isEmpty()) {
                        quitting = false;
                        LOG.log(System.Logger.Level.DEBUG, "event loop ends: the application quit");
                        return LoopEnd.QUIT;
                    }
                    if (windows.isEmpty() && lifetime == LoopLifetime.UNTIL_LAST_WINDOW) {
                        LOG.log(System.Logger.Level.DEBUG, "event loop ends: the last window closed");
                        return LoopEnd.LAST_WINDOW_CLOSED;
                    }

                    // A covered window's frame waits (decision 113): it is not drawn, and it does not
                    // keep the loop polling; the loop wakes at least every COVERED_RECHECK to see
                    // whether the window has been uncovered, and draws the frame then.
                    boolean framePending = false;
                    boolean coveredPending = false;
                    for (LwjglWindow window : windows) {
                        if (window.frameRequested()) {
                            if (window.isCovered()) {
                                coveredPending = true;
                            } else {
                                framePending = true;
                            }
                        }
                    }
                    long sleepBudgetNanos = uiRuntime.nanosUntilNextDeadline();
                    // A close waiting for a fullscreen animation is woken by AppKit's notification of
                    // its end; the recheck is for the animation AppKit never announces the end of.
                    if ((coveredPending || closeWaiting)
                            && (sleepBudgetNanos < 0 || sleepBudgetNanos > COVERED_RECHECK_NANOS)) {
                        sleepBudgetNanos = COVERED_RECHECK_NANOS;
                    }
                    if (lossWatch.rebuilding()
                            && (sleepBudgetNanos < 0 || sleepBudgetNanos > ContextLossWatch.RETRY_NANOS)) {
                        sleepBudgetNanos = ContextLossWatch.RETRY_NANOS; // the next attempt at a lost context
                    }
                    try {
                        parkedInPump = true;
                        try {
                            if (parksItself) {
                                // No native event can come; the wait ends at a deadline or a post.
                                if (!framePending && sleepBudgetNanos < 0) {
                                    java.util.concurrent.locks.LockSupport.park(this);
                                } else if (!framePending && sleepBudgetNanos > 0) {
                                    java.util.concurrent.locks.LockSupport.parkNanos(this,
                                            Math.min(sleepBudgetNanos, (long) (MAX_WAIT_SECONDS * 1e9)));
                                }
                            } else if (framePending || sleepBudgetNanos == 0) {
                                glfwPollEvents();
                            } else if (sleepBudgetNanos < 0) {
                                glfwWaitEvents();
                            } else {
                                glfwWaitEventsTimeout(
                                        Math.min(sleepBudgetNanos / 1_000_000_000.0, MAX_WAIT_SECONDS));
                            }
                        } finally {
                            parkedInPump = false;
                        }
                        if (macMenuBar != null) {
                            macMenuBar.sync(); // the window with the keyboard may have changed
                        }
                        // Before any window draws: one whose context went with the device would draw
                        // nothing, and a rebuild must happen between frames.
                        lossWatch.afterPoll(windows);
                    } catch (Crashes.ShutdownRequested shutdown) {
                        throw shutdown;
                    } catch (Throwable error) {
                        // Application code resident in GLFW callbacks (live-resize
                        // repaint, close veto, content-scale listener) surfaces its
                        // exception when the native poll returns, the only place
                        // it can be caught.
                        crashed = true;
                        lastCrash = error;
                        if (!Crashes.dispatch(CrashPhase.EVENT_POLL, error)) {
                            throw Crashes.shutdownRequested(error);
                        }
                        requestFrameAll(); // callbacks may have half-applied state
                    }

                    // Deterministic frame order: user input first, then posted tasks
                    // (animation/layout/paint happen inside the frame render).
                    // Copy: an input handler may legally create/close windows.
                    for (LwjglWindow window : List.copyOf(windows)) {
                        try {
                            // The poll just delivered AppKit's word on any native fullscreen
                            // transition; act on what was waiting for it (a no-op off macOS).
                            window.settleNativeFullscreen();
                            // And the window manager's word on a window that left a fullscreen on the
                            // monitor, which may have given it back elsewhere than it was.
                            window.settleWindowedGeometry();
                            window.notifyInputBatchEnd();
                        } catch (Crashes.ShutdownRequested shutdown) {
                            throw shutdown;
                        } catch (Throwable error) {
                            crashed = true;
                            lastCrash = error;
                            if (!Crashes.dispatch(CrashPhase.INPUT, error)) {
                                throw Crashes.shutdownRequested(error);
                            }
                        }
                    }

                    // Deliberately NOT followed by a blanket repaint: a drain buys
                    // no frame. Every posted task invalidates what it mutates (the
                    // contract on Ui.post), so a window nothing touched stays idle,
                    // which is what makes a timer that polls a few times a second
                    // free, and what stops a paint that arms a poll from sustaining
                    // its own frame rate forever. A task that THREW is the
                    // exception: it applied part of its mutation and invalidated
                    // none of it, extent unknown, so settle every window.
                    uiRuntime.drain(this::requestFrameAll);

                    // ONE window per iteration blocks on vblank (the pacer); the rest
                    // swap unthrottled into the same vblank; the compositor prevents
                    // tearing. All-windows vsync would serialize N animated windows
                    // down to refresh/N fps each (six bouncing gadgets = 10 fps).
                    boolean vsyncTaken = false;
                    LwjglWindow vsyncWindow = null;
                    for (LwjglWindow window : List.copyOf(windows)) {
                        if (window.closeRequested() || window.isCovered()) {
                            continue;
                        }
                        try {
                            boolean hadVsync = vsyncTaken;
                            if (window.frameRequested()) {
                                vsyncTaken |= window.renderNow(!vsyncTaken);
                            }
                            // Once a render burst settles, present the same frame again so
                            // both double buffers match; a sparse present otherwise lets the
                            // compositor surface a one-frame-old buffer (thumb ghost/flicker).
                            vsyncTaken |= window.syncBuffers(!vsyncTaken);
                            if (vsyncTaken && !hadVsync) {
                                vsyncWindow = window;
                            }
                        } catch (Crashes.ShutdownRequested shutdown) {
                            throw shutdown;
                        } catch (Throwable error) {
                            // Scene contains its own frame crashes; this net catches raw
                            // frame callbacks; keep the OTHER windows rendering.
                            crashed = true;
                            lastCrash = error;
                            if (!Crashes.dispatch(CrashPhase.FRAME, error)) {
                                throw Crashes.shutdownRequested(error);
                            }
                            window.requestFrame();
                        }
                    }

                    if (vsyncWindow != null) {
                        // The swap blocked, or should have, to the refresh of the monitor that
                        // window is on, which is not the primary's when it sits on another.
                        pacer.setPeriodNanos(vsyncWindow.refreshPeriodNanos());
                        pacer.afterVsyncedPresent();
                    }

                    if (!crashed) {
                        crashStreak = 0;
                    } else if (++crashStreak >= CRASH_STREAK_LIMIT) {
                        LOG.log(Level.ERROR, "event loop crashed {0} consecutive iterations; giving up", crashStreak);
                        throw new IllegalStateException(
                                "event loop crashed " + crashStreak + " consecutive iterations", lastCrash);
                    }
                } finally {
                    closeTurnPool(pool);
                }
            }
            return LoopEnd.STOPPED;
        } finally {
            running = false;
        }
    }

    @Override
    public void setLoopLifetime(LoopLifetime newLifetime) {
        java.util.Objects.requireNonNull(newLifetime, "lifetime");
        uiRuntime.checkUiThread();
        lifetime = newLifetime;
    }

    @Override
    public LoopLifetime loopLifetime() {
        return lifetime;
    }

    @Override
    public void requestQuit() {
        uiRuntime.checkUiThread();
        ensureOpen();
        ending.requestQuit();
    }

    @Override
    public void setQuitHandler(@Nullable QuitHandler handler) {
        uiRuntime.checkUiThread();
        ending.setQuitHandler(handler);
    }

    /**
     * Reads the appearance, reduced motion and contrast the user chose, reports them, and follows
     * them as they change: AppKit on macOS, the registry and a hidden window's broadcasts on Windows,
     * the desktop portal on its own thread on Linux. A platform that cannot be read leaves the
     * preferences at {@code NONE}, which is logged.
     */
    private void followSystemPreferences() {
        try {
            if (Platform.current().isMacOs()) {
                limn.scene.SystemPreferences.report(MacSystemPreferences.read());
                MacSystemPreferences.follow(preferencesChanged);
            } else if (Platform.current().isWindows()) {
                limn.scene.SystemPreferences.report(WindowsSystemPreferences.read());
                windowsPreferences = WindowsSystemPreferences.follow(preferencesChanged);
                WindowsDarkMenus.declare();   // once, here, so the process looks one way with or without a tray
            } else {
                String bus = System.getenv("DBUS_SESSION_BUS_ADDRESS");
                if (limn.backend.lwjgl.a11y.linux.PortalAppearanceWatch.canWatch(bus)) {
                    portalWatch = new limn.backend.lwjgl.a11y.linux.PortalAppearanceWatch(bus,
                            read -> uiRuntime.post(() -> {
                                if (!terminated) {
                                    limn.scene.SystemPreferences.report(read);
                                }
                            }));
                    limn.concurrent.internal.Threads.daemon(
                            limn.backend.lwjgl.a11y.linux.PortalAppearanceWatch.THREAD_NAME, portalWatch);
                    // The portal answers in milliseconds; waiting for it here is what lets an
                    // application read the desktop's preferences right after this constructor.
                    limn.scene.SystemPreferences first = portalWatch.awaitFirst(PORTAL_FIRST_READING_MILLIS);
                    if (first != null) {
                        limn.scene.SystemPreferences.report(first);
                    }
                }
            }
        } catch (RuntimeException | LinkageError error) {
            LOG.log(Level.WARNING, "the system's appearance and motion preferences cannot be read", error);
        }
    }

    /** A new reading after the platform said a preference changed (macOS and Windows). */
    private void readSystemPreferences() {
        if (terminated) {
            return;
        }
        try {
            limn.scene.SystemPreferences.report(Platform.current().isMacOs()
                    ? MacSystemPreferences.read() : WindowsSystemPreferences.read());
        } catch (RuntimeException | LinkageError error) {
            LOG.log(Level.WARNING, "the system's preferences could not be read again", error);
        }
    }

    /** The user closed {@code window}: its handler and policy decide, after the poll that said so. */
    void userClosed(LwjglWindow window) {
        if (!terminated) {
            ending.userClosed(window);
        }
    }

    /** {@code window} was given the keyboard: it is the front window now. */
    void toFront(LwjglWindow window) {
        if (frontToBack.remove(window)) {
            frontToBack.add(0, window);
        }
    }

    /** Whether another open window registered {@code window} as its own (a dialog, a menu). */
    private boolean owned(LwjglWindow window) {
        for (LwjglWindow other : windows) {
            if (other != window && !other.closeRequested() && other.ownsPopup(window)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Draws and presents every window's pending frame now, then re-presents each
     * so both of its buffers hold it. UI thread only.
     *
     * <p>Called immediately before a native call that parks the UI thread for an
     * unbounded time: a system file chooser, which returns only when the user
     * picks or cancels. While that call is on the stack no GLFW callback fires,
     * so the frame the loop would have drawn on this iteration never happens and
     * the compositor keeps showing whatever was swapped last. Presenting here is
     * what decides <em>which</em> picture the user stares at: an event handler
     * dispatches the button's release and its click in the same batch, so
     * without this the frozen window still shows the button pressed. Both
     * buffers are filled because a long freeze is exactly when a compositor
     * surfacing the one-frame-old back buffer becomes visible.
     *
     * <p>No window takes vsync: the pacing the loop grants to one window per
     * iteration exists to throttle a render burst, and there is no next
     * iteration to throttle; blocking on a vblank here would only delay the
     * chooser.
     */
    void presentBeforeBlocking() {
        uiRuntime.checkUiThread();
        for (LwjglWindow window : List.copyOf(windows)) {
            if (window.closeRequested()) {
                continue;
            }
            try {
                if (window.frameRequested()) {
                    window.renderNow(false);
                }
                window.syncBuffers(false);
            } catch (Crashes.ShutdownRequested shutdown) {
                throw shutdown;
            } catch (Throwable error) {
                // A paint that throws must not swallow the dialog the caller
                // asked for: contain it exactly as the loop's frame phase does,
                // leave the frame pending, and let the chooser open anyway.
                if (!Crashes.dispatch(CrashPhase.FRAME, error)) {
                    throw Crashes.shutdownRequested(error);
                }
                window.requestFrame();
            }
        }
    }

    private void destroyClosedWindows() {
        // Two phases: destroy() runs arbitrary app callbacks (a dialog result
        // completing, a scene teardown) that may create or close windows;
        // mutating 'windows' inside a live iterator is a CME. Snapshot the
        // dying windows, drop them from the list FIRST (callbacks see a
        // consistent list), then destroy. Windows closed by those callbacks
        // are flagged and picked up by the next sweep.
        List<LwjglWindow> closing = null;
        closeWaiting = false;
        for (int i = 0; i < windows.size(); i++) {
            LwjglWindow window = windows.get(i);
            if (window.closeRequested() && window.closeWaitsForFullscreen()) {
                closeWaiting = true; // closed once AppKit's animation ends; see the loop's sleep
                continue;
            }
            if (window.closeRequested()) {
                if (closing == null) {
                    closing = new ArrayList<>();
                }
                closing.add(window);
            }
        }
        if (closing == null) {
            return;
        }
        // Whose keyboard goes with the windows that close: read before they are destroyed.
        LwjglWindow heir = null;
        boolean keyboardGoes = false;
        for (LwjglWindow window : closing) {
            if (window.hasTheKeyboard() && !window.isPopupWindow()) {
                keyboardGoes = true;
                LwjglWindow owner = ownerOf(window);
                if (owner != null && !closing.contains(owner)) {
                    heir = owner;
                }
            }
        }
        windows.removeAll(closing);
        frontToBack.removeAll(closing);
        if (macMenuBar != null) {
            closing.forEach(macMenuBar::closed);
        }
        if (keyboardGoes && heir == null) {
            for (LwjglWindow candidate : frontToBack) {
                if (!candidate.isPopupWindow() && candidate.isVisible() && !candidate.closeRequested()) {
                    heir = candidate; // no owner: the window that was in front of the others
                    break;
                }
            }
        }
        boolean poppedModal = false;
        for (LwjglWindow window : closing) {
            // A modal destroyed without an explicit popModal (e.g. its
            // parent closed) must still leave the modal stack; otherwise
            // it would keep blocking input forever.
            if (modalStack.isModal(window)) {
                modalStack.pop(window);
                poppedModal = true;
            }
            // In-scene modals this window hosted have no window of their own
            // to close; drop them so they stop blocking siblings forever.
            poppedModal |= modalStack.removeOwnedBy(window);
            window.destroy();
            ending.forget(window); // a question it never answered counts as allowed
            for (LwjglWindow owner : windows) {
                owner.unregisterChildPopup(window); // an owned window that closed leaves its owner's list
            }
        }
        if (heir != null && !heir.closeRequested() && !isInputBlocked(heir)) {
            // A window that had the keyboard closed, and the desktop does not always hand the
            // keyboard on by itself: on macOS the application was left with no window to type
            // in, and its menu bar fell back to the one an application with no window shows. It
            // goes to the window that owned the one that closed, or to the one in front.
            heir.focus();
        }
        if (poppedModal) {
            focusTopModal();
        }
    }

    @Override
    public void pushModal(NativeWindow modal, @Nullable NativeWindow parent) {
        uiRuntime.checkUiThread();
        modalStack.push(modal, parent);
        focusTopModal();
        requestFrameAll(); // repaint every window so blocked ones dim in
    }

    @Override
    public void popModal(NativeWindow modal) {
        uiRuntime.checkUiThread();
        modalStack.pop(modal);
        focusTopModal();
        requestFrameAll(); // repaint so released windows undim
    }

    @Override
    public BackendPeer.SceneModalHandle pushSceneModal(NativeWindow owner, boolean toolkitScope) {
        uiRuntime.checkUiThread();
        LwjglWindow ownerWin = (LwjglWindow) owner;
        // The token IS the modal identity; the owner is exempted so it stays
        // interactive (its overlay blocks its own content), while its siblings,
        // owned popups (window scope) or every window (toolkit scope), lock.
        SceneModalToken token = new SceneModalToken(ownerWin);
        modalStack.push(token, toolkitScope ? null : ownerWin, ownerWin);
        focusTopModal();
        requestFrameAll();
        return () -> {
            uiRuntime.checkUiThread();
            modalStack.pop(token);
            focusTopModal();
            requestFrameAll();
        };
    }

    private void requestFrameAll() {
        for (LwjglWindow window : windows) {
            window.requestFrame();
        }
    }

    /** @return whether {@code window} is one of the active modals */
    boolean isModal(LwjglWindow window) {
        return modalStack.isModal(window);
    }

    /** @return whether {@code window}'s input is currently blocked by a modal */
    boolean isInputBlocked(LwjglWindow window) {
        if (modalStack.isEmpty()) {
            return false;
        }
        return modalStack.isBlocked(window,
                (parent, w) -> parent == w
                        || (parent instanceof LwjglWindow p && p.ownsPopup((LwjglWindow) w)),
                (host, w) -> host == w
                        || (host instanceof LwjglWindow h && h.ownsTransientPopup((LwjglWindow) w)));
    }

    @Override
    public void signalModalBlocked() {
        uiRuntime.checkUiThread();
        onBlockedClick();
    }

    /**
     * The OS activated a modal-blocked window (focus-stealing click/raise).
     * Immediately hand activation back to the modal that blocks it: the window
     * that stole focus must never keep it, so the modal in front stays put
     * instead of flickering. No beep/attention here (that's for a real click).
     */
    void onBlockedWindowActivated(LwjglWindow window) {
        LwjglWindow top = focusTargetOf(modalStack.topModal());
        if (top != null && top != window) {
            top.focusNative();
        }
    }

    /** A click landed on a modal-locked window: raise the modal, attention, beep. */
    void onBlockedClick() {
        LwjglWindow top = focusTargetOf(modalStack.topModal());
        if (top != null) {
            top.focusNative();
            top.requestAttention();
        }
        audio.play(blockedClickTone, 0.7f, false);
    }

    /**
     * Hands focus to the top modal, and keeps the always-on-top band clear enough
     * for it to actually reach the front.
     *
     * <p>Focusing raises a window over ordinary ones but never over a floating one,
     * so when the new top modal's surface is an ordinary window (an in-scene
     * dialog's host), every floating modal has to step down first. When the new top
     * is itself floating, nothing steps down: floating windows order among
     * themselves, so focusing is enough, and the modals below stay visible above the
     * window they are blocking instead of disappearing behind it.
     */
    private void focusTopModal() {
        Object top = modalStack.topModal();
        boolean topFloats = top instanceof LwjglWindow window && window.floatsByConfig();
        for (LwjglWindow window : windows) {
            if (modalStack.isModal(window)) {
                window.setFloating(window == top || topFloats);
            }
        }
        LwjglWindow target = focusTargetOf(top);
        if (target != null) {
            target.focusNative();
        }
    }

    /** The window to focus for a modal: itself for a native window, the host for a scene modal. */
    private static LwjglWindow focusTargetOf(Object modal) {
        if (modal instanceof LwjglWindow window) {
            return window;
        }
        if (modal instanceof SceneModalToken token) {
            return token.owner();
        }
        return null;
    }

    /** Identity of an in-scene modal on the modal stack; carries its host window. */
    private record SceneModalToken(LwjglWindow owner) {
    }

    @Override
    public limn.backend.RenderStats renderStats() {
        uiRuntime.checkUiThread();
        limn.backend.RenderStats total = limn.backend.RenderStats.EMPTY;
        for (LwjglWindow window : windows) {
            total = total.plus(window.renderStats());
        }
        return total;
    }

    @Override
    public limn.render3d.Render3DStats render3DStats() {
        uiRuntime.checkUiThread();
        limn.render3d.Render3DStats total = limn.render3d.Render3DStats.EMPTY;
        for (LwjglWindow window : windows) {
            total = total.plus(window.render3DStats());
        }
        return total;
    }

    @Override
    public java.util.List<limn.backend.Display> displays() {
        uiRuntime.checkUiThread();
        java.util.List<limn.backend.Display> out = new ArrayList<>();
        PointerBuffer monitors = glfwGetMonitors();
        if (monitors != null) {
            for (int i = 0; i < monitors.limit(); i++) {
                out.add(new LwjglDisplay(monitors.get(i), i, this));
            }
        }
        return out;
    }

    @Override
    public limn.backend.@Nullable Display primaryDisplay() {
        uiRuntime.checkUiThread();
        long primary = glfwGetPrimaryMonitor();
        return primary == NULL ? null : displayFor(primary);
    }

    /** Wraps a GLFW monitor handle, resolving its index for a stable {@link limn.backend.Display#id()}. */
    LwjglDisplay displayFor(long monitor) {
        int index = 0;
        PointerBuffer monitors = glfwGetMonitors();
        if (monitors != null) {
            for (int i = 0; i < monitors.limit(); i++) {
                if (monitors.get(i) == monitor) {
                    index = i;
                    break;
                }
            }
        }
        return new LwjglDisplay(monitor, index, this);
    }

    @Override
    public void stop() {
        running = false;
        wakeLoop();
    }

    /** How long after the user acted outside our windows a window may still ride on it. */
    private static final long CONSENT_NANOS = 5_000_000_000L;
    private @Nullable String consentToken;
    private long consentAt;
    private boolean consented;

    /**
     * Notes that the user just acted on something of this application's outside its windows, a
     * tray's icon or an item of its menu, with the token the desktop gave for it if it gave one.
     * A window brought in front soon after does it with that proof. UI thread.
     */
    void userActed(@Nullable String token) {
        uiRuntime.checkUiThread();
        consentToken = token;
        consentAt = System.nanoTime();
        consented = true;
    }

    /** @return whether the user acted outside our windows a moment ago */
    boolean userJustActed() {
        return consented && System.nanoTime() - consentAt < CONSENT_NANOS;
    }

    /** @return the token of that action, or null when the desktop gave none */
    @Nullable String consentToken() {
        return userJustActed() ? consentToken : null;
    }

    /** {@code -Dlimn.application.name}: the application's name for a launch that passes none. */
    private static final String NAME_PROPERTY = "limn.application.name";

    /** Whether the application's package makes it an agent on macOS: no Dock icon, no bar of its own. */
    private boolean macAgent;

    /** The system's menu bar on macOS, or {@code null}: another system, an agent, or the property that says no. */
    private @org.jspecify.annotations.Nullable MacMenuBar macMenuBar;

    @Override
    public limn.backend.spi.@org.jspecify.annotations.Nullable SystemMenuBar systemMenuBar() {
        return macMenuBar;
    }

    /** Opens an autorelease pool for one turn of the loop; nothing where the system has none. */
    private static long openTurnPool() {
        if (!Platform.current().isMacOs() || !ObjC.isAvailable()) {
            return 0;
        }
        return ObjC.msg(ObjC.msg(ObjC.cls("NSAutoreleasePool"), "alloc"), "init");
    }

    /** Drains the pool {@link #openTurnPool} opened, and with it what the turn's calls were handed. */
    private static void closeTurnPool(long pool) {
        if (pool != 0) {
            ObjC.msgVoid(pool, "drain");
        }
    }

    /** @return the capabilities windows of one kind of context share; see {@link GlCapabilitiesCache} */
    /** @return what notices lost contexts; for tests */
    ContextLossWatch lossWatch() {
        return lossWatch;
    }

    GlCapabilitiesCache<Object> glCapabilities() {
        return glCapabilities;
    }

    /**
     * Draws into a picture off screen: inside a frame in the frame's own context, which stays
     * current; otherwise in the context of the first open window that can draw. Null with no such
     * window.
     */
    /**
     * A picture off screen, drawn again once when its text asked for fallback faces still loading:
     * a window heals such boxes at its next frame, a picture keeps them, and the first picture of a
     * server is often the first text in a script the default face lacks.
     */
    private limn.graphics.@org.jspecify.annotations.Nullable Image paintOffscreen(int width, int height,
            float scale, java.util.function.Consumer<limn.graphics.Canvas> painter) {
        int faces = fontStore.landings(); // a picture drawn inside this painter may settle them first
        limn.graphics.Image picture = paintOffscreenOnce(width, height, scale, painter);
        if (picture == null) {
            return null;
        }
        fontStore.settleNow();
        return fontStore.landings() != faces ? paintOffscreenOnce(width, height, scale, painter) : picture;
    }

    private limn.graphics.@org.jspecify.annotations.Nullable Image paintOffscreenOnce(int width, int height,
            float scale, java.util.function.Consumer<limn.graphics.Canvas> painter) {
        if (GlCanvas.current() != null) {
            return GlOffscreen.paintHere(fontStore, width, height, scale, painter);
        }
        for (LwjglWindow window : windows) {
            limn.graphics.Image picture = window.paintOffscreen(width, height, scale, painter);
            if (picture != null) {
                return picture;
            }
        }
        if (offscreen == null) {
            offscreen = new OffscreenContext(fontStore, headless);
        }
        limn.graphics.Image picture = offscreen.paint(width, height, scale, painter);
        if (picture == null && !offscreenFailureLogged) {
            offscreenFailureLogged = true;
            LOG.log(Level.WARNING, "no picture can be drawn off screen: {0}", offscreen.failure());
        }
        return picture;
    }

    /**
     * A canvas surface: of the frame's context inside a frame, of the backend's own context outside
     * every frame (the one a picture off screen falls back to), made now if it has not been.
     */
    private limn.graphics.CanvasSurface createCanvasSurface(int width, int height) {
        GlCanvas frame = GlCanvas.current();
        if (frame != null) {
            return frame.surfaceHome().create(width, height);
        }
        if (offscreen == null) {
            offscreen = new OffscreenContext(fontStore, headless);
        }
        return offscreen.surfaces().create(width, height);
    }

    /** The backend's own context for pictures off screen, made when no window can draw one. */
    private @org.jspecify.annotations.Nullable OffscreenContext offscreen;
    private boolean offscreenFailureLogged;

    /** @return the windows that are open, for the menu bar's rule of which bar is shown */
    List<LwjglWindow> openWindows() {
        return windows;
    }

    /** @return the window {@code window} is a popup of or is owned by, or {@code null} */
    @org.jspecify.annotations.Nullable LwjglWindow ownerOf(LwjglWindow window) {
        for (LwjglWindow candidate : windows) {
            if (candidate != window && candidate.ownsPopup(window)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Whether a dialog, as a window or drawn in a scene, keeps {@code window}'s commands out of
     * reach: {@code window} is the dialog, or is one it blocks. A menu or a dropdown that holds
     * the keyboard as a modal does is no dialog.
     */
    boolean aDialogKeepsOutOfReach(LwjglWindow window) {
        for (ModalStack.Active active : modalStack.active()) {
            Object modal = active.modal();
            if (modal instanceof LwjglWindow popup && popup.isPopupWindow()) {
                continue;
            }
            Object parent = active.parent();
            if (modal == window || parent == null || parent == window
                    || modal instanceof SceneModalToken token && token.owner() == window
                    || parent instanceof LwjglWindow owner && owner.ownsPopup(window)) {
                return true;
            }
        }
        return false;
    }

    /** @return the application's name as the system's menu bar should write it in its items */
    String applicationNameForTheSystem() {
        String given = applicationName;
        if (given != null) {
            return given;
        }
        String shown = MacApplication.shownName();
        return shown != null ? shown : applicationName();
    }

    /** The trays made and not yet disposed, so that closing takes their icons away. */
    private final List<TrayPeer> trays = new ArrayList<>();

    @Override
    public TrayPeer createTray(String id, TrayHost host) {
        uiRuntime.checkUiThread();
        if (headless) {
            return TrayPeer.NONE; // no display, so no tray to show an icon in
        }
        TrayPeer made = platformTray(id, host);
        if (made == TrayPeer.NONE) {
            return made;
        }
        TrayPeer tracked = new TrayPeer() {
            @Override
            public void update(TrayState state) {
                made.update(state);
            }

            @Override
            public void hide() {
                made.hide();
            }

            @Override
            public boolean isAvailable() {
                return made.isAvailable();
            }

            @Override
            public void dispose() {
                trays.remove(this);
                made.dispose();
            }
        };
        trays.add(tracked);
        return tracked;
    }

    private TrayPeer platformTray(String id, TrayHost host) {
        if (terminated) {
            return TrayPeer.NONE;
        }
        if (Platform.current().isWindows()) {
            return new WindowsTray(id, host, uiRuntime::post);
        }
        if (Platform.current().isMacOs()) {
            return MacTray.canShow() ? new MacTray(id, host, uiRuntime::post) : TrayPeer.NONE;
        }
        if (Platform.current().isLinux()) {
            return StatusNotifierTray.create(id, host, uiRuntime::post, System.getenv("DBUS_SESSION_BUS_ADDRESS"),
                    this::userActed);
        }
        return TrayPeer.NONE;
    }

    @Override
    public void close() {
        if (terminated) {
            return;
        }
        uiRuntime.checkUiThread();
        running = false;
        for (TrayPeer tray : List.copyOf(trays)) {
            tray.dispose();   // an icon left behind would outlive the process on some systems
        }
        if (macMenuBar != null) {
            macMenuBar.dispose();
        }
        trays.clear();
        if (offscreen != null) {
            offscreen.dispose();
            offscreen = null;
        }
        if (systemClipboard != null) {
            // Its thread, and what it holds of the display while that is still open (on Wayland,
            // the pointer, keyboard and pinch of its own on GLFW's connection).
            systemClipboard.close();
            systemClipboard = null;
        }
        if (Platform.current().isMacOs()) {
            MacQuitCommand.forget(quitCommand);
            MacSystemPreferences.forget(preferencesChanged);
        }
        if (windowsPreferences != null) {
            windowsPreferences.close();
            windowsPreferences = null;
        }
        if (portalWatch != null) {
            portalWatch.stop();
            portalWatch = null;
        }
        limn.scene.SystemPreferences.report(limn.scene.SystemPreferences.NONE);
        for (LwjglWindow window : windows) {
            window.destroy();
        }
        windows.clear();
        frontToBack.clear();
        terminated = true;
        Ui.uninstall(uiRuntime);
        limn.graphics.TextRulers.uninstall(textRuler);
        limn.backend.spi.GlyphOutlines.uninstall(glyphOutlines);
        limn.backend.spi.OffscreenPainter.uninstall(offscreenPainter);
        limn.graphics.Fonts.uninstallCatalog(fontCatalog);
        limn.graphics.Fonts.uninstallLoader(fontLoader);
        limn.graphics.Images.uninstallDecoder(imageDecoder);
        limn.graphics.SvgIcon.uninstallRenderer(svgRenderer);
        // Each window's Gl3DContext was disposed by its GlCanvas in destroy() above
        // (with its context current); the router is stateless, so just drop it.
        limn.render3d.Graphics3D.uninstall(graphics3d);
        // Each window's GlVideoContext was disposed by its GlCanvas above, with
        // that window's context current; this router holds nothing of its own.
        limn.video.VideoSurfaces.uninstall(videoSurfaces);
        // Each context's canvas surfaces went with its canvas, the backend's own context's included.
        limn.graphics.CanvasSurfaces.uninstall(canvasSurfaces);
        Sounds.uninstallEngine(audio);
        Sounds.uninstallDecoder(audioDecoder);
        audio.close();
        uiRuntime.close();
        textRuler.close(); // its native shaping buffers, before the store it shaped from
        fontStore.close();
        for (Long handle : cursors.values()) {
            glfwDestroyCursor(handle); // glfwDestroyCursor(NULL) is a documented no-op
        }
        cursors.clear();
        imageCursors.destroyAll();
        org.lwjgl.glfw.GLFWMonitorCallback monitors = org.lwjgl.glfw.GLFW.glfwSetMonitorCallback(null);
        if (monitors != null) {
            monitors.free();
        }
        if (Platform.current().isLinux()) {
            keepEglLoaded();
        }
        glfwTerminate();
        GLFWErrorCallback previous = glfwSetErrorCallback(null);
        if (previous != null) {
            previous.free();
        }
    }

    /**
     * Keeps the system's EGL library, where the windowing library loaded it (with no display, or on
     * Wayland), in the process after {@code glfwTerminate} unloads it: the library leaves a destructor
     * of its own with the UI thread, which ran into unmapped code when that thread ended after a
     * normal return from {@code main}, and the process died with a segmentation fault at its exit.
     * {@code RTLD_NOLOAD} loads nothing where the library is not there.
     */
    private static void keepEglLoaded() {
        org.lwjgl.system.linux.DynamicLinkLoader.dlopen("libEGL.so.1",
                org.lwjgl.system.linux.DynamicLinkLoader.RTLD_NOW
                        | org.lwjgl.system.linux.DynamicLinkLoader.RTLD_NOLOAD
                        | org.lwjgl.system.linux.DynamicLinkLoader.RTLD_NODELETE);
    }

    private void ensureOpen() {
        Checks.notClosed(terminated, "the backend");
    }
}
