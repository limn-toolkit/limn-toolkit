package limn.components;

import limn.i18n.I18n;
import limn.i18n.I18nString;
import limn.i18n.PropertyBundle;

/**
 * The component chrome that is small enough not to deserve a domain of its own:
 * a placeholder and a failure message.
 *
 * <p>Each domain owns its file family and registers it here, in a static block, so
 * touching one of its strings is what makes its translations available. There is no
 * central list of bundles to keep in step with the classes that need them, and a
 * domain nobody uses costs nothing.
 *
 * @see ColorPickerStrings
 * @see ThemeStrings
 */
final class ComponentStrings {

    static {
        I18n.addBundle(PropertyBundle.family("/limn/i18n/components"));
    }

    static final I18nString SEARCH_PLACEHOLDER =
            new I18nString("limn.searchField.placeholder", "Search…");

    // What a screen reader calls a search field's trailing button, for the SplitPane divider's
    // reason: it paints a glyph, holds no text and no tooltip, and no application can reach the
    // drawn region to name it, so without this the one field in the toolkit that ships a trailing
    // button out of the box publishes an operable control with an empty name.
    static final I18nString SEARCH_CLEAR =
            new I18nString("limn.searchField.clear", "Clear");

    // What a screen reader calls each thumb of a RangeSlider: two sliders in one control, which
    // a reader can only tell apart by name.
    static final I18nString RANGE_LOWER =
            new I18nString("limn.rangeSlider.lower", "Minimum");
    static final I18nString RANGE_UPPER =
            new I18nString("limn.rangeSlider.upper", "Maximum");

    static final I18nString VIEWPORT3D_NO_BACKEND =
            new I18nString("limn.viewport3d.noBackend", "3D unavailable (no GPU backend)");

    static final I18nString VIDEO_NO_BACKEND =
            new I18nString("limn.videoView.noBackend", "Video unavailable (no GPU backend)");

    static final I18nString VIDEO_DECODE_FAILED =
            new I18nString("limn.videoView.decodeFailed", "This video cannot be played");

    // MediaControls' tooltips, which are also what a screen reader calls each control of the
    // transport. Here rather than in MediaControls because touching them is then what registers
    // the file family that translates them, whatever else the application shows. Until the audit
    // before 1.0 they were declared in the widget and translated nowhere, and a reader on a pt-BR
    // desktop heard "Play" and "Mute".
    static final I18nString MEDIA_PLAY = new I18nString("limn.mediaControls.play", "Play");
    static final I18nString MEDIA_PAUSE = new I18nString("limn.mediaControls.pause", "Pause");
    static final I18nString MEDIA_SCRUB =
            new I18nString("limn.mediaControls.scrub", "Drag to scrub");
    static final I18nString MEDIA_MUTE = new I18nString("limn.mediaControls.mute", "Mute");
    static final I18nString MEDIA_UNMUTE = new I18nString("limn.mediaControls.unmute", "Unmute");
    static final I18nString MEDIA_VOLUME = new I18nString("limn.mediaControls.volume", "Volume");

    // The text widgets' context menu. Plain platform verbs on purpose: these are the four rows a
    // user has read in every other application, and a cleverer word here is one they have to
    // stop and parse.
    static final I18nString TEXT_MENU_CUT =
            new I18nString("limn.textMenu.cut", "Cut");

    static final I18nString TEXT_MENU_COPY =
            new I18nString("limn.textMenu.copy", "Copy");

    static final I18nString TEXT_MENU_PASTE =
            new I18nString("limn.textMenu.paste", "Paste");

    static final I18nString TEXT_MENU_SELECT_ALL =
            new I18nString("limn.textMenu.selectAll", "Select All");

    // The two editing commands the text widgets' own menu does not list, for an item of the role.
    static final I18nString EDIT_UNDO =
            new I18nString("limn.edit.undo", "Undo");

    static final I18nString EDIT_REDO =
            new I18nString("limn.edit.redo", "Redo");

