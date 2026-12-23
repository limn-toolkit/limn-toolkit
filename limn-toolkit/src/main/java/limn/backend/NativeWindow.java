package limn.backend;

import org.jspecify.annotations.Nullable;
import limn.backend.spi.WindowPeer;

/**
 * A top-level native window. Sizes exposed to the toolkit are in <em>logical
 * points</em>; the backend multiplies by the monitor's {@linkplain
 * #contentScale() content scale} (a float: 1.0, 1.25, 1.5, 2.0…) to obtain
 * physical framebuffer pixels. All methods are UI-thread-only unless noted.
 *
 * <p>This is the application's view of a window, which the 1.0 contract freezes. What the toolkit
 * asks of a window below it (input, frames, the input method, owned popups) is
 * {@link WindowPeer}'s, in the incubating layer; every window is one, which is why this interface
 * is sealed: an application uses windows, and a backend implements them there.
 */
public sealed interface NativeWindow extends AutoCloseable permits WindowPeer {

    /** Notified when the window moves to a monitor with a different content scale. */
    @FunctionalInterface
    interface ContentScaleListener {
        void onContentScaleChanged(float newScale);
    }

    /** @return the current title */
    String title();

    /** Sets the native title bar text. */
    void setTitle(String title);

    /** @return width in logical points (framebuffer width ÷ content scale) */
    float logicalWidth();

    /** @return height in logical points (framebuffer height ÷ content scale) */
    float logicalHeight();

    /** @return framebuffer width in physical pixels */
    int framebufferWidth();

    /** @return framebuffer height in physical pixels */
    int framebufferHeight();

    /**
     * @return the content scale in effect for this window: the monitor's, or
     *         the {@linkplain #overrideContentScale(float) forced} one.
     *         Fractional values (1.25, 1.5, 1.75) are first-class citizens,
     *         never assume integer
     */
    float contentScale();

    /**
     * Forces the rendering content scale, ignoring the monitor's. Screenshot
     * scenes use it to validate 1.0/1.25/1.5/2.0 rendering on any monitor.
     * Pass {@code 0} to return to the monitor scale.
     */
    void overrideContentScale(float scale);

    /** Resizes the window to the given size in logical points. */
    void setSize(int width, int height);

    /**
     * Constrains user resizing to the given bounds in logical points; pass
     * {@code <= 0} for any bound to leave it unconstrained. Only affects
     * interactive resizes; {@link #setSize} is not clamped. A window made from a
     * {@link WindowConfig} with {@link WindowConfig#minSize} or {@link WindowConfig#maxSize}
     * starts with those. The default implementation ignores it (headless/embedding).
     * UI thread only.
     */
    default void setSizeLimits(int minWidth, int minHeight, int maxWidth, int maxHeight) {
    }

    /**
     * Constrains user resizing to {@code limits}, as the four numbers do, with the open bounds
     * said by name: {@code window.setSizeLimits(SizeLimits.atLeast(480, 360))}, and
     * {@link SizeLimits#NONE} to lift them. UI thread only.
     *
     * @param limits the bounds, in logical points
     */
    default void setSizeLimits(SizeLimits limits) {
        setSizeLimits(limits.minWidth(), limits.minHeight(), limits.maxWidth(), limits.maxHeight());
    }

    /**
     * @return the bounds the user may resize this window within, as its configuration or the last
     *         {@link #setSizeLimits} set them; {@link SizeLimits#NONE} where the implementation
     *         keeps none (headless, embedding)
     */
    default SizeLimits sizeLimits() {
        return SizeLimits.NONE;
    }

    /**
     * Sets the window icon (title bar / taskbar) from one or more candidate
     * sizes; the platform picks the closest (16–48px covers the common slots).
     * No-op where the platform has no per-window icons (macOS uses the app
     * bundle's icon; a Wayland desktop shows the application entry's). The
     * default implementation ignores it (headless/embedding). UI thread only.
     */
    default void setIcon(limn.graphics.Image... icons) {
    }

