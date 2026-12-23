package limn.components;

import limn.i18n.I18n;
import limn.scene.Change;
import limn.scene.Constraints;
import limn.scene.LayoutDirection;
import limn.scene.Scene;
import limn.scene.Size;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR 088 §4: {@link Breadcrumbs} go back to any level but the current one, collapse the middle
 * levels into a "…" from the second onwards and then the first, list the hidden levels in its menu,
 * and reflect their order right to left.
 */
class BreadcrumbsTest extends ComponentTestBase {

    private Breadcrumbs<String> crumbs;
    private Scene scene;
    private final List<String> visited = new ArrayList<>();

    @BeforeEach
    void english() {
        I18n.setLocale(Locale.ENGLISH);
    }

    @AfterEach
    void resetLanguage() {
        I18n.setLocale(Locale.ENGLISH);
    }

    private void build(String... levels) {
        crumbs = new Breadcrumbs<String>().onNavigate(visited::add);
        crumbs.setPath(List.of(levels));
        scene = new Scene(crumbs);
        scene.setTextRuler(RULER);
    }

    private float natural() {
        return crumbs.measure(Constraints.loose(10_000, 200)).width();
    }

    private void layout(float width) {
        scene.layoutPass(width, 40);
    }

    private static List<String> labels(Menu menu) {
        List<String> out = new ArrayList<>();
        for (MenuItem item : menu.items()) {
            out.add(item.label());
        }
        return out;
    }

    @Test
    void everyLevelButTheLastGoesBack() {
        build("Clients", "ACME", "Order 123");
        layout(1000);
        assertTrue(crumbs.crumb(0) instanceof Button);
        assertTrue(crumbs.crumb(1) instanceof Button);
        assertTrue(crumbs.crumb(2) instanceof Label, "the current level is text");
        ((Button) crumbs.crumb(1)).pressAsUser();
        assertEquals(List.of("ACME"), visited);
        assertFalse(crumbs.moreButton().isVisible(), "everything fits");
    }

    @Test
    void theMiddleLevelsCollapseFromTheSecondOnwards() {
        build("Root", "Alpha", "Beta", "Gamma", "Here");
        float all = natural();
        layout(all - 1);
        assertFalse(crumbs.crumb(1).isVisible(), "the second level goes first");
        assertTrue(crumbs.crumb(0).isVisible());
        assertTrue(crumbs.crumb(4).isVisible());
        assertTrue(crumbs.moreButton().isVisible());
        assertEquals(List.of("Alpha"), labels(crumbs.hiddenMenu()));

        crumbs.hiddenMenu().items().get(0).activate(Change.Origin.USER);
        assertEquals(List.of("Alpha"), visited, "a row of the menu goes back to its level");

        layout(10);
        assertFalse(crumbs.crumb(0).isVisible(), "at last the first collapses too");
        assertTrue(crumbs.crumb(4).isVisible(), "the current level never does");
        assertEquals(List.of("Root", "Alpha", "Beta", "Gamma"), labels(crumbs.hiddenMenu()),
                "the menu is in path order");
        assertTrue(crumbs.crumb(4).width() <= 10, "the current level is cut to what is left");
    }

    @Test
    void theOrderIsReflectedRightToLeft() {
        build("Root", "Here");
        crumbs.setLayoutDirection(LayoutDirection.RTL);
        layout(1000);
        assertTrue(crumbs.crumb(0).x() > crumbs.crumb(1).x(), "the root at the right");
    }

    @Test
    void aNewPathReplacesTheLevels() {
        build("A", "B");
        layout(1000);
        crumbs.setPath(List.of("A", "B", "C"));
        layout(1000);
        assertEquals(List.of("A", "B", "C"), crumbs.path());
        assertTrue(crumbs.crumb(1) instanceof Button, "B is no longer the current level");
        Size size = crumbs.measure(Constraints.loose(10_000, 200));
        assertTrue(size.width() > 0);
    }

    /**
     * Choosing a level from the "…" menu gives the keyboard back to the "…" and the application
     * sets the shorter path: while levels are still hidden the keyboard stays on the button, where
     * it was dropped on nothing because the button was taken out of the tree and put back.
     */
    @Test
    void aNewPathKeepsTheKeyboardOnTheButtonWhileLevelsAreHidden() {
        build("Clients", "Northern region", "Open orders", "September", "Order 123");
        layout(natural() - 1);
        assertTrue(crumbs.moreButton().isVisible());
        crumbs.moreButton().requestFocus();
        assertEquals(crumbs.moreButton(), scene.focusedWidget());

        crumbs.setPath(List.of("Clients", "Northern region", "Open orders", "September"));
        assertEquals(crumbs.moreButton(), scene.focusedWidget(), "the path alone does not move it");
        layout(natural() - 1);
        assertTrue(crumbs.moreButton().isVisible(), "a level is still hidden");
        assertEquals(crumbs.moreButton(), scene.focusedWidget());
    }

    /** When every level fits, the "…" goes and the level standing where it was takes the keyboard. */
    @Test
    void theButtonGivesTheKeyboardToTheLevelAtItsPlaceWhenEveryLevelFits() {
        build("Clients", "Northern region", "Open orders", "September", "Order 123");
        layout(natural() - 1);
        crumbs.moreButton().requestFocus();
        crumbs.setPath(List.of("Clients", "Northern region", "Open orders"));
        layout(1000);
        assertFalse(crumbs.moreButton().isVisible());
        assertEquals(crumbs.crumb(1), scene.focusedWidget(), "the second level is where it stood");

        // A wider box does the same with the path as it was.
        build("Clients", "Northern region", "Open orders", "September", "Order 123");
        layout(natural() - 1);
        crumbs.moreButton().requestFocus();
        layout(1000);
        assertEquals(crumbs.crumb(1), scene.focusedWidget());

        // A path of two has only its first level to go back to.
        build("Clients", "Northern region", "Open orders", "September", "Order 123");
        layout(natural() - 1);
        crumbs.moreButton().requestFocus();
        crumbs.setPath(List.of("Clients", "Northern region"));
        layout(1000);
        assertEquals(crumbs.crumb(0), scene.focusedWidget());
    }
}
