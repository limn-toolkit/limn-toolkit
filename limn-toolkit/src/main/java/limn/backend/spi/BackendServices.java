package limn.backend.spi;

import java.util.Objects;

import limn.concurrent.Ui;
import limn.concurrent.UiRuntime;
import limn.graphics.CanvasSurfaces;
import limn.graphics.FontCatalog;
import limn.graphics.FontLoader;
import limn.graphics.Fonts;
import limn.graphics.ImageDecoder;
import limn.graphics.Images;
import limn.graphics.SvgIcon;
import limn.graphics.SvgRenderer;
import limn.graphics.TextRuler;
import limn.graphics.TextRulers;
import limn.render3d.Graphics3D;
import limn.sound.AudioDecoder;
import limn.sound.AudioEngine;
import limn.sound.Sounds;
import limn.video.VideoSurfaces;
import org.jspecify.annotations.Nullable;

/**
 * Everything a {@link limn.backend.Backend} provides to the toolkit besides its windows, named in one place and
 * installed by one call.
 *
 * <p>Until 2026-09-22 a backend installed each of these through a static setter of its own, and
 * nothing on the SPI said which it owed: a backend that forgot the text ruler measured every string
 * as zero wide, with no error anywhere. A backend now builds this record in its constructor and calls
 * {@link #install()}; the record's constructor refuses a missing required service on the spot.
 *
 * <p>Five services are <b>required</b> — nothing draws without them. Seven are <b>optional</b>, and
 * {@code null} is how a backend says it has none: a machine with no audio device, a backend without
 * 3D or without GPU video surfaces, one that cannot outline glyphs or draw off a window. The toolkit
 * then reports the capability as unavailable ({@code Sounds.isAvailable()}, {@code Graphics3D},
 * {@code VideoSurfaces}) or degrades (a printed document draws text it cannot outline from nothing,
 * and a layer under a Porter-Duff rule as normal painting, each with a warning) rather than failing.
 *
 * @param ui            the user-interface thread's runtime, bound to the thread that will run the loop
 * @param textRuler     measures and shapes text
 * @param fontCatalog   the font families the platform offers
 * @param fontLoader    reads a font file the application names, and a family's faces ahead of
 *                      their first use
 * @param imageDecoder  decodes image files
 * @param svgRenderer   draws SVG
 * @param graphics3d    the 3D viewport's renderer, or {@code null} for none
 * @param videoSurfaces GPU surfaces a video view composites, or {@code null} for none
 * @param audioEngine   plays sound, or {@code null} for no audio device
 * @param audioDecoder  decodes sound files, or {@code null} when there is no audio at all
 * @param glyphOutlines the outlines of the glyphs the text ruler shapes, which a printed document
 *                      writes as text, or {@code null} for none
 * @param offscreenPainter draws into a picture off any window, which a printed document asks for
 *                      where PDF has no operator for what was drawn, or {@code null} for none
 * @param canvasSurfaces pictures kept on the device that the canvas draws into and composites, or
 *                      {@code null} for none
 */