    /**
     * Sets the handler asked whether this window may close: when the <em>user</em> closes it (the
     * OS close button, Alt-F4, Cmd-W), and when the application is ending
     * ({@link Backend#requestQuit()}). It answers through the {@link CloseRequest} it is handed, at
     * once or later, so an "unsaved changes" dialog can decide. With no handler, the window agrees.
     * A program's {@link #requestClose()} bypasses it. {@code null} clears. UI thread only.
     *
     * <p>A window created with an owner ({@link WindowConfig#popup(NativeWindow, int, int)} or
     * {@link WindowConfig#ownedBy}: a native dialog, a menu) is not asked when the application ends: its owner speaks for it, and it closes with it.
     *
     * <p>No default: a backend that ignored it lost an application's "unsaved changes"
     * veto silently. A backend with no close gesture of its own (headless, embedded) keeps the
     * handler, asks it only when the application ends, and says so in its implementation.
     *
     * @param handler the handler, or {@code null} for none
     */
    void setCloseRequestHandler(@Nullable CloseRequestHandler handler);

    /** @return the handler set with {@link #setCloseRequestHandler}, or {@code null} for none */
    @Nullable CloseRequestHandler closeRequestHandler();

    /**
     * Sets what a user's close does once it is allowed: dispose the window (the default), hide it,
     * or end the application. A program's {@link #requestClose()} disposes whatever this says. UI
     * thread only.
     *
     * @param policy the policy; never {@code null}
     * @throws NullPointerException if {@code policy} is {@code null}
     */
    void setClosePolicy(ClosePolicy policy);

    /** @return what a user's close does; {@link ClosePolicy#DISPOSE} unless set */
    ClosePolicy closePolicy();

    /**
     * Shows the window. A window nothing has been drawn in yet appears with its first frame and not
     * before, so that it is never on screen empty, where the desktop and a screen reader take it for
     * a window that does not answer; {@link #isVisible()} answers {@code true} from this call on.
     * A window that has drawn appears at once. Nothing on a closed window. UI thread only.
     */
    void show();

    /**
     * Hides the window without closing it, and withdraws a {@link #show()} that was waiting for the
     * first frame. UI thread only.
     */
    void hide();

    /**
     * Minimizes the window: it leaves the screen and stays in the desktop's dock or task bar,
     * from where the user brings it back. Unlike {@link #hide}, the user can reach it again
     * without the application's help. UI thread only.
     *
     * <p>The default does nothing, which is the answer of a window with no desktop under it;
     * so do {@link #maximize}, {@link #restore} and the two readings beside them.
     */
    default void minimize() {
    }

    /**
     * Maximizes the window: it fills the screen's work area, keeping its frame. A window in
     * fullscreen is left as it is. UI thread only.
     */
    default void maximize() {
    }

    /**
     * Puts a minimized or a maximized window back to the size and the place it had before.
     * A window that is neither is left as it is. UI thread only.
     */
    default void restore() {
    }

    /**
     * @return whether the window is minimized now. Under Wayland a client is not told, and the
     *         answer is {@code false}
     */
    default boolean isMinimized() {
        return false;
    }

    /** @return whether the window is maximized now */
    default boolean isMaximized() {
        return false;
    }

    /**
     * @return the window's content's place and size in native screen coordinates: {@link #screenX},
     *         {@link #screenY}, and its logical size by {@link #logicalToScreenFactor}. UI thread only
     */
    default ScreenRect bounds() {
        float toScreen = logicalToScreenFactor();
        return new ScreenRect(screenX(), screenY(), Math.round(logicalWidth() * toScreen),
                Math.round(logicalHeight() * toScreen));
    }

    /**
     * @return where the window is, how large and in which state, now. UI thread only
     */
    default WindowState state() {
        return new WindowState(isVisible(), isMinimized(), isMaximized(), isFullscreen(), bounds());
    }

    /**
     * Observes the window's state: the listener is told each time the window is shown or
     * hidden, minimized, maximized or restored, enters or leaves fullscreen, is moved or changes
     * size, whether the application did it or the user. It is told on the UI thread, after the
     * change and once for it, with the state as it then is; a window the user drags or resizes
     * tells it at each place and size along the way.
     *
     * <p>The default tells nothing, which is the answer of a window with no desktop under it.
     *
     * @param listener what to tell
     * @return a handle that unsubscribes; cancelling it twice is a no-op. UI thread only
     */
    default limn.concurrent.Subscription observeState(java.util.function.Consumer<WindowState> listener) {
        java.util.Objects.requireNonNull(listener, "listener");
        return () -> { };
    }

