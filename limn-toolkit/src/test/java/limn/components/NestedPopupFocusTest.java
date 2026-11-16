package limn.components;

import limn.input.Keys;
import limn.scene.Change;
import limn.scene.Scene;
import limn.scene.Widget;
import limn.scene.layout.Column;
import limn.scene.layout.SizedBox;
import limn.testing.HeadlessBackend;
import limn.testing.HeadlessWindow;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import static limn.testing.SceneDriver.drive;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A combo box's list opened inside a popover keeps the popover open when a click hands the list's
 * window the keyboard, as the desktop does on macOS: the popover closed on its window losing the
 * keyboard, took the list down with it, and the click never chose its row, so the Showcase's
 * status filter in its Filter popover kept no choice.
 */
class NestedPopupFocusTest extends ComponentTestBase {

    private final long[] now = {TimeUnit.SECONDS.toNanos(1)};
    private HeadlessBackend backend;
    private HeadlessWindow owner;
    private Scene scene;

    private void frames(int rounds) {
        for (int round = 0; round < rounds; round++) {
            now[0] += TimeUnit.MILLISECONDS.toNanos(16);
            runtime.drain();
            for (HeadlessWindow w : new ArrayList<>(backend.windows())) {
                if (!w.isClosed() && w.scene() != null) {
                    w.frame();
                }
            }
        }
    }

    @Test
    void aComboListFocusedInsideAPopoverKeepsBothOpenAndTheChoiceIsKept() {
        Button filter = new Button("Filter");
        Column root = new Column();
        root.add(filter);
        backend = new HeadlessBackend(runtime);
        owner = backend.open("Orders", 600, 400);
        runtime.setDelayClock(() -> now[0]);
        scene = new Scene(root, () -> now[0]);
        scene.setTextRuler(RULER);
        scene.bind(owner);
        owner.frame();

        ComboBox<String> status = new ComboBox<>(List.of("Open", "Paid", "Overdue"));
        status.setSelectionMode(SelectionMode.MULTI);
        List<Integer> chosen = new ArrayList<>();
        status.onSelect(() -> {
            for (int i : status.selectedIndices()) {
                chosen.add(i);
            }
        });
        Popover popover = new Popover(new SizedBox(200, 32, status))
                .setDisplayMode(DisplayMode.NATIVE_WINDOW).attachTo(filter);
        drive(scene).click(filter);
        frames(3);
        assertTrue(popover.isOpen(), "sanity: the popover is up");
        HeadlessWindow popoverWindow = backend.windows().get(backend.windows().size() - 1);
        Scene popoverScene = popoverWindow.scene();

        drive(popoverScene).click(status);
        frames(3);
        assertTrue(status.isOpen(), "sanity: the list is up");
        HeadlessWindow list = backend.windows().get(backend.windows().size() - 1);

        // The desktop's click on the list: the popover's window gives the keyboard to the list's.
        owner.desktopFocus(false);
        popoverWindow.desktopFocus(false);
        list.desktopFocus(true);
        frames(3);
        assertTrue(popover.isOpen(), "the popover stays while a popup inside it has the keyboard");
        assertTrue(status.isOpen(), "and so does the list");

        drive(list.scene()).click(list.scene().root().width() / 2, 4 + 32 * 1.5f);
        frames(3);
        assertEquals(1, status.selectedIndices().length, "the row the click landed on is chosen");
        assertTrue(popover.isOpen());

        // Every window losing the keyboard, as another application taking it: both go.
        list.desktopFocus(false);
        frames(3);
        assertFalse(popover.isOpen(), "the application losing the keyboard still closes it");
    }

    @Test
    void aMenuOpenedFromAButtonInsideAPopoverKeepsThePopoverWhileItHasTheKeyboard() {
        Button filter = new Button("Filter");
        Column root = new Column();
        root.add(filter);
        backend = new HeadlessBackend(runtime);
        owner = backend.open("Orders", 600, 400);
        runtime.setDelayClock(() -> now[0]);
        scene = new Scene(root, () -> now[0]);
        scene.setTextRuler(RULER);
        scene.bind(owner);
        owner.frame();

        List<String> ran = new ArrayList<>();
        Button more = new Button("More");
        PopupMenu[] menu = new PopupMenu[1];
        more.onAction(() -> {
            menu[0] = new PopupMenu(new Menu().addItem("Export", () -> ran.add("Export")));
            menu[0].showFor(more);
        });
        Popover popover = new Popover(new SizedBox(200, 32, more))
                .setDisplayMode(DisplayMode.NATIVE_WINDOW).attachTo(filter);
        drive(scene).click(filter);
        frames(3);
        assertTrue(popover.isOpen(), "sanity: the popover is up");
        HeadlessWindow popoverWindow = backend.windows().get(backend.windows().size() - 1);

        drive(popoverWindow.scene()).click(more);
        frames(3);
        assertTrue(menu[0] != null && menu[0].isOpen(), "sanity: the menu is up");
        HeadlessWindow menuWindow = backend.windows().get(backend.windows().size() - 1);

        // The menu takes the keyboard, as it does on every desktop.
        owner.desktopFocus(false);
        popoverWindow.desktopFocus(false);
        menuWindow.desktopFocus(true);
        frames(3);
        assertTrue(popover.isOpen(), "the popover stays while the menu opened inside it has the keyboard");
        assertTrue(menu[0].isOpen(), "and so does the menu");

        menuWindow.desktopFocus(false);
        frames(3);
        assertFalse(menu[0].isOpen(), "the application losing the keyboard closes the menu");
        assertFalse(popover.isOpen(), "and the popover it was opened from");
    }
}
