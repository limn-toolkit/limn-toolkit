# ADR 086: A backend without a display draws with the same canvas

- **Status:** **Accepted**, 2026-11-03, at the owner's word ("Também sem tela"), after the measure of
  section 1; built the same day on the branch of ADR 085.
- **Date:** 2026-11-03
- **Scope:** where `Images.render` and the pictures a printed page needs are drawn when no window of
  the application's can draw them, and whether the backend starts on a machine with no display.
- **New public API:** `Backend.canOpenWindows()` (a default: true); the system property
  `limn.backend.headless` (`auto`, the default; `true`; `false`), named by
  `LwjglBackend.HEADLESS_PROPERTY`.
- **Changed behaviour:** a machine with no display used to stop the backend at its start
  ("glfwInit() failed"); it now starts without one, opens no window and no tray, and draws.
  `-Dlimn.backend.headless=false` keeps the old failure.
- **Relates to:** [ADR 085](085-the-canvas-is-the-toolkits-whole-2d-api-measured-against-the-platforms-own.md)
  (question 4, and section 4.8's "canvas over an image on any thread"; `Images.render` of its section
  15); [ADR 003](003-gles-angle.md) (ANGLE, the fallback this uses); [ADR 082](082-a-lost-graphics-context-is-rebuilt-in-the-same-windows.md)
  (the contexts the toolkit owns).

---

## 0. The question

After ADR 085, `Images.render` drew with the context of a window of the application's, so it failed
with none open, and a machine with no display (a server, a container, a CI job, a Windows service)
could not start the backend at all. ADR 085 had set the gap down as "a canvas over an image on any
thread, without a window", which "needs a CPU rasterizer", a second engine whose edges would differ
from the screen's. The owner asked whether that was so: would an invisible window not do, and are
the software fallbacks the toolkit already uses (ANGLE, the system's software OpenGL) not rendering
on the processor already?

They are. A software OpenGL (Apple's software renderer, Mesa's llvmpipe, Direct3D's WARP under
ANGLE) runs the same canvas program as a GPU: the same shaders, the same coverage, the same pixels
but for the rounding a different rasterizer may give an edge. The question was never how to rasterize
without a GPU; it was how to get a context without a window, and, apart from it, how to draw off the
UI thread. A second rasterizer is not needed for the first, and this record does not propose one.

## 1. What was measured

A throwaway probe asked each system for a context with no window shown, four ways: a hidden window of
the windowing library; its null platform, which needs no display, with an EGL context; the same with
OSMesa; and ANGLE's EGL with a one-pixel pbuffer and no window.

| Where | Hidden window | With no window at all |
| --- | --- | --- |
| macOS, the user's session | GPU (Apple M5 Max, OpenGL 4.1 on Metal) | a CGL context, no window (the device tests already use it); EGL and OSMesa are not installed |
| Fedora, its desktop | GPU (virgl) | the null platform and EGL: GPU (virgl) |
| Fedora, no `DISPLAY` nor `WAYLAND_DISPLAY` | the windowing library does not start: "Failed to detect any supported platform" | the null platform and EGL: the GPU (virgl, through the render node `/dev/dri/renderD128`); with `LIBGL_ALWAYS_SOFTWARE=1`, llvmpipe, OpenGL 4.6 core |
| Windows, the user's session | GPU (Parallels' driver) | — |
| Windows, session 0 (a service's, or SSH's) | the windowing library starts and its events run; making the window's OpenGL context ends the process (an access violation in `ntdll`) | ANGLE's pbuffer: OpenGL ES 3.0 on Direct3D 11, on the GPU |

OSMesa is installed on none of them. Not measured: macOS with no user session at all.

## 2. Decision

- **No second rasterizer.** A picture with no window is drawn by the same `GlCanvas`, through a
  context the backend owns, on the same profile as the windows.