    /**
     * Brings the window in front of the others and gives it the keyboard, whatever state it is
     * in: shown if it was hidden, restored if it was minimized. It is what a click on an
     * application's tray icon or on a "show the window" command calls. Whether a window may come
     * in front of another application's is the desktop's to allow, as for {@link #focus}.
     * UI thread only.
     */
    default void toFront() {
        if (isMinimized()) {
            restore();
        }
        show();
        focus();
    }

    /**
     * Sets the whole-window opacity in {@code [0..1]} at the compositor level,
     * the fade primitive behind {@link limn.scene.Scene#fadeWindow}. Affects
     * the entire window uniformly, decorations included. A no-op where the
     * platform's compositor does not support per-window opacity, and under
     * Wayland, which gives a program none; the default implementation ignores
     * it (headless/embedding). UI thread only.
     */
    default void setOpacity(float opacity) {
    }

    /**
     * Sets the mouse cursor shown while the pointer is over this window. The
     * scene calls this as the hovered widget changes; {@code null} or
     * {@link Cursor#DEFAULT} restores the plain arrow. A shape the platform
     * cannot provide falls back to the arrow. The default implementation ignores
     * it (headless/embedding). UI thread only.
     */
    default void setCursor(@Nullable Cursor cursor) {
    }

    /** Brings this window to the front and gives it input focus. UI thread only. */
    void focus();

    /**
     * @return whether the window is shown: on screen, or about to be with its first frame (see
     *         {@link #show()}). {@code false} once hidden or closed
     */
    boolean isVisible();

    /** @return whether this window has already been closed/destroyed */
    boolean isClosed();

    /**
     * Makes the window fullscreen on the monitor it occupies, in one of two ways, chosen by whether
     * the call names a display mode.
     *
     * <p><b>Naming no mode</b>, {@code width}, {@code height} and {@code refreshRate} all &le; 0 as
     * {@link #enterFullscreen()} passes them, leaves the display in the mode it is in, which is
     * the fullscreen a document, a dashboard or any application that is not a game wants:
     * <ul>
     *   <li><b>macOS</b>: native fullscreen, what the green button and Control-Command-F do. The
     *       window moves to a Space of its own with an animation of most of a second, the menu bar
     *       and the title bar slide in when the pointer reaches the top of the screen, and the
     *       person can leave it the way they leave any application's. This call returns before the
     *       animation ends, and the window reports its new size when AppKit resizes it.</li>
     *   <li><b>Windows and X11</b>: a borderless window covering the monitor at the mode it is
     *       in, on X11 through the window manager's fullscreen state where it has one.</li>
     *   <li><b>Wayland</b>: the compositor's fullscreen.</li>
     * </ul>
     *
     * <p><b>Naming a mode</b>, a size or a refresh rate or both, is the exclusive fullscreen a game
     * asks for: the display is switched to the mode it lists nearest to the one named, which
     * holds the application for a noticeable moment each way (more than half a second on a Mac),
     * and is switched back by {@link #exitFullscreen()}. A dimension &le; 0 beside a named one is
     * the current one. The size is in screen coordinates, as a {@link Resolution}'s is: pixels on
     * Windows, X11 and Wayland, points on macOS. On macOS the window covers the menu bar and the
     * Dock and has no Space of its own; the mode a Retina display is in is usually not one it can
     * be switched to, so naming the current mode switches to another. Wayland lets no application
     * change the display's mode, and there the window is fullscreen at the compositor's whatever
     * is named.
     *
     * <p><b>Losing the focus</b> tells the two apart. A window at a named mode is minimized when
     * another window takes the focus, on every platform, and a switched mode is switched back until
     * the window is restored, which is what a game wants when the person switches away from it. A
     * window at the mode the display is in is not: on Windows, X11 and Wayland it stays fullscreen
     * behind the window that took the focus, as a browser's fullscreen does, and the person comes
     * back to it as they left it; on macOS the person moves to another Space and back.
     *
     * <p>A window already fullscreen one way and asked for the other leaves the first: a switched
     * mode is switched back before native fullscreen begins, and native fullscreen is left, with
     * its animation, before the mode is switched. The windowed position and size are remembered
     * for {@link #exitFullscreen()}. UI thread only.
     *
     * @param width       width in screen coordinates, or &le; 0 to name none
     * @param height      height in screen coordinates, or &le; 0 to name none
     * @param refreshRate refresh rate in Hz, or &le; 0 to name none
     */
    void enterFullscreen(int width, int height, int refreshRate);

