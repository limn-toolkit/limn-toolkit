# ADR 090: A scene drawn by its owner says when it wants a frame, and what the frame changed

- **Status:** **Accepted and implemented**, 2026-12-15, at the owner's word, after a prototype of
  it and of two more pieces (section 6), which are proposed and not built.
- **Date:** 2026-12-15
- **Scope:** a `Scene` bound to no window, drawn into a canvas surface or a picture by whoever
  holds it; and drawing and reading back only the part of a surface that changed.
- **New public API:** `Scene.onFrameRequested(Runnable)`, `Scene.isFrameRequested()`,
  `Scene.lastFrameDamage()`; the record `limn.scene.FrameDamage`;
  `CanvasSurface.readPixels(ByteBuffer, int, int, int, int)`, `CanvasSurface.repaint(float,
  Repainter)` and the interface `CanvasSurface.Repainter`.
- **Changed behaviour:** none. A scene in a window asks it for frames exactly as before.
- **Relates to:** [ADR 043](043-a-frame-repaints-what-changed-and-every-exception-is-named.md)
  (the damage this reports); [ADR 089](089-a-picture-kept-on-the-device-is-a-canvas-surface.md)
  (the surface such a scene is drawn into); [ADR 040](040-a-handler-answers-the-user-and-a-watcher-hears-everything.md).

---

## 0. The question

An application keeps each of its screens in a scene with no window, draws it into a
`CanvasSurface`, and sends the picture to a television's stream. It had no way to know that a
screen had moved, so every 33 ms it drew the scene, read 8 MB back and compared them with the
picture before, for a screen that stands still most of the time.

The scene knew all along. Every `invalidate()` lands in its damage, and every request for a frame
goes through one line; with no window, that line did nothing and the damage never left the scene.

## 1. Decision

- **The scene tells its owner that a frame is wanted**, once, from the first request until a frame
  is drawn. Everything that would have woken a window's loop is such a request: a change, a
  declared damage, a layout owed, an animation with more to run. A scene never drawn owes its
  first frame, so the handler set on one is told at once.
- **The same fact can be asked**, `isFrameRequested()`: before a frame it says whether there is
  anything to draw, after one whether another follows.
- **What a frame changed is read after it**, `lastFrameDamage()`: nothing, the whole scene, or a
  few rectangles in the scene's units on the device grid. Not before it, because the frame is what
  settles it: its tickers move things, its layout places them, and glass widens what is behind it.
- **It speaks of the scene, not of a buffer.** A frame painted whole because its canvas was cleared
  still reports only what moved, which is what a stream needs and what the buffer's age would hide.
- **A rectangle of a surface can be read by itself**, counted from the top left as the canvas
  counts, its bytes those of the whole read.
- **A surface can be painted over its last picture**, `repaint`. Its painter is handed the canvas and
  a buffer's age, 1 over the last picture and 0 from nothing, which is what `Scene.renderFrame`
  already takes: the scene then draws only its damage, as it does in a window. The surface decides
  the age, because it alone knows when its picture cannot be drawn over: there is none, the scale or
  size is another, the context was lost, pixels came from elsewhere, or the last painter threw.
  `paint` goes on starting from nothing.

## 2. What it does not promise

- **A requested frame may change nothing.** The last step of an animation asks for a frame before
  it knows it was the last, and a disposal asks for one without touching a pixel. The answer after
  the frame is empty, and nothing needs reading.
- **The handler draws nothing.** It runs inside whatever asked. It takes note, and the owner's own
  pace decides when.
- **With partial rendering off every frame is the whole scene**, since `invalidate()` keeps no
  rectangle in that mode, and "nothing" would be false.
- **What the application draws itself around the scene** is in the damage only when declared with
  `Scene.damage`, its old place and its new one, each a unit larger for the antialiased edge, which
  `Widget.invalidate()` adds by itself and `damage` does not.
- **A picture painted over and over is not byte for byte the one painted whole.** A shape cut by a
  changed rectangle is interpolated over other triangles, and an antialiased edge can land one level
  of 255 away. Section 4 has the measurement.
- **A surface follows one scene, and the scene one surface.** A frame drawn elsewhere has spent the
  damage this picture needed. The surface cannot see that; its caller passes 0 for that frame.

## 3. Cost

A scene nobody asks pays a flag per request and a copy of at most eight rectangles per frame, and
allocates nothing: the record is made when it is read. A prototype that made it on every frame was
caught by `AccessibleIdleCostTest` and `ListViewAccessibilityTest`.

A label changing on a screen of 60 translucent cards (960 x 540 units), only the damage read back in
both; the median of 40, in milliseconds, on one Mac:

| Renderer | 1920 x 1080, whole / over the last | 3840 x 2160, whole / over the last |
| --- | --- | --- |
| OpenGL on Metal, M5 Max | 0.97 / 0.37 | 1.31 / 0.45 |
| ANGLE on Metal, M5 Max | 0.69 / 0.37 | 1.71 / 0.32 |
| Apple's software renderer | 46.2 / 0.43 | 156 / 0.58 |

So it matters most where there is no GPU: there a whole frame does not fit a 33 ms turn at all.

## 4. How far a picture painted over strays

A small screen of text, bars, glass over one of them, a fading label and a translucent ring moving
over it all, changed 2400 times at each of five scales (1, 1.25, 1.5, 1.75, 2), each picture against
the same frame painted whole. On OpenGL and on ANGLE, both on an M5 Max: never more than one level
apart. On Apple's software renderer: 5 levels at worst, in at most 57 channel readings over a stretch
of 400 frames, with stretches of a single level before and after such ones. It does not grow with
the number of changes.

## 5. Tests

`SceneWithoutAWindowTest`: an idle scene asks for nothing, fifty changes ask once, a label's new
text damages the label's box, an animation asks until it ends and a paused one does not, and the
cases that are the whole scene, a layout its owner ran before the frame among them. `GlCanvasSurfaceTest`: a rectangle's bytes against the whole read's,
directly and through a pack buffer; a copy kept outside the device by reading only each frame's
damage, equal byte for byte to the surface's picture after every one of 120 frames, at three scales,
painted whole and painted over (to one level on Apple's software renderer, where two whole paints of
one unchanged scene already differ by that now and then); section 4's comparison, 300 changes at each scale; what a repaint
leaves alone; and every case in which its painter is told to start from nothing.

## 6. Proposed with it, and not built

- **A hook before a window's frame**, outside every paint, where an application may draw into
  surfaces of that window.
- **A scene drawn inside another scene's `onPaint`** is refused when it lays out, because the rule
  that a paint announces nothing counts the outer paint. The prototype set the outer count aside for
  the inner frame and still refused a write to any widget of the scene being painted.