- **The backend's own context** (`OffscreenContext`), made on the first picture no window can draw
  and kept until the backend stops, with a canvas of its own:
  - macOS: CGL, accelerated, else Apple's software renderer by its id, and that one alone under
    `limn.backend.macSoftwareGl` (from 2026-12-16), which until then only the windows followed;
  - Linux: a hidden window of the windowing library, which with no display runs on its null platform
    and asks EGL for an OpenGL 3.3 core context (and asks EGL with a display too, from 2026-12-26:
    the amendment of that day);
  - Windows: a hidden window's OpenGL context where the process draws with the system's OpenGL;
    ANGLE's context on a pbuffer where it draws with ANGLE, and where it has no display. If a window
    moves the process onto ANGLE after the context was made, the context is forgotten and made again
    on ANGLE.
  A picture is still drawn first in the frame's own context inside a frame, then in an open window's;
  the backend's context comes last.
- **A backend without a display.** `limn.backend.headless`: `true` starts so anywhere; `false` never
  (a machine with no display fails to start, as before); `auto`, the default, starts so on Linux with
  neither `DISPLAY` nor `WAYLAND_DISPLAY`, in Windows' session 0 (read through
  `ProcessIdToSessionId`), and on any machine where the windowing library finds no display to start
  on. Such a backend runs the windowing library's null platform (its own on Windows, whose events run
  in session 0), skips the system's menu bar on macOS, answers `canOpenWindows()` false, refuses a
  window with an `IllegalStateException` that says why and how to change it, answers no tray
  (`TrayPeer.NONE`), and draws pictures and documents. Its event loop runs with no window when told to
  (`LoopLifetime.UNTIL_QUIT`), as a tray application's does.
- **Not now: drawing off the UI thread.** A context can be made current on another thread, but the
  canvas reads the font store, the shaper and the glyph atlas, which are the UI thread's. A picture is
  drawn on the UI thread, and a document's bytes are written on a worker as before.

## 3. As built

`OffscreenContext`, `WindowsSession`, `EglContext.onAnglePbuffer`, `AngleFallback.takeWithoutWindows`;
`LwjglBackend` decides, starts, refuses and draws as section 2 says; `Backend.canOpenWindows()`.

