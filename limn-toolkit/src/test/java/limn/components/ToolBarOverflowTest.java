package limn.components;

import limn.scene.Change;
import limn.scene.Constraints;
import limn.scene.LayoutDirection;
import limn.scene.Scene;
import limn.scene.Size;
import limn.scene.Widget;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR 088 §2: a {@link ToolBar} narrower than its items moves them into a "More" menu, lowest
 * priority first and the trailing one first among equals, keeps what it cannot write as a menu row,
 * drops a divider at the edge of the overflow, and puts its button at the trailing end in either
 * direction. Every width is derived from {@link SizeTokens} and the items' own fixed sizes.
 */
class ToolBarOverflowTest extends ComponentTestBase {

    private static final SizeTokens MEDIUM = SizeTokens.MEDIUM;
    private static final float PAD = MEDIUM.toolBarPad();
    private static final float GAP = MEDIUM.toolBarGap();
    private static final float H = 28;

    /** A fixed-size stand-in; it has no menu form of its own unless the bar is given one. */
    private static final class Block extends Widget<Block> {
        private final float w;

        Block(float w) {
            this.w = w;
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(w, H);
        }
    }

    private ToolBar bar;
    private Scene scene;

    private ToolBar newBar() {
        bar = new ToolBar();
        scene = new Scene(bar);
        scene.setTextRuler(RULER);
        return bar;
    }

    private Block movable(String name, float w) {
        Block block = new Block(w);
        bar.addItem(block, MenuItem.of(name, () -> { }));
        return block;
    }

    private void layout(float width) {
        scene.layoutPass(width, H + 2 * PAD);
    }

    private float moreWidth() {
        return bar.moreButton().measure(Constraints.loose(1000, H)).width();
    }

    private static List<String> labels(Menu menu) {
        List<String> out = new ArrayList<>();
        for (MenuItem item : menu.items()) {
            out.add(item.isSeparator() ? "---" : item.label());
        }
        return out;
    }

    @Test
    void aBarThatFitsLaysOutAsItAlwaysDid() {
        newBar();
        Block a = movable("A", 40);
        Block b = movable("B", 40);
        layout(400);
        assertFalse(bar.isOverflowing());
        assertFalse(bar.moreButton().isVisible(), "no button while everything fits");
        assertEquals(PAD, a.x(), 1e-3);
        assertEquals(PAD + 40 + GAP, b.x(), 1e-3);
        Size natural = bar.measure(Constraints.loose(1000, 200));
        assertEquals(PAD + 40 + GAP + 40 + PAD, natural.width(), 1e-3, "the button is not in the natural width");
    }

    @Test
    void trailingItemsLeaveFirstUntilTheRestAndTheButtonFit() {
        newBar();
        Block[] blocks = new Block[5];
        for (int i = 0; i < blocks.length; i++) {
            blocks[i] = movable("I" + i, 60);
        }
        // Room for exactly two items and the button.
        float width = PAD + 60 + GAP + 60 + GAP + moreWidth() + PAD;
        layout(width);

        assertTrue(bar.isOverflowing());
        assertEquals(3, bar.overflowCount());
        assertTrue(blocks[0].isVisible() && blocks[1].isVisible());
        assertFalse(blocks[2].isVisible() || blocks[3].isVisible() || blocks[4].isVisible());
        assertTrue(bar.moreButton().isVisible());
        assertEquals(PAD + 60 + GAP + 60 + GAP, bar.moreButton().x(), 1e-3, "after the last shown item");
        assertEquals(List.of("I2", "I3", "I4"), labels(bar.overflowMenu()), "in the bar's order");

        layout(1000);
        assertFalse(bar.isOverflowing(), "widening brings every item back");
        for (Block block : blocks) {
            assertTrue(block.isVisible());
        }
        assertFalse(bar.moreButton().isVisible());
    }

    @Test
    void aHigherPriorityStaysLongerAndAPinnedItemNeverLeaves() {
        newBar();
        Block a = movable("A", 60);
        Block b = movable("B", 60);
        Block c = movable("C", 60);
        bar.setOverflowPriority(c, 1);
        layout(PAD + 60 + GAP + 60 + GAP + moreWidth() + PAD);
        assertTrue(a.isVisible());
        assertFalse(b.isVisible(), "B is the trailing item of the lowest priority");
        assertTrue(c.isVisible());

        bar.setOverflowPriority(c, 0);
        bar.setPinned(a, true);
        bar.setPinned(b, true);
        layout(PAD + 60 + GAP + 60 + GAP + moreWidth() + PAD);
        assertTrue(a.isVisible() && b.isVisible());
        assertFalse(c.isVisible());
    }

