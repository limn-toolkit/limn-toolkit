package limn.demo;

import limn.components.Label;
import limn.components.Theme;
import limn.components.tree.Tree;
import limn.graphics.Image;
import limn.graphics.Images;
import limn.graphics.Rect;
import limn.graphics.TextRulers;
import limn.i18n.I18n;
import limn.scene.ControlSize;
import limn.scene.Scene;
import limn.scene.Widget;
import limn.testing.HeadlessBackend;
import limn.testing.HeadlessUi;
import limn.testing.HeadlessWindow;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * No focus ring in the Showcase is cut by what holds its widget. A widget that paints past its box
 * says how far ({@code paintOutset}), and where a focusable one lies wholly inside every clipping
 * ancestor, what it paints past its box must be inside them too: a field flush against the top of
 * a split pane's page had its ring cut, and pages were each given a padding by hand to avoid it,
 * which is the mistake this keeps from coming back. A widget a scroll leaves partly outside its
 * viewport is not judged: its box is cut as well, and that is the scroll's.
 *
 * <p>Every page, in the window the Showcase opens, at 1100 by 760 and at a narrow 720 by 600.
 */
class ShowcaseFocusRingsTest {

    private static final float EPS = 0.5f;

    @Test
    void noFocusRingIsCutByAClippingAncestor() throws Exception {
        List<String> cut = new ArrayList<>();
        try (HeadlessUi ui = new HeadlessUi(() -> 0L)) {
            I18n.setLocale(Locale.ENGLISH);
            Theme.setCurrent(Theme.dark());
            ControlSize.setProcessDefault(ControlSize.MEDIUM);
            TextRulers.install(HeadlessWindow.RULER);
            limn.graphics.ImageDecoder blank = bytes -> new Image(16, 16, new byte[16 * 16 * 4]);
            Images.installDecoder(blank);
            limn.graphics.SvgIcon.installRenderer(
                    limn.testfixtures.FakeSvg.renderer((svg, px) -> new Image(1, 1, new byte[4])));
            try {
                HeadlessBackend backend = new HeadlessBackend(ui.runtime());
                for (int[] size : new int[][] {{1100, 760}, {720, 600}}) {
                    Scene scene = AppScene.create().scene();
                    HeadlessWindow window = backend.open(AppScene.TITLE, size[0], size[1]);
                    scene.bind(window);
                    window.frame();
                    @SuppressWarnings("unchecked")
                    Tree<AppScene.Place> navigation = (Tree<AppScene.Place>) find(scene.root(), Tree.class);
                    // The page the window opens on, the orders, and then every page by its id.
                    check(scene.root(), size[0] + "x" + size[1] + " (first page)", size, cut);
                    for (AppScene.Place top : AppScene.places(new Label(""), () -> new Label(""))) {
                        List<AppScene.Place> each = new ArrayList<>(top.under);
                        each.add(0, top);
                        for (AppScene.Place place : each) {
                            AppScene.Place shown = byId(navigation, place.id());
                            if (shown == null || shown.page == null) {
                                continue;
                            }
                            navigation.setSelected(shown);
                            window.frame();
                            check(scene.root(), size[0] + "x" + size[1] + " " + place.id(), size, cut);
                        }
                    }
                }
            } finally {
                Images.uninstallDecoder(blank);
                TextRulers.uninstall(HeadlessWindow.RULER);
            }
        }
        assertEquals(List.of(), cut, "focus rings cut by a clipping ancestor");
    }

    @SuppressWarnings("unchecked")
    private static AppScene.Place byId(Tree<AppScene.Place> navigation, String id) throws Exception {
        java.lang.reflect.Field field = Tree.class.getDeclaredField("model");
        field.setAccessible(true);
        Tree.Model<AppScene.Place> model = (Tree.Model<AppScene.Place>) field.get(navigation);
        for (AppScene.Place top : model.roots()) {
            if (top.id().equals(id)) {
                return top;
            }
            for (AppScene.Place place : model.children(top)) {
                if (place.id().equals(id)) {
                    return place;
                }
            }
        }
        return null;
    }

    private static Widget<?> find(Widget<?> root, Class<?> kind) {
        if (kind.isInstance(root)) {
            return root;
        }
        for (Widget<?> child : root.children()) {
            Widget<?> found = find(child, kind);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static void check(Widget<?> w, String page, int[] size, List<String> cut) throws Exception {
        if (!w.isVisible()) {
            return;
        }
        if (w.isFocusable() && w.isEnabled() && w.width() > 0 && w.height() > 0) {
            float outset = (float) call(w, "paintOutset");
            if (outset > 0) {
                Rect box = w.localToSceneBounds(0, 0, w.width(), w.height());
                float[] clip = {0, 0, size[0], size[1]};
                for (Widget<?> p = w.parent(); p != null; p = p.parent()) {
                    Widget<?> child = childOnPath(p, w);
                    if ((boolean) call(p, "clipsChildren")) {
                        float cx = (float) call(p, "clipX", child);
                        float cy = (float) call(p, "clipY", child);
                        float cw = (float) call(p, "clipWidth", child);
                        float ch = (float) call(p, "clipHeight", child);
                        Rect r = p.localToSceneBounds(cx, cy, cw, ch);
                        clip[0] = Math.max(clip[0], r.x());
                        clip[1] = Math.max(clip[1], r.y());
                        clip[2] = Math.min(clip[2], r.x() + r.width());
                        clip[3] = Math.min(clip[3], r.y() + r.height());
                    }
                }
                boolean boxInside = box.x() >= clip[0] - EPS && box.y() >= clip[1] - EPS
                        && box.x() + box.width() <= clip[2] + EPS && box.y() + box.height() <= clip[3] + EPS;
                boolean ringInside = box.x() - outset >= clip[0] - EPS && box.y() - outset >= clip[1] - EPS
                        && box.x() + box.width() + outset <= clip[2] + EPS
                        && box.y() + box.height() + outset <= clip[3] + EPS;
                if (boxInside && !ringInside) {
                    cut.add(page + ": " + describe(w) + " at " + box + " inside " + java.util.Arrays.toString(clip));
                }
            }
        }
        for (Widget<?> child : w.children()) {
            check(child, page, size, cut);
        }
    }

    private static String describe(Widget<?> w) {
        String name = w.getClass().getSimpleName();
        if (w instanceof limn.components.Button b) {
            name += " \"" + b.text() + "\"";
        }
        return name;
    }

    private static Widget<?> childOnPath(Widget<?> ancestor, Widget<?> w) {
        Widget<?> c = w;
        while (c.parent() != ancestor) {
            c = c.parent();
        }
        return c;
    }

    private static Object call(Widget<?> w, String name, Object... args) throws Exception {
        Class<?>[] types = args.length == 0 ? new Class<?>[0] : new Class<?>[] {Widget.class};
        for (Class<?> c = w.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, types);
                m.setAccessible(true);
                return m.invoke(w, args);
            } catch (NoSuchMethodException next) {
                // up
            }
        }
        throw new NoSuchMethodException(name);
    }
}
