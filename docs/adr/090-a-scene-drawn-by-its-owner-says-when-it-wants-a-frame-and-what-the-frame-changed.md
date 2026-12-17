# ADR 090: A scene drawn by its owner says when it wants a frame, and what the frame changed

- **Status:** **Accepted and implemented**, 2026-12-15, at the owner's word, after a prototype of
  it and of two more pieces: one is section 6, the other, a hook before a window's frame, is not
  built.
- **Date:** 2026-12-15
- **Scope:** a `Scene` bound to no window, drawn into a canvas surface or a picture by whoever
  holds it; and drawing and reading back only the part of a surface that changed.
- **New public API:** `Scene.onFrameRequested(Runnable)`, `Scene.isFrameRequested()`,
  `Scene.lastFrameDamage()`; the record `limn.scene.FrameDamage`;
  `CanvasSurface.readPixels(ByteBuffer, int, int, int, int)`, `CanvasSurface.repaint(float,
  Repainter)` and the interface `CanvasSurface.Repainter`.
- **Changed behaviour:** a scene may be drawn, and laid out, from inside another's paint (section 6).
  A scene in a window asks it for frames exactly as before.
- **Relates to:** [ADR 043](043-a-frame-repaints-what-changed-and-every-exception-is-named.md)
  (the damage this reports); [ADR 089](089-a-picture-kept-on-the-device-is-a-canvas-surface.md)
  (the surface such a scene is drawn into); [ADR 040](040-a-handler-answers-the-user-and-a-watcher-hears-everything.md).

---

## 0. The question

An application keeps each of its screens in a scene with no window, draws it into a
`CanvasSurface`, and sends the picture to a video stream. It had no way to know that a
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
  changed rectangle is interpolated over other triangles, and an antialiased edge or a wide gradient
  can land one level of 255 away. Section 4 has the measurement.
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

How many pixels, and where, was asked when an application's first screen came out with most of
its frames a level away. Its tiles and their shadows over a flat colour were identical in 600 changes
of 600. Over its wallpaper, three translucent radial gradients each wider than half the screen, 587
were one level away on OpenGL and 590 on ANGLE, in 9 pixels of 2 073 600 at most and no more at the
end than at the start. On Apple's software renderer nearly every frame was one level away, over the
flat colour too, in up to 2 900 pixels; and over the wallpaper one frame of 300 had one pixel 13
levels away, gone at the next frame, which two whole paints of that frame did not have. Why was not
looked into. A count of frames that differ says little, and the largest level alone can be one
pixel's; a comparison wants both the level and the pixels past it.

## 5. Tests

`SceneWithoutAWindowTest`: an idle scene asks for nothing, fifty changes ask once, a label's new
text damages the label's box, an animation asks until it ends and a paused one does not, and the
cases that are the whole scene, a layout its owner ran before the frame among them. `GlCanvasSurfaceTest`: a rectangle's bytes against the whole read's,
directly and through a pack buffer; a copy kept outside the device by reading only each frame's
damage, equal byte for byte to the surface's picture after every one of 120 frames, at three scales,
painted whole and painted over (to one level on Apple's software renderer, where two whole paints of
one unchanged scene already differ by that now and then); section 4's comparison, 300 changes at each scale; what a repaint
leaves alone; and every case in which its painter is told to start from nothing.

`SceneInsideAPaintTest` holds section 6, both what is allowed and what stays refused, and
`GlCanvasSurfaceTest` its pixels: a scene shown from another's paint against the same scene drawn by
itself, over 200 changes. The same class holds section 7's mark, its damage included, and its missing
face.

## 6. A scene drawn from inside another's paint

A window that shows such a scene without reading it back draws it into a surface of its own, which is
the window's only when made and painted inside the window's frame. From a widget's `onPaint` that
frame was refused the first time it laid out: a paint announces nothing (ADR 040), the rule counted
paints on the thread, and the outer one was among them.

- **A frame, and a layout its owner runs, set the outer count aside** and put it back. Ticks and
  layout of the inner scene are not a paint; its own passes count again.
- **The rule did not become one per scene.** A widget of no scene, or of a scene nobody is painting,
  is still refused from inside an `onPaint`. Each scene also knows that it is being painted, and
  every widget of one that is, however far out, is refused whatever the inner frame runs.
- **The widget draws the inner scene when a note taken between frames says so.** A paint runs once
  for each rectangle its frame repaints. By the second, a scene where something moves has asked for
  its next frame, and a widget that asked `isFrameRequested()` drew it twice; the second drawing's
  `lastFrameDamage()` replaced the first's. The test of it was written that way and caught it.

A hook before a window's frame, outside every paint, was proposed with this and is not built: the note
does what was wanted of it.

## 7. What the first application to use it found

An application held every picture of its screens against what the scene said had changed.

- **A mark around a widget, drawn over its neighbours**, was painted after the frame and so outside
  its damage, and where it is was known only once the widget had painted. Asked for were rectangles
  added to a frame already drawn, and the region a frame repainted, to draw the mark clipped to it.
  Neither is needed: the widget counts the mark in its `paintOutset()` and notes its place as it
  paints, and the front painter draws what was noted. Any pass that touches the mark paints the widget.
  Rectangles added after the frame would also have been wrong over the last picture, where the place
  the mark left has to be repainted before it is drawn.
- **A ticker that returns `true` to look for work** keeps a frame owed for ever. Said in the Javadoc.
- **A frame whose text asked for a missing face**, with none of the packages that carry the faces on
  the class path, was drawn a second time for nothing, and the second frame had no change left to
  tell: the picture changed and the damage was empty. It is drawn again only when faces came, and
  then their arrival lays every scene out and the damage is the whole scene.
- **A picture painted over its last was up to 6 levels from the whole one**, in the gaps between
  tiles under a bar of buttons, where section 4 says one. The buttons declared their shadows' reach
  and the `Row` that held them did not: it declared the focus ring's, as every layout does unless told,
  so a pass that began below it, inside the shadows, skipped it and them. Rebuilt with the toolkit
  alone at the same places, the difference covered the same pixels, 5 levels at most. A layout now
  counts what its children declare (ADR 043, section 4) and the difference is zero.
- **A widget painting past its own `paintOutset()`** shows up only by comparing pixels, and then as
  something else. A check for it is proposed and not built.

## 8. What a review of it corrected (2026-12-17)

- **A layout the owner runs at a new size asks for a frame.** It repainted the next one whole and told
  nobody there was one to draw.
- **The inner frame speaks its own language.** The widget whose paint draws it has a locale in scope,
  and the inner scene's tickers read it.
- **A scene is not drawn, nor laid out, from its own paint**: it throws. The inner frame spent the
  damage of the outer one and stopped it halfway.
- **A fade or a slide is stepped where the owner set a handler.** In a scene in no window they go
  straight to their end, because nobody is known to draw it (ADR 071, ADR 072); the handler is who
  says somebody does.
- **The system's "underline access keys" repaints such a scene too**, from its first frame on.
- **A picture left half drawn by frames that threw is repainted whole**, once, after the next frame
  that paints. After eight in a row nothing more is asked for, and the next frame repainted only what
  had changed since. Not every frame until one succeeds: a widget that throws at every paint would
  then keep its whole window from being drawn, where today it spoils only the frames that touch it.

The same review found faults older than this work, in every scene: `setBackground` repainted nothing,
a layout that threw at a new size was never run again, and a scene bound to a second window after its
first closed no longer heard the palette or the language. ADR 043, section 9.4.4, has those about what
a hidden widget leaves behind.
