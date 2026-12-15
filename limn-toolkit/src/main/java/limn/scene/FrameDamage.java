package limn.scene;

import limn.graphics.Rect;

import java.util.List;
import java.util.Objects;

/**
 * What one frame of a scene changed: nothing, the whole scene, or a few rectangles of it
 * ({@link Scene#lastFrameDamage()}). For whoever keeps the picture a scene was drawn into and has
 * to carry the change on: a stream that encodes only what moved, a copy that is kept in step.
 *
 * <p>The rectangles are in the scene's units and lie on the device pixel grid of the canvas the
 * frame was drawn with, so each edge multiplied by that canvas's content scale and rounded is a
 * whole pixel and nothing that changed lies outside. They may overlap, there are at most a handful,
 * and one may be larger than what moved inside it, since near ones are merged.
 *
 * @param whole whether everything may have changed; {@code rects} is then empty
 * @param rects what changed when it was not everything; empty with {@code whole} false when the
 *              frame changed nothing
 */
public record FrameDamage(boolean whole, List<Rect> rects) {

    /** The whole scene. */
    public static final FrameDamage WHOLE = new FrameDamage(true, List.of());
    /** Nothing: the picture is the one the frame before left. */
    public static final FrameDamage NOTHING = new FrameDamage(false, List.of());

    /** Copies {@code rects}, and refuses rectangles beside {@code whole}, which says more than they do. */
    public FrameDamage {
        rects = List.copyOf(Objects.requireNonNull(rects, "rects"));
        if (whole && !rects.isEmpty()) {
            throw new IllegalArgumentException("damage is the whole scene or a list of rectangles, not both");
        }
    }

    /** @return whether the frame changed nothing */
    public boolean isEmpty() {
        return !whole && rects.isEmpty();
    }
}
