package limn.components;

import limn.accessibility.Accessible;
import limn.accessibility.AccessibleNode;
import limn.i18n.I18n;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR 088 §4.3: breadcrumbs are a group named "Breadcrumb" holding the levels' buttons in path
 * order and the current level's text described "Current page"; the "…" opens a popup and is
 * described by the levels it hides.
 */
class BreadcrumbsAccessibilityTest extends AccessibleComponentTestBase {

    @AfterEach
    void resetLanguage() {
        I18n.setLocale(Locale.ENGLISH);
    }

    @Test
    void aGroupOfLevelsAndTheCurrentPage() {
        I18n.setLocale(Locale.ENGLISH);
        Breadcrumbs<String> crumbs = new Breadcrumbs<>();
        crumbs.setPath(List.of("Clients", "ACME", "Order 123"));
        bind(crumbs);

        AccessibleNode group = node("Breadcrumb");
        assertEquals(Accessible.Role.GROUP, group.role());
        List<AccessibleNode> children = childrenOf(group);
        assertEquals(List.of("Clients", "ACME", "Order 123"),
                children.stream().map(AccessibleNode::name).toList(), describe(tree()));
        assertEquals(Accessible.Role.BUTTON, children.get(0).role());
        AccessibleNode current = children.get(2);
        assertEquals(Accessible.Role.LABEL, current.role());
        assertEquals("Current page", current.description());
    }

    @Test
    void theEllipsisSaysWhatItHides() {
        I18n.setLocale(Locale.ENGLISH);
        Breadcrumbs<String> crumbs = new Breadcrumbs<>();
        bind(crumbs);
        scene.setTextRuler(RULER); // ten points a character: the levels are wider than the window
        crumbs.setPath(List.of("Clients", "A very long account name", "Another long level", "Here"));
        frame();

        AccessibleNode more = node("Show hidden levels");
        assertEquals(Accessible.Role.BUTTON, more.role());
        assertTrue(more.has(Accessible.State.HAS_POPUP));
        assertTrue(more.description().startsWith("A very long account name"), describe(tree()));
    }
}