    // What a screen reader calls the bar between a split's two panes. The toolkit has to supply
    // it: the divider paints a line and no text, it has no tooltip, and an application cannot
    // reach it to name it, so without this a split whose divider was made a tab stop publishes a
    // focusable control with an empty name.
    static final I18nString SPLIT_DIVIDER =
            new I18nString("limn.splitPane.divider", "Divider");

    // What a screen reader calls the two halves of a spinner's stepper column. Same situation as
    // the divider above, and the same answer: the arrows are painted glyphs with no text and no
    // tooltip, and they are SYNTHETIC children, so none of the three routes that name a widget --
    // setAccessibleName, a bound caption, a tooltip -- reaches them at all. Without a word here a
    // reader hears "button, button" beside every number, twenty-two times in a colour picker, and
    // no application can correct it.
    static final I18nString SPINNER_INCREMENT =
            new I18nString("limn.spinner.increment", "Increase");
    static final I18nString SPINNER_DECREMENT =
            new I18nString("limn.spinner.decrement", "Decrease");

    // What a screen reader is told when a spinner refuses a typed number: {0} is the text as
    // typed, {1} the value that stands, as it is shown. Spoken rather than published, because the
    // node never carried the typed text and the value did not move, so nothing in the tree changes
    // and the border's flash is the only other sign of it.
    //
    // "Not accepted" and never "is not a number", for a reason heard rather than read: the
    // commonest refusal is a point typed where the language groups thousands with one, and a
    // German voice reads "1.234" as twelve hundred and thirty-four, so a sentence calling it no
    // number contradicts what the listener has just heard. It also serves a time spinner's "7:75"
    // and an emptied field without a second sentence. The value that stands is said because
    // nothing else says it: Enter leaves the value where it was, so no value change follows, and
    // after a focus loss the reader is already on the next control.
    static final I18nString SPINNER_REFUSED =
            new I18nString("limn.spinner.refusedAnnouncement", "“{0}” not accepted, still {1}");

    // What a screen reader calls the layer an in-scene dropdown list is drawn on, and the
    // toolkit has to supply it for the divider's reason and one more: that layer paints nothing
    // at all, holds no text, can never acquire a tooltip, and is a private inner class no
    // application can reach to name. It holds the keyboard for the whole life of the list, so
    // without this it is a focusable control with an empty name.
    static final I18nString COMBO_POPUP =
            new I18nString("limn.comboBox.popup", "Options");

    // The name of an editable combo box's button that shows its list: the button paints a
    // chevron and holds no text, and no application can reach it to name it.
    static final I18nString COMBO_SHOW_OPTIONS =
            new I18nString("limn.comboBox.showOptions", "Show options");

    // An editable combo's list while a search it asked for runs, when it found nothing, and when
    // it failed: one line in the list each, which is not an option. And how many a search found,
    // said once when it arrives, since the list's length changes under a reader otherwise
    // unannounced.
    static final I18nString COMBO_LOADING =
            new I18nString("limn.comboBox.loading", "Loading…");
    static final I18nString COMBO_NO_RESULTS =
            new I18nString("limn.comboBox.noResults", "No results");
    static final I18nString COMBO_SEARCH_FAILED =
            new I18nString("limn.comboBox.searchFailed", "Search failed");
    static final limn.i18n.PluralString COMBO_RESULTS = limn.i18n.PluralString.of(
            "limn.comboBox.results", "{0} result", "{0} results");

    // What joins the texts of a combo's many selected items, where a list is written out: the
    // language's own list comma (Arabic's "، ", Chinese and Japanese "、"), never a literal ", ".
    static final I18nString COMBO_SEPARATOR =
            new I18nString("limn.comboBox.separator", ", ");

    // The badge that counts the chips a combo holding many had no room for, after the ones shown.
    // A string and not a literal "+" and number, so the number is written in the digits the
    // toolkit shows and a language may place the sign where it reads it.
    static final I18nString COMBO_MORE =
            new I18nString("limn.comboBox.more", "+{0}");

