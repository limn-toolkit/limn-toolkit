package limn.components;

import limn.accessibility.Accessibility;
import limn.backend.FileDialogs;
import limn.backend.SizeLimits;
import limn.backend.WindowConfig;
import limn.backend.WindowStyle;
import limn.backend.spi.BackendServices;
import limn.backend.spi.FrameInfo;
import limn.graphics.CanvasSurfaces;
import limn.graphics.FontCatalog;
import limn.graphics.FontLoader;
import limn.graphics.Icon;
import limn.graphics.Image;
import limn.graphics.ImageDecoder;
import limn.graphics.StyledLayout;
import limn.graphics.SvgRenderer;
import limn.i18n.I18nString;
import limn.input.Keys;
import limn.scene.Constraints;
import limn.scene.Scene;
import limn.scene.Size;
import limn.scene.Widget;
import limn.scene.event.KeyEvent;
import limn.scene.event.MouseEvent;
import limn.scene.layout.Grid;
import limn.scene.layout.Opacity;
import limn.scene.layout.SizedBox;
import limn.scene.layout.Transform;
import limn.testing.SceneDriver;
import limn.testing.StubWindow;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The calls that say only what the caller has to say: each is the longer call with the value that
 * meant "none" or "as usual" filled in, and a caller who writes the short one gets the same thing.
 */
class SaidWithoutPlaceholdersTest extends ComponentTestBase {

    /** A widget that asks for 40 by 30, or for what it is told to. */
    private static final class Block extends Widget<Block> {
        private final float wide;
        private final float tall;
        private final List<String> heard = new ArrayList<>();

        Block() {
            this(40, 30);
        }

        Block(float wide, float tall) {
            this.wide = wide;
            this.tall = tall;
        }

        @Override
        protected Size onMeasure(Constraints c) {
            return c.constrain(wide, tall);
        }

        @Override
        protected void onMouseEvent(MouseEvent event) {
            if (event.type() != MouseEvent.Type.MOVE && event.type() != MouseEvent.Type.ENTER
                    && event.type() != MouseEvent.Type.EXIT) {
                heard.add(event.type() + " " + event.button() + " x" + event.clickCount()
                        + " at " + (int) event.x());
            }
        }

        @Override
        protected void onKeyEvent(KeyEvent event) {
            heard.add((event.isPressed() ? "DOWN " : "UP ") + event.key() + " +" + event.modifiers());
        }
    }

    private static final Icon BLANK = new Icon() {
        @Override
        public Image image(int pixelSize, boolean dark) {
            throw new UnsupportedOperationException("never rasterized");
        }
    };

