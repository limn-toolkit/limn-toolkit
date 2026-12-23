# ADR 091: A window appears with its first frame

- **Status:** **Accepted and implemented**, 2026-12-23, at the owner's word, who chose the backend
  over a change to the demo and a paragraph in a guide: every application gets it without touching
  its code.
- **Date:** 2026-12-23
- **Scope:** when the LWJGL backend puts a window on screen: one that starts shown, and one shown
  with `NativeWindow.show()` before anything was drawn in it, which is every popup, menu and dialog.
- **New public API:** none.
- **Changed behaviour:** `NativeWindow.show()` and `WindowConfig.visible(true)` put a window on
  screen once its first frame is drawn, and no longer at the call; `NativeWindow.isVisible()` answers
  `true` from the call on.
- **Relates to:** [ADR 039](039-an-accessible-tree-is-a-snapshot-and-the-platform-reads-it-on-its-own-thread.md)
  (a client asks a window what it is before it has painted);
  [ADR 046](046-the-public-api-ends-where-a-module-says-and-a-backend-owes-what-the-spi-says.md)
  section 5 (what a backend owes is written on the SPI);
  [ADR 023](023-a-posted-task-is-not-a-frame.md) (a window is created with a frame pending).

---

## 0. What was measured before anything was decided

A window was born on screen. GLFW showed it inside `createWindow`, and the application then built
its scene, bound it and reached the loop, which is when the window's thread first answers anything
the desktop sends it. For that long the window stood there empty and silent.

- **Windows 11, NVDA 2024.4.2, 2026-12-22.** NVDA asks the window that came to the front what it is
  (`_isUIAWindowHelper`), from its own main thread, and waits. In 21 starts of the demo's tab list it
  waited 0.6 to 1.1 s in 6 of them, and its watchdog, which gives up at half a second, logged a
  freeze recovery each time: 3 of 18 ordinary starts, and 3 of 3 with the JVM interpreting
  (`-Xint`), which is a slow machine's start. With the window kept hidden until the scene was bound,
  as an experiment in the demo alone: 0 of 9, the 3 interpreted ones included.
- **macOS 27, VoiceOver, the same day.** "java is not responding" was said at the opening in 6 of 6
  readings with the window born visible and in 3 of 6 with it kept hidden.

Nothing an application does wrong: it is what `createWindow`, a scene and `runEventLoop` in that
order do, and it is the order every guide shows.

## 1. Decision

- **A window is never born on screen.** It is made hidden whatever its configuration says, and one
  that starts shown is owed a show.
- **The show is paid with the first frame.** The loop draws the window's first frame with the window
  still hidden, shows it, and draws the frame again on screen, since what a hidden window presents
  a desktop may show nothing of. By then the loop is turning, so whatever the desktop or a screen
  reader asks the window from that moment is answered on the next turn.
- **`show()` before the first frame is the same promise**, and not a second path: a popup, a menu
  and a dialog are made hidden and shown at once, and they too appear with their first frame. After
  the first frame `show()` shows at once, as it did.
- **`isVisible()` answers for the application's intent**, `true` from the show on. A dialog or a
  popup opened before its owner's first frame asks the owner exactly that to decide whether to
  show itself, and the scene asks it to say whether its accessible tree is on screen. What the
  desktop has on screen is asked inside the backend, where a sheet or the keyboard needs the fact.
- **`hide()` withdraws a show that was waiting**, and a window hidden before its first frame never
  appears.
- **A focus asked of a window that is about to appear is given as it appears.**
- **A window still appears when there is no first frame to wait for**: nothing draws in it, its
  framebuffer has no size, or its first frame threw. An application whose drawing fails keeps a
  window to say so in, as it always had.
- **A window kept hidden on purpose stays hidden**: only a configuration that starts shown or a
  call to `show()` owes anything. A hidden window still draws, which is how the gallery takes its
  pictures.

## 2. What it does not promise

- **Not that the window is on screen when `show()` returns.** It is on screen some turns into the
  loop, and how many is the machine's business. Code that timed a step from before the loop and
  counted on the window being there found it not yet there on a loaded machine (section 4).
- **Not a window before the loop runs.** An application that shows a window and then blocks the UI
  thread without ever running the loop shows nothing, where it used to show an empty frame.
