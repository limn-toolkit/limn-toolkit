package limn.backend.lwjgl;

import limn.backend.spi.MenuRow;
import limn.backend.spi.TrayHost;
import limn.backend.spi.TrayPicture;
import limn.backend.spi.TrayState;
import limn.graphics.Color;
import limn.graphics.Icon;
import limn.graphics.Image;
import limn.graphics.SvgIcon;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the Windows tray works out before it asks the system anything. */
class WindowsTrayTest {

    private static MenuRow row(String label, char mnemonic) {
        return new MenuRow(1, MenuRow.Kind.COMMAND, label, true, false, mnemonic, List.of());
    }

    @Test
    void anIconsNumberIsSixteenBitsNeverZeroAndTheSameEachRun() {
        for (String id : new String[] {"orders", "limn-showcase", "a", "x".repeat(64)}) {
            int number = WindowsTray.numberOf(id);
            assertTrue(number >= 1 && number <= 0xFFFF, id + " -> " + number);
            assertEquals(number, WindowsTray.numberOf(id));
        }
        assertEquals(41274, WindowsTray.numberOf("orders"), "a release that changed this would lose the user's choice");
        assertTrue(WindowsTray.numberOf("orders") != WindowsTray.numberOf("limn-showcase"));
    }

    @Test
    void theStructureIsAsTheSystemLaysItOut() {
        // NOTIFYICONDATAW, 64-bit: the tooltip's 128 units end where the state begins, and the
        // version shares its place with the timeout after the balloon's 256.
        assertEquals(WindowsTray.DATA_TIP + WindowsTray.TIP_UNITS * 2, 296);
        assertEquals(296 + 4 + 4 + 256 * 2, WindowsTray.DATA_VERSION);
        assertEquals(WindowsTray.DATA_VERSION + 4 + 64 * 2 + 4 + 16 + 8, WindowsTray.DATA_SIZE);
    }

    @Test
    void aTooltipIsCutToItsRoomAndNeverThroughAPair() {
        assertEquals("Orders\0", new String(WindowsTray.tip("Orders"), StandardCharsets.UTF_16LE));
        byte[] cut = WindowsTray.tip("x".repeat(300));
        assertEquals(WindowsTray.TIP_UNITS * 2, cut.length);
        String pair = "x".repeat(126) + "😀";
        String kept = new String(WindowsTray.tip(pair), StandardCharsets.UTF_16LE);
        assertEquals("x".repeat(126) + "\0", kept, "half a character is not shown");
    }

    @Test
    void anAmpersandInALabelIsTheTextsAndTheAccessLetterIsMarked() {
        assertEquals("Save && close", WindowsTray.label(row("Save & close", (char) 0)));
        assertEquals("&Open", WindowsTray.label(row("Open", 'O')));
        assertEquals("E&xit", WindowsTray.label(row("Exit", 'X')));
        assertEquals("Name Ctrl", WindowsTray.label(row("Name\tCtrl", (char) 0)));
    }

    @Test
    void anAcceleratorGoesInTheMenusSecondColumn() {
        MenuRow row = new MenuRow(1, MenuRow.Kind.COMMAND, "Quit", true, false, 'Q', List.of(), null, "Q",
                limn.input.Keys.MOD_CONTROL);
        assertEquals("&Quit\tCtrl+Q", WindowsTray.label(row));
        // MENUITEMINFOW, 64-bit: the item's bitmap is its last member.
        assertEquals(WindowsTray.ITEM_INFO_BITMAP + 8, WindowsTray.ITEM_INFO_SIZE);
    }

    @Test
    void onMacOsAKeyIsALowerCaseLetterOrAFunctionKeysCharacter() {
        assertEquals("q", MacTray.keyEquivalent("Q"));
        assertEquals(",", MacTray.keyEquivalent(","));
        assertEquals(String.valueOf((char) 0xF708), MacTray.keyEquivalent("F5"));
        assertEquals("\uF729", MacTray.keyEquivalent("Home"), "a key that types nothing has AppKit's character for it");
        assertEquals("", MacTray.keyEquivalent("Key400"), "a key with no such form is not shown");
        assertEquals("", MacTray.keyEquivalent(""));
        assertEquals(1L << 20 | 1L << 17,
                MacTray.modifierMask(limn.input.Keys.MOD_SUPER | limn.input.Keys.MOD_SHIFT));
    }

    @Test
    void darkMenusAreDeclaredFromTheBuildThatTakesAModeUnlessTurnedOff() {
        assertFalse(WindowsDarkMenus.wanted(17763, null), "the number is another function there");
        assertFalse(WindowsDarkMenus.wanted(0, null));
        assertTrue(WindowsDarkMenus.wanted(18362, null));
        assertTrue(WindowsDarkMenus.wanted(26100, "true"));
        assertFalse(WindowsDarkMenus.wanted(26100, "false"));
    }

