# ADR 088: A tool bar moves what does not fit into a menu, and a selection and a path are bars built on it

- **Status:** Accepted and implemented, 2026-11-13. The owner asked for the three pieces together
  (a tool bar that overflows, a bar of actions over a selection, breadcrumbs) and approved writing
  this record and building it in one round; the questions of section 6 were decided by their
  recommendations so the build could proceed, and stand until the owner answers otherwise. Built
  the same day (section 9). Owed: the reader runs of section 8.
- **Date:** 2026-11-13
- **Scope:** `ToolBar` when its items are wider than the box it is given; a new `SelectionBar`
  over the rows of a `Table`, a `ListView` or a `Tree`; a new `Breadcrumbs`.
- **New public API:** `ToolBar.addItem(Widget, MenuItem)`, `ToolBar.setOverflowPriority`,
  `ToolBar.setPinned`, `ToolBar.isOverflowing`, `ToolBar.overflowCount`; `SelectionBar` and
  `Breadcrumbs` in `limn.components`.
- **Compatibility:** additive. A bar that fits lays out exactly as before (section 2.3); a bar that
  did not fit used to draw its trailing items past its own edge, clipped by whatever held it, and
  now shows a "More" button instead.

---

## 0. What this rests on

Read at `d4627c2c` (`main`, two commits ahead of `origin/main`). No probe was run.

- **`ToolBar` (217 lines) has no notion of width.** It measures `pad + Σ items + gaps + pad`,
  constrained by its box, and lays every item out from the leading edge whatever its width; an
  item past the trailing pad is drawn over the bar's border and clipped by the parent. It
  publishes one `TOOL_BAR`, `HORIZONTAL`, and nothing on any item's behalf; separators it builds
  itself (`addSeparator`) are tracked so the bar can set their inset per step.
- **`TabbedPane` overflows by scrolling.** When its headers are wider than the pane, the strip
  becomes a viewport between two scroll chevrons and a list button; the list is a popup of its own
  on `AnchoredPopup` (ADR 068), because a list of tabs closes rows and is not a menu.
- **`PopupMenu`** shows a `Menu` of `MenuItem`s (action, check, submenu, separator, icon,
  enabled) in a window of its own or in the scene, flips and clamps to the work area, mirrors its
  cascade right to left, takes the keyboard while open and publishes `MENU` and `MENU_ITEM`s.
  `showFor(widget)` drops it from a widget's box.
- **`Button`** carries `Style.TERTIARY` (no fill at rest, the caption in colour, a tint under
  the pointer: ADR 075 §6 names "a tool bar's" action as its use). A button that owns a popover
  publishes the `POPUP_OWNER` shape (ADR 045 §3: `HAS_POPUP`, the expand facet, `EXPAND` or
  `COLLAPSE` in place of `PRESS`) through `PopupOwnerAccessibility`; its press is private.
- **The rows engine** (ADR 055) is shared by `ListView`, `Table` and `Tree`; each announces
  every change of its selection as `Change.Aspect.SELECTION` to `observeChanges`, whatever moved
  it, and keeps its single `onSelect` slot for the user's changes. `clearSelection()` is a
  caller's write, announced `CODE`.
- **Strings.** `ComponentStrings` holds the chrome strings in 21 languages; `PluralString`
  chooses a form per CLDR category and writes the count in the locale's digits; `COMBO_SEPARATOR`
  is the language's list comma.
- **Roles.** `Accessible.Role` has no link, no navigation landmark and no "current" state. Adding
  any of them is a bridge change on three platforms (section 6, question 6).

## 1. Why