    /**
     * Makes the window fullscreen without changing the display's mode: native fullscreen on macOS,
     * a borderless window covering the monitor at its current mode on Windows and X11, and the
     * compositor's fullscreen on Wayland. The fullscreen of an application rather than a game: it
     * is not minimized when another window takes the focus, but stays fullscreen behind it. See
     * {@link #enterFullscreen(int, int, int)}. UI thread only.
     */
    default void enterFullscreen() {
        enterFullscreen(0, 0, 0);
    }

    /**
     * Makes the window fullscreen at {@code mode}, switching the display to it: the exclusive
     * fullscreen a game asks for, on every platform but Wayland, which changes no display's mode.
     * The normalized form of {@link #enterFullscreen(int, int, int)} that takes a
     * {@link Resolution}, such as one from {@code display().availableResolutions()}. To keep the
     * display as it is, call {@link #enterFullscreen()} instead: on macOS a Retina display's current
     * mode is usually not among those a switch can reach. The window is minimized when another
     * window takes the focus, and the display switched back until it is restored. UI thread only.
     *
     * @param mode the mode to switch to
     * @throws NullPointerException if {@code mode} is null, as it is from a display that lists none
     */
    default void enterFullscreen(Resolution mode) {
        java.util.Objects.requireNonNull(mode, "mode");
        enterFullscreen(mode.width(), mode.height(), mode.refreshRate());
    }

    /**
     * Leaves fullscreen of either kind, and does nothing for a window that is not fullscreen. A
     * switched mode is switched back and the windowed position and size asked for before this
     * returns, and given back as the window had them: where the window manager answers later, as
     * on X11, a window it gives back maximized when it was not, or elsewhere or at another size, is
     * asked once more when the answer comes. macOS native fullscreen is left with its animation,
     * after this returns, and is left whether the application or the person entered it. UI thread
     * only.
     */
    void exitFullscreen();

    /**
     * Whether the window is fullscreen, of either kind. On macOS that includes native fullscreen
     * the person entered with the green button, Control-Command-F or the menu, and the answer is
     * where the window is going rather than where its animation has got to: {@code true} from the
     * moment {@link #enterFullscreen()} returns or the person starts the animation, {@code false}
     * from the moment {@link #exitFullscreen()} returns or the person starts leaving. Elsewhere it
     * is whether this window was made fullscreen and has not been told to leave.
     *
     * <p>Each change of this answer is told to the window's {@linkplain WindowPeer#setInput input}, through
     * {@link limn.backend.spi.WindowInput#windowFullscreenChanged}, including the changes the person makes on
     * macOS. A window that can never be fullscreen never tells it.
     *
     * @return whether the window is, or is going to be, fullscreen
     */
    boolean isFullscreen();

    /**
     * @return whether this window is currently locked by an active modal (its
     *         input is ignored); the scene dims it while true
     */
    boolean isModalBlocked();

    /** @return the backend that owns this window (popup creation, shutdown) */
    Backend backend();

    /**
     * @return the platform's file and folder choosers, owned by this window; {@link FileDialogs#NONE}
     *         for a window with none (headless, embedded). No default: a backend that answered
     *         {@code NONE} by omission made every "Open…" in an application silently do nothing.
     *         UI thread only.
     */
    FileDialogs fileDialogs();

    /**
     * @return what hands an address or a file to the system this window is on;
     *         {@link Launcher#NONE} for a window with no desktop under it (headless, embedded).
     *         No default, for the reason {@link #fileDialogs()} has none: a link that silently
     *         opens nothing. UI thread only.
     */
    Launcher launcher();

