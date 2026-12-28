# ADR 088: A tool bar moves what does not fit into a menu, and a selection and a path are bars built on it

- **Status:** Accepted and implemented, 2026-11-13. The owner asked for the three pieces together
  (a tool bar that overflows, a bar of actions over a selection, breadcrumbs) and approved writing
  this record and building it in one round; the questions of section 6 were decided by their
  recommendations so the build could proceed, and stand until the owner answers otherwise. Built
  the same day (section 9). The reader runs of section 8 were heard on 2026-12-23 on the four
  guests: the "More" button and its menu, the announced count and the "…" button's description
  are said; the current page's description takes a reader's own navigation and is still owed
  under NVDA and Orca. The
  run found the keyboard left on nothing when a level is chosen from the "…" menu, corrected the
  same day (4.3, section 8), and the same in a tool bar whose "More" button goes while holding
  it, corrected the same day and heard on the four guests over a fourth script. The first rule,
  the last item of the bar, was heard under NVDA and Orca while VoiceOver took the keyboard by
  itself to the command standing where the button was; the owner changed the rule to that
  command, and the four readers say it (2.5, section 8).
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
  never left on an invisible widget. The other way (added 2026-12-23, section 8): the button that
  goes while holding focus, because the bar is wider or the application hid an item and the rest
  fit, gives it to the first of the items that were behind it, which stands where the button
  was. One of them that takes none, or is disabled, is passed over for the next; when none of
  them takes it, the last item of the bar that does is given it, the nearest to that place; and
  a bar with no item that takes it leaves the keyboard on nothing, as there is nothing in it to
  hold it. (Built first as the last item of the bar, which is that place only when one item
  comes back; changed the same day at the owner's word, section 8.)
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
- **Focus** (added 2026-12-23, after the reader run of section 8): the keyboard is never left on a
  widget that is no longer shown. A level that holds it when it collapses gives it to the "…".
  The "…" keeps it through a new path while levels are still hidden; when every level fits, by a
  shorter path or a wider box, the "…" goes and the keyboard goes to the level standing where it
  was, the second, or the first of a path of two. A path of one has nothing that takes it.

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

## 8. What must be heard, and what was heard

The reader runs CONTRIBUTING asks of a component that publishes something new: under NVDA,
VoiceOver and Orca, the "More" button and its menu, the selection bar's name and its announced
count, the breadcrumbs' group, the current page's description and the "…" button's description.
~~None was run for this record; they are owed.~~

Heard 2026-12-23 in pt-BR on the build of that day, over three gallery entries and scripts
written for it, each holding its bar in a box too narrow for it: `tool-bar` (five commands, three
of them in the menu), `selection-bar` (a list in `MULTI` with one row selected) and `breadcrumbs`
(five levels, three of them hidden). NVDA 2024.4.2 (two readings of each script) and 2026.3.3
(one) on Windows 11, VoiceOver on macOS 27.2 (three), Orca 48.9 on Fedora 42 over Wayland and Orca
46.1 on Ubuntu 24.04 over X11 (three each, keys from the guest's presser; on Windows and macOS the
keys went through the scene). Where no count is given, every reading of that reader said it.

- **The "More" button and its menu: said by the three.**
  - *NVDA, both versions:* "Mais, botão, recolhido"; Space, "expandido", "Exportar como
    documento, 1 de 3"; the arrows, "Imprimir todas as páginas, 2 de 3" and "Compartilhar com a
    equipe, 3 de 3"; Enter on the second, what its button announces, "Enviado para a impressora",
    then "Mais, botão, recolhido"; Escape from the menu opened again, "Mais, botão, recolhido".
  - *Orca, both:* "Mais collapsed button, opens popup"; "menu, Exportar como documento"; each row
    by its name; on Enter the announcement and the button again; on Escape the button again. 46.1
    also says "expanded" and "collapsed" as the menu opens and closes (one of its three readings
    of the breadcrumbs said "collapsed" for the opening too).
  - *VoiceOver:* "Mais reduzido botão"; "menu 3 itens Exportar como documento"; each row by its
    name; "Enviado para a impressora", "Mais reduzido botão".
  - The arrows do not stop on a row whose button is disabled, so a command that left the bar
    disabled is not reached through the menu's keys; the script's three are enabled for that.
- **The selection bar's announced count: said by NVDA and Orca; VoiceOver says its own.** NVDA and
  both Orcas said "2 selecionados" and "3 selecionados" as the selection grew. VoiceOver, over six
  changes, said the bar's count once, its own "adicionado à seleção, 2 linhas selecionadas" four
  times and neither once: it counts a list's selected rows itself, and the polite announcement
  mostly loses to that.
- **The selection bar's name: said on entering by NVDA and Orca 46.1 only.** Shift+Tab from the
  list into the bar: NVDA "3 selecionados, barra de ferramentas, Arquivar, botão"; Orca 46.1 "3
  selecionados tool bar, Arquivar push button"; Orca 48.9 "Arquivar button" and nothing of the bar,
  which is that version's own rule (its speech generator presents nothing for a tool bar among the
  ancestors of the control the keyboard reaches, and it said nothing of the first script's tool
  bar either); VoiceOver "Arquivar botão",
  then its hint, which gives the kind of container and not its name. The clear button gave the
  keyboard to the list, heard as "Cordilheiras, lista, Caucasus, não selecionado, 5 de 10" (NVDA),
  "Cordilheiras, List with 10 items, Caucasus, not selected" (Orca) and "Caucasus item de lista"
  (VoiceOver).
