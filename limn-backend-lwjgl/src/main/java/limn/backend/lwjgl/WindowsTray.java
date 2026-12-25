package limn.backend.lwjgl;

import limn.backend.lwjgl.transfer.Ffi;
import limn.backend.spi.TrayHost;
import limn.backend.spi.TrayPeer;
import limn.backend.spi.TrayPicture;
import limn.backend.spi.MenuRow;
import limn.backend.spi.TrayState;
import limn.concurrent.internal.Threads;
import limn.graphics.Color;
import limn.graphics.Image;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.APIUtil;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.SharedLibrary;
import org.lwjgl.system.windows.MSG;
import org.lwjgl.system.windows.User32;
import org.lwjgl.system.windows.WNDCLASSEX;
import org.lwjgl.system.windows.WindowProc;
import org.lwjgl.system.windows.WindowsLibrary;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * A tray icon on Windows: an icon in the notification area, added through the shell on a hidden
 * window, with the system's popup menu.
 *
 * <p><b>A thread of its own</b>, with the hidden window and its message pump. The shell's
 * callbacks arrive there, and the popup menu is tracked there: the call that shows it returns
 * only when it closes, and on the UI thread that would hold every frame of the toolkit for as
 * long as a menu stays open. The UI thread hands this thread a state and posts it a message;
 * this thread asks the UI thread for the menu's rows, with a bounded wait, and posts it what the
 * user chose.
 *
 * <p><b>Pictures are drawn on the UI thread</b>, the icon's with the state that carries it and a
 * row's with the reading of the menu, and this thread hands the system what was drawn. An icon's
 * bitmap is asked for on the UI thread, and an icon that keeps to it, as an SVG one does, refuses
 * any other. When the system says the task bar may be another, in colour or in scale, this
 * thread asks the UI thread to draw the picture again.
 *
 * <p>The window is a top-level one, never shown: a window that only receives messages is not
 * told when the shell restarts, which is when an icon has to be added again.
 */
final class WindowsTray implements TrayPeer {

    private static final System.Logger LOG = System.getLogger(WindowsTray.class.getName());

    private static final int WM_NULL = 0x0000;
    private static final int WM_SETTINGCHANGE = 0x001A;
    private static final int WM_DISPLAYCHANGE = 0x007E;
    private static final int WM_CONTEXTMENU = 0x007B;
    private static final int WM_APP_ICON = 0x8000 + 1;
    private static final int WM_APP_UPDATE = 0x8000 + 2;
    private static final int WM_APP_END = 0x8000 + 3;
    private static final int NIN_SELECT = 0x0400;
    private static final int NIN_KEYSELECT = 0x0401;

    private static final int NIM_ADD = 0;
    private static final int NIM_MODIFY = 1;
    private static final int NIM_DELETE = 2;
    private static final int NIM_SETFOCUS = 3;
    private static final int NIM_SETVERSION = 4;
    private static final int NIF_MESSAGE = 0x1;
    private static final int NIF_ICON = 0x2;
    private static final int NIF_TIP = 0x4;
    private static final int NIF_SHOWTIP = 0x80;
    private static final int NOTIFYICON_VERSION_4 = 4;

    /** {@code NOTIFYICONDATAW} on 64-bit Windows, and where its members are. */
    static final int DATA_SIZE = 976;
    static final int DATA_HWND = 8;
    static final int DATA_ID = 16;
    static final int DATA_FLAGS = 20;
    static final int DATA_MESSAGE = 24;
    static final int DATA_ICON = 32;
    static final int DATA_TIP = 40;
    static final int DATA_VERSION = 816;
    /** The tooltip's room, in UTF-16 units, its end included. */
    static final int TIP_UNITS = 128;

    private static final int MF_GRAYED = 0x1;
    private static final int MF_CHECKED = 0x8;
    private static final int MF_POPUP = 0x10;
    private static final int MF_SEPARATOR = 0x800;
    private static final int TPM_RIGHTBUTTON = 0x2;
    private static final int TPM_RETURNCMD = 0x100;
    private static final int TPM_LAYOUTRTL = 0x8000;
    private static final int SM_CXSMICON = 49;
    private static final int COLOR_WINDOWTEXT = 8;
    private static final int WS_POPUP = 0x80000000;
    private static final int WS_EX_TOOLWINDOW = 0x80;
    private static final String CLASS_NAME = "LimnTray";