public record BackendServices(UiRuntime ui, TextRuler textRuler, FontCatalog fontCatalog,
                              FontLoader fontLoader, ImageDecoder imageDecoder,
                              SvgRenderer svgRenderer, Graphics3D.@Nullable Provider graphics3d,
                              VideoSurfaces.@Nullable Provider videoSurfaces, @Nullable AudioEngine audioEngine,
                              @Nullable AudioDecoder audioDecoder, @Nullable GlyphOutlines glyphOutlines,
                              @Nullable OffscreenPainter offscreenPainter,
                              CanvasSurfaces.@Nullable Provider canvasSurfaces) {

    public BackendServices {
        Objects.requireNonNull(ui, "ui: a backend must provide the user-interface runtime");
        Objects.requireNonNull(textRuler, "textRuler: without it every text measures zero");
        Objects.requireNonNull(fontCatalog, "fontCatalog (FontCatalog.EMPTY when the platform lists none)");
        Objects.requireNonNull(fontLoader, "fontLoader (FontLoader.UNAVAILABLE when files cannot be read)");
        Objects.requireNonNull(imageDecoder, "imageDecoder: images and icons decode through it");
        Objects.requireNonNull(svgRenderer, "svgRenderer: every icon is an SVG");
    }

    /**
     * The services nothing draws without, and none of the optional ones: each of those is added by
     * the method of its name, so a backend names what it has and passes no {@code null} for what it
     * has not.
     *
     * <pre>{@code
     * BackendServices.of(ui, ruler, catalog, loader, images, svg)
     *         .audio(engine, decoder)
     *         .canvasSurfaces(surfaces)
     *         .install();
     * }</pre>
     *
     * @return the services, with every optional one absent
     * @throws NullPointerException if any of the six is {@code null}
     */
    public static BackendServices of(UiRuntime ui, TextRuler textRuler, FontCatalog fontCatalog,
                                     FontLoader fontLoader, ImageDecoder imageDecoder,
                                     SvgRenderer svgRenderer) {
        return new BackendServices(ui, textRuler, fontCatalog, fontLoader, imageDecoder, svgRenderer,
                null, null, null, null, null, null, null);
    }

    /** @return these services with {@code provider} as the 3D viewport's renderer */
    public BackendServices graphics3d(Graphics3D.Provider provider) {
        return new BackendServices(ui, textRuler, fontCatalog, fontLoader, imageDecoder, svgRenderer,
                Objects.requireNonNull(provider, "provider"), videoSurfaces, audioEngine, audioDecoder,
                glyphOutlines, offscreenPainter, canvasSurfaces);
    }

    /** @return these services with {@code provider} making the GPU surfaces a video view composites */
    public BackendServices videoSurfaces(VideoSurfaces.Provider provider) {
        return new BackendServices(ui, textRuler, fontCatalog, fontLoader, imageDecoder, svgRenderer,
                graphics3d, Objects.requireNonNull(provider, "provider"), audioEngine, audioDecoder,
                glyphOutlines, offscreenPainter, canvasSurfaces);
    }

    /**
     * @param engine  plays sound, or {@code null} on a machine with no audio device, where the
     *                decoder can still read a file's length
     * @param decoder decodes sound files
     * @return these services with sound
     */
    public BackendServices audio(@Nullable AudioEngine engine, AudioDecoder decoder) {
        return new BackendServices(ui, textRuler, fontCatalog, fontLoader, imageDecoder, svgRenderer,
                graphics3d, videoSurfaces, engine, Objects.requireNonNull(decoder, "decoder"),
                glyphOutlines, offscreenPainter, canvasSurfaces);
    }

    /** @return these services with {@code outlines} giving the outlines of the glyphs the ruler shapes */
    public BackendServices glyphOutlines(GlyphOutlines outlines) {
        return new BackendServices(ui, textRuler, fontCatalog, fontLoader, imageDecoder, svgRenderer,
                graphics3d, videoSurfaces, audioEngine, audioDecoder,
                Objects.requireNonNull(outlines, "outlines"), offscreenPainter, canvasSurfaces);
    }

    /** @return these services with {@code painter} drawing into a picture off any window */
    public BackendServices offscreenPainter(OffscreenPainter painter) {
        return new BackendServices(ui, textRuler, fontCatalog, fontLoader, imageDecoder, svgRenderer,
                graphics3d, videoSurfaces, audioEngine, audioDecoder, glyphOutlines,
                Objects.requireNonNull(painter, "painter"), canvasSurfaces);
    }

    /** @return these services with {@code provider} making the pictures kept on the device */
    public BackendServices canvasSurfaces(CanvasSurfaces.Provider provider) {
        return new BackendServices(ui, textRuler, fontCatalog, fontLoader, imageDecoder, svgRenderer,
                graphics3d, videoSurfaces, audioEngine, audioDecoder, glyphOutlines, offscreenPainter,
                Objects.requireNonNull(provider, "provider"));
    }

    /**
     * The services of a backend that keeps no canvas surface, as the record stood before canvas
     * surfaces were added.
     */
    public BackendServices(UiRuntime ui, TextRuler textRuler, FontCatalog fontCatalog,
                           FontLoader fontLoader, ImageDecoder imageDecoder,
                           SvgRenderer svgRenderer, Graphics3D.@Nullable Provider graphics3d,
                           VideoSurfaces.@Nullable Provider videoSurfaces, @Nullable AudioEngine audioEngine,
                           @Nullable AudioDecoder audioDecoder, @Nullable GlyphOutlines glyphOutlines,
                           @Nullable OffscreenPainter offscreenPainter) {
        this(ui, textRuler, fontCatalog, fontLoader, imageDecoder, svgRenderer, graphics3d, videoSurfaces,
                audioEngine, audioDecoder, glyphOutlines, offscreenPainter, null);
    }

    /**
     * The services of a backend that draws no picture off a window, as the record stood before the
     * offscreen painter was added.
     */
    public BackendServices(UiRuntime ui, TextRuler textRuler, FontCatalog fontCatalog,
                           FontLoader fontLoader, ImageDecoder imageDecoder,
                           SvgRenderer svgRenderer, Graphics3D.@Nullable Provider graphics3d,
                           VideoSurfaces.@Nullable Provider videoSurfaces, @Nullable AudioEngine audioEngine,
                           @Nullable AudioDecoder audioDecoder, @Nullable GlyphOutlines glyphOutlines) {
        this(ui, textRuler, fontCatalog, fontLoader, imageDecoder, svgRenderer, graphics3d, videoSurfaces,
                audioEngine, audioDecoder, glyphOutlines, null, null);
    }

    /**
     * The services of a backend that outlines no glyph, as the record stood before glyph outlines were added.
     */
    public BackendServices(UiRuntime ui, TextRuler textRuler, FontCatalog fontCatalog,
                           FontLoader fontLoader, ImageDecoder imageDecoder,
                           SvgRenderer svgRenderer, Graphics3D.@Nullable Provider graphics3d,
                           VideoSurfaces.@Nullable Provider videoSurfaces, @Nullable AudioEngine audioEngine,
                           @Nullable AudioDecoder audioDecoder) {
        this(ui, textRuler, fontCatalog, fontLoader, imageDecoder, svgRenderer, graphics3d, videoSurfaces,
                audioEngine, audioDecoder, null, null, null);
    }

    /**
     * Installs every service where the toolkit reads it. Once, from the backend's constructor, on the
     * thread the backend's loop will run on.
     */
    public void install() {
        Ui.install(ui);
        TextRulers.install(textRuler);
        Fonts.installCatalog(fontCatalog);
        Fonts.installLoader(fontLoader);
        Images.installDecoder(imageDecoder);
        SvgIcon.installRenderer(svgRenderer);
        if (graphics3d != null) {
            Graphics3D.install(graphics3d);
        }
        if (videoSurfaces != null) {
            VideoSurfaces.install(videoSurfaces);
        }
        if (audioEngine != null) {
            Sounds.installEngine(audioEngine);
        }
        if (audioDecoder != null) {
            Sounds.installDecoder(audioDecoder);
        }
        if (glyphOutlines != null) {
            GlyphOutlines.install(glyphOutlines);
        }
        if (offscreenPainter != null) {
            OffscreenPainter.install(offscreenPainter);
        }
        if (canvasSurfaces != null) {
            CanvasSurfaces.install(canvasSurfaces);
        }
    }
}
