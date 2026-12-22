package limn.backend.lwjgl.a11y.linux;

import limn.accessibility.Accessible;

import java.util.EnumMap;
import java.util.Map;

/**
 * Which bit of AT-SPI2's state set each of the toolkit's states is, read off the machine.
 *
 * <p>Bit indices into the 64-bit set the platform passes as two words, from the same typelib and
 * the same script as {@link AtspiRoles}.
 *
 * <p><b>One state deliberately maps to nothing.</b> There is no password state here: on this
 * platform being a password is the <em>role</em>, {@code PASSWORD_TEXT}, and the nearest-looking
 * bit, {@code INVALID_ENTRY}, means the entry's contents were rejected. Mapping a password onto it
 * would tell a reader that every password field on screen is in error, which is worse than saying
 * nothing, so a password says nothing here and everything in its role.
 */
final class AtspiStates {

    private AtspiStates() {
    }

    /** The platform's own bit for a control that accepts input; it rides with {@code ENABLED}. */
    static final int SENSITIVE = 24;

    /**
     * The platform's own bit for a node that can open and is closed: {@code EXPANDABLE} without
     * {@code EXPANDED}, which the toolkit carries as two facts and this platform as three.
     * Read with {@link #EXPANDABLE}'s bit off the Fedora KDE 44 guest
     * (libatspi 2.60.6, {@code Atspi.StateType} typelib) on 2026-09-13 by
     * {@code scripts/a11y/linux/dump-atspi-constants.py}, the same run that read
     * {@link AtspiRoles}'s TREE numbers.
     */
    static final int COLLAPSED = 5;

    /** {@code Atspi.StateType.EXPANDABLE}, from the same 2026-09-13 reading as {@link #COLLAPSED}. */
    static final int EXPANDABLE = 9;

    /**
     * {@code Atspi.StateType.DEFUNCT}: an object that has left its application's tree. Read with
     * {@link #COLLAPSED} off the Fedora KDE 44 guest (libatspi 2.60.6, typelib) on 2026-09-13 by
     * {@code scripts/a11y/linux/dump-atspi-constants.py --all}
     * (readings/fedora-atspi-constants-all.txt). Never a toolkit state: a node that has it is not
     * in any published tree.
     */
    static final int DEFUNCT = 6;

    /**
     * {@code Atspi.StateType.SINGLE_LINE}: text that holds one line only. Bit 26 in the 2026-09-13
     * reading (readings/fedora-atspi-constants-all.txt) and in the guest's typelib again on
     * 2026-09-30. Never a toolkit state: derived for an editable node that is not
     * {@code MULTI_LINE}.
     */
    static final int SINGLE_LINE = 26;

    /**
     * {@code Atspi.StateType.MANAGES_DESCENDANTS}: a container that tells its clients where its
     * cursor is with {@code ActiveDescendantChanged}. Bit 31, read off the Ubuntu 24.04 and the
     * Fedora 42 guests' typelibs on 2026-12-22. Never a toolkit state: derived for a selection
     * container that can hold several and takes the keyboard itself
     * ({@code AtspiTree#managesItsDescendants}).
     */
    static final int MANAGES_DESCENDANTS = 31;

    /** {@code Atspi.StateType.FOCUSED}, for the one place that derives it: the cursor's row. */
    static final int FOCUSED = 12;

    private static final Map<Accessible.State, Integer> BIT = new EnumMap<>(Accessible.State.class);

    static {
        BIT.put(Accessible.State.ENABLED, 8);
        BIT.put(Accessible.State.FOCUSABLE, 11);
        BIT.put(Accessible.State.FOCUSED, FOCUSED);
        BIT.put(Accessible.State.VISIBLE, 30);
        BIT.put(Accessible.State.SHOWING, 25);
        BIT.put(Accessible.State.SELECTABLE, 22);
        BIT.put(Accessible.State.SELECTED, 23);
        BIT.put(Accessible.State.CHECKED, 4);
        BIT.put(Accessible.State.MIXED, 32);            // INDETERMINATE
        BIT.put(Accessible.State.PRESSED, 20);
        BIT.put(Accessible.State.EXPANDED, 10);
        BIT.put(Accessible.State.EXPANDABLE, EXPANDABLE);
        BIT.put(Accessible.State.HAS_POPUP, 42);
        BIT.put(Accessible.State.READ_ONLY, 43);
        BIT.put(Accessible.State.EDITABLE, 7);
        BIT.put(Accessible.State.MULTI_LINE, 17);
        BIT.put(Accessible.State.INVALID, 36);          // INVALID_ENTRY
        BIT.put(Accessible.State.REQUIRED, 33);
        BIT.put(Accessible.State.BUSY, 3);
        BIT.put(Accessible.State.MODAL, 16);
        BIT.put(Accessible.State.ACTIVE, 1);
        BIT.put(Accessible.State.DEFAULT, 39);          // IS_DEFAULT
        BIT.put(Accessible.State.HORIZONTAL, 14);
        BIT.put(Accessible.State.VERTICAL, 29);
        // SUPPORTS_AUTOCOMPLETION, 37 in the 2026-09-13 reading (readings/fedora-atspi-constants-
        // all.txt). With the list's CONTROLLED_BY naming the field, it is what Orca 50.2 asks
        // before it reads a selection change in that list while the user types
        // (is_presentable_selection_change): without it an editable combo's narrowed list was
        // read twice, once at its cursor and again at its selection (2026-09-30, Fedora guest).
        BIT.put(Accessible.State.AUTOCOMPLETES, 37);
    }

    /**
     * @param state the toolkit's state
     * @return its bit index, or {@code null} when the platform carries it as something other than
     *         a state
     */
    static Integer bitOf(Accessible.State state) {
        return BIT.get(state);
    }

    /**
     * The platform's state set for one node.
     *
     * @param has answers whether the node holds a state
     * @return the 64-bit set
     */
    static long setOf(java.util.function.Predicate<Accessible.State> has) {
        long out = 0;
        for (Accessible.State state : Accessible.State.values()) {
            Integer bit = BIT.get(state);
            if (bit != null && has.test(state)) {
                out |= 1L << bit;
            }
        }
        if (has.test(Accessible.State.ENABLED)) {
            // Enabled and sensitive are one fact to this toolkit and two bits here; a reader that
            // checks only sensitivity would find every control inert without the second.
            out |= 1L << SENSITIVE;
        }
        if (has.test(Accessible.State.EXPANDABLE) && !has.test(Accessible.State.EXPANDED)) {
            // Collapsed is what this platform calls a node that can open and has not: derived, so
            // that Orca can say "collapsed" on a closed tree row rather than nothing. Its
            // state-changed:collapsed travels with the EXPANDED or EXPANDABLE flip that moved it
            // (AtspiEvents.expandChanged), so a client's cached set never holds both.
            out |= 1L << COLLAPSED;
        }
        if (has.test(Accessible.State.EDITABLE) && !has.test(Accessible.State.MULTI_LINE)) {
            // A field of one line says so, as GTK 3's entries do (a combo's entry too), where
            // GTK 4.22 and Qt 6 publish neither bit on theirs (read on the Fedora guest,
            // 2026-09-30). It is what Orca 50.2 asks when an insertion follows Return: on a
            // single-line field it is the field taking a chosen value and is not read, on any other
            // it is read as auto text, so an editable combo's Enter was heard as the field and
            // then its new text a second time. EDITABLE is constant on every node that has it, so
            // the derived bit never moves and raises no change of its own.
            out |= 1L << SINGLE_LINE;
        }
        return out;
    }
}