    /**
     * @return what prints a PDF through the system's own print dialog, owned by this window;
     *         {@link Printer#NONE} for a window with no printing under it (headless, embedded).
     *         No default, for the reason {@link #launcher()} has none: a "Print…" that silently
     *         prints nothing. UI thread only.
     */
    Printer printer();

    /** @return the system clipboard */
    Clipboard clipboard();

    /** @return window x in native screen coordinates */
    int screenX();

    /** @return window y in native screen coordinates */
    int screenY();

    /** Moves the window (native screen coordinates; see {@link #logicalToScreenFactor()}). */
    void setScreenPosition(int x, int y);

    /**
     * Makes the window transparent to MOUSE input: clicks, wheel and hover pass
     * through to whatever sits beneath it, for overlay/HUD windows whose empty
     * (usually transparent) regions must not steal the desktop's mouse. While
     * enabled this window receives no mouse events at all; poll
     * {@link #cursorX()}/{@link #cursorY()} to decide when to turn it back off
     * (e.g. the cursor entered one of the overlay's visible items). Keyboard
     * focus is unaffected. No-op where the platform lacks support.
     */
    default void setMousePassthrough(boolean passthrough) {
    }

    /**
     * @return the cursor's current x in logical points relative to this
     *         window's content area; polled, so it works while unfocused or
     *         {@linkplain #setMousePassthrough(boolean) mouse-passthrough}
     *         (which mutes events). {@code NaN} when unsupported. UI thread only.
     */
    default float cursorX() {
        return Float.NaN;
    }

    /** @return the cursor's current y; see {@link #cursorX()} */
    default float cursorY() {
        return Float.NaN;
    }

    /**
     * Sets how this window treats the pointer: visibility, confinement,
     * relative capture. See each {@link PointerMode} constant; {@code null}
     * means {@link PointerMode#NORMAL}. In {@link PointerMode#RELATIVE} the
     * window stops receiving {@link limn.backend.spi.WindowInput#mouseMoved} and receives
     * {@link limn.backend.spi.WindowInput#mouseDelta} instead. Interactions that capture from a
     * widget must restore {@code NORMAL} when they end (release/EXIT/detach);
     * the mode is window state and survives the widget. No-op where
     * unsupported. UI thread only.
     */
    default void setPointerMode(@Nullable PointerMode mode) {
    }

    /** @return the current {@link PointerMode} (default {@link PointerMode#NORMAL}) */
    default PointerMode pointerMode() {
        return PointerMode.NORMAL;
    }

    /**
     * Shows a custom {@link ImageCursor} instead of the current standard
     * {@link #setCursor(Cursor) shape}; {@code null} clears it and restores the
     * last shape. The scene drives this from
     * {@link limn.scene.Widget#setImageCursor} hover resolution; call it
     * directly only in windowless/manual setups. UI thread only.
     */
    default void setImageCursor(@Nullable ImageCursor cursor) {
    }

    /**
     * Warps the pointer to ({@code x}, {@code y}) in logical points relative to
     * this window's content area. No input event is synthesized; the next real
     * mouse event reflects the new position. Useful with
     * {@link PointerMode#RELATIVE} interactions and edge-wrap schemes; may be
     * restricted by the platform while the window is unfocused, and does
     * nothing under Wayland, which lets no program move the pointer. UI thread
     * only.
     */
    default void setCursorPosition(float x, float y) {
    }

    /**
     * Raises this window above the OS chrome so it can cover the whole display.
     * On macOS the menu bar and Dock draw at window levels above an ordinary
     * always-on-top window, so a full-screen transparent overlay would otherwise
     * be occluded by them. When enabled the window floats above that chrome
     * (a cube can fly over the menu bar; transparent regions still show it
     * through, and {@linkplain #setMousePassthrough(boolean) passthrough} keeps
     * it clickable); disabling restores the normal always-on-top level. No-op
     * where the platform needs nothing extra to cover its chrome. UI thread only.
     */
    default void setAboveSystemChrome(boolean above) {
    }