**Verified** with `HeadlessDrawing`, a program that starts the backend, opens no window, draws an
image with `Images.render` (a disc, an eraser's hole in it) and writes a document whose layer an
eraser crosses (a Porter-Duff layer, which the PDF holds as a picture the backend drew), then checks
the pixels and the file:

| Where | Mode | Context it drew with | Result |
| --- | --- | --- | --- |
| this Mac | forced without a display | CGL, Apple M5 Max | OK |
| this Mac | with its display, no window | CGL, Apple M5 Max | OK |
| Fedora | no display (auto) | virgl, Mesa 26.2.4 | OK |
| Fedora | no display, software only | llvmpipe | OK |
| Fedora | its desktop, no window | virgl | OK |
| Windows 11 | session 0 over SSH (auto) | ANGLE on Direct3D 11 | OK |
| Windows 11 | the user's session, no window | Parallels' driver, OpenGL 4.1 | OK |

`HeadlessBackendTest` runs the program in a JVM of its own both ways on the build machine, and holds
which machines start without a display by themselves.

**A lost device** (ADR 082). The backend's context is lost with the windows' at a virtual machine's
resume, and on Windows the windows' contexts are made again with the system's OpenGL unloaded from the
process, which a context left holding it would keep loaded. So the loss watch lets the backend's
context go at every sign that the machine was away, windows open or none, and before every rebuild;
the context is made again on the next picture, and ANGLE's display with it where no window holds it.
`OffscreenAcrossRebuild`, a program run on Windows 11 in the user's session with
`-Dlimn.backend.rebuildContextAfter=1`, draws a picture with no window open, opens a window, has every
context made again by the path a loss takes, and draws a second picture after the window closes: the
windows' contexts were made again on the first attempt, `opengl32.dll` unloaded, and both pictures
were right.

**A consumer of it.** A throwaway program outside this repository, an HTTP server that answers a
name with a PNG avatar, resolved the toolkit from a file repository published from this branch as any
application would, and ran in a Linux container with no display and no GPU: a Java 17 runtime on
Ubuntu 22.04 (glibc 2.35), on arm64, with only EGL and Mesa's drivers added to the image. The
backend started without a display by itself and drew with llvmpipe (OpenGL 4.5 core). The main
thread made the backend and ran its loop, `UNTIL_QUIT`; the server's threads handed each picture to
it through `Ui.executor()` and encoded the PNG themselves. Under 800 requests sixteen at a time, on
two processors, every answer was a PNG, about 80 a second, the slowest in 0.3 s; a stop by
`SIGTERM` ended the loop and closed the backend. It found three defects, all fixed:

- The first picture in a script the default face lacks (Arabic, Hebrew, Devanagari, CJK) was drawn
  in boxes: the faces for it start loading in the background on the first glyph missed, and land on
  the UI thread, which a picture drawn there does not give back before it returns. A window heals
  such boxes at its next frame; a picture kept them, and a server caches it. The backend now waits
  for the worker's parse, folds the faces in, and draws the picture again, once a backend's life.
  A printed document already waited for them.
- Every picture that took longer than a frame's budget logged a warning advising to move the work
  to a worker, which drawing cannot be; a backend without a display has no frame to hold back, and
  reports no task as slow.
- A run of it that returned from `main` instead of being stopped died with a segmentation fault
  after the backend closed: `glfwTerminate` unloads the system's EGL library, and a destructor the
  library had left with the UI thread ran, into unmapped code, when that thread ended. Releasing the
  thread's EGL state first did not help; keeping the library loaded did, each time, so the backend
  keeps it (`RTLD_NODELETE`) to the process's end. `System.exit`, which the test's own child used,
  ends the process before that thread and hid it; the child now returns from `main`.

## Amendment (2026-12-16): a picture at its own size, and where a processor's time goes

**A picture drawn one texel to a pixel was not exact on Apple's software renderer.** It interpolates
the texture coordinate across a triangle with an error that grows with the quad, and linear sampling
blends that much of the neighbour in. Noise of 0 and 255 drawn 1:1 was up to 1 level off at
1280 x 720, 16 at 1920 x 1080 and 52 at 3840 x 2160, and exact on OpenGL over Metal and on ANGLE. The
canvas shader now works the coordinate out from the fragment's own pixel for a quad on the pixel grid,
and the three are exact at every size tried. A quad off the grid keeps the interpolated coordinate, and so do a mirrored
one and a shape filled with an `ImagePaint`. A layer's picture is sampled by the nearest texel and had
the fault only far past any screen: one of 7380 x 4120 takes some texels from the one beside.

**The first drawing with a program may round differently there.** A screen of text drawn nine times
was the same every time but the first, where 3 bytes of 8 294 400 were one level away, whether
it went into a picture or a surface. With the program let go after a second idle and compiled again,
the same 3 bytes came back for one drawing. Nothing is done about it: a comparison on that renderer
allows a level, or draws once before it compares.

**Shadows are most of what a screen of glass costs a processor.** 24 translucent tiles with shadows
(blur 44, 60 for the one chosen) over three wide radial gradients, 1920 x 1080 at scale 1.5, the
choice moving to the next tile; medians of 11 on an M5 Max, in milliseconds, read back included:

| Apple's software renderer | Whole | Repainted |
| --- | --- | --- |
| As it is | 719 | 214 |
| Background kept in a `CanvasSurface` | 638 | 183 |
| Shadows kept in two `CanvasSurface`s | 464 | 143 |
| Both kept | 383 | 117 |
| No shadows | 230 | 70 |

The shader evaluates an error function at every pixel of the shadow's quad, the ones inside the shape
included. Kept as pictures the shadows were 3 levels from the drawn ones at most. On the GPU every row
is 1 to 3 ms. The toolkit keeping shadows by itself where a processor draws is not built.

**It also loses triangles that reach past what is drawn.** A scissor, or the edge of the target, cuts
them wrong for some rectangles, the same ones at every try: one of a quad's two halves is missing along
the rectangle's diagonal, or both are. It shows as what was there before, in a frame drawn in part over
the last one and in a layer, whose picture is the size of its part. It happens with two triangles and a
plain colour in OpenGL alone, with no Limn in the process (Apple Software Renderer 4.1 APPLE-24.0.2,
macOS 27, M5 Max), and no order of the vertices avoids it. Random triangles and rectangles, counted
where more than an edge's pixels were wrong:

| How they are cut | Under a scissor, of 20 000 | In a target the size of the rectangle, of 4 001 | Gaps between pieces that touch, of 6 000 |
| --- | --- | --- | --- |
| By the renderer | 638 | 236 | 6 |
| By four clip planes | 0 | 0 | 21 |
| On the processor, before they are sent | 0 | 0 | 0 |

A viewport in the scissor's place lost none inside a larger target and as many as before in one its own
size, so it does not serve a layer. The clip planes lost none either, and left out a pixel where two
pieces of a shape meet. So the canvas cuts its triangles itself there (`TriangleCut`), each shared edge
at the same points for both its triangles; on any other renderer it sends what it always did. Of 400
parts of a frame drawn again and compared with the whole, a layer went from 37 wrong to none and a
rounded rectangle from 400 wrong by up to 3 levels to none, in the same time. A circle's edge is still up
to 5 levels from the whole frame's in about one part in five, as it was before.

**3D lost more, since a mesh reaches past its view as a matter of course.** 300 views there against the
same ones on the GPU, 50 of each kind, counted where more than a two-hundredth of the picture was
missing inside a surface:

| View | As the renderer cuts | Cut first |
| --- | --- | --- |
| A floor of 200 x 200 from above | 41 | 0 |
| The same toward the horizon | 40 | 0 |
| A room from inside | 35 | 0 |
| A sphere past every edge | 3 | 0 |
| Twelve objects, a wall and their shadows | 35 | 0 |

The 3D context now cuts a mesh whose box is not inside the view (`MeshCutter`), and inside the light's
for the shadow map: in the mesh's own space, at every draw, sending the vertices used and no others. The
shader works the new corners' positions out again, and one that rounded to a millionth past the edge lost
its triangle as before, so the cut is made inside the edge by what the sum can round. With that none was
lost in 4 000 views with floors of 200 to 20 000, and the most missing inside a surface was 2 pixels. A
thousand units from the origin, with the eye almost touching an object, the cut shows as up to two
pixels missing at the picture's edge.

Not covered: a mesh with a `Material.Raw`, whose own vertex shader may put a vertex anywhere, so nothing
outside it can tell which triangles are in the view. Lines were never lost.

## Amendment (2026-12-26): on Linux the context comes from EGL with a display too

**On X11 the backend's own context could not live beside a window's.** Since ADR 082 a Linux window's
context is the backend's, made through EGL and made current by EGL's own call, which the windowing
library does not know of. The hidden window of this decision still took the library's own choice,
which on X11 is GLX, and a thread holds a context of one kind at a time. Measured on the Ubuntu 24.04
guest (X11, Mesa 25.2.8) on the day, in a process of its own for each order:

- a window open, shown or hidden, and then the first canvas surface made outside a frame: the hidden
  window's GLX context is refused the thread, and Xlib ends the process (`BadAccess` on
  `X_GLXMakeCurrent`);
