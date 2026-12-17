package limn.demo.site;

import limn.components.Badge;
import limn.components.Breadcrumbs;
import limn.components.Button;
import limn.components.Checkbox;
import limn.components.Dialog;
import limn.components.SelectionBar;
import limn.components.TextField;
import limn.components.ToolBar;
import limn.components.table.Table;
import limn.input.Keys;
import limn.scene.Scene;
import limn.scene.Widget;
import limn.scene.layout.Column;
import limn.scene.layout.SizedBox;
import limn.testing.HeadlessUi;
import limn.testing.NoopCanvas;
import limn.testing.TestRulers;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static limn.testing.SceneDriver.drive;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the guides say their status, people, empty-table, popover and dialog examples do. */
class StatusExampleTest {

    private static Scene scene(Widget<?> root) {
        Scene scene = new Scene(root);
        scene.setTextRuler(TestRulers.FIXED);
        scene.layoutPass(600, 400);
        scene.renderFrame(new NoopCanvas(600, 400));
        return scene;
    }

    @Test
    void theStylesAreWhatTheGuideSays() {
        try (HeadlessUi ui = new HeadlessUi()) {
            List<Widget<?>> buttons = StatusExample.actions().children();
            assertSame(Button.Style.PRIMARY, ((Button) buttons.get(0)).style());
            assertSame(Button.Style.SECONDARY, ((Button) buttons.get(1)).style());
            assertSame(Button.Style.TERTIARY, ((Button) buttons.get(2)).style());
            assertTrue(((Button) buttons.get(3)).isDestructive());
        }
    }

    @Test
    void aCountPast99ShowsNinetyNinePlusAndTheGroupDrawsFour() {
        try (HeadlessUi ui = new HeadlessUi()) {
            Badge unread = StatusExample.unread(250);
            assertEquals("99+", unread.text());
            assertEquals("Overdue", StatusExample.statusBadge(StatusExample.Status.OVERDUE).text());
            Widget<?> row = StatusExample.approvers(List.of("Ana Lima", "Rui Costa", "Mei Chen",
                    "Omar Haddad", "Lena Vogel", "Kofi Mensah"));
            limn.components.AvatarGroup group = (limn.components.AvatarGroup) row.children().get(1);
            assertEquals(4, group.children().size(), "three faces and the count");
            assertEquals(3, group.hiddenCount());
        }
    }

    @Test
    void theToolBarKeepsSaveAndLetsTheSearchFieldGoLast() {
        try (HeadlessUi ui = new HeadlessUi()) {
            List<String> names = List.of("save", "share", "wrap", "find");
            List<String> left = new ArrayList<>();
            for (float width = 600; width >= 60; width -= 10) {
                Button save = new Button("Save");
                Button share = new Button("Share");
                Checkbox wrap = new Checkbox("Word wrap");
                TextField find = new TextField();
                ToolBar bar = StatusExample.documentBar(save, share, wrap, find);
                // In a box, because a scene's root is given the whole window.
                Column root = new Column();
                root.add(new SizedBox(width, SizedBox.UNSET, bar));
                scene(root);
                if (width == 600) {
                    assertFalse(bar.isOverflowing(), "600 units hold them all");
                }
                List<Widget<?>> items = List.of(save, share, wrap, find);
                for (int i = 0; i < items.size(); i++) {
                    if (!items.get(i).isShowing() && !left.contains(names.get(i))) {
                        left.add(names.get(i));
                    }
                }
            }
            assertEquals(List.of("wrap", "share", "find"), left, "the trailing one first, the field last, Save never");
        }
    }

    @Test
    void theBarOverTheOrdersSwapsWithTheFiltersAndRunsItsActions() {
        try (HeadlessUi ui = new HeadlessUi()) {
            Table<String> orders = StatusExample.orders(List.of("ACME", "Globex"), () -> { });
            ToolBar filters = new ToolBar().addItem(new Button("Filter"));
            List<String> ran = new ArrayList<>();
            Column page = StatusExample.ordersWithActions(orders, filters, () -> ran.add("export"),
                    () -> ran.add("delete"));
            Scene scene = scene(page);
            SelectionBar chosen = (SelectionBar) page.children().get(0);
            float top = orders.localToScene(0, 0).y();
            assertTrue(filters.isShowing());
            orders.setSelectedRow(0);
            scene.renderFrame(new NoopCanvas(600, 400));
            assertEquals(1, chosen.count());
            assertFalse(filters.isShowing());
            assertEquals(top, orders.localToScene(0, 0).y(), "the rows do not move");
            for (String name : List.of("Export", "Delete")) {
                drive(scene).click(button(chosen, name));
            }
            assertEquals(List.of("export", "delete"), ran);
        }
    }