A business screen has a tool bar over its data, and the window is resized: on a laptop, in a
split, with a long translation. Web component libraries (Fluent's command bar, Carbon's and
Material's) all move what does not fit into a "more" menu; a desktop toolkit that clips instead
leaves commands unreachable, by mouse, by keyboard and by reader alike. Two patterns sit on top of
that bar in nearly every list screen: the "3 selected · Delete · Export · ✕" bar that appears over
a table when rows are chosen, and a path of where the screen is ("Clients › ACME › Order 123")
whose levels go back. The Showcase draws neither, and an application builds both by hand from a
`Row`, a `Label` and buttons, without overflow, plural rules or reader semantics.

## 2. ToolBar overflow

### 2.1 API

```java
public final class ToolBar extends Widget<ToolBar> {
    public ToolBar addItem(Widget<?> item);                        // as before
    public ToolBar addItem(Widget<?> item, MenuItem overflowItem); // what the menu shows for it
    public ToolBar addSeparator();                                 // as before
    public ToolBar setOverflowPriority(Widget<?> item, int priority); // default 0; lower leaves first
    public ToolBar setPinned(Widget<?> item, boolean pinned);      // never leaves the bar
    public boolean isOverflowing();
    public int overflowCount();                                    // items in the menu now
}
```

### 2.2 What an item becomes in the menu

The menu is built when it opens, from the items that are out of the bar at that moment, in the
bar's order:

| Item | Menu row |
| --- | --- |
| given with `addItem(item, overflowItem)` | that `MenuItem`, as given |
| `Button` | an action named by its caption (or its accessible name, then its tooltip, for an icon-only button), with its icon, enabled as the button is; choosing it presses the button as a click does, so `onAction` and the watchers hear `INVOKED`/`USER` |
| `Checkbox` | a check row named by its caption, checked as the box is; choosing it toggles the box as a click does, so `onChange` hears it |
| `Separator` | a separator, dropped at either end of the menu and where two would meet |
| anything else | nothing: the item is **pinned** and never leaves the bar |

Question 1 decided that an item the toolkit cannot turn into a row stays in the bar rather than
leaving the bar with nothing in the menu: a segmented control or a search field that vanished
would be a command lost, which is what this record exists to prevent. An application that wants
one to overflow says what it is in a menu with `addItem(item, overflowItem)`.

### 2.3 Which items leave, and where the button goes

- **Measure is unchanged:** the bar asks for its natural width, so a parent that can give it room
  gives it all of it, and a bar that fits lays out to the point as before. The button is not
  counted in the natural width.
- **Layout:** when the natural width is more than the box, the "More" button appears at the
  trailing end and items leave until the rest and the button fit. They leave **lowest priority
  first, and among equals the trailing one first** (question 2): with no priority set, the bar
  empties from its end, which is what every command bar does and what a reader of the bar expects.
  A pinned item never leaves; if the pinned items alone do not fit, they are clipped as before.
- **Separators** are never chosen to leave. After each step, a separator stays in the bar only
  with a shown item on both sides of it, and goes into the menu only with a hidden item on both
  sides of it. A divider at the edge of the overflow is dropped from both.
- **An item the application hid** with `setVisible(false)` is neither in the bar nor in the menu.
  The bar hides the items it moves with `setVisible(false)` and records that it did; an
  application's own `setVisible` on an item the bar is holding is heard and wins.

### 2.4 The button

A `Button` in `Style.TERTIARY` whose caption is "…" (U+2026), named for a reader and a tooltip by
`limn.toolBar.more` ("More"). The ellipsis and not a chevron "»" (question 3): it has no direction,
so it needs no mirroring and no glyph, and it is the overflow sign Fluent's command bar uses. It
sits at the trailing end, after the last shown item and a gap, that is on the right reading left
to right and on the left reading right to left (ADR 032); its menu opens from its box, and the
menu mirrors itself.

### 2.5 Readers, keys and focus

- **Tree:** the bar stays one `TOOL_BAR`. A moved item is published as an invisible node, as
  any invisible widget is, which readers skip; the button is out of the tree while everything
  fits, so a bar that fits publishes exactly what it did, and otherwise is the bar's last child, a `BUTTON` with the `POPUP_OWNER`
  shape (`HAS_POPUP`, expanded while the menu is open, `EXPAND`/`COLLAPSE`), which is the tab
  strip's list button's shape. Every moved command is reachable by a reader through it, as a
  `MENU_ITEM` with its name and state.
- **Keys:** Tab reaches the button as any button; Space or Enter opens the menu, which takes the
  keyboard (arrows, Enter, Escape) as every `PopupMenu` does; Escape returns to the button.
- **Focus:** an item that held focus when it is moved loses it to the button, so the keyboard is
  never left on an invisible widget.
- **Partial rendering (ADR 043):** the overflow is computed in layout; a change of which items are
  shown is a layout of the bar alone.

### 2.6 Strings

`limn.toolBar.more` = "More", in the 21 languages.

## 3. SelectionBar

### 3.1 API

```java
public final class SelectionBar extends Widget<SelectionBar> {
    public SelectionBar(Table<?> rows);
    public SelectionBar(ListView<?> rows);
    public SelectionBar(Tree<?> rows);

    public SelectionBar addAction(Widget<?> action);                 // a ToolBar item
    public SelectionBar addAction(Widget<?> action, MenuItem overflowItem);
    public SelectionBar addSeparator();
    public SelectionBar setIdleContent(@Nullable Widget<?> content); // shown while nothing is
    public ToolBar toolBar();                                        // priorities, pinning, gap
    public int count();
}
```

### 3.2 Where it lives: a bar above the rows, not over the header

Question 4 weighed the two places web libraries use: a bar **laid over the table's header** while
rows are selected (Material's data table, Carbon's batch actions), and a bar of its own **above
the rows** (Gmail, Fluent's command bar in a details list). The record takes the second:

- **The header stays a header.** Laid over it, the bar hides the column names, the sort and the
  resize handles while rows are chosen; a reader in the table would still find `COLUMN_HEADER`s
  the eye cannot see, or the table would have to withdraw them and announce a structure change on
  every first selection. Above the rows, nothing of the table changes.
- **One component for three widgets.** A list and a tree have no header to lay a bar over; a bar of
  its own serves the three alike through what the rows engine already gives them.
- **No layout jump when it matters.** An application that already shows a tool bar above the rows
  gives it as the idle content; the bar swaps the two faces in the same box, the taller one's
  height, so the rows do not move when the first row is chosen. Without idle content the bar takes
  no height while nothing is selected (question 5).

The application places it, in a `Column` above the rows or wherever its layout wants it.

### 3.3 Layout and paint

The selection face is a `ToolBar`: the count as a strong `Label` at the leading end, the
application's actions after it, and the clear button at the trailing end. The count and the clear
button are pinned, so the actions overflow into the tool bar's "More" menu (section 2) and the
count and the way out never do. The bar paints the tool bar's surface; nothing new is themed.

### 3.4 The count and the clear

- **The count** is `limn.selectionBar.count`, a `PluralString` ("{0} selected"), so "1 selected"
  and the Czech, Polish, Russian or Arabic forms are each the language's own, and the number is in
  the locale's digits. It is re-read on every `SELECTION` change the rows announce, whatever made
  it.
- **The clear button** is a tertiary `Button` "✕" named `limn.selectionBar.clear` ("Clear
  selection"), which calls the widget's `clearSelection()`. That write is announced `CODE`, as
  every caller's is; an application that must hear it watches the rows, which the rows' own
  `onSelect` Javadoc already recommends for every change. Escape inside the bar does the same.
- **Focus:** when the selection empties while focus is inside the bar (the clear pressed, an
  action that deleted the rows), focus goes to the rows widget, so the keyboard is not left on a
  face that has just gone.

### 3.5 Readers

The bar publishes the tool bar's `TOOL_BAR`, named by the count ("3 selected"), so a reader that
enters it hears what its actions apply to; the count `Label` inside is ignored, since the name
already says it. When the count changes while the bar is shown, the new count is announced
politely, as a combo box announces its results. The rows widget announces its own selection
as before; the bar adds only the count.

### 3.6 Strings

`limn.selectionBar.count` (`PluralString`, every form the language has) and
`limn.selectionBar.clear`, in the 21 languages.

## 4. Breadcrumbs

### 4.1 API

```java
public final class Breadcrumbs<T> extends Widget<Breadcrumbs<T>> {
    public Breadcrumbs();
    public Breadcrumbs<T> setPath(List<? extends T> path);  // root first, current last
    public List<T> path();
    public Breadcrumbs<T> setTextFunction(Function<? super T, String> text); // default toString
    public Breadcrumbs<T> onNavigate(@Nullable Consumer<? super T> handler); // single slot
}
```

### 4.2 Layout and paint

- **Each level but the last** is a tertiary `Button` with the level's text: focusable, the caption
  in colour, tinted under the pointer, so it reads as a place to go back to. Choosing it calls
  `onNavigate` with the level; the path is the application's to change.
- **The last level** is the current one: a strong `Label`, not a button, since going to where one
  is does nothing.
- **Between two levels** the bar paints a chevron in `textMuted`, `chevronHalfW` wide on each side
  of its centre, with `spacingSmall` around it. It points along the reading direction: "›" reading
  left to right, "‹" reading right to left (ADR 032); the order of the levels is reflected the same
  way.
- **When the levels do not fit,** middle levels collapse into a "…" tertiary button, from the
  second level onwards, until the rest fits: "Clients › … › Order 123". The first level and the
  last stay as long as they can; when even "first › … › last" does not fit, the first collapses
  too, and the last is clipped with an ellipsis. The "…" opens a `PopupMenu` of the hidden levels
  in path order; choosing one navigates to it.
- **No new token:** the buttons and label take the step's sizes, the chevron the step's
  `chevronHalfW`, the gaps `spacingSmall`.

### 4.3 Readers, keys and focus

- **Tree:** a `GROUP` named by `limn.breadcrumbs.name` ("Breadcrumb"), an application's own name
  winning; inside it, in path order, each level's `BUTTON`, then the current level's `LABEL`
  described by `limn.breadcrumbs.current` ("Current page"). The "…" is a `BUTTON` with the
  `POPUP_OWNER` shape named by `limn.breadcrumbs.more` ("Show hidden levels") and described by the
  hidden levels' texts joined by the language's list comma, so a reader hears what it holds before
  opening it, as an avatar group's "+k" is (ADR 075 §3.3). The chevrons are paint and not nodes.
- **What is missing** (question 6): the web's pattern is a navigation landmark holding a list of
  links, the last one `aria-current="page"`. The toolkit has no landmark, link role or current
  state, on any platform's bridge; the record maps the pattern onto what the three bridges carry
  today and leaves the roles to a record of their own.
- **Keys:** Tab walks the levels' buttons and the "…" as any buttons; Space or Enter navigates or
  opens the menu. The current level takes no focus.

### 4.4 Strings

`limn.breadcrumbs.name`, `limn.breadcrumbs.current` and `limn.breadcrumbs.more`, in the 21
languages.

## 5. What they replace

Nothing in the toolkit; in an application, the hand-built row of a label and buttons over a table
and the hand-built path label. `ToolBar`'s clipping of its trailing items is replaced by the menu.

## 6. Questions for the owner, and what was taken

1. **An item the toolkit cannot turn into a menu row:** pinned (taken), or moved with nothing in
   the menu, or refused at `addItem`. *Pinned: losing a command is the defect this record fixes.*
2. **Which items leave first:** trailing first with a priority to override (taken), or priority
   only. *Every command bar empties from its end; the priority is for the "Save" an application
   wants kept.*
3. **The button's glyph:** "…" (taken) or "»". *No direction to mirror, no glyph coverage risk,
   Fluent's sign.*
4. **Where the selection bar lives:** above the rows (taken) or over the header. *Section 3.2.*
5. **A selection bar with no idle content and nothing selected:** no height (taken) or its height
   reserved. *An empty strip over a table reads as a broken tool bar; the idle content is the way
   to keep the rows from moving.*
6. **Landmark, link and current roles for breadcrumbs:** later, in a record of their own (taken),
   or now. *Three bridges and the contracts change; the mapping of section 4.3 is heard correctly
   today, as a group of buttons and a current page.*
7. **The clear button's origin:** the rows' public `clearSelection()`, announced `CODE` (taken),
   or a user-origin clear reaching `onSelect`, which needs a new entry point on the three widgets.
   *The watchers hear it either way; a public "clear as the user" verb is more API than the bar
   needs.*

## 7. Not in this record

A vertical tool bar; an overflow that keeps the items' own widgets in the popup (a popover of
widgets rather than a menu); a selection bar laid over a table's header; breadcrumbs whose levels
open a menu of their siblings; the landmark, link and current roles (question 6).

## 8. What must be heard

The reader runs CONTRIBUTING asks of a component that publishes something new: under NVDA,
VoiceOver and Orca, the "More" button and its menu, the selection bar's name and its announced
count, the breadcrumbs' group, the current page's description and the "…" button's description.
None was run for this record; they are owed.

## 9. Built, 2026-11-13

On `feat/toolbar-overflow-selection-bar-breadcrumbs`, as the sections above say. Where the build
had to choose what the text left open:

- **`Button`** gained a package-private popup-owner hook, the one a popover already used, so the
  "More" and "…" buttons publish the `POPUP_OWNER` shape with no public API; a package-private
  press, so a menu row presses a button the way a click does (`INVOKED`/`USER`, `onAction`); and
  `Checkbox` a package-private toggle as the user's.
- **`ToolBar`** no longer gives room to an item the application hid; it did, which nothing relied
  on. A bar that fits shows its dividers wherever the application put them, edges included; the
  dropping of section 2.3 applies only while an item is out. The "…" is placed after the last shown
  item, not pushed to the far end of a bar wider than its items.
- **`SelectionBar`** is transparent to readers by ADR 039's predicate: it declares nothing, and its
  tool bar, named by the count, is the node. The count is set as text when the selection changes,
  so a language switched while rows stay selected shows the old count's words until the next
  change.
- **`Breadcrumbs`** shows a level that is an `I18nString` as it, following the language, when no
  text function is set.
- **Tests:** `ToolBarOverflowTest`, `ToolBarOverflowAccessibilityTest`, `SelectionBarTest`,
  `BreadcrumbsTest`, `BreadcrumbsAccessibilityTest`; rows in `DamageContractTest`,
  `NotificationContractTest` and `NonTextContrastAuditTest`, and `SelectionBar` on the coverage
  test's transparent list. The Showcase's Basics page shows breadcrumbs over its form, its Table page
  a selection bar over the stock, and the widgets guide a section on the three.

## 10. Revised, 2026-11-16, after the owner tried the Showcase

The owner found the three weak in use and in the Showcase. What changed:

- **The "More" and the breadcrumbs' "…" are a three-dot icon** (`icons/more.svg`), not the
  ellipsis as a caption: drawn at the body size the character read as a stray dot. Still no
  direction to mirror; still named "More" and "Show hidden levels".
- **The selection bar reads as a mode.** Its tool bar is tinted in the accent with an accent
  edge (`ToolBar`'s package-private accent), the clear button leads as an icon-only close (the
  search field's glyph) where a mode's bar keeps its way out, then the count, then "Select all"
  (`limn.selectionBar.selectAll`, 21 languages) while a multiple selection holds less than every
  row, the first item to leave when the bar is narrow, then a divider and the actions. It sits at
  its own height, centred in the box when idle content is taller, rather than stretched to it.
  The count is held as `PluralString.forCount`, so a language switched while rows stay selected
  rewrites it, which section 9 had left owed.
- **Breadcrumbs** take an icon per level (`setIconFunction`), a tighter chevron slot (the buttons
  bring their padding), and the current level starts at a button's caption inset, so its text
  lines up after the last chevron as every other level's does.
- **The Showcase.** The Basics page's breadcrumbs over a single customer are gone; its new section
  is a document's tool bar (Save with the highest priority, three commands, two toggles, Archive
  and Delete) whose width a slider sets, so the overflow is seen happening. The Trees page shows
  breadcrumbs of the selection's place in the drive, whose levels choose that folder, and a
  selection bar over the tree with the hint as its idle content. The Table page's selection bar
  takes the tool row's place while rows are selected, and its Delete removes them.
- **Focus rings at a split pane's edge** (found on the Orders page): a split pane's panes clipped
  their content exactly at their box, so a control flush against the split's outer edge had its
  ring cut, and every page had been padded by hand to avoid it. A pane now cuts at the box only on
  the side facing the other pane and reaches `Strokes.FOCUS_RING_OUTSET` past the three others.
  `ShowcaseFocusRingsTest` walks every Showcase page at two window sizes and fails on a focusable
  widget whose declared paint outset is cut by a clipping ancestor.