    // ---- pictures -----------------------------------------------------------------------------

    /** A square of one colour, half transparent; drawn for a dark surface it is white. */
    private static Icon square(int rgb, boolean tintable) {
        return new Icon() {
            @Override
            public Image image(int pixelSize, boolean dark) {
                int colour = dark ? 0xFFFFFF : rgb;
                byte[] px = new byte[pixelSize * pixelSize * 4];
                for (int i = 0; i < px.length; i += 4) {
                    px[i] = (byte) (colour >> 16);
                    px[i + 1] = (byte) (colour >> 8);
                    px[i + 2] = (byte) colour;
                    px[i + 3] = (byte) 0x80;
                }
                return new Image(pixelSize, pixelSize, px);
            }

            @Override
            public boolean tintable() {
                return tintable;
            }
        };
    }

    /** An icon as an SVG one is: its bitmap is asked for on one thread, and it refuses any other. */
    private static Icon confinedTo(Thread thread, List<String> askedOn, Icon icon) {
        return new Icon() {
            @Override
            public Image image(int pixelSize, boolean dark) {
                askedOn.add(Thread.currentThread().getName());
                if (Thread.currentThread() != thread) {
                    throw new IllegalStateException("Not on the UI thread: " + Thread.currentThread().getName());
                }
                return icon.image(pixelSize, dark);
            }

            @Override
            public boolean tintable() {
                return icon.tintable();
            }
        };
    }

    private static TrayState state(Icon picture, Icon shape) {
        return new TrayState("Orders", "", picture == null ? null : new TrayPicture(picture, null, false, 0),
                shape == null ? null : new TrayPicture(shape, null, false, 0), false, false, false);
    }

    @Test
    void thePictureIsTheShapeInTheTaskBarsColourWhenThereIsOneElseTheOneInColour() {
        Icon picture = square(0x2E7DFF, false);
        Icon shape = square(0x808080, true);

        Image onLight = WindowsTray.picture(state(picture, shape), new WindowsTray.Look(20, true, null));
        assertNotNull(onLight);
        assertEquals(20, onLight.width());
        assertEquals(0x00, onLight.pixels()[0] & 0xFF, "the shape, black on a light task bar");
        Image onDark = WindowsTray.picture(state(picture, shape), new WindowsTray.Look(16, false, null));
        assertEquals(0xFF, onDark.pixels()[0] & 0xFF, "and white on a dark one");
        Image contrast = WindowsTray.picture(state(picture, shape),
                new WindowsTray.Look(16, false, Color.rgb(0x00FF00)));
        assertEquals(0x00, contrast.pixels()[0] & 0xFF, "a high-contrast scheme's text colour before either");
        assertEquals(0xFF, contrast.pixels()[1] & 0xFF);

        Image coloured = WindowsTray.picture(state(picture, null), new WindowsTray.Look(16, true, null));
        assertEquals(0x2E, coloured.pixels()[0] & 0xFF, "with no shape, the picture as it is");
        Image forDark = WindowsTray.picture(state(picture, null), new WindowsTray.Look(16, false, null));
        assertEquals(0xFF, forDark.pixels()[0] & 0xFF, "in its form for a dark task bar when that is what it is on");
        assertNull(WindowsTray.picture(state(null, null), new WindowsTray.Look(16, true, null)));
    }

    @Test
    void everyRowsPictureIsDrawnBeforeTheMenuIsBuiltAndARowThatCannotBeDrawnGoesWithout() {
        Icon refuses = new Icon() {
            @Override
            public Image image(int pixelSize, boolean dark) {
                throw new IllegalStateException("refused");
            }
        };
        MenuRow inside = new MenuRow(3, MenuRow.Kind.COMMAND, "Recent", true, false, (char) 0, List.of(),
                square(0x808080, true), "", 0);
        MenuRow open = new MenuRow(1, MenuRow.Kind.COMMAND, "Open", true, false, (char) 0, List.of(),
                square(0x2E7DFF, false), "", 0);
        MenuRow more = new MenuRow(2, MenuRow.Kind.SUBMENU, "More", true, false, (char) 0, List.of(inside));
        MenuRow broken = new MenuRow(4, MenuRow.Kind.COMMAND, "Broken", true, false, (char) 0, List.of(), refuses, "", 0);

        Map<MenuRow, Image> light = WindowsTray.rowPictures(List.of(open, more, broken), 20, false);
        assertEquals(20, light.get(open).width());
        assertEquals(0x2E, light.get(open).pixels()[0] & 0xFF, "a picture in colour is left as it is");
        assertEquals(0x00, light.get(inside).pixels()[0] & 0xFF, "a submenu's row, a shape in the menu's text colour");
        assertNull(light.get(more), "a row with no icon has no picture");
        assertNull(light.get(broken), "and the row whose icon refused is shown without one");
        assertEquals(2, light.size());

        Map<MenuRow, Image> dark = WindowsTray.rowPictures(List.of(open, more), 16, true);
        assertEquals(0xFF, dark.get(inside).pixels()[0] & 0xFF, "white on a dark menu");
        MenuRow equal = new MenuRow(2, MenuRow.Kind.SUBMENU, "More", true, false, (char) 0, List.of(inside));
        assertEquals(more, equal);
        assertNull(dark.get(equal), "a picture is its own row's, whatever row is equal to that one");
    }