    @Test
    void anItemWithNoMenuFormIsPinned() {
        newBar();
        Block plain = new Block(60);
        bar.addItem(plain);
        Block b = movable("B", 60);
        layout(PAD + 60 + GAP + moreWidth() + PAD);
        assertTrue(plain.isVisible(), "a widget the bar cannot write as a row stays");
        assertFalse(b.isVisible());
        assertEquals(List.of("B"), labels(bar.overflowMenu()));
    }

    @Test
    void aDividerAtTheEdgeOfTheOverflowIsDroppedFromTheBarAndTheMenu() {
        newBar();
        Block a = movable("A", 60);
        bar.addSeparator();
        Separator divider = (Separator) bar.children().get(1);
        movable("B", 60);
        bar.addSeparator();
        movable("C", 60);
        layout(PAD + 60 + GAP + moreWidth() + PAD);

        assertTrue(a.isVisible());
        assertFalse(divider.isVisible(), "nothing shown after it");
        assertEquals(List.of("B", "---", "C"), labels(bar.overflowMenu()),
                "a divider between two rows, none at either end");
    }

    @Test
    void aButtonBecomesARowThatPressesIt() {
        newBar();
        movable("A", 60);
        int[] pressed = { 0 };
        List<Change.Origin> origins = new ArrayList<>();
        Button save = new Button("Save").onAction(() -> pressed[0]++);
        save.observeChanges((source, change) -> {
            if (change.aspect() == Change.Aspect.INVOKED) {
                origins.add(change.origin());
            }
        });
        bar.addItem(save);
        Checkbox wrap = new Checkbox("Wrap");
        bar.addItem(wrap);
        layout(PAD + 60 + GAP + moreWidth() + PAD);

        Menu menu = bar.overflowMenu();
        assertEquals(List.of("Save", "Wrap"), labels(menu));
        menu.items().get(0).activate(Change.Origin.USER);
        assertEquals(1, pressed[0], "the row presses the button as a click does");
        assertEquals(List.of(Change.Origin.USER), origins);
        menu.items().get(1).activate(Change.Origin.USER);
        assertTrue(wrap.isChecked(), "the check row toggles the box");
    }

    @Test
    void theApplicationsOwnVisibilityWins() {
        newBar();
        movable("A", 60);
        Block b = movable("B", 60);
        layout(PAD + 60 + GAP + moreWidth() + PAD);
        assertFalse(b.isVisible());

        b.setVisible(false); // already invisible: the app now says so too
        b.setVisible(true);
        b.setVisible(false);
        layout(1000);
        assertFalse(b.isVisible(), "the bar does not show an item the application hid");
        assertFalse(bar.isOverflowing());
        assertTrue(labels(bar.overflowMenu()).isEmpty());
    }

    @Test
    void theButtonIsAtTheTrailingEndReadingRightToLeft() {
        newBar();
        bar.setLayoutDirection(LayoutDirection.RTL);
        Block a = movable("A", 60);
        movable("B", 60);
        float width = PAD + 60 + GAP + moreWidth() + PAD;
        layout(width);
        assertEquals(width - PAD - 60, a.x(), 1e-3, "the first item at the right");
        Button more = bar.moreButton();
        assertTrue(more.x() + more.width() <= a.x() + 1e-3, "the button to its left");
        assertEquals(PAD, more.x(), 1e-3);
    }

    @Test
    void theButtonIsTheLastChildWhereverItemsAreAdded() {
        newBar();
        movable("A", 60);
        Block late = movable("B", 60);
        List<Widget<?>> children = bar.children();
        assertEquals(late, children.get(children.size() - 2));
        assertEquals(bar.moreButton(), children.get(children.size() - 1));
    }

    private float natural() {
        return bar.measure(Constraints.loose(10000, H + 2 * PAD)).width();
    }