- **Not one frame fewer.** The first frame is drawn twice, once hidden and once on screen. The
  second is a whole frame: what a hidden window's presents left in its buffers is not known, so the
  age of the buffer starts again at the show, as after a resize.

## 3. Alternatives considered

- **Keep the window hidden in the demo and say so in a guide.** It was the measured experiment, and
  it leaves every other application as it was. Refused by the owner for that reason.
- **Show first, at the top of the first frame, then draw.** The order a popup always had, moved into
  the loop. It answers the screen reader as well, since the loop is turning, and leaves the window
  empty for as long as the first frame takes, which is the longest frame a window ever draws: its
  programs are compiled in it. Kept only as what Wayland does by itself (section 4).
- **Only for windows that start shown.** Then a dialog opened from a slow handler would still stand
  empty, and `show()` would mean two things depending on how the window was configured.

## 4. What building it found

- **On Wayland a hidden window must not present.** A hidden surface has no role, a present commits
  a buffer to it, and giving a role to a surface that already has a buffer is a protocol error
  (`xdg_wm_base` error 4, "wl_surface already has a buffer committed") that ends the connection to
  the compositor, and every window of the process with it. The windows already open showed nothing
  wrong; the next `createWindow` failed. The backend's own EGL context presented without asking,
  where GLFW's own swap leaves a hidden Wayland window out, so the backend's now does the same. The
  defect was older than this record: a window made hidden, drawn by the loop for a while and then
  shown met it too, and nothing in the toolkit did that. On Wayland the order is therefore draw,
  show, draw and present, and the compositor puts the window up with that first buffer, as the
  protocol always had it.
- **On macOS a window just shown draws once whatever the system says of it.** The loop skips a
  window macOS calls covered, and a window shown a moment ago is not yet called visible; the rule
  that let a window's first frame through now lets through the first frame after each show.
- **Two tests timed their steps from before the loop.** `ApplicationEndingProcessTest` armed its
  timers and then ran the loop, with the windows already on screen. With the show inside the loop,
  the macOS guest under the load of four guests at once ran a step before the one it depended on.
  Its modes now start once the three windows are on screen, and the user's close counts from the
  question being asked.

## 5. Tests

`WindowAppearsWithItsFirstFrameTest`, in a process of its own with real windows, reads what each of
seven windows answered: before the loop, shown to the application and not on screen; at its first
frame, not on screen, and at its second, on screen; a window nothing draws in, on screen all the
same; one whose first frame threw, on screen for the next; one never shown and one hidden before
its first frame, never on screen; one hidden and shown again, back at once; one drawn hidden and
shown late, on screen; and a window opened after all of that, which is what a Wayland connection
ended by a hidden present would refuse.

## 6. Measured after, on 2026-12-23

- **Windows 11, NVDA 2024.4.2, the tab list.** 26 starts with this record built, 12 ordinary and 14
  with the JVM interpreting: no freeze recovery in any. 9 interpreted starts of the build before it,
  run between them: a freeze recovery in all 9, NVDA held 0.8 to 0.9 s. The opening tab was spoken in
  all 9 of those and in 25 of the 26. In the one left, NVDA logged "Foreground took too long to
  change", the foreground having stayed with a window of the virtual machine's own tools, and said
  nothing for the whole reading; the calls that bring the window to the front are the ones GLFW
  made at creation, a first frame later, and one reading does not say whether that moment counts.
- **macOS 27, VoiceOver, the tab list.** "java is not responding" in 1 of 6 readings, and in 3 of 3
  of the build before it, read between them. Fewer, not none: what VoiceOver waits on there is the
  process as much as its window.
- **Linux, Orca with real keys, the gallery's seventeen entries.** Fedora 42 on Wayland (Orca 48.9)
  and Ubuntu 24.04 on X11 (Orca 46.1): every list, menu, popover and picker opened, and what Orca
  said in the eight entries that open a window of their own was what it said of the build before
  it the same hour, but for two lines already known to come and go in both builds.
- **The suites on the four guests at once**, 9392 tests each: no failure in a test that opens a
  window. One test of a video page that opens none timed out on three guests under that load and
  passed on each alone; `WindowedGeometryTest`'s half-second watch ran out on the macOS guest, as it
  did in one of two runs of the build before this record.