- a canvas surface first and then a window: no error, and three seconds later the thread still had the
  hidden window's GLX context current and no EGL one. The window's own was refused each frame, which
  nothing reported, and what it drew went to the hidden window's context.

A picture off screen asked for with a window open is drawn in that window's context and never met
this; a canvas surface made outside a frame always lives in the backend's own, and met it at once.

**The hidden window now asks EGL for its context wherever the backend makes one on Linux**, on X11
as on the null platform; on Wayland the library's own choice was EGL already, so nothing changes
there. Two EGL contexts take the thread from one another whoever made them current. GLX stays as what
is left where EGL gives no such window, which is where a window falls back to GLX too, and EGL lets
go of the thread before it is tried, so that the refusal that ended the process cannot come back by
that road.

Checked the same day. `OffscreenBesideWindowsTest` runs both orders in a process of its own and
failed both on the Ubuntu guest before the change, the first with the X error and the second with the
window's context not current; after it, it passes there and on the Fedora 42 guest (Wayland), with the
rest of the backend's tests, and on macOS. The probe of both orders, with the window shown and hidden,
ends cleanly on both guests, the window's EGL context current on the thread three seconds in. Not
tried: an X11 server without EGL, where GLX is what is left.

Not done: a window's make-current that EGL refuses is still not reported. With both contexts EGL's it
has no cause left that is known, and a log line there is a change of its own.