    /** An item that leaves holding the keyboard hands it to the button it is now behind. */
    @Test
    void anItemLeavingWithTheKeyboardGivesItToTheButton() {
        newBar();
        Button first = new Button("Alpha");
        Button last = new Button("Charlie");
        bar.addItem(first).addItem(new Button("Bravo")).addItem(last);
        layout(1000);
        last.requestFocus();
        layout(natural() - 1);
        assertFalse(last.isVisible());
        assertEquals(bar.moreButton(), scene.focusedWidget());
    }

    /**
     * The button that goes holding the keyboard hands it to the first of the items that were
     * behind it, which stands where the button was.
     */
    @Test
    void theButtonGivesTheKeyboardToTheFirstItemThatWasBehindItWhenEveryItemFits() {
        newBar();
        Button first = new Button("Alpha");
        Button second = new Button("Bravo");
        Button last = new Button("Charlie");
        bar.addItem(first).addItem(second).addItem(last);
        float natural = natural();
        layout(natural - 1);
        bar.moreButton().requestFocus();
        assertEquals(bar.moreButton(), scene.focusedWidget());
        float buttonX = bar.moreButton().x();
        layout(natural + 200);
        assertFalse(bar.moreButton().isVisible());
        assertEquals(last, scene.focusedWidget(), "a wider bar, one item behind the button");
        assertEquals(buttonX, last.x(), 1e-3, "it stands where the button was");

        // Two behind it: the first of the two, not the last of the bar.
        layout(natural - 150);
        assertFalse(second.isVisible());
        assertFalse(last.isVisible());
        bar.moreButton().requestFocus();
        buttonX = bar.moreButton().x();
        layout(natural + 200);
        assertEquals(second, scene.focusedWidget(), "a wider bar, two items behind the button");
        assertEquals(buttonX, second.x(), 1e-3);

        // The application hiding an item so that the rest fit does the same.
        layout(natural - 1);
        bar.moreButton().requestFocus();
        first.setVisible(false);
        layout(natural - 1);
        assertFalse(bar.moreButton().isVisible());
        assertEquals(last, scene.focusedWidget(), "an item the application hid");
    }

    /**
     * Items behind the button that take no keyboard, or are disabled, are passed over, and when
     * none of them takes it the last item of the bar that does is given it.
     */
    @Test
    void theKeyboardPassesOverAnItemThatCannotTakeIt() {
        newBar();
        Button first = new Button("Alpha");
        Button second = new Button("Bravo");
        Button disabled = new Button("Charlie");
        disabled.setEnabled(false);
        bar.addItem(first).addItem(second).addItem(disabled);
        movable("Block", 60);
        float natural = natural();
        layout(natural - 1);
        bar.moreButton().requestFocus();
        layout(natural + 200);
        assertEquals(second, scene.focusedWidget(), "the block behind the button takes none");

        // A disabled command behind the button is passed over for the next that was behind it.
        newBar();
        Button stays = new Button("Alpha");
        Button off = new Button("Bravo");
        off.setEnabled(false);
        Button next = new Button("Charlie");
        bar.addItem(stays).addItem(off).addItem(next);
        natural = natural();
        layout(natural - 150);
        assertFalse(off.isVisible());
        bar.moreButton().requestFocus();
        layout(natural + 200);
        assertEquals(next, scene.focusedWidget());

        // A bar with nothing that takes it leaves the keyboard on nothing, and does not fail.
        newBar();
        movable("A", 60);
        movable("B", 60);
        layout(PAD + 60 + GAP + moreWidth() + PAD);
        bar.moreButton().requestFocus();
        layout(1000);
        assertFalse(bar.moreButton().isVisible());
        assertEquals(null, scene.focusedWidget());
    }

    /** While an item is still behind it the button stays, and keeps the keyboard. */
    @Test
    void theButtonKeepsTheKeyboardWhileAnItemIsStillBehindIt() {
        newBar();
        Button last = new Button("Charlie");
        bar.addItem(new Button("Alpha")).addItem(new Button("Bravo")).addItem(last);
        float natural = natural();
        layout(natural - 150);
        bar.moreButton().requestFocus();
        layout(natural - 1);
        assertFalse(last.isVisible());
        assertEquals(bar.moreButton(), scene.focusedWidget());
    }
}