    /** How long this thread waits for the UI thread to read the menu before it opens the last rows. */
    private static final long MENU_WAIT_MILLIS = 400;
    /** Two key activations nearer than this are one: the shell sends Enter's twice. */
    private static final long KEY_REPEAT_NANOS = 300_000_000L;

    private static final Map<Long, WindowsTray> BY_WINDOW = new ConcurrentHashMap<>();
    private static final Set<Integer> NUMBERS = new HashSet<>();
    private static final Map<String, Long> FUNCTIONS = new ConcurrentHashMap<>();
    private static SharedLibrary shell32;
    private static SharedLibrary gdi32;
    private static WindowProc procedure;
    private static boolean hooked;

    private final TrayHost host;
    private final Executor ui;
    private final int number;
    private final Thread thread;

    /** What the icon shows, with its picture as the UI thread drew it; written on the UI thread only. */
    private volatile @Nullable Shown shown;
    private volatile long hwnd;
    private volatile boolean available;
    private volatile boolean disposed;

    // The tray's own thread only.
    private long data;
    private long icon;
    private boolean added;
    private int taskbarCreated;
    private @Nullable Shown applied;
    private Menu lastMenu = new Menu(List.of(), Map.of());
    private long lastKey;

    WindowsTray(String id, TrayHost host, Executor ui) {
        this.host = host;
        this.ui = ui;
        this.number = claimNumber(id);
        this.thread = Threads.daemon("limn-tray-" + id, this::run);
    }

    /**
     * The sixteen bits the shell's callback carries and the system keys the user's choice for the
     * icon by, beside the executable's path: derived from the identifier, so the same on every
     * run, and the next free one when two identifiers of this process derive the same.
     */
    private static synchronized int claimNumber(String id) {
        int number = numberOf(id);
        while (!NUMBERS.add(number)) {
            number = number == 0xFFFF ? 1 : number + 1;
        }
        return number;
    }

    /** @return a number from 1 to 65535 derived from {@code id} */
    static int numberOf(String id) {
        int hash = id.hashCode();
        int folded = (hash ^ (hash >>> 16)) & 0xFFFF;
        return folded == 0 ? 1 : folded;
    }

    // ---- the UI thread ------------------------------------------------------------------------

    @Override
    public void update(TrayState next) {
        Objects.requireNonNull(next, "state");
        shown = drawn(next, shown);
        post(WM_APP_UPDATE);
    }

    @Override
    public void hide() {
        shown = null;
        post(WM_APP_UPDATE);
    }

    /**
     * What the icon shows and its picture. The picture is drawn here, on the UI thread, and the
     * tray's own thread only hands the system what was drawn: an icon's bitmap is asked for on the
     * UI thread, and an icon that keeps to it, as an SVG one does, refuses any other.
     *
     * @param state what to show
     * @param look  the task bar the picture was drawn for
     * @param image the picture, or {@code null} with none to show or one that could not be drawn
     */
    private record Shown(TrayState state, Look look, @Nullable Image image) {
    }

    /**
     * The task bar as a picture is drawn for it.
     *
     * @param size     the small icon's side there, in pixels
     * @param lightBar whether the task bar is light
     * @param contrast the text colour of a high-contrast scheme, or {@code null} with none on
     */
    record Look(int size, boolean lightBar, @Nullable Color contrast) {

        /** @return the task bar as it is now */
        static Look now() {
            Color contrast = null;
            if (WindowsSystemPreferences.highContrastOn()) {
                int rgb = (int) user("GetSysColor", "i>i", COLOR_WINDOWTEXT);   // 0x00BBGGRR
                contrast = Color.rgb((rgb & 0xFF) << 16 | rgb & 0xFF00 | rgb >> 16 & 0xFF);
            }
            return new Look(smallIconSize(), WindowsSystemPreferences.systemSurfacesAreLight(), contrast);
        }
    }

