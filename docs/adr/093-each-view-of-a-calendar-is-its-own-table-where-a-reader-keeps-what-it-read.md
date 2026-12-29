# ADR 093: Each view of a calendar is its own table, where a reader keeps what it read

- **Status:** **Accepted and implemented**, 2026-12-29, at the owner's word ("fix the size of the
  calendar's grid").
- **Date:** 2026-12-29
- **Scope:** `CalendarView`, alone and in a `DatePicker`'s popup, on Linux. The way it is done is
  open to any widget: a widget can say that what it publishes is another object from now on, and a
  platform's bridge says whether that makes a new object there.
- **New public API:** `Widget.renewAccessibleIdentity()` (protected, final);
  `AccessibilityBridge.honoursIdentityRenewal()` (default `false`).
- **Changed behaviour:** on Linux a calendar's days, months and years are three tables, one at a
  time, where they were one table whose row and column count changed. On macOS and Windows nothing
  changes.
- **Relates to:** [ADR 039](039-an-accessible-tree-is-a-snapshot-and-the-platform-reads-it-on-its-own-thread.md)
  section 1.3 (identity is minted over the widget tree and a widget keeps its identifier for as
  long as it exists; this is the one exception, and the widget asks for it);
  [ADR 042](042-a-date-is-an-iso-value-and-the-calendar-it-is-drawn-in-is-the-readers.md)
  section 8 (a calendar is published as a table);
  [ADR 045](045-a-widget-is-one-of-ten-shapes-and-the-bridge-translates-the-shape.md) (what a
  platform is told is the bridge's to decide).

---

## 0. What was there, and how it was found

A calendar shows a month of days, six rows by seven or eight columns; Ctrl and Up climbs to the
twelve months of the year, three rows by four; again, to a block of years, six by four. All three
were published as one table, the calendar's own node, with the row and column count of what it
showed at the moment.

Orca 51 on Fedora 45 with KDE said, after a day was picked with Enter and the view climbed to the
months: "Data de entrega, tabela com 6 linhas 8 colunas", and then the months. The table has three
rows and four columns by then. The same in a date picker's popup: opened, climbed, "6 linhas 7
colunas" for the months.

It was found when the lab's readings were made faster. The reference recorded at three seconds a
step said "3 linhas 4 colunas", and the faster reading did not. The slow one was right by chance:
Orca throws away everything it keeps every 60 seconds, and in a reading of that length the 60th
second fell two seconds before the sentence, every time.

## 1. Why Orca says the old count, and why no event helps

Read in Orca 51.0's source, with its debug log beside it.

- Orca keeps the row and column count of a table it has read, under the object
  (`ax_table.py`, a cache keyed by `hash(table)`). Picking a day makes it read them: its handler
  for a selection change in a table asks for the row count.
- It forgets them when it handles a `children-changed` from the table, an
  `object-attributes-changed`, a row or column reorder, or after 60 seconds
  (`scripts/default.py`, `ax_cache_manager.py`).
- It queues events by priority (`event_manager.py`): `active-descendant-changed` is high,
  `children-changed` is low, the others normal. A climb sends both, and Orca speaks on the first,
  from what it kept, before it handles the second.

So the toolkit already sends what makes Orca forget, and Orca handles it after it has spoken. An
event of another kind would be handled no sooner: nothing that forgets is queued above the event
that speaks. The count published as an object attribute (`rowcount`, `colcount`), which Orca
prefers when it is there, is kept the same way.

What Orca keeps, it keeps for an object. A table it has not read has nothing kept about it.

## 2. Decision: where a reader keeps what it read, each view is another object

A widget may say that what it publishes from now on is another object:
`renewAccessibleIdentity()`. `CalendarView` says it when its view changes, and not when a month or
a year block is paged: the next month is the same grid.

The platform's bridge decides what that does, with `honoursIdentityRenewal()`.

- **Linux answers yes.** The next tree carries the widget's node, and every node beneath it, under
  identifiers no client has seen. The nodes published until then leave as a removed widget's do,
  and if the widget held the keyboard the focus is announced as arriving on the new node.
- **macOS and Windows answer no**, and the widget is the node it was.

A widget its parent keys, a pooled row, is renewed for as long as it stands for that key; mounted
for another key it is that key's node.

## 3. What was weighed

- **Leave it, and report it to Orca.** The defect is Orca's: a count kept past the change that
  outdates it. It is worth reporting, with the owner's word, and it does not help a person using
  Orca 51 today, nor the versions already installed.
- **Send another event.** None is handled before the one Orca speaks on (section 1).
- **Send the cursor's event later than the structure's**, so that Orca has handled one before the
  other arrives. It would work when Orca is idle and fail when it is busy, and a reading that is
  right depending on load is worse than one that is wrong the same way every time.
- **Renew the identity on every platform.** Tried first, and heard on the four readers
  (section 5): VoiceOver followed the new table and stopped saying the cell the cursor landed on,
  and NVDA read the table's name again on every change of view. Neither had said a wrong count
  before. So the platform decides.
- **Give the days, the months and the years three nodes of their own under the calendar.** The
  table would no longer be the widget that holds the keyboard, on every platform, for a defect one
  reader has.

## 4. What it costs

- **One more exception to "a widget keeps its identifier".** That rule is what lets a reader
  follow a node while its content changes, and a widget that renews without need makes a reader
  start over on it. The Javadoc says when, and the calendar is the one widget that does.
- **On Linux a reader that had described the calendar describes the new table from the top.**
  Orca 51 did already, at every change of view and every page: it says the table's name and size
  whenever the cell it was on is gone. What changed is the size it says.
- **A platform whose readers begin to keep such things** has to change its answer, and would be
  found the way this was: by listening.

## 5. What the readers say

Heard on 2026-12-29 with the gallery's "Calendar" and "Date picker" in pt-BR. The step is Ctrl and
Up from the days to the months, after a day was picked in "Calendar" and right after the popup
opened in "Date picker".

| Reader | Before | Renewed on every platform (not kept) | As decided |
|---|---|---|---|
| Orca 51.0, Fedora 45, KDE on Wayland | "tabela com 6 linhas 8 colunas" for the months | "tabela com 3 linhas 4 colunas" | "tabela com 3 linhas 4 colunas" |
| VoiceOver, macOS 27 | "Out., em exibição célula (2 de 4)" | "Data de entrega tabela", and the cell is not said | as before |
| NVDA 2024.4.2 and 2026.3.3, Windows 11 | "Out., em exibição item de dados coluna 2" | the same with "linha 3" added, and "Data de entrega grade de dados" before it | as before |
| Orca 46.1, Ubuntu 24.04, GNOME on X11 | the months, and no size: "Set.", "Out., em exibição.", "Nov.", "Dez." | not heard | as before |

Nothing else in the two scripts changed on Orca 51: the days, the months, the years, the paging
and the picking are said as they were.

**Orca 46.1 on Ubuntu 24.04 never had the defect, and says what it said.** It gives a table's size
when the keyboard comes into the calendar and not when the view changes, so there was no kept count
for it to say. It takes the renewed table the same way: heard after the change was merged, three
readings of each script, the calendar, the date field and the date picker are said as before. The
column in between is empty for it because its desktop was held by another program while that was
tried, and those readings were void.

## 6. Tests

- `AccessibleIdentityTest.aWidgetThatRenewsItsIdentityIsANewNodeWithEverythingInItAndNothingElseMoves`:
  the widget, the child it draws and the widget it holds are new nodes, the old ones are gone, a
  sibling keeps its identifier, focus is on the new node and announced, and the frames after renew
  nothing.
- `AccessibleIdentityTest.whereTheBridgeDoesNotAskForItARenewalChangesNothing`.
- `AccessibleIdentityTest.aKeyedCellThatRenewsIsNewForThatKeyAndIsItsKeysNodeWhenRemounted`.
- `CalendarViewAccessibilityTest.eachViewIsItsOwnTableAndAPageOfAViewIsTheSameOne` and
  `whereNoReaderKeepsTheCountTheViewsStayOneTable`.
- `AtspiApplicationTest`, `AxBridgeTest` and `UiaBridgeTest` hold each platform's answer.

The first and the third fail with the walk's rule taken out.
