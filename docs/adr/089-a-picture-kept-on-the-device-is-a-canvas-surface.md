# ADR 089: A picture kept on the device is a canvas surface

- **Status:** **Accepted**, 2026-12-11, at the owner's word, after a first proposal (pictures shared
  between processes with no copy: IOSurface, dmabuf, D3D11 handles, and video decoded into them) was
  set aside as too large for what it bought; built the same day. Revised 2026-12-12 (section 7):
  on ANGLE over Metal `readPixels` and `Images.render` read through a pack buffer; measured on
  Windows on 2026-12-21, after which `Images.render` reads through one on ANGLE over Direct3D 11
  too. Extended
  2026-12-15 by [ADR 090](090-a-scene-drawn-by-its-owner-says-when-it-wants-a-frame-and-what-the-frame-changed.md):
  `readPixels` of one rectangle, and `repaint`, which draws over the last picture; and 2026-12-16
  (section 8) by `writePixels` of one rectangle. Section 9 is what a review found, 2026-12-17.
- **Date:** 2026-12-11
- **Scope:** a picture the canvas draws into and composites without a round trip through an
  `Image`, its bytes in and out without a conversion, and the two conversions an `Image` still pays.
- **New public API:** `limn.graphics.CanvasSurface` (a `GpuSurface`: `paint`, `readPixels`,
  `writePixels`, whole or one rectangle, `repaint` and its `Repainter`, `byteSize`, `hasPicture`,
  `resize`, `dispose`); `limn.graphics.CanvasSurfaces` (`create`, `isAvailable`, and the backend's `Provider`); `BackendServices` gains the optional
  `canvasSurfaces`, its old constructor kept.
- **Changed behaviour:** none visible. `Images.render` keeps the framebuffer of a picture over
  `limn.backend.keptPicturePixels` once its size comes twice in a row on the same canvas; the
  readback's unpremultiply and the upload's premultiply give the same bytes as before, by table.
- **Relates to:** [ADR 085](085-the-canvas-is-the-toolkits-whole-2d-api-measured-against-the-platforms-own.md)
  (`Images.render`, `drawSurface`); [ADR 086](086-a-backend-without-a-display-draws-with-the-same-canvas.md)
  (the backend's own context, where a surface made outside every frame lives);
  [ADR 082](082-a-lost-graphics-context-is-rebuilt-in-the-same-windows.md) (a lost context);
  [ADR 014](014-hardware-decode-is-a-seam-and-not-a-flag.md) (video surfaces, whose shape this follows).

---

## 0. The question

An application drawing in one process and showing its frames in another (a sandboxed renderer and
a compositor, say) moved each frame today as `Images.render` in the first and `new Image` plus
`drawImage` in the second. Measured stage by stage, most of that time was not the drawing nor the
copy between processes, but what lay around them: a framebuffer made and deleted per picture, a
flip and an unpremultiply on the processor, an array allocated, and on the other side a premultiply
on the processor, a new texture and its mipmaps for an image drawn once.

Sharing the device memory itself between processes would remove the copy too, but it needs a
different handle and a different import on each system and each backend profile (IOSurface on
macOS, dmabuf on Linux, a shared D3D11 texture that only ANGLE can import on Windows), and
the copy was the cheapest stage. This record takes the rest.

## 1. What was measured

A throwaway benchmark (`FrameHandoffBench`, kept out of this change) timed each stage, median of 25 after 8,
at 1920 x 1080 and 3840 x 2160, on two machines: a Linux container (llvmpipe, Mesa 25.2, 4 vCPU),
and an Apple M5 Max (macOS, the system's OpenGL and ANGLE on Metal). A translucent scene is the
worst case for the alpha arithmetic.

On the container, translucent scene:

| | 1080p | 4K |
| --- | --- | --- |
| `Images.render` | 23.5 ms | 82.6 ms |
| `CanvasSurface.paint` + `readPixels` into a mapped file | 15.0 ms | 53.9 ms |
| `new Image` + `drawImage`, the upload part | 15.9 ms | 55.1 ms |
| `writePixels` from the mapped file + `drawSurface`, the upload part | 0.9 ms | 2.8 ms |
| unpremultiply and flip, per pixel / by table | 13.5 / 6.6 ms | 55.9 / 28.5 ms |
| premultiply, per pixel / by table | 9.6 / 3.2 ms | 37.9 / 14.0 ms |

The Mac's figures are in section 6.

## 2. Decision

- **`CanvasSurface`**, a picture kept on the device: an RGBA8 texture and its framebuffer. The
  canvas paints into it (`paint`), the canvas composites it (`drawSurface`, one rectangle), and its
  bytes go out (`readPixels`) and come in (`writePixels`) through a caller's `ByteBuffer` in the
  device's own layout: RGBA, premultiplied, display-encoded, rows bottom-up. Neither direction
  converts or allocates; `readPixels` is synchronous, so the whole picture is in the buffer when it
  returns.
- **Which context.** Made inside a window's frame, a surface belongs to that window and is used
  inside its frames; made outside every frame, it belongs to the backend's own context (ADR 086)
  and is used outside frames. Used anywhere else, it throws; drawn by another context, it logs and
  draws nothing, as a video surface does.
- **A lost context** takes the picture (`hasPicture()` answers false) and keeps the object; the next
  `paint` or `writePixels` makes the device memory again.
- **The depth and stencil buffer** is made by the first `paint`, so a surface that only receives
  pixels holds four bytes a pixel.
- **`Images.render` keeps a large framebuffer** once its size comes twice in a row on a canvas:
  one drawn once pays nothing, one drawn every frame stops making and deleting one.
- **The conversions an `Image` still pays** are by table and moved by row, byte for byte the same.

## 3. Not done

- No memory shared between processes and no video decoded into a shared texture: the first
  proposal, set aside.
- No asynchronous readback, one asked in a frame and collected in a later one. A pack buffer is
  used where it was measured faster, and synchronously (section 7); split in two it would take
  0.1 to 0.2 ms of the frame that asks instead of 0.5 to 1.3 ms, which no caller has asked for.

## 4. Tests

`GlCanvasSurfaceTest` (a real context: the painted bytes against `Images.render`'s, written bytes
drawn against `drawImage`, a paint inside a frame, sizes, a lost context, the context rules, and
the read through a pack buffer against the direct one on whatever device the test has),
`CanvasSurfaceHandoffTest` (a second JVM paints and reads into a mapped file; this one writes and
draws: the picture against the image's, and 300 frames each whole), `PixelConversionTest` (every
alpha and channel against the arithmetic replaced), and `GlOffscreenTest`'s keep rule and its
picture read through a pack buffer against the one read directly.

## 5. Where it ran

Linux container, llvmpipe: every test above, and the whole backend and toolkit suites. The Mac:
section 6. Windows: compiled only.

## 6. The Mac

Apple M5 Max, macOS 27.2, the same day: the tests of section 4 pass on the system's OpenGL and on
ANGLE over Metal (`-Dlimn.backend.angle=force`), none skipped. Translucent scene, milliseconds:

| | OpenGL 1080p | OpenGL 4K | ANGLE 1080p | ANGLE 4K |
| --- | --- | --- | --- | --- |
| `Images.render` | 4.1 | 11.6 | 12.5 | 44.4 |
| `paint` + `readPixels` into a mapped file | 1.2 | 1.2 | 10.3 | 35.9 |
| of which the read, after the drawing | 0.8 | 0.5 | 9.9 | 35.2 |
| `new Image` + `drawImage`, the upload part | 3.1 | 8.7 | 3.8 | 13.6 |
| `writePixels` + `drawSurface`, the upload part | 0.8 | 0.6 | 0.6 | 2.9 |
| unpremultiply and flip, per pixel / by table | 2.9 / 2.5 | 11.9 / 10.4 | 3.0 / 2.5 | 12.1 / 10.0 |
| premultiply, per pixel / by table | 2.4 / 1.6 | 9.7 / 6.3 | 2.5 / 1.6 | 9.7 / 6.1 |

On the system's OpenGL a frame from one process shows in another in about 2 ms at either size,
against about 7 ms at 1080p and 20 ms at 4K through `Images.render` and a new `Image`. On ANGLE the
receiving side gains as much, and the drawing side was held by ANGLE's `glReadPixels` (10 ms at
1080p, 35 ms at 4K) until section 7.

## 7. The read on ANGLE, and two figures checked (2026-12-12)

The same Mac, the benchmark extended. Median of 25 after 8, milliseconds.

**A pack buffer.** `glReadPixels` into a pack buffer, the buffer mapped, its bytes copied to the
mapped file: the call still returns with the whole picture in the caller's memory, because mapping
waits for the read. The bytes are the direct read's, compared whole at both sizes on both contexts.

| `paint` + read into a mapped file | OpenGL 1080p | OpenGL 4K | ANGLE 1080p | ANGLE 4K |
| --- | --- | --- | --- | --- |
| direct, into the caller's memory | 1.2 | 1.3 | 10.3 | 36.7 |
| through a pack buffer | 0.4 | 1.4 | 0.5 | 1.7 |
| of that: asked and flushed / the device's time / mapped and copied | 0.1 / 0.2 / 0.1 | 0.2 / 0.5 / 0.6 | 0.1 / 0.2 / 0.1 | 0.2 / 0.6 / 0.6 |

So on ANGLE over Metal `GlCanvasSurface.readPixels` goes through a pack buffer the surface keeps
from its first read (four more bytes a pixel, counted in its statistics), and through the API a
painted frame is in the mapped file in 0.5 ms at 1080p and 1.3 ms at 4K. A device that refuses the
buffer or its mapping gets the direct read, from then on. Everywhere else the read stays the
direct one: on the system's OpenGL the two are within a millisecond of each other, and on Linux,
on Windows and on ANGLE over Direct3D 11 the pack buffer is unmeasured. *(Windows was measured on
2026-12-21, below.)*

**`Images.render`** paid the same read. Its framebuffer now has a pack buffer of its own where
the read goes through one, and the conversion to straight alpha, top-down, reads straight out of
the buffer's mapping, with no copy between:

| `Images.render` | OpenGL 1080p | OpenGL 4K | ANGLE 1080p | ANGLE 4K |
| --- | --- | --- | --- | --- |
| empty scene, direct read | 2.5 | 5.8 | 7.6 | 30.7 |
| empty scene, pack buffer | 1.2 | 5.2 | 1.2 | 5.1 |
| translucent scene, direct read | 4.0 | 12.1 | 12.5 | 44.3 |
| translucent scene, pack buffer | 3.0 | 11.3 | 3.0 | 10.8 |
| empty scene, framebuffer not kept, direct read | 3.2 | 7.6 | 8.9 | 34.7 |
| empty scene, framebuffer not kept, pack buffer | 1.6 | 7.1 | 2.0 | 8.1 |

On ANGLE over Metal a picture now costs no more than on the system's OpenGL, a quarter of what
it did or less. A kept framebuffer holds 12 bytes a pixel there instead of 8; one made for a single
picture makes and deletes its buffer with it, and still gains. On the system's OpenGL the pack
buffer was the faster one too at 1080p and level at 4K, on this one Mac; that context stays on
the direct read until more than one machine says otherwise.

**Windows, measured 2026-12-21.** The same benchmark on a Windows 11 ARM64 guest of that Mac, on
the virtual machine's display adapter: its own OpenGL 3.3 (the guest's driver, over Metal) and
ANGLE over Direct3D 11, forced. Median of 25 after 8, milliseconds, the least and the most of the
runs of the benchmark (three on OpenGL, five on ANGLE). No Windows machine with a graphics card of
its own has been measured.

| | OpenGL 1080p | OpenGL 4K | ANGLE 1080p | ANGLE 4K |
| --- | --- | --- | --- | --- |
| `Images.render`, empty scene, direct read | 3.1 to 3.3 | 12.0 to 12.5 | 3.0 to 3.2 | 20.5 to 22.5 |
| `Images.render`, empty scene, pack buffer | 4.4 to 5.3 | 16.4 to 19.6 | 2.4 to 2.6 | 8.3 to 8.4 |
| `paint` + read into a mapped file, direct | 1.2 to 1.6 | 3.8 to 6.0 | 1.1 to 2.8 | 3.8 to 6.8 |
| `paint` + read into a mapped file, pack buffer | 2.8 to 4.0 | 10.1 to 16.0 | 1.1 to 1.8 | 3.9 to 6.0 |

On the guest's own OpenGL the pack buffer is the slower read for both, so that context keeps the
direct one, which is what it had. On ANGLE over Direct3D 11 a picture drawn off screen is read
in two fifths of the time at 4K, every run agreeing, so `Images.render` reads through a pack
buffer there as it does over Metal: through the API an empty picture went from 20 to 21 ms to
8.5 ms at 4K and a translucent one from 24 to 26 ms to 12 ms. A surface was never slower through
the buffer and in some runs a millisecond or so faster, in others not at all; that is not worth
four more bytes a pixel, so `CanvasSurface.readPixels` stays direct there. The rule is two rules
now, one for each reader (`PackBufferRead`), held by `PackBufferReadTest`. Linux is still
unmeasured.

**Does `glFinish` wait?** The 0.4 to 0.7 ms of "`paint`, finished" looked too short. A scene whose
cost is all on the device (200 translucent layers) takes 1.4 ms at 1080p and 5.0 ms at 4K waited
for by `glFinish`, by a fence, or by reading one pixel, the three within 0.1 ms of each other on
the system's OpenGL and within 0.6 ms on ANGLE, and 0.02 ms not waited for. It waits; the usual
scene is that cheap on this machine.

**The 4K read no slower than the 1080p one** on the system's OpenGL (0.5 against 0.8 ms). The
processor alone copies a 4K frame into the mapped file in 0.56 ms and a 1080p one in 0.13 ms, and
a sentinel written first is gone from the first, middle and last pixel after the read: the bytes
arrive, a 4K read costs about one copy, and the 1080p figure is mostly a fixed cost.

## 8. Writing one rectangle (2026-12-16)

A compositor is told where each frame of another process changed, repaints and reads back only
there, and still sent the device the whole picture: 8 MB at 1080p and 33 MB at 4K for the hand of a
clock. `writePixels(source, x, y, width, height)` sends the rectangle alone.

- **`source` is the whole picture, not the rectangle's rows packed.** The frame already lies whole in
  shared memory, and the device takes a rectangle out of it by a row length (`GL_UNPACK_ROW_LENGTH`)
  and an address, with no copy. It is not the mirror of `readPixels` of a rectangle, whose rows are
  packed, and the Javadoc says so; packed rows handed over by mistake are refused as too small,
  unless the buffer they lie in is as large as a picture.
- **The rectangle counts from the top left**, as `readPixels` counts it; the rows stay bottom-up.
- **With no picture it throws** (`IllegalStateException`): a new surface, a new size or a lost
  context has nothing to keep around the rectangle, and a picture transparent but for a rectangle
  would pass for a good one. What else the surface should hold is the caller's to know.
- **It is somebody else's pixels**, as a whole write is: the next `repaint` starts from nothing.

The same Mac, from a mapped file, median of 60 after 20, milliseconds of the call, which returns when
the bytes have been taken:

| | OpenGL 1080p | OpenGL 4K | ANGLE 1080p | ANGLE 4K | software 1080p | software 4K |
| --- | --- | --- | --- | --- | --- | --- |
| whole | 0.8 to 0.9 | 0.5 | 0.5 | 2.0 | 0.11 | 0.46 |
| half by half | 0.25 | 1.0 | 0.14 | 0.5 | 0.08 | 0.27 |
| a square an eighth of the width | 0.04 | 0.12 | 0.03 | 0.07 | 0.01 | 0.04 |
| 64 x 64 | 0.005 | 0.005 | 0.016 | 0.017 | 0.001 | 0.001 |

Those are writes one after another. At an application's pace, one every 33 ms, the same calls on the
system's OpenGL take about three times as long: 2.1 to 3.3 ms for the whole at 1080p and 1.3 to 1.6
at 4K, and 0.05 to 0.14 for a rectangle of 200 x 64. Whether the file was rewritten in between, by
this process or by another, makes no difference; a processor that slows down between frames would
explain it, and was not looked into.

Two things it does not give. On the system's OpenGL a rectangle is not always the cheaper: at 4K the
driver has a faster way for a whole picture, so one from about a seventh of the picture up to half
costs as much as the whole or more (2.2 ms at worst, drawn and finished, against 0.6), and so does
one a few pixels short of it (1.2 ms); at 1080p only that last one does, by 0.15 ms. On ANGLE
the smaller costs less, and one nearly whole the same. And on Apple's software renderer the first draw after any write costs 0.4 ms at 1080p and 1.7 ms at
4K whatever was written, so the call is what gets cheaper there, not that draw. Linux and Windows
are unmeasured.

Tests: `GlCanvasSurfaceTest` (a rectangle at every edge and corner, of one pixel and of the whole,
from a direct buffer and a heap one, byte for byte inside and outside it; what is refused; a draw
queued before the write), on OpenGL, ANGLE and Apple's software renderer; `OffscreenContextTest`
(the same on Apple's software renderer, in the backend's own context).

## 9. What a surface refuses (2026-12-17)

A review set out to break the type, and it gave way where it was used against its own rules without
being told so.

- **Its own painter may not use it.** Resized or painted again from inside its painter it took the new
  size's empty texture for a picture, and the next `repaint` drew only what had changed over nothing;
  disposed there, the rest of the painting landed on the window. Every method that touches the device
  now throws while the painter runs. Drawn into itself it was right on a GPU and wrong in four pixels of
  five on Apple's software renderer, which is what sampling the texture being drawn into allows: it logs
  and draws nothing, as a surface of another context does.
- **A read into a read-only buffer is refused.** The driver was handed its address and wrote through it;
  with a file mapped for reading, the process ended there.
- **A size past the device's limit is refused by `create` and `resize`**, which keep what there was. It
  was accepted, and the paint after it threw.
- **No depth and stencil buffer to be had** leaves the surface as it was before that paint. The refused
  buffer stayed attached: later paints drew nothing and said nothing, and a read gave the read before's
  bytes. Half of a first picture, whose painter threw, is let go of too.
- **A face that lands while a surface inside is painted** has the one outside painted again as well: what
  tells them is how often faces landed, not who waited for them. `Images.render` goes by the same.

Tests: `GlCanvasSurfaceTest`, on OpenGL, ANGLE and Apple's software renderer; the refused buffers by a
profile that answers for the device.