    // What a count badge shows past the most it counts: "99+", so the badge does not grow with its
    // count. A string for the reason COMBO_MORE is one: the number is written in the digits the
    // toolkit shows, and a language places the sign where it reads it.
    static final I18nString BADGE_AT_LEAST =
            new I18nString("limn.badge.atLeast", "{0}+");

    // What a reader hears for a combo's empty option when the application's text function gave it
    // no words: an option a reader lands on must say something, and a blank row says nothing.
    static final I18nString COMBO_NONE =
            new I18nString("limn.comboBox.none", "None");

    // What a screen reader is told a combo holding many holds: the count, then every name, the ones
    // a "+N" hides from sight included (ADR 052 §4). And the same field holding none. The names are
    // {0} and the count {1}, since a plural string appends its count after the caller's arguments.
    static final limn.i18n.PluralString COMBO_SELECTED = limn.i18n.PluralString.of(
            "limn.comboBox.selected", "{1} selected: {0}", "{1} selected: {0}");
    static final I18nString COMBO_NONE_SELECTED =
            new I18nString("limn.comboBox.noneSelected", "None selected");

    // The tabbed pane's three overflow controls, for the divider's reason: each paints a chevron
    // and no text, none has a tooltip of its own, and all three are instances of a private inner
    // class no application can reach to name. They are the tooltip a sighted user hovers and the
    // name a screen reader reads, from one string.
    //
    // They name a position in the TAB ORDER and never a screen side. The chevrons are turned
    // around right to left and the pane puts the previous-tabs control on the edge reading starts
    // from, so "scroll left" would be true where it was written and false in half the world.
    static final I18nString TAB_PREVIOUS =
            new I18nString("limn.tabbedPane.previousTabs", "Previous tabs");

    static final I18nString TAB_NEXT =
            new I18nString("limn.tabbedPane.nextTabs", "Next tabs");

    static final I18nString TAB_LIST_ALL =
            new I18nString("limn.tabbedPane.allTabs", "All tabs");

    /** What a row of the list of every tab says of the tab the pane shows, as its description. */
    static final I18nString TAB_LIST_CURRENT =
            new I18nString("limn.tabbedPane.currentTab", "Current tab");

    // ADR 088. A tool bar's "More" button: its caption is an ellipsis, which is no name, so this is
    // its tooltip and what a reader calls it.
    static final I18nString TOOLBAR_MORE =
            new I18nString("limn.toolBar.more", "More");

    // ADR 088. A selection bar's count, the number last as a plural string writes it, and its way
    // out. The count is also the bar's name to a reader.
    static final limn.i18n.PluralString SELECTION_COUNT = limn.i18n.PluralString.of(
            "limn.selectionBar.count", "{0} selected", "{0} selected");
    static final I18nString SELECTION_CLEAR =
            new I18nString("limn.selectionBar.clear", "Clear selection");
    static final I18nString SELECTION_ALL =
            new I18nString("limn.selectionBar.selectAll", "Select all");

    // ADR 088. Breadcrumbs: the group's name, what the current level is described by, and the
    // button that holds the levels that did not fit.
    static final I18nString BREADCRUMBS_NAME =
            new I18nString("limn.breadcrumbs.name", "Breadcrumb");
    static final I18nString BREADCRUMBS_CURRENT =
            new I18nString("limn.breadcrumbs.current", "Current page");
    static final I18nString BREADCRUMBS_MORE =
            new I18nString("limn.breadcrumbs.more", "Show hidden levels");

    // The close button a closable tab draws: a synthetic child with no text of its own.
    static final I18nString TAB_CLOSE =
            new I18nString("limn.tabbedPane.closeTab", "Close tab");

    // Said when the keyboard moves a tab: its title and where it now is in the tab order.
    static final I18nString TAB_MOVED =
            new I18nString("limn.tabbedPane.tabMoved", "{0}, position {1} of {2}");

