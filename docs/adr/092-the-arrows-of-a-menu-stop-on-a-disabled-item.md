# ADR 092: The arrows of a menu stop on a disabled item

- **Status:** **Accepted and implemented**, 2026-12-28, at the owner's word, who asked whether the
  answer changed with few applications built on the toolkit yet, and took the change before 1.3.0
  rather than after it.
- **Date:** 2026-12-28
- **Scope:** every menu the toolkit draws, which is one widget, `PopupMenu`: a context menu, a menu
  bar's menu, a tool bar's "More" and a path's "…". Not a menu the system draws (a tray's, the menu
  bar on macOS), and not the other widgets whose arrows pass a disabled member by.
- **New public API:** none.
- **Changed behaviour:** in an open menu Up, Down, Home and End stop on a disabled item; a menu
  opens with the highlight on its first item even when that one is disabled.
- **Relates to:** [ADR 045](045-a-widget-is-one-of-ten-shapes-and-the-bridge-translates-the-shape.md)
  section 3 (the menu shape's rules, which both a bar's titles and a column's rows publish by);
  [ADR 039](039-an-accessible-tree-is-a-snapshot-and-the-platform-reads-it-on-its-own-thread.md)
  (a node that is not enabled publishes no verb; the cursor is the first node published active);
  [ADR 088](088-a-tool-bar-moves-what-does-not-fit-into-a-menu-and-a-selection-and-a-path-are-bars-built-on-it.md)
  (the "More" menu, where the question came up).

---

## 0. What was there, and how it was found

The arrows of a menu passed over a disabled item as they pass over a separator. One rule,
`MenuItem.isSelectable()` (enabled, and not a separator), answered three different questions: can
the item be chosen, can the pointer highlight it, and can the arrows stop on it.

It was found listening to a tool bar on the five screen readers of the lab. A tool bar moves a
button that does not fit into its "More" menu, and a disabled button goes there as a disabled item.
In the bar the button is in the reading order and a reader says it is unavailable. In the menu it
was drawn, dimmed, and published without `ENABLED`, and the arrows never reached it: a reader
follows the cursor, so the item was never said. The same held for every menu, the Cut, Copy and
Paste of a text field included.

So a person looking at the menu saw the command and saw that it was unavailable. A person using a
screen reader was told nothing, and could not tell a command that is unavailable now from one the
application does not have.

## 1. Decision: the arrows stop on every item but a separator

There are two rules where there was one.

- **Can it be chosen** is as before: enabled, and not a separator. Enter, Space, a click, the
  item's access letter and its shortcut ask this, and so does the arrow that opens a submenu.
- **Can the arrows stop on it** is: not a separator. Up, Down, Home and End ask this, and so does
  the highlight a menu opens with.

On a disabled item nothing is chosen. Enter and Space leave the menu open and run nothing, and the
arrow that opens a submenu opens none. An access letter still goes to enabled items only: a letter
chooses, and with two items sharing one it is the enabled ones it cycles through. The pointer does
not move the highlight onto a disabled item either; it is the keyboard's cursor that had no way to
get there, and a pointer's user has the picture.

**Drawn**, the highlight on a disabled item is the keyboard's ring alone, around dimmed text. The
tint behind an enabled item says what Enter will choose, and there Enter chooses nothing.

**Published**, the item under the arrows is the cursor as any other is: `ACTIVE` in the deepest
column, the selected member of its column, and the active descendant the move's event names. It is
still published without `ENABLED`, and so with no verb at all, `FOCUS` included: a reader cannot
send the cursor to it, and hears it when the arrows arrive.

## 2. What was weighed

- **Leave it.** Windows' own menus stop on a disabled item; macOS's and GTK's pass it by. A toolkit
  that draws its own menus on the three could keep either. What decided it is that the toolkit's
  menus are read by NVDA, Orca and VoiceOver through the cursor, and a row the cursor cannot reach
  is a row those readers' users are not told about. The authoring practices for a menu on the web
  ask for the same thing for the same reason.
- **Stop on it only while a screen reader is running.** A menu would then answer the same key in
  two ways on one machine, and a keyboard's user without a reader gains from the same rule: the
  ring shows where the cursor is while it crosses a run of disabled items, where before it jumped.
- **Do it after 1.3.0.** It changes what the arrows do in every application's menus, and such a
  change costs least while few applications exist to notice it.

## 3. What it costs

- **One more press per disabled item** on the way down a menu. A menu of Cut, Copy and Paste with
  nothing selected is three presses to cross where it was one.
- **A menu can open on an item that does nothing**, when its first is disabled. Enter there leaves
  it open.
- **The other widgets keep their rule.** A group of buttons that work as one choice still passes
  a disabled member by. Each widget with arrows of its own is a different shape with a different
  practice behind it, and none was looked at here.

## 4. Tests

- `MenuTest.theArrowsLandOnADisabledRowAndNothingIsChosenThere`: the highlight a menu opens with,
  Up, Down, Home and End over disabled items and a separator, and Enter, Space and a letter on a
  disabled item.
- `PopupMenuAccessibilityTest.aDisabledRowUnderTheArrowsIsTheCursorAndSaysItIsDisabled`: the
  disabled item under the arrows is the active descendant, `ACTIVE` and selected, without
  `ENABLED` and with no verb, and stops being the cursor when the arrows leave.
- The gallery's "Context menu, driven" has a disabled Paste, and its reader script stops on it.

Both tests fail with the rule as it was.

## 5. What the readers say on it

Heard on 2026-12-28 with the gallery's "Context menu, driven" in pt-BR, whose third item, Colar
(Paste), is disabled, three readings on each reader. Before the change the arrows stopped on the
same item, enabled, and each reader said its name and no more.

| Reader | On the disabled item |
|---|---|
| NVDA 2024.4.2 and 2026.3.3, Windows 11 | "Colar indisponível 3 de 4" |
| Orca 46.1, Ubuntu 24.04 on X11 | "Colar grayed." |
| Orca 48.9, Fedora 42 on Wayland | "Colar grayed." |
| VoiceOver, macOS 27 | "Colar escurecido", and as its hint "Este item não tem ação disponível." |

Each says the item and says it is unavailable, in the reader's own word: "grayed" is Orca's, left
in English by its Portuguese translation. The position NVDA gives counts the items and not the
separator, as before. The same listening heard the gallery's menu bar, its tool bar with a "More"
menu and its path with a "…" menu, none of which has a disabled item: their speech is what it was.

Not heard: a disabled item that has a submenu, and a menu whose first item is disabled.