    private Scene drawn(Widget<?> root, int width, int height) {
        Scene scene = new Scene(root);
        scene.setTextRuler(RULER);
        scene.renderFrame(new RecordingTestCanvas(width, height), 0);
        return scene;
    }

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (proxy, method, args) -> {
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    // ------------------------------------------------------------------ boxes

    @Test
    void aBoxOfOneDimensionLeavesTheOtherToItsChild() {
        Constraints loose = Constraints.loose(500, 500);
        assertEquals(new Size(120, 30), SizedBox.ofWidth(120, new Block()).measure(loose));
        assertEquals(new SizedBox(120, SizedBox.UNSET, new Block()).measure(loose),
                SizedBox.ofWidth(120, new Block()).measure(loose));
        assertEquals(new Size(40, 200), SizedBox.ofHeight(200, new Block()).measure(loose));
        assertThrows(NullPointerException.class, () -> SizedBox.ofWidth(120, null),
                "a spacer has both dimensions, and the constructor for them");
        assertThrows(IllegalArgumentException.class, () -> SizedBox.ofHeight(Float.NaN, new Block()));
    }

    @Test
    void aBoxOfOneExtentOffTheStepLeavesTheOtherToItsChild() {
        Constraints loose = Constraints.loose(500, 500);
        assertEquals(new Size(77, 30), TokenBox.ofWidth(tokens -> 77, new Block()).measure(loose));
        assertEquals(new TokenBox(tokens -> 77, null, new Block()).measure(loose),
                TokenBox.ofWidth(tokens -> 77, new Block()).measure(loose));
        assertEquals(new Size(40, 88), TokenBox.ofHeight(tokens -> 88, new Block()).measure(loose));
        assertThrows(NullPointerException.class, () -> TokenBox.ofWidth(null, new Block()));
    }

    // ------------------------------------------------------- text that is not there

    @Test
    void aLabelAndAButtonStartWithNoText() {
        assertEquals("", new Label().text());
        assertEquals("", new Button().text());
        assertNull(new Button().iconInternal());

        Button iconOnly = new Button(BLANK);
        assertEquals("", iconOnly.text());
        assertSame(BLANK, iconOnly.iconInternal());
        assertTrue(iconOnly.isFocusable(), "it is a button like any other");
        assertThrows(NullPointerException.class, () -> new Button((Icon) null));
    }

    @Test
    void aDialogWithATitleAloneHasNoMessage() throws ReflectiveOperationException {
        Field message = Dialog.class.getDeclaredField("message");
        message.setAccessible(true);
        assertNull(message.get(new Dialog("Edit contact")));
        assertNull(message.get(new Dialog(I18nString.literal("Edit contact"))));
        assertNull(message.get(new Dialog("Edit contact", "")), "which is what an empty one meant");
        assertEquals("Saved.", ((I18nString) message.get(new Dialog("Edit contact", "Saved."))).get());
    }

    // --------------------------------------------------------------- scrolling

    @Test
    void aScrollViewSaysItsAxesByName() {
        ScrollView down = new ScrollView(new Block(1000, 1000));
        ScrollView across = ScrollView.horizontal(new Block(1000, 1000));
        ScrollView both = ScrollView.both(new Block(1000, 1000));
        drawn(down, 200, 200);
        drawn(across, 200, 200);
        drawn(both, 200, 200);

        assertEquals(0, down.maxOffsetX());
        assertTrue(down.maxOffsetY() > 0);
        assertTrue(across.maxOffsetX() > 0, "sideways");
        assertEquals(0, across.maxOffsetY(), "and not down");
        assertTrue(both.maxOffsetX() > 0);
        assertTrue(both.maxOffsetY() > 0);
    }

    // ------------------------------------------------------------------ windows

    @Test
    void aStyledWindowLeavesOutWhatItChains() {
        WindowConfig plain = WindowConfig.styled("Starting", 480, 300, WindowStyle.UNDECORATED_TRANSLUCENT);
        assertFalse(plain.visible(), "created hidden, to be placed first");
        assertFalse(plain.resizable());
        assertFalse(plain.decorated());
        assertTrue(plain.transparent());
        assertFalse(plain.floating(), "not above the others unless it says so");
        assertTrue(plain.focusOnShow(), "and it takes the keyboard, as a window does");

        WindowConfig splash = plain.floating(true).focusOnShow(false);
        WindowConfig spelled = WindowConfig.styled("Starting", 480, 300,
                WindowStyle.UNDECORATED_TRANSLUCENT, true, false);
        assertEquals(spelled.floating(), splash.floating());
        assertEquals(spelled.focusOnShow(), splash.focusOnShow());
        assertEquals(spelled.transparent(), splash.transparent());
    }

    @Test
    void sizeLimitsAreSaidByTheBoundThatIsThere() {
        assertEquals(new SizeLimits(480, 360, 0, 0), SizeLimits.atLeast(480, 360));
        assertEquals(new SizeLimits(0, 0, 1920, 1080), SizeLimits.atMost(1920, 1080));

        StubWindow window = new StubWindow();
        window.setSizeLimits(SizeLimits.atLeast(480, 360));
        assertEquals(new SizeLimits(480, 360, 0, 0), window.sizeLimits());
        window.setSizeLimits(SizeLimits.NONE);
        assertEquals(SizeLimits.NONE, window.sizeLimits(), "and lifted the same way");
    }

    @Test
    void aFileDialogAsksOnlyForWhatTheCallerHas() {
        List<String> asked = new ArrayList<>();
        FileDialogs dialogs = new FileDialogs() {
            @Override
            public CompletionStage<Optional<Path>> openFile(String title, @Nullable Path initial,
                                                            @Nullable Filter filter) {
                asked.add("open " + title + " " + initial + " " + (filter == null ? null : filter.description()));
                return CompletableFuture.completedFuture(Optional.empty());
            }

            @Override
            public CompletionStage<List<Path>> openFiles(String title, @Nullable Path initial,
                                                         @Nullable Filter filter) {
                asked.add("several " + title + " " + initial + " " + (filter == null ? null : filter.description()));
                return CompletableFuture.completedFuture(List.of());
            }

            @Override
            public CompletionStage<Optional<Path>> saveFile(String title, @Nullable Path initial,
                                                            @Nullable Filter filter) {
                asked.add("save " + title + " " + initial + " " + (filter == null ? null : filter.description()));
                return CompletableFuture.completedFuture(Optional.empty());
            }

            @Override
            public CompletionStage<Optional<Path>> chooseFolder(String title, @Nullable Path initial) {
                asked.add("folder " + title + " " + initial);
                return CompletableFuture.completedFuture(Optional.empty());
            }
        };
        FileDialogs.Filter pdf = FileDialogs.Filter.of("PDF", "*.pdf");

        dialogs.openFile("Open");
        dialogs.openFile("Open", pdf);
        dialogs.openFiles("Add");
        dialogs.openFiles("Add", pdf);
        dialogs.saveFile("Save");
        dialogs.saveFile("Save", pdf);
        dialogs.chooseFolder("Where");

        assertEquals(List.of("open Open null null", "open Open null PDF", "several Add null null",
                "several Add null PDF", "save Save null null", "save Save null PDF", "folder Where null"),
                asked);
        assertThrows(NullPointerException.class, () -> dialogs.openFile("Open", (FileDialogs.Filter) null),
                "no filter is the call without one");
    }

    // ---------------------------------------------------------------- motions

    @Test
    void aMotionWithNothingToRunArrivesAsOneWithNullDoes() {
        Transform moved = new Transform(new Block());
        Opacity faded = new Opacity(moved);
        drawn(faded, 200, 200);

        moved.slideTo(10, 20, 0.3);
        moved.scaleTo(2, 3, 0.3);
        moved.rotateTo(45, 0.3);
        faded.fadeTo(0.25f, 0.3);
        runtime.drain();

        // A scene nobody draws for goes straight to the end of each.
        assertEquals(10, moved.translationX());
        assertEquals(20, moved.translationY());
        assertEquals(2, moved.scaleX());
        assertEquals(3, moved.scaleY());
        assertEquals(45, moved.rotation());
        assertEquals(0.25f, faded.opacity());

        boolean[] swapped = {false};
        moved.flipTo(Transform.Flip.FORWARD, 0.3, () -> swapped[0] = true);
        for (int i = 0; i < 10 && !swapped[0]; i++) {
            runtime.drain();
        }
        assertTrue(swapped[0], "what swaps the two faces still runs");
    }

    // -------------------------------------------------------------------- spi

    @Test
    void aFrameOfAKnownAgeIsOneForContentWithNoSample() {
        FrameInfo frame = new FrameInfo(400, 300, 2f, 3);
        assertEquals(new FrameInfo(400, 300, 2f, false, Float.NaN, 3), frame);
        assertFalse(frame.rePresent());
        assertTrue(Float.isNaN(frame.gpuFrameMs()));
        assertEquals(3, frame.bufferAge());
    }

    @Test
    void aBackendNamesTheServicesItHas() {
        ImageDecoder images = stub(ImageDecoder.class);
        SvgRenderer svg = stub(SvgRenderer.class);
        BackendServices needed = BackendServices.of(runtime, RULER, FontCatalog.EMPTY,
                FontLoader.UNAVAILABLE, images, svg);
        assertSame(runtime, needed.ui());
        assertSame(svg, needed.svgRenderer());
        assertNull(needed.graphics3d());
        assertNull(needed.videoSurfaces());
        assertNull(needed.audioEngine());
        assertNull(needed.audioDecoder());
        assertNull(needed.glyphOutlines());
        assertNull(needed.offscreenPainter());
        assertNull(needed.canvasSurfaces());

        CanvasSurfaces.Provider surfaces = stub(CanvasSurfaces.Provider.class);
        BackendServices more = needed.canvasSurfaces(surfaces);
        assertSame(surfaces, more.canvasSurfaces());
        assertNull(more.offscreenPainter(), "and nothing else with it");
        assertSame(images, more.imageDecoder());
        assertNull(needed.canvasSurfaces(), "the one it came from is as it was");

        assertThrows(NullPointerException.class, () -> BackendServices.of(runtime, null,
                FontCatalog.EMPTY, FontLoader.UNAVAILABLE, images, svg), "a required one is still required");
        assertThrows(NullPointerException.class, () -> needed.canvasSurfaces(null),
                "and a service a backend has not is one it does not name");
    }

    // -------------------------------------------------------------- the names

    @Test
    void theNamesAreTheNumbersTheyReplace() {
        // Bridges and callers written before the names compare with the numbers.
        assertEquals(-1, Accessibility.HEADER_ROW);
        assertEquals(-2, Accessibility.SUMMARY_ROW);
        assertEquals(Integer.MAX_VALUE, StyledLayout.ANY_LINES);

        Grid grid = new Grid(2);
        grid.expandedColumn(1);
        grid.expandedColumn(Grid.NO_COLUMN); // accepted, as -1 was

        Transform flat = new Transform(new Block());
        flat.setPerspective(800);
        flat.setPerspective(Transform.NO_PERSPECTIVE);
        assertEquals(Float.POSITIVE_INFINITY, flat.perspective());

        assertEquals(-1f, TextArea.UNSET);
        assertEquals(-1f, TextField.UNSET);
        assertEquals(-1f, ImageView.UNSET);
        assertEquals(-1f, VideoView.UNSET);
    }

    // ------------------------------------------------------------- the driver

    @Test
    void theDriverHasTheHalvesOfItsGestures() {
        Block block = new Block(200, 200);
        block.setFocusable(true);
        Scene scene = drawn(block, 200, 200);
        SceneDriver driver = SceneDriver.drive(scene);

        driver.rightClick(50, 50);
        assertTrue(block.heard.contains("PRESS " + Keys.MOUSE_RIGHT + " x1 at 50"), block.heard.toString());
        assertTrue(block.heard.contains("RELEASE " + Keys.MOUSE_RIGHT + " x1 at 50"), block.heard.toString());

        block.heard.clear();
        driver.doubleClick(60, 60);
        assertTrue(block.heard.contains("PRESS " + Keys.MOUSE_LEFT + " x2 at 60"), block.heard.toString());

        block.heard.clear();
        driver.mouseDown(20, 20);
        assertEquals(List.of("PRESS " + Keys.MOUSE_LEFT + " x1 at 20"), block.heard, "down, and held");
        driver.mouseUp(20, 20);
        assertTrue(block.heard.contains("RELEASE " + Keys.MOUSE_LEFT + " x1 at 20"), block.heard.toString());

        block.heard.clear();
        driver.drag(90, 150, 180, 150); // away from the last press, which would make this a second click
        assertEquals("PRESS " + Keys.MOUSE_LEFT + " x1 at 90", block.heard.get(0));
        assertTrue(block.heard.stream().anyMatch(heard -> heard.startsWith("DRAG") && heard.endsWith("at 180")),
                block.heard.toString());
        assertTrue(block.heard.stream().anyMatch(heard -> heard.startsWith("RELEASE") && heard.endsWith("at 180")),
                block.heard.toString());

        block.requestFocus();
        block.heard.clear();
        driver.keyDown(Keys.RIGHT, Keys.MOD_SHIFT);
        assertEquals(List.of("DOWN " + Keys.RIGHT + " +" + Keys.MOD_SHIFT), block.heard, "down, and held");
        driver.keyUp(Keys.RIGHT, Keys.MOD_SHIFT);
        assertEquals(List.of("DOWN " + Keys.RIGHT + " +" + Keys.MOD_SHIFT, "UP " + Keys.RIGHT + " +" + Keys.MOD_SHIFT),
                block.heard);
    }
}