    /**
     * The state with its picture: the one already drawn when neither the picture nor the task bar
     * is another, so that a state equal to the one shown is the same object and changes nothing.
     */
    private static Shown drawn(TrayState next, @Nullable Shown before) {
        Look look = Look.now();
        if (before != null && look.equals(before.look())
                && Objects.equals(next.picture(), before.state().picture())
                && Objects.equals(next.monochrome(), before.state().monochrome())) {
            return next.equals(before.state()) ? before : new Shown(next, look, before.image());
        }
        Image image = null;
        try {
            image = picture(next, look);
        } catch (RuntimeException failed) {
            LOG.log(System.Logger.Level.WARNING, "the tray's picture could not be drawn", failed);
        }
        return new Shown(next, look, image);
    }

    /**
     * The picture at the small icon's size: the monochrome one in the task bar's colour when there
     * is one, else the one in colour. On the UI thread, which is where an icon is drawn.
     *
     * @return the picture, or {@code null} when the state has none
     */
    static @Nullable Image picture(TrayState now, Look look) {
        TrayPicture shape = now.monochrome();
        if (shape != null) {
            Color tint = look.contrast() != null ? look.contrast()
                    : look.lightBar() ? Color.rgb(0x000000) : Color.rgb(0xFFFFFF);
            return shape.render(look.size(), tint, !look.lightBar());
        }
        TrayPicture picture = now.picture();
        return picture == null ? null : picture.render(look.size(), null, !look.lightBar());
    }

    /**
     * Draws the picture again when the task bar is no longer the one it was drawn for, and has the
     * tray's thread show it. The tray's thread asks for this when the system says a setting, the
     * displays or the shell changed, since it cannot draw an icon itself.
     */
    private void redraw() {
        Shown before = shown;
        if (before == null || disposed) {
            return;
        }
        Shown next = drawn(before.state(), before);
        if (next != before) {
            shown = next;
            post(WM_APP_UPDATE);
        }
    }

    @Override
    public boolean isAvailable() {
        return available && !disposed;
    }

