---
title: "Canvas surfaces"
description: "A picture kept on the GPU: a costly drawing shown many times, a screen drawn in no window, and frames handed from one process to another."
---

A `CanvasSurface` is a picture that stays on the device. You draw into it with the same
[`Canvas`](/docs/drawing/) a widget paints with, the canvas shows it as one rectangle with
`drawSurface`, and its pixels go out to a buffer of yours and come in from one with nothing
converted on the way. It is for three things:

- something costly that changes seldom, drawn once and shown at every frame;
- a screen that is in no window, drawn for a video stream, a remote display or another process;
- pictures that arrive many times a second from somewhere else.

For a picture made once, a thumbnail or a file to save, `Images.render` is simpler, and it gives you
an `Image`; [Drawing](/docs/drawing/#pictures-and-images) shows it.

## A drawing kept

A chart of fifty thousand points has no reason to be drawn again because a button near it was
hovered. This one draws its points when they change, and one rectangle otherwise:

{% snippet guide:surface-kept %}

`paint` replaces the picture. Its first argument is how many pixels the picture has to a unit, so one
made for a window takes the window's `contentScale()` and comes out as sharp as the rest of it.
`drawSurface` then puts the picture under whatever
transform, opacity and clip the canvas has.

`hasPicture()` is asked at every paint, and not only the first time. A graphics context can be lost
with its device, on a driver update or when a virtual machine resumes; Limn makes the window's
context again, and what the surface held is gone until you paint it again. To watch a widget of yours
go through it, start with `-Dlimn.backend.rebuildContextAfter=5`: five seconds in, every context is made
again by the path a loss takes.

A surface holds its own memory, 4 bytes a pixel for one that only receives pixels and twice that
once it has been painted into, until `dispose()`. A widget hands its surface to `disposeLater` as it
leaves, because the memory can only be freed inside a frame.

## Where a surface can be used

A surface belongs to the graphics context it was made in, and it is used there:

| Made | Belongs to | Paint, read, write and dispose it |
| --- | --- | --- |
| inside a window's frame, in an `onPaint` | that window | inside that window's frames |
| outside every frame | the backend's own context, which is there [with no display](/docs/printing/#on-a-server) too | outside frames, on the UI thread |

Used anywhere else it throws, with a message that says which of the two it is. To show in a window
what was drawn outside its frames, read it and write it into a surface of the window's, as the last
two sections do; a scene that is only shown can be [drawn inside the frame](#a-scene-inside-another)
instead.

## A screen in no window

A `Scene` needs no window to be drawn: `renderFrame` draws it on any canvas. What a window adds is
knowing when. With `onFrameRequested` a scene tells you the same: your handler runs once when the first
thing in it asks for a frame, a label that changed, a hover, an animation with more to run, and not
again until a frame has been drawn. A screen that stands still asks for nothing, and costs nothing.

{% snippet guide:surface-screen %}

Four things carry it:

- **The handler only takes note.** It runs inside whatever asked, which may be a widget halfway through
  a change, so it draws nothing itself. Here it sets a timer, and the timer is the frame rate.
- **`repaint` draws over the last picture.** It tells the painter whether there is one to draw over,
  and `renderFrame` takes that as the age of the buffer: the scene then paints only what changed, as it
  does in a window. With no GPU this is most of the saving: a label changing on a full 1920 by 1080
  screen took 0.4 ms on a Mac's software renderer, where the whole screen took 46.
- **`lastFrameDamage()` says what that frame changed**: nothing, the whole scene, or a few rectangles.
  Read it after `renderFrame`. It is what a stream encodes, and what a copy has to bring over.
- **`readPixels` of a rectangle reads only that part**, and returns when the pixels are in your buffer.

With a handler set, fades and slides in the scene are animated, a step at each frame you draw. A scene
in no window and with no handler puts them straight at their end, because nothing says that its
frames are being drawn.

A surface follows one scene, and the scene one surface. Drawn somewhere else in between, a scene has
already spent what it knew had changed, so pass 0 for the age at the next frame. And what you draw on
the same canvas beside the scene is not in its damage: draw it inside the scene, with
`setFrontPainter` if it goes over everything, and declare where it was and where it is with
`Scene.damage`.

### The rectangles

The damage is in the scene's units, on the pixel grid of the scale it was drawn with, so each edge
times that scale is a whole pixel:

{% snippet guide:surface-part %}

## The bytes

`readPixels` and `writePixels` use the device's own layout, so that neither has to go over the picture:

- RGBA, 8 bits a channel, 4 bytes a pixel, rows packed with no padding;
- alpha **premultiplied** into the colours, which are as a display shows them;
- rows **bottom-up**: the first row of the buffer is the bottom row of the picture.

That is not the layout of an `Image`, whose alpha is straight and whose rows start at the top. What one
surface reads another writes back exactly, in the same process or in another. A library that expects
its first row at the top needs the rows turned over; most take a negative stride for that.

A rectangle, on the other hand, is counted from the **top** left corner, as everything on a canvas is.
The two calls differ in what their buffer holds:

| Call | The buffer holds |
| --- | --- |
| `readPixels(target, x, y, width, height)` | the rectangle alone, its rows packed one after another |
| `writePixels(source, x, y, width, height)` | the **whole** picture, of which only the rectangle is read |

`readPixels` needs a direct buffer, a file mapped into memory included; `writePixels` takes any, and
from a direct one the device takes the bytes where they lie.

## Frames from another process

The other half of the screen above is a widget that shows its picture. It sends the device the whole
picture once and then only the parts it is told about:

{% snippet guide:surface-view %}

Between two processes the picture is a file both have mapped, and the parts are a few numbers in
whatever the two already talk with. A frame handed over this way took 0.9 ms to show at 1920 by 1080 on
Linux's software renderer, where a new `Image` for each took 15.9.

Nothing stops the first process from writing while the second reads, and a frame caught in between
shows half of each. Keep two pictures and say which one is ready, or wait for the other side to
answer before drawing the next.

Writing a rectangle is for the small change of a large picture. A rectangle of a good part of it can
cost as much as the whole, or more, because some drivers have a faster way for a whole picture.

## A scene inside another

A preview of a page, or a thumbnail that stays alive, needs no bytes at all: the widget that shows the
scene draws it into a surface of its own window, from its `onPaint`.

{% snippet guide:surface-inner %}

The inner scene has its own layout, its own size and its own scale, so a screen of 1920 by 1080 shrinks
as a picture does, without laying itself out again for the small box. It is a picture, too: it takes no
input, and a screen reader is told nothing of what is in it, so give the widget a name.
