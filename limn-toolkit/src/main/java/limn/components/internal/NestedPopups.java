package limn.components.internal;

import limn.concurrent.Ui;
import limn.scene.Scene;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * The popups open now, of both kinds the toolkit draws in a window of its own (an anchored popup
 * and a menu), so a popup can tell that the window holding the keyboard is a popup opened from
 * inside it: a combo box's list or a menu opened from a popover. A popup closes when the
 * application's keyboard leaves its owner and itself; without this, the popover closed the moment
 * the list or the menu inside it took the keyboard, and took that one down before its click chose
 * anything. UI thread only.
 */
public final class NestedPopups {

    /** One open popup. */
    public interface Member {

        /** @return the scene it was opened from */
        @Nullable Scene ownerScene();

        /** @return the scene of its own window, or null while it has none */
        @Nullable Scene ownScene();

        /** Asks again whether it keeps the keyboard, and closes when it does not. */
        void recheckFocus();
    }

    private static final List<Member> OPEN = new ArrayList<>();

    private NestedPopups() {
    }

    /** @param member a popup that has just opened */
    public static void opened(Member member) {
        if (!OPEN.contains(member)) {
            OPEN.add(member);
        }
    }

    /** @param member a popup that has just closed */
    public static void closed(Member member) {
        OPEN.remove(member);
    }

    /**
     * Whether a popup opened from {@code scene}, or from one opened from it, has the keyboard.
     *
     * @param scene a popup's own scene
     * @return true when the keyboard is in a popup nested inside it
     */
    public static boolean keyboardInside(@Nullable Scene scene) {
        if (scene == null) {
            return false;
        }
        for (int i = 0; i < OPEN.size(); i++) {
            Member nested = OPEN.get(i);
            Scene own = nested.ownScene();
            if (nested.ownerScene() == scene && own != null && own != scene
                    && (own.isWindowFocused() || keyboardInside(own))) {
                return true;
            }
        }
        return false;
    }

    /**
     * A popup opened from {@code ownerScene} closed on the keyboard leaving it: the popup whose
     * window that scene is heard no blur of its own while the nested one had the keyboard, and
     * asks again, a turn later.
     *
     * @param ownerScene the scene the closed popup was opened from
     */
    public static void nestedClosedOnBlur(@Nullable Scene ownerScene) {
        if (ownerScene == null) {
            return;
        }
        for (int i = 0; i < OPEN.size(); i++) {
            Member outer = OPEN.get(i);
            if (outer.ownScene() == ownerScene) {
                Ui.post(outer::recheckFocus);
            }
        }
    }
}