    @Test
    void aRowsSvgIsOneColourAsAShapeAndKeepsItsOwnAsAPicture() {
        LunaSvgRenderer renderer = new LunaSvgRenderer();
        SvgIcon.installRenderer(renderer);
        try {
            SvgIcon shape = SvgIcon.of("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 16 16'>"
                    + "<circle cx='8' cy='8' r='7' fill='#D32F2F'/>"
                    + "<rect x='4' y='7' width='8' height='2' fill='#FFFFFF'/></svg>");
            MenuRow asShape = new MenuRow(1, MenuRow.Kind.COMMAND, "Stop", true, false, (char) 0, List.of(), shape, "", 0);
            MenuRow asPicture = new MenuRow(2, MenuRow.Kind.COMMAND, "Stop", true, false, (char) 0, List.of(),
                    shape.asPicture(), "", 0);
            Map<MenuRow, Image> drawn = WindowsTray.rowPictures(List.of(asShape, asPicture), 32, false);
            assertEquals(Set.of("000000"), opaqueColours(drawn.get(asShape)),
                    "a red disc with a white bar, as a shape, is a disc of the menu's text colour");
            assertEquals(Set.of("D32F2F", "FFFFFF"), opaqueColours(drawn.get(asPicture)),
                    "and as a picture it is the disc and the bar");

            SvgIcon inherits = SvgIcon.of("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 16 16'>"
                    + "<circle cx='8' cy='8' r='7' fill='currentColor'/></svg>").asPicture();
            MenuRow inherited = new MenuRow(3, MenuRow.Kind.COMMAND, "Dot", true, false, (char) 0, List.of(), inherits, "", 0);
            assertEquals(Set.of("000000"), opaqueColours(WindowsTray.rowPictures(List.of(inherited), 32, true).get(inherited)),
                    "what a picture leaves to the current colour is black, on a dark menu too");
        } finally {
            SvgIcon.uninstallRenderer(renderer);
        }
    }

    /** The colours of the pixels that are fully opaque, which leaves out the softened edges. */
    private static Set<String> opaqueColours(Image image) {
        Set<String> out = new TreeSet<>();
        byte[] p = image.pixels();
        for (int i = 0; i < p.length; i += 4) {
            if ((p[i + 3] & 0xFF) == 0xFF) {
                out.add(String.format("%02X%02X%02X", p[i] & 0xFF, p[i + 1] & 0xFF, p[i + 2] & 0xFF));
            }
        }
        return out;
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void anIconsBitmapIsAskedForOnTheUiThreadAndNeverOnTheTraysOwn() throws Exception {
        ExecutorService ui = Executors.newSingleThreadExecutor();
        List<String> askedOn = new CopyOnWriteArrayList<>();
        TrayHost host = new TrayHost() {
            @Override
            public List<MenuRow> menu() {
                return List.of();
            }

            @Override
            public void choose(int id) {
            }

            @Override
            public void activate() {
            }

            @Override
            public void availabilityChanged() {
            }
        };
        WindowsTray tray = new WindowsTray("limn-test-confined-icon", host, ui);
        try {
            Thread uiThread = ui.submit(Thread::currentThread).get();
            Icon picture = confinedTo(uiThread, askedOn, square(0x2E7DFF, false));
            Icon shape = confinedTo(uiThread, askedOn, square(0x808080, true));
            ui.submit(() -> tray.update(state(picture, null))).get();
            ui.submit(() -> tray.update(state(picture, shape))).get();
            // With a shell to take it the icon is added; with none, as in a session with no desktop,
            // the tray's thread has still had the time it took to ask for the bitmap itself.
            long until = System.nanoTime() + 2_000_000_000L;
            while (!tray.isAvailable() && System.nanoTime() < until) {
                Thread.sleep(20);
            }
            Thread.sleep(200);
            assertFalse(askedOn.isEmpty(), "the pictures were drawn");
            assertEquals(List.of(), askedOn.stream().filter(name -> !name.equals(uiThread.getName())).toList(),
                    "and on no thread but the UI thread");
        } finally {
            ui.submit(tray::dispose).get();
            ui.shutdown();
        }
    }
}
