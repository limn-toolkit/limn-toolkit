package limn.graphics;

import limn.backend.spi.TrayPicture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An {@link SvgIcon} is a shape that takes the colour it is drawn in, and
 * {@link SvgIcon#asPicture()} is the same SVG as a picture that keeps its own.
 */
class SvgIconPictureTest {

    /** Draws every SVG as an opaque red square. */
    private final SvgRenderer red = limn.testfixtures.FakeSvg.renderer((svg, px) -> {
        byte[] pixels = new byte[px * px * 4];
        for (int i = 0; i < pixels.length; i += 4) {
            pixels[i] = (byte) 0xD3;
            pixels[i + 1] = (byte) 0x2F;
            pixels[i + 2] = (byte) 0x2F;
            pixels[i + 3] = (byte) 0xFF;
        }
        return new Image(px, px, pixels);
    });

    @AfterEach
    void uninstall() {
        SvgIcon.uninstallRenderer(red);
    }

    @Test
    void anSvgIconIsAShapeAndAsAPictureItIsNot() {
        SvgIcon shape = SvgIcon.of("<svg/>");
        assertTrue(shape.tintable());

        SvgIcon picture = shape.asPicture();
        assertFalse(picture.tintable());
        assertNotSame(shape, picture);
        assertTrue(shape.tintable(), "the icon it was made from is the shape it was");
        assertSame(picture, picture.asPicture(), "a picture is already one");
    }

    @Test
    void aPictureKeepsTheRateAndARateKeepsThePicture() {
        SvgIcon shape = SvgIcon.of("<svg/>");
        assertFalse(shape.asPicture().withFrameRate(12).tintable());
        assertEquals(12, shape.withFrameRate(12).asPicture().frameRate());
        assertTrue(shape.withFrameRate(12).tintable());
    }

    @Test
    void aSystemsMenuColoursTheShapeAndLeavesThePictureAsItIs() {
        SvgIcon.installRenderer(red);
        SvgIcon shape = SvgIcon.of("<svg/>");
        Color text = Color.rgb(0x000000);

        byte[] coloured = new TrayPicture(shape, null, false, 0).render(8, text, false).pixels();
        assertEquals(0x00, coloured[0] & 0xFF, "the shape in the menu's text colour");
        assertEquals(0x00, coloured[1] & 0xFF);

        byte[] kept = new TrayPicture(shape.asPicture(), null, false, 0).render(8, text, false).pixels();
        assertEquals(0xD3, kept[0] & 0xFF, "the picture in its own");
        assertEquals(0x2F, kept[1] & 0xFF);
        assertEquals(0x2F, kept[2] & 0xFF);
        assertEquals(0xFF, kept[3] & 0xFF);
    }
}