    /**
     * @return multiplier from logical points to native screen coordinates
     *         (1.0 on macOS, the monitor scale on Windows/X11), for
     *         positioning popups relative to widget bounds
     */
    float logicalToScreenFactor();

    /**
     * @return the {@link Display} this window currently sits on (the monitor
     *         containing the window's centre), or {@code null} when
     *         headless/embedded. Its {@link Display#workArea()} is what external
     *         popups clamp against to stay on screen. UI thread only.
     */
    default @Nullable Display display() {
        return null;
    }

    /**
     * Captures the next rendered frame (post-flush, pre-swap) and hands the
     * pixels to {@code sink}: a per-window screenshot without touching the
     * frame callback, and without a file. Requests a frame, so it works on an
     * idle window. {@code sink} runs on the UI thread inside that frame.
     *
     * <p>The image is display-referred: it is what the composite produced, not
     * scene-referred content awaiting a display transform. See
     * {@link limn.backend.spi.GpuRenderer#captureFramebuffer(java.util.function.Consumer)}.
     */
    void captureNextFrame(java.util.function.Consumer<limn.graphics.Image> sink);

    /**
     * Captures the next rendered frame to a PNG file, creating the parent
     * directories if they are missing: the {@code --screenshot} path.
     */
    default void captureNextFrame(java.nio.file.Path pngFile) {
        java.util.Objects.requireNonNull(pngFile, "pngFile");
        captureNextFrame(image -> limn.graphics.Images.save(
                image, limn.graphics.ImageFormat.PNG, pngFile));
    }

    /**
     * @return the platform accessibility bridge for this window, or
     *         {@link AccessibilityBridge#NONE} when it has none.
     *
     *         <p>{@code default} on the merits rather than as a compatibility dodge: none is the
     *         <em>correct</em> behaviour for a window with no accessibility — a test double, an
     *         embedded surface, any future backend on its first day — and getting exactly zero cost
     *         by writing nothing is better than getting it by writing the same stub in each.
     */
    default AccessibilityBridge accessibility() {
        return AccessibilityBridge.NONE;
    }

    /**
     * Hands this window the platform accessibility bridge an application chose for it.
     *
     * <p>The other half of the seam above, and it was missing: an application could read what a
     * window's bridge was and had no way to say what it should be, so the per-platform bridges
     * ADR&nbsp;039 makes optional artifacts could be added to a classpath and never installed. It
     * is a setter and not a constructor argument because the Windows bridge needs
     * {@link #nativeHandle()} to exist before it can be made, and that handle is the window's.
     *
     * <p>{@code default} for the same reason the getter is: a window with no accessibility is a
     * correct window, and ignoring the offer is the correct thing for one to do.
     *
     * @param bridge what to hand a scene bound here, never {@code null}
     */
    default void setAccessibility(AccessibilityBridge bridge) {
    }

    /**
     * This window's handle in the platform's own terms: an {@code HWND} on Windows, an
     * {@code NSWindow} on macOS, an {@code xcb_window_t} or {@code wl_surface} on Linux.
     *
     * <p>Exists for one caller and should have no other: a platform accessibility bridge that has
     * to attach to the window itself. The Windows one replaces the window procedure to answer
     * {@code WM_GETOBJECT}; the macOS one will need the {@code NSWindow} to reach its content
     * view. Nothing in the toolkit reads this, and an application that finds itself wanting it for
     * anything else is describing a gap in this interface rather than a use for this method.
     *
     * @return the handle, or {@code 0} where there is none — a test double, an embedded surface, a
     *         platform this backend has not been taught
     */
    default long nativeHandle() {
        return 0;
    }

    /** Registers a listener for runtime monitor/content-scale changes. */
    void setContentScaleListener(ContentScaleListener listener);

    /**
     * Marks the window dirty so the loop renders a frame for it. UI thread
     * only: from a background thread, hop with
     * {@code Ui.post(window::requestFrame)}.
     */
    void requestFrame();

    /** Asks the window to close (processed by the event loop). Any-thread safe. */
    void requestClose();

    /** Same as {@link #requestClose()}; actual destruction happens in the loop/backend. */
    @Override
    void close();
}
