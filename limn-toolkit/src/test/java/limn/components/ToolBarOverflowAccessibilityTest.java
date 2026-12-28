package limn.components;

import limn.accessibility.Accessible;
import limn.accessibility.AccessibleNode;
import limn.scene.Constraints;
import limn.scene.Size;
import limn.scene.Widget;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR 088 §2.5: the "More" button is out of the tree while everything fits, and while items are
 * out it is the bar's last node, a button that owns a popup, named "More"; a moved item is
 * published invisible.
 */
class ToolBarOverflowAccessibilityTest extends AccessibleComponentTestBase {

    private static final class Box extends Widget<Box> {
        private final float w;

        Box(String name, float w) {
            setAccessibleName(name);
            this.w = w;
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(w, 24);
        }
    }

    @Test
    void theButtonIsTheBarsLastNodeOnlyWhileItemsAreOut() {
        ToolBar bar = new ToolBar();
        Box wide = new Box("Wide", 300);
        Box cut = new Box("Cut", 150);
        bar.addItem(wide);
        bar.addItem(cut, MenuItem.of("Cut", () -> { }));
        bind(bar); // a 400-point window: 300 + 150 does not fit

        String more = ComponentStrings.TOOLBAR_MORE.get();
        AccessibleNode toolBar = node(Accessible.Role.TOOL_BAR);
        List<AccessibleNode> children = childrenOf(toolBar);
        AccessibleNode last = children.get(children.size() - 1);
        assertEquals(Accessible.Role.BUTTON, last.role(), describe(tree()));
        assertEquals(more, last.name());
        assertTrue(last.has(Accessible.State.HAS_POPUP));
        assertTrue(last.has(Accessible.State.SHOWING));
        assertFalse(node("Cut").has(Accessible.State.VISIBLE), "the moved item is invisible");

        assertEquals("", last.description(),
                "its tooltip says \"More\" too, and one word is not both the name and the "
                        + "description: " + describe(tree()));

        bar.setPinned(cut, true);
        frame();
        for (AccessibleNode child : childrenOf(node(Accessible.Role.TOOL_BAR))) {
            assertFalse(more.equals(child.name()), "no button once nothing is out: " + describe(tree()));
        }
    }
}