    // The segmented control's two overflow chevrons, for the spinner arrows' reason: they are
    // painted glyphs with no text and no tooltip, and they are SYNTHETIC children, so none of the
    // three routes that name a widget -- setAccessibleName, a bound caption, a tooltip -- can
    // reach them at all, and no application can correct a reader that says "button, button".
    //
    // They name a position in the segment ORDER and never a screen side, for the reason the two
    // above carry: the chevrons are turned around right to left and the back arrow sits in the
    // gutter reading starts from, so "scroll left" would be true where it was written and false
    // in half the world.
    static final I18nString SEGMENT_PREVIOUS =
            new I18nString("limn.segmentedControl.previousSegments", "Previous segments");

    static final I18nString SEGMENT_NEXT =
            new I18nString("limn.segmentedControl.nextSegments", "Next segments");

    // What a screen reader calls the strip of top-level menu titles. The bar is focusable from
    // its constructor, so it is a permanent tab stop and the every-focusable-node-is-named rule
    // always covers it, and the class holds no string of its own: its titles name the menus, not
    // the strip. Unlike the four above, MenuBar is a public class an application can reach with
    // setAccessibleName or a tooltip, and the name is redundant with the role -- which is the
    // argument against supplying one, and is why the argument is written here. It is supplied
    // anyway, because the alternative is a tab stop with an empty name in every application that
    // has not thought about it. An application's own name still wins over this one.
    static final I18nString MENU_BAR =
            new I18nString("limn.menuBar.name", "Menu bar");

    // What a screen reader calls the layer a whole open menu cascade is drawn on, for the
    // dropdown layer's reason in the same words: it paints nothing itself, holds no text, can
    // never acquire a tooltip, and is a private inner class no application can reach to name. It
    // is focusable from its constructor and takes the focus in both presentations, so for the
    // whole life of the cascade it is the focused widget and the every-focusable-node-is-named
    // rule always covers it. The columns beneath it are the menus and carry the menus' names.
    static final I18nString MENU_POPUP =
            new I18nString("limn.popupMenu.name", "Menu");

    // A menu column's two scroll-hint bands, for the segmented control's chevrons' reason: they
    // are painted glyphs with no text and no tooltip, and they are SYNTHETIC children, so none of
    // the three routes that name a widget -- setAccessibleName, a bound caption, a tooltip -- can
    // reach them at all.
    //
    // They name a position in the ITEM order and never a screen side. A menu column scrolls
    // vertically and never mirrors, so "up" and "down" would be true here; they are still refused,
    // because a user who cannot see the column is told where the rows are in the list and not
    // where the ink is on the glass, and because these two must read like the four above them.
    static final I18nString MENU_SCROLL_PREVIOUS =
            new I18nString("limn.popupMenu.previousItems", "Previous items");

    static final I18nString MENU_SCROLL_NEXT =
            new I18nString("limn.popupMenu.moreItems", "More items");

    // The dialog a ColorPickerButton raises. Here rather than in ColorPickerStrings
    // because two of the three are the words every dialog in every application uses,
    // and this is the first place the toolkit itself has had to supply them: a Dialog
    // an application builds takes its own button captions.
    static final I18nString COLOR_TITLE = new I18nString("limn.color.title", "Colour");
    static final I18nString OK = new I18nString("limn.ok", "OK");
    static final I18nString CANCEL = new I18nString("limn.cancel", "Cancel");

    private ComponentStrings() {
    }

    // A list whose rows the user moves (ListView.onReorder), by dragging or with Alt+Shift and an
    // arrow: said after each move, since a row that went somewhere else says nothing by itself.
    // {0} is the row's name, or LIST_ITEMS for several; then its place and the row count.
    static final I18nString LIST_MOVED = new I18nString("limn.list.moved", "{0}, {1} of {2}");
    static final limn.i18n.PluralString LIST_ITEMS = limn.i18n.PluralString.of(
            "limn.list.items", "{0} item", "{0} items");
    // Where a keyboard drag would drop, between two rows: said at each arrow.
    static final I18nString DROP_BEFORE = new I18nString("limn.drop.before", "Before {0}");
    static final I18nString DROP_AFTER = new I18nString("limn.drop.after", "After {0}");
}