    private static Button button(Widget<?> under, String text) {
        for (Widget<?> child : under.children()) {
            if (child instanceof Button button && text.equals(button.text())) {
                return button;
            }
            Button found = button(child, text);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    @Test
    void aLevelOfThePathGoesBackToIt() {
        try (HeadlessUi ui = new HeadlessUi()) {
            StatusExample.Place clients = new StatusExample.Place("Clients", null);
            StatusExample.Place acme = new StatusExample.Place("ACME", clients);
            List<String> shown = new ArrayList<>();
            Breadcrumbs<StatusExample.Place> crumbs = StatusExample.whereAmI(place -> shown.add(place.title()));
            crumbs.setPath(acme.path());
            Scene scene = scene(crumbs);
            drive(scene).click(button(crumbs, "Clients"));
            assertEquals(List.of("Clients"), shown);
            assertEquals(1, crumbs.path().size(), "the path ends where the user went");
        }
    }

    @Test
    void theTableSaysItHasNothingAndLoadsAgain() {
        try (HeadlessUi ui = new HeadlessUi()) {
            List<String> customers = new ArrayList<>();
            AtomicBoolean cleared = new AtomicBoolean();
            Table<String> table = StatusExample.orders(customers, () -> cleared.set(true));
            Scene scene = scene(new limn.scene.layout.SizedBox(400, 300, table));
            assertTrue(table.isShowingEmptyContent(), "no rows: the empty content shows");
            StatusExample.reload(table, customers, () -> List.of("Kestrel Outdoor", "Corvid Print"));
            assertTrue(table.isLoading());
            ui.pumpUntil(() -> !table.isLoading());
            scene.layoutPass(400, 300);
            assertEquals(2, table.rowCount());
            assertFalse(table.isShowingEmptyContent());
            assertFalse(cleared.get());
        }
    }

    @Test
    void theFilterButtonOpensThePopoverWithItsFieldFocused() {
        try (HeadlessUi ui = new HeadlessUi()) {
            TextField customer = new TextField();
            Button filter = StatusExample.filterButton(customer, new Checkbox(Checkbox.Variant.BOX, "Overdue only"));
            limn.scene.layout.Column root = new limn.scene.layout.Column();
            root.add(filter);
            limn.testing.HeadlessWindow window = new limn.testing.HeadlessBackend(ui.runtime())
                    .open("Orders", 600, 400);
            Scene scene = new Scene(root);
            scene.setTextRuler(TestRulers.FIXED);
            scene.bind(window);
            window.frame();
            scene.requestFocus(filter);
            drive(scene).press(Keys.SPACE);
            ui.pumpUntil(() -> customer.scene() != null);
            assertSame(customer, customer.scene().focusedWidget(),
                    "the popover's own window: the field inside has its keyboard");
            drive(scene).press(Keys.ESCAPE);
            assertSame(filter, scene.focusedWidget(), "Escape closed it; the focus never left the button");
        }
    }

    @Test
    void returnKeepsTheOrder() {
        try (HeadlessUi ui = new HeadlessUi()) {
            Scene scene = scene(new limn.components.Label("Order 1042"));
            AtomicReference<String> result = new AtomicReference<>();
            Dialog dialog = StatusExample.deleteOrder(1042).setDisplayMode(limn.components.DisplayMode.IN_SCENE);
            dialog.show(scene).thenAccept(result::set);
            scene.layoutPass(600, 400);
            drive(scene).press(Keys.ENTER);
            ui.runtime().drain(); // a dialog's fade with no window to step it arrives on the next turn
            assertEquals("keep", result.get(), "Return gives the safe answer, never Delete");
        }
    }
}
