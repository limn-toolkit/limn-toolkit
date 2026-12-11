# ADR 089: A picture kept on the device is a canvas surface

- **Status:** **Accepted**, 2026-12-11, at the owner's word, after a first proposal (pictures shared
  between processes with no copy: IOSurface, dmabuf, D3D11 handles, and video decoded into them) was
  set aside as too large for what it bought; built the same day.
- **Date:** 2026-12-11
- **Scope:** a picture the canvas draws into and composites without a round trip through an
  `Image`, its bytes in and out without a conversion, and the two conversions an `Image` still pays.
- **New public API:** `limn.graphics.CanvasSurface` (a `GpuSurface`: `paint`, `readPixels`,
  `writePixels`, `byteSize`, `hasPicture`, `resize`, `dispose`); `limn.graphics.CanvasSurfaces`
  (`create`, `isAvailable`, and the backend's `Provider`); `BackendServices` gains the optional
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

- No memory shared between processes and no video decoded into a shared texture; the first
  proposal stays on record in the project's notes, set aside.
- No asynchronous readback (a pixel pack buffer): on ANGLE over Metal `glReadPixels` is the costly
  stage, and is the next to measure.

## 4. Tests

`GlCanvasSurfaceTest` (a real context: the painted bytes against `Images.render`'s, written bytes
drawn against `drawImage`, a paint inside a frame, sizes, a lost context, the context rules),
`CanvasSurfaceHandoffTest` (a second JVM paints and reads into a mapped file; this one writes and
draws: the picture against the image's, and 300 frames each whole), `PixelConversionTest` (every
alpha and channel against the arithmetic replaced), and `GlOffscreenTest`'s keep rule.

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
receiving side gains as much, and the drawing side is held by ANGLE's `glReadPixels` (10 ms at
1080p, 35 ms at 4K), the stage section 3 leaves for later.