    @Override
    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        available = false;
        post(WM_APP_END);
    }

    private void post(int message) {
        long window = hwnd;
        if (window != NULL) {
            user("PostMessageW", "pipp>i", window, message, 0, 0);
        }
    }

    // ---- the tray's thread ----------------------------------------------------------------------

    private void run() {
        try {
            long window = makeWindow();
            if (window == NULL) {
                LOG.log(System.Logger.Level.WARNING, "the tray's window could not be made");
                return;
            }
            BY_WINDOW.put(window, this);
            long broadcast = wide("TaskbarCreated");
            taskbarCreated = (int) user("RegisterWindowMessageW", "p>i", broadcast);
            MemoryUtil.nmemFree(broadcast);
            data = MemoryUtil.nmemCalloc(1, DATA_SIZE);
            hwnd = window;
            apply();
            if (disposed) {
                user("PostMessageW", "pipp>i", window, WM_APP_END, 0, 0);
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                MSG msg = MSG.calloc(stack);
                while (User32.GetMessage(null, msg, NULL, 0, 0)) {
                    User32.TranslateMessage(msg);
                    User32.DispatchMessage(msg);
                }
            }
        } catch (Throwable failed) {
            LOG.log(System.Logger.Level.WARNING, "the tray's thread ended", failed);
        } finally {
            end();
        }
    }

    private static synchronized long makeWindow() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer name = stack.UTF16(CLASS_NAME);
            if (procedure == null) {
                procedure = WindowProc.create(WindowsTray::procedure);
                WNDCLASSEX windowClass = WNDCLASSEX.calloc(stack)
                        .cbSize(WNDCLASSEX.SIZEOF)
                        .lpfnWndProc(procedure)
                        .hInstance(WindowsLibrary.HINSTANCE)
                        .lpszClassName(name);
                User32.RegisterClassEx(null, windowClass);
            }
            if (!hooked) {
                hooked = true;
                // A process that ends with its icons shown leaves them until the pointer passes over.
                Runtime.getRuntime().addShutdownHook(new Thread(WindowsTray::removeAll, "limn-tray-exit"));
            }
            return User32.CreateWindowEx(null, WS_EX_TOOLWINDOW, name, stack.UTF16(""), WS_POPUP,
                    0, 0, 0, 0, NULL, NULL, WindowsLibrary.HINSTANCE, NULL);
        }
    }

    private static void removeAll() {
        for (WindowsTray tray : BY_WINDOW.values()) {
            long window = tray.hwnd;
            if (window != NULL) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    long d = stack.ncalloc(8, DATA_SIZE, 1);
                    MemoryUtil.memPutInt(d, DATA_SIZE);
                    MemoryUtil.memPutLong(d + DATA_HWND, window);
                    MemoryUtil.memPutInt(d + DATA_ID, tray.number);
                    shell("Shell_NotifyIconW", "ip>i", NIM_DELETE, d);
                }
            }
        }
    }

    private void end() {
        long window = hwnd;
        hwnd = NULL;
        boolean was = available;
        available = false;
        if (window != NULL) {
            if (added) {
                shell("Shell_NotifyIconW", "ip>i", NIM_DELETE, data);
                added = false;
            }
            BY_WINDOW.remove(window);
            user("DestroyWindow", "p>i", window);
        }
        if (icon != NULL) {
            user("DestroyIcon", "p>i", icon);
            icon = NULL;
        }
        if (data != NULL) {
            MemoryUtil.nmemFree(data);
            data = NULL;
        }
        synchronized (WindowsTray.class) {
            NUMBERS.remove(number);
        }
        if (was && !disposed) {
            ui.execute(host::availabilityChanged);
        }
    }

    private static long procedure(long window, int message, long wParam, long lParam) {
        WindowsTray tray = BY_WINDOW.get(window);
        if (tray != null) {
            try {
                if (tray.handle(message, wParam, lParam)) {
                    return 0;
                }
            } catch (Throwable failed) {
                LOG.log(System.Logger.Level.WARNING, "a tray message could not be served", failed);
            }
        }
        return User32.DefWindowProc(window, message, wParam, lParam);
    }

    private boolean handle(int message, long wParam, long lParam) {
        switch (message) {
            case WM_APP_UPDATE -> {
                apply();
                return true;
            }
            case WM_APP_END -> {
                user("PostQuitMessage", "i>v", 0);
                return true;
            }
            case WM_APP_ICON -> {
                clicked((int) (lParam & 0xFFFF), (short) (wParam & 0xFFFF), (short) ((wParam >> 16) & 0xFFFF));
                return true;
            }
            case WM_DISPLAYCHANGE -> {
                ui.execute(this::redraw);   // the task bar's monitor may be another, at another scale
                return false;
            }
            case WM_SETTINGCHANGE -> {
                // The task bar may have gone light or dark, which a monochrome icon follows.
                WindowsDarkMenus.flush();
                ui.execute(this::redraw);
                return false;
            }
            default -> {
                if (message == taskbarCreated && taskbarCreated != 0) {
                    added = false;   // the shell began again, and knows no icon of ours
                    applied = null;
                    apply();
                    ui.execute(this::redraw);   // and its task bar may be at another scale
                    return true;
                }
                return false;
            }
        }
    }

    /** Adds the icon, or changes it to what the state says now. */
    private void apply() {
        Shown now = shown;
        if (now == null && !disposed && data != NULL && added) {
            // Hidden: the structure still names the window and the number the icon was added by.
            shell("Shell_NotifyIconW", "ip>i", NIM_DELETE, data);
            added = false;
            applied = null;
            if (available) {
                available = false;
                ui.execute(host::availabilityChanged);
            }
            return;
        }
        if (now == null || disposed || data == NULL || now == applied && added) {
            return;
        }
        TrayState state = now.state();
        long next = now.image() == null ? NULL : iconOf(now.image());
        MemoryUtil.memSet(data, 0, DATA_SIZE);
        MemoryUtil.memPutInt(data, DATA_SIZE);
        MemoryUtil.memPutLong(data + DATA_HWND, hwnd);
        MemoryUtil.memPutInt(data + DATA_ID, number);
        MemoryUtil.memPutInt(data + DATA_FLAGS, NIF_MESSAGE | NIF_ICON | NIF_TIP | NIF_SHOWTIP);
        MemoryUtil.memPutInt(data + DATA_MESSAGE, WM_APP_ICON);
        MemoryUtil.memPutLong(data + DATA_ICON, next);
        byte[] tip = tip(state.tooltip().isEmpty() ? state.title() : state.tooltip());
        for (int i = 0; i < tip.length; i++) {
            MemoryUtil.memPutByte(data + DATA_TIP + i, tip[i]);
        }
        MemoryUtil.memPutInt(data + DATA_VERSION, NOTIFYICON_VERSION_4);
        boolean taken;
        if (added) {
            taken = shell("Shell_NotifyIconW", "ip>i", NIM_MODIFY, data) != 0;
        } else {
            taken = shell("Shell_NotifyIconW", "ip>i", NIM_ADD, data) != 0;
            if (taken) {
                shell("Shell_NotifyIconW", "ip>i", NIM_SETVERSION, data);
            }
            added = taken;   // with no shell to take it, tried again when one says it started
        }
        if (icon != NULL) {
            user("DestroyIcon", "p>i", icon);
        }
        icon = next;
        applied = now;
        if (taken != available) {
            available = taken;
            ui.execute(host::availabilityChanged);
        }
    }

    /** The tooltip as the structure holds it: UTF-16, cut to its room, never through a pair. */
    static byte[] tip(String text) {
        String cut = text;
        if (cut.length() > TIP_UNITS - 1) {
            int end = TIP_UNITS - 1;
            if (Character.isHighSurrogate(cut.charAt(end - 1))) {
                end--;
            }
            cut = cut.substring(0, end);
        }
        return (cut + "\0").getBytes(StandardCharsets.UTF_16LE);
    }

    /**
     * The small icon's side in pixels on the monitor the task bar is on, which with monitors of
     * different scales is not the size the process was started at; the system's own answer where
     * the task bar cannot be asked.
     */
    private static int smallIconSize() {
        try {
            long name = wide("Shell_TrayWnd");
            long taskBar;
            try {
                taskBar = user("FindWindowW", "pp>p", name, NULL);
            } finally {
                MemoryUtil.nmemFree(name);
            }
            if (taskBar != NULL) {
                int dpi = (int) user("GetDpiForWindow", "p>i", taskBar);
                if (dpi > 0) {
                    return Math.max(16, (int) user("GetSystemMetricsForDpi", "ii>i", SM_CXSMICON, dpi));
                }
            }
        } catch (RuntimeException | LinkageError older) {
            // Before Windows 10's build 14393 neither call exists.
        }
        return Math.max(16, (int) user("GetSystemMetrics", "i>i", SM_CXSMICON));
    }

    /** An icon handle from straight-alpha pixels, by a 32-bit colour bitmap and an empty mask. */
    private static long iconOf(Image image) {
        int w = image.width();
        int h = image.height();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long header = stack.ncalloc(8, 124, 1);                 // BITMAPV5HEADER
            MemoryUtil.memPutInt(header, 124);
            MemoryUtil.memPutInt(header + 4, w);
            MemoryUtil.memPutInt(header + 8, -h);                   // top-down
            MemoryUtil.memPutShort(header + 12, (short) 1);
            MemoryUtil.memPutShort(header + 14, (short) 32);
            MemoryUtil.memPutInt(header + 16, 3);                   // BI_BITFIELDS
            MemoryUtil.memPutInt(header + 40, 0x00FF0000);
            MemoryUtil.memPutInt(header + 44, 0x0000FF00);
            MemoryUtil.memPutInt(header + 48, 0x000000FF);
            MemoryUtil.memPutInt(header + 52, 0xFF000000);
            long bitsOut = stack.ncalloc(8, 8, 1);
            long dc = user("GetDC", "p>p", NULL);
            long color = gdi("CreateDIBSection", "ppippi>p", dc, header, 0, bitsOut, NULL, 0);
            user("ReleaseDC", "pp>i", NULL, dc);
            if (color == NULL) {
                return NULL;
            }
            long bits = MemoryUtil.memGetAddress(bitsOut);
            byte[] rgba = image.pixels();
            for (int i = 0; i < rgba.length; i += 4) {
                MemoryUtil.memPutByte(bits + i, rgba[i + 2]);
                MemoryUtil.memPutByte(bits + i + 1, rgba[i + 1]);
                MemoryUtil.memPutByte(bits + i + 2, rgba[i]);
                MemoryUtil.memPutByte(bits + i + 3, rgba[i + 3]);
            }
            long mask = gdi("CreateBitmap", "iiiip>p", w, h, 1, 1, NULL);
            long info = stack.ncalloc(8, 32, 1);                    // ICONINFO
            MemoryUtil.memPutInt(info, 1);
            MemoryUtil.memPutLong(info + 16, mask);
            MemoryUtil.memPutLong(info + 24, color);
            long handle = user("CreateIconIndirect", "p>p", info);
            gdi("DeleteObject", "p>i", color);
            gdi("DeleteObject", "p>i", mask);
            return handle;
        }
    }

    /** A callback of the icon's, as version 4 sends it: the event, and where on the screen. */
    private void clicked(int event, int x, int y) {
        Shown showing = shown;
        if (showing == null || disposed) {
            return;
        }
        TrayState now = showing.state();
        switch (event) {
            case WM_CONTEXTMENU -> menu(now, x, y);
            case NIN_SELECT -> activateOrMenu(now, x, y);
            case NIN_KEYSELECT -> {
                long at = System.nanoTime();
                if (at - lastKey > KEY_REPEAT_NANOS) {
                    lastKey = at;
                    activateOrMenu(now, x, y);
                }
            }
            default -> {
                // The pointer moving over the icon, a button going down: nothing of ours.
            }
        }
    }

    private void activateOrMenu(TrayState now, int x, int y) {
        if (now.activates()) {
            ui.execute(host::activate);
        } else {
            menu(now, x, y);
        }
    }

    /** Opens the system's popup at the place the shell gave and tells the UI thread what was chosen. */
    private void menu(TrayState now, int x, int y) {
        int size = smallIconSize();
        boolean dark = WindowsDarkMenus.isDeclared() && WindowsSystemPreferences.applicationsAreDark();
        CompletableFuture<Menu> reading = new CompletableFuture<>();
        ui.execute(() -> {
            try {
                List<MenuRow> read = host.menu();
                reading.complete(new Menu(read, rowPictures(read, size, dark)));
            } catch (RuntimeException | Error failed) {
                reading.completeExceptionally(failed);
            }
        });
        try {
            lastMenu = reading.get(MENU_WAIT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            LOG.log(System.Logger.Level.DEBUG, "the UI thread did not read the tray's menu in time", e);
        }
        List<MenuRow> rows = lastMenu.rows();
        if (rows.isEmpty()) {
            return;
        }
        List<Long> texts = new ArrayList<>();
        List<Long> bitmaps = new ArrayList<>();
        long popup = build(rows, lastMenu.pictures(), texts, bitmaps);
        try {
            // The system asks for both: the window in front for the menu to close on a click
            // elsewhere, and a message after it for the next one to open.
            user("SetForegroundWindow", "p>i", hwnd);
            int flags = TPM_RETURNCMD | TPM_RIGHTBUTTON | (now.rightToLeft() ? TPM_LAYOUTRTL : 0);
            int chosen = (int) user("TrackPopupMenuEx", "piiipp>i", popup, flags, x, y, hwnd, NULL);
            user("PostMessageW", "pipp>i", hwnd, WM_NULL, 0, 0);
            if (chosen != 0) {
                ui.execute(() -> host.choose(chosen));
            } else if (added) {
                shell("Shell_NotifyIconW", "ip>i", NIM_SETFOCUS, data);   // the keys go back to the icons
            }
        } finally {
            user("DestroyMenu", "p>i", popup);
            for (long text : texts) {
                MemoryUtil.nmemFree(text);
            }
            for (long bitmap : bitmaps) {
                gdi("DeleteObject", "p>i", bitmap);
            }
        }
    }

    /**
     * The rows as the UI thread read them, and the pictures it drew for them then: a row's icon is
     * drawn on the UI thread as the tray's is.
     *
     * @param rows     the menu's rows
     * @param pictures the picture of each row that has one, by the row itself
     */
    private record Menu(List<MenuRow> rows, Map<MenuRow, Image> pictures) {
    }

    /**
     * Each row's picture as a menu draws one beside its text: at the small icon's size, a tintable
     * icon in the menu's text colour, white on a dark menu and black on a light one. On the UI
     * thread. A row whose picture cannot be drawn is shown without it.
     *
     * @param rows the menu's rows, whose submenus are drawn too
     * @param size the small icon's side in pixels
     * @param dark whether the menu is dark
     * @return the pictures, by the row itself and not by a row equal to it
     */
    static Map<MenuRow, Image> rowPictures(List<MenuRow> rows, int size, boolean dark) {
        Map<MenuRow, Image> out = new IdentityHashMap<>();
        drawRows(rows, size, dark, out);
        return out;
    }

    private static void drawRows(List<MenuRow> rows, int size, boolean dark, Map<MenuRow, Image> out) {
        for (MenuRow row : rows) {
            if (row.icon() != null) {
                try {
                    out.put(row, new TrayPicture(row.icon(), null, false, 0)
                            .render(size, dark ? Color.rgb(0xFFFFFF) : Color.rgb(0x000000), dark));
                } catch (RuntimeException failed) {
                    LOG.log(System.Logger.Level.WARNING, "a tray menu row's picture could not be drawn", failed);
                }
            }
            drawRows(row.children(), size, dark, out);
        }
    }

    private static long build(List<MenuRow> rows, Map<MenuRow, Image> pictures, List<Long> texts,
            List<Long> bitmaps) {
        long menu = user("CreatePopupMenu", ">p");
        int position = 0;
        for (MenuRow row : rows) {
            if (row.kind() == MenuRow.Kind.SEPARATOR) {
                user("AppendMenuW", "pipp>i", menu, MF_SEPARATOR, 0, NULL);
                position++;
                continue;
            }
            long text = wide(label(row));
            texts.add(text);
            int flags = (row.enabled() ? 0 : MF_GRAYED) | (row.checked() ? MF_CHECKED : 0);
            if (row.kind() == MenuRow.Kind.SUBMENU && !row.children().isEmpty()) {
                user("AppendMenuW", "pipp>i", menu, flags | MF_POPUP,
                        build(row.children(), pictures, texts, bitmaps), text);
            } else {
                user("AppendMenuW", "pipp>i", menu, flags, row.id(), text);
            }
            Image picture = pictures.get(row);
            if (picture != null) {
                long bitmap = menuBitmap(picture);
                if (bitmap != NULL) {
                    bitmaps.add(bitmap);
                    try (MemoryStack stack = MemoryStack.stackPush()) {
                        long info = stack.ncalloc(8, ITEM_INFO_SIZE, 1);      // MENUITEMINFOW
                        MemoryUtil.memPutInt(info, ITEM_INFO_SIZE);
                        MemoryUtil.memPutInt(info + 4, MIIM_BITMAP);
                        MemoryUtil.memPutLong(info + ITEM_INFO_BITMAP, bitmap);
                        user("SetMenuItemInfoW", "piip>i", menu, position, 1, info);
                    }
                }
            }
            position++;
        }
        return menu;
    }

    /** {@code MENUITEMINFOW} on 64-bit Windows, and where its item bitmap is. */
    static final int ITEM_INFO_SIZE = 80;
    static final int ITEM_INFO_BITMAP = 72;
    private static final int MIIM_BITMAP = 0x80;

    /**
     * A row's picture as the bitmap a menu draws beside its text: alpha multiplied into the
     * colours, as a menu expects.
     */
    private static long menuBitmap(Image image) {
        int size = image.width();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long header = stack.ncalloc(8, 40, 1);                  // BITMAPINFOHEADER
            MemoryUtil.memPutInt(header, 40);
            MemoryUtil.memPutInt(header + 4, size);
            MemoryUtil.memPutInt(header + 8, -size);                // top-down
            MemoryUtil.memPutShort(header + 12, (short) 1);
            MemoryUtil.memPutShort(header + 14, (short) 32);
            long bitsOut = stack.ncalloc(8, 8, 1);
            long dc = user("GetDC", "p>p", NULL);
            long bitmap = gdi("CreateDIBSection", "ppippi>p", dc, header, 0, bitsOut, NULL, 0);
            user("ReleaseDC", "pp>i", NULL, dc);
            if (bitmap == NULL) {
                return NULL;
            }
            long bits = MemoryUtil.memGetAddress(bitsOut);
            byte[] rgba = image.pixels();
            for (int i = 0; i < rgba.length; i += 4) {
                int alpha = rgba[i + 3] & 0xFF;
                MemoryUtil.memPutByte(bits + i, (byte) ((rgba[i + 2] & 0xFF) * alpha / 255));
                MemoryUtil.memPutByte(bits + i + 1, (byte) ((rgba[i + 1] & 0xFF) * alpha / 255));
                MemoryUtil.memPutByte(bits + i + 2, (byte) ((rgba[i] & 0xFF) * alpha / 255));
                MemoryUtil.memPutByte(bits + i + 3, (byte) alpha);
            }
            return bitmap;
        }
    }

    /**
     * A label as a Windows menu reads one: an ampersand marks the access key, so each of the
     * text's own is doubled and one goes before the row's access letter, and a tab, which would
     * start a second column, is a space.
     */
    static String label(MenuRow row) {
        String text = row.label();
        int at = row.mnemonicAt();
        StringBuilder out = new StringBuilder(text.length() + 4);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (i == at) {
                out.append('&');
            }
            out.append(c == '\t' ? ' ' : c);
            if (c == '&') {
                out.append('&');
            }
        }
        // After a tab a menu draws its second column, where an accelerator is written.
        String shortcut = row.shortcutText();
        if (!shortcut.isEmpty()) {
            out.append('\t').append(shortcut);
        }
        return out.toString();
    }

    // ---- calls ----------------------------------------------------------------------------------

    private static long wide(String text) {
        byte[] bytes = (text + "\0").getBytes(StandardCharsets.UTF_16LE);
        long memory = MemoryUtil.nmemCalloc(1, bytes.length);
        for (int i = 0; i < bytes.length; i++) {
            MemoryUtil.memPutByte(memory + i, bytes[i]);
        }
        return memory;
    }

    private static long user(String name, String signature, long... args) {
        long function = FUNCTIONS.computeIfAbsent(name, n -> APIUtil.apiGetFunctionAddress(User32.getLibrary(), n));
        return Ffi.call(function, signature, args);
    }

    private static long shell(String name, String signature, long... args) {
        long function = FUNCTIONS.computeIfAbsent(name, n -> {
            synchronized (WindowsTray.class) {
                if (shell32 == null) {
                    shell32 = APIUtil.apiCreateLibrary("shell32");
                }
            }
            return APIUtil.apiGetFunctionAddress(shell32, n);
        });
        return Ffi.call(function, signature, args);
    }

    private static long gdi(String name, String signature, long... args) {
        long function = FUNCTIONS.computeIfAbsent(name, n -> {
            synchronized (WindowsTray.class) {
                if (gdi32 == null) {
                    gdi32 = APIUtil.apiCreateLibrary("gdi32");
                }
            }
            return APIUtil.apiGetFunctionAddress(gdi32, n);
        });
        return Ffi.call(function, signature, args);
    }
}
