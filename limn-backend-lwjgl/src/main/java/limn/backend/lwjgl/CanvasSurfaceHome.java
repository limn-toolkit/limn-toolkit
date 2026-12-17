package limn.backend.lwjgl;

import limn.backend.RenderStats;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * The context the {@link GlCanvasSurface}s made in it belong to, and the one place that says
 * whether that context is the current one. Two kinds: a window's, whose surfaces are used inside
 * its frames, and the backend's own ({@link OffscreenContext}), whose surfaces are used outside
 * every frame.
 *
 * <p>The object outlives its context's losses: a window keeps its {@link GlCanvas}
 * through a loss, and the backend keeps its {@link OffscreenContext}, so a surface's owner is
 * checked by identity across a loss as a video surface's is.
 */
abstract class CanvasSurfaceHome {

    private final Set<GlCanvasSurface> surfaces = Collections.newSetFromMap(new IdentityHashMap<>());
    private final FontStore fonts;

    CanvasSurfaceHome(FontStore fonts) {
        this.fonts = fonts;
    }

    /** A window's: its surfaces are used inside its frames. */
    static CanvasSurfaceHome of(GlCanvas window, FontStore fonts) {
        return new CanvasSurfaceHome(fonts) {
            @Override
            void enter() {
                GlCanvas frame = GlCanvas.current();
                if (frame == null || frame.surfaceHome() != this) {
                    throw new IllegalStateException(frame == null
                            ? "this canvas surface was made in a window's frame and is used only inside that window's"
                            + " frames, where its context is current; none is being drawn now"
                            : "this canvas surface belongs to another window and is used only inside that window's"
                            + " frames");
                }
            }

            @Override
            GlCanvas baseCanvas() {
                return window.offscreen();
            }
        };
    }

    /** The backend's own: its surfaces are used outside every frame. */
    static CanvasSurfaceHome of(OffscreenContext context, FontStore fonts) {
        return new CanvasSurfaceHome(fonts) {
            @Override
            void enter() {
                GlCanvas frame = GlCanvas.current();
                if (frame != null) {
                    if (frame.surfaceHome() == this) {
                        return; // inside a paint of another surface of this context
                    }
                    throw new IllegalStateException("this canvas surface was made outside every frame and belongs to"
                            + " the backend's own context; it is used outside frames, not inside a window's");
                }
                String failure = context.enter();
                if (failure != null) {
                    throw new IllegalStateException("no context for canvas surfaces here: " + failure);
                }
            }

            @Override
            GlCanvas baseCanvas() {
                return context.canvas();
            }
        };
    }

    /**
     * Makes sure this context is the current one, making it so where that is this home's to do.
     *
     * @throws IllegalStateException where it is not and cannot be
     */
    abstract void enter();

    /** The canvas a surface is painted with outside a frame of this context; this context must be current. */
    abstract GlCanvas baseCanvas();

    FontStore fonts() {
        return fonts;
    }

    GlCanvasSurface create(int width, int height) {
        enter();
        GlCanvasSurface surface = new GlCanvasSurface(this, width, height);
        GlCanvasSurface.checkDevice(width, height);
        surfaces.add(surface);
        return surface;
    }

    void forget(GlCanvasSurface surface) {
        surfaces.remove(surface);
    }

    /** Every surface forgets its device names without a GL call: the context they lived in is gone. */
    void contextLost() {
        for (GlCanvasSurface surface : surfaces) {
            surface.contextLost();
        }
    }

    /** Releases every surface, with this context current: the context itself is going. */
    void disposeAll() {
        for (GlCanvasSurface surface : new ArrayList<>(surfaces)) {
            surface.release();
        }
        surfaces.clear();
    }

    RenderStats stats() {
        RenderStats stats = RenderStats.EMPTY;
        for (GlCanvasSurface surface : surfaces) {
            stats = stats.plus(surface.stats());
        }
        return stats;
    }

    /** @return how many surfaces live in this context; for tests */
    int count() {
        return surfaces.size();
    }

    /** @return a surface's home if it is one of this backend's, else null */
    static @Nullable CanvasSurfaceHome homeOf(Object surface) {
        return surface instanceof GlCanvasSurface gl ? gl.home() : null;
    }
}