- **The breadcrumbs' group: said by NVDA and Orca.** "Trilha de navegação, grupo, Clientes, botão"
  and "Trilha de navegação panel, Clientes button"; VoiceOver "Clientes botão" and nothing of
  the group, in its three readings.
- **The "…" button's description: said by NVDA and Orca.** "Mostrar níveis ocultos, botão,
  recolhido, Região Norte, Pedidos em aberto, Entregas de setembro de 2026" (NVDA); the name,
  "collapsed button", the same three levels and "opens popup" (Orca). VoiceOver said "Mostrar
  níveis ocultos reduzido botão" and the description on none of nine arrivals: it is published as
  help, which VoiceOver speaks with its hint, late and not every time (ADR 074 section 8.5 heard
  the same of a field's helper). The menu itself was said as the tool bar's was.
- **The current page's description: said by VoiceOver once, in passing; under NVDA and Orca not
  heard, and still owed.** The current level takes no keyboard (4.3) and these runs lead a reader
  by the keyboard, so none of them stood on it; it takes the reader's own navigation, which these
  runs do not send. VoiceOver said it all the same in the three readings taken after the
  correction below, "Região Norte, Página atual", as the "…" went from under its cursor and the
  new current level appeared. What holds it meanwhile for the other two is the tree: `BreadcrumbsAccessibilityTest` and the script's
  last step, a `LABEL` described "Current page".
- **Found by the run, and corrected the same day: a level chosen from the "…" menu left the
  keyboard on nothing.** On the four guests the driver reported no focused widget after Enter;
  NVDA and Orca said nothing, and VoiceOver said the button once more and then stood on nothing.
  The menu gives the keyboard back to the "…", and the `setPath` an application makes on
  navigating took the button out of the tree and put it back, which dropped the keyboard; it was
  restored for a level's button and not for the "…", whether the "…" was still needed for the new
  path or not. `setPath` now leaves the button where it is, and section 4.3 gained the rule for
  the "…" that goes while holding the keyboard. The script's last step was changed with it, to
  choose the first hidden level, after which the two levels left fit whatever the font. Heard
  again on the four guests, three readings each, the driver reporting a button focused in every
  one: NVDA "Clientes, botão"; Orca 48.9 "Trilha de navegação panel, Clientes button" and 46.1
  "Clientes push button"; VoiceOver "Região Norte, Página atual" and then "Clientes botão" (that
  second phrase caught in two readings of three, its hint for a button following in the third).
- **Found by looking for the same in the tool bar, and corrected the same day: the "More" button
  going while it held the keyboard left the keyboard on nothing.** Measured in the headless
  scene, with three buttons in a bar one pixel narrower than its natural width and the keyboard
  on the button: a wider bar left no focused widget, and so did the application hiding an item
  so that the rest fit. The bar hid its button without looking at what held the keyboard, and a
  widget that is hidden loses it; only the other direction was written (2.5). The button now
  gives the keyboard to the last item that takes it. `ToolBarOverflowTest` holds both directions,
  the item passed over and the button that stays.
- **That correction, heard the same day over a fourth script.** The gallery gained "Tool bar
  that gets room" (script `tool-bar-room`): four commands in a bar held to a width that keeps
  two, the first of the two in the "More" menu lifting the limit. Tab, Tab, Space, Enter on that
  command, Shift+Tab. One reading on each guest with the toolkit as it was, three with the
  correction (NVDA 2024.4.2 twice and 2026.3.3 once).
  - *As it was.* After Enter, NVDA said nothing, and neither Orca said anything, the driver
    reporting no focused widget on the two Linux guests. Shift+Tab then said "Exportar como
    documento", the last command, which is where a window with the keyboard on nothing starts
    from going backwards.
  - *With the correction, NVDA and Orca.* After Enter: NVDA "Exportar como documento, botão";
    Orca 48.9 "Exportar como documento button", 46.1 "Exportar como documento push button".
    After Shift+Tab: "Mostrar todos os comandos" and the button's role. Three readings of three
    on each.
  - *VoiceOver, the same with and without it.* After Enter it said "Mostrar todos os comandos,
    botão", and after Shift+Tab "Abrir, botão", in the one reading before and the three after.
    The bridge's trace (`-Dlimn.a11y.ax.trace=true`, one reading each way) says why. As it was,
    the bridge reported no focus change when the menu closed, and 0.2 s later VoiceOver wrote
    `AXFocused` on the "Show every command" button, which moved the keyboard there. With the
    correction the bridge reported the focus on "Export as a document" and posted the
    notification, and 0.2 s later VoiceOver made the same write on "Show every command" all the
    same. So under VoiceOver the keyboard ends on the command it had under its cursor in the
    menu, now a button of the bar standing where "More" was; which of those two made it choose
    that button was not measured.
  - **The question this left, and the owner's answer the same day.** The rule as first built
    gave the keyboard to the last item of the bar. When more than one command comes back, as
    here, the last is at the far end and the first that came back is the one standing where the
    button was, which is also where VoiceOver goes by itself. The owner chose that one: 2.5 now
    gives the keyboard to the first of the items that were behind the button.
  - *Heard again with the rule changed*, three readings on each guest (NVDA 2024.4.2 twice and
    2026.3.3 once), the script's last step now Tab. After Enter, all four say the command
    standing where the button was: NVDA "Mostrar todos os comandos, botão"; Orca 48.9 "Mostrar
    todos os comandos button", 46.1 "Mostrar todos os comandos push button"; VoiceOver "Mostrar
    todos os comandos, botão". After Tab, all four say "Exportar como documento" and the
    button's role. Three readings of three on each. In the reading taken with the bridge's
    trace, the bridge reported the focus on "Show every command" as the menu closed and
    VoiceOver made no write of its own.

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

## 11. Revised, 2026-12-28: the "More" button was described by its own name

The button is named "More" (`setAccessibleName`) and has "More" as its tooltip, and the publish
step makes a description of a tooltip whenever something else named the node, so the button
carried the word as its name and as its description. The step now leaves a tooltip out of the
description when it reads as the name reads, in the node's language, for every widget and not
for this button alone; a tooltip that adds something is the description as before. The "…" of
the breadcrumbs was not touched by this: its name and its description differ.
`ButtonAccessibilityTest` and `ToolBarOverflowAccessibilityTest` hold it.
