package limn.backend.lwjgl;

import limn.graphics.BlendMode;
import limn.graphics.Canvas;
import limn.graphics.CanvasSurface;
import limn.graphics.CanvasSurfaces;
import limn.graphics.Color;
import limn.graphics.Gradient;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.function.Consumer;

/**
 * A program, not a test: the drawing side of a frame handed from one process to another, as an
 * application process hands its frames to a compositor. It starts the backend as a server would,
 * opens no window, makes a {@link CanvasSurface} outside every frame (the backend's own context),
 * and paints into it and reads it straight into a file mapped by both processes.
 *
 * <p>The file is {@link #HEADER} bytes of counters, then {@link #SLOTS} frames. Frame {@code k},
 * counted from 1, goes into slot {@code k % SLOTS}; the counter {@link #PUBLISHED} says which was
 * written last and {@link #TAKEN} which the other side has finished with, so a slot is written
 * only once the other side has let go of it. That handshake is the application's, not the
 * toolkit's: what the toolkit answers for is that {@link CanvasSurface#readPixels} returns only
 * with the whole frame in the file.
 *
 * <p>Arguments: the file, then {@code scene} (one frame: {@link #SCENE}) or {@code frames}
 * (as many frames as the fourth argument says, each one colour all over, a different one each:
 * {@link #colour}), then the size as {@code WIDTHxHEIGHT}, then the count. Prints {@code OK}.
 */
public final class CanvasSurfaceProducer {

    static final int HEADER = 64;
    static final int SLOTS = 2;
    static final int PUBLISHED = 0;
    static final int TAKEN = 4;
    static final VarHandle INT = MethodHandles.byteBufferViewVarHandle(int[].class, ByteOrder.nativeOrder());

    /** A scene with every kind of pixel: opaque, clear, and translucent over translucent. */
    static Consumer<Canvas> scene(int w, int h) {
        return c -> {
            c.fillRect(0, 0, w, h, Color.rgba(0x3366CC, 0.5f));
            c.fillCircle(w * 0.3f, h * 0.5f, h * 0.3f, Color.rgb(0xCC2020));
            c.fillCircle(w * 0.7f, h * 0.5f, h * 0.3f, Color.rgba(0xFF8019, 0.6f));
            c.fillRect(4, 4, w - 8, 6, Gradient.linear(4, 0, w - 4, 0, Color.rgba(0x00FF00, 0.2f), Color.rgb(0x0000FF)));
            c.drawText("Limn", 6, h - 8, limn.graphics.Font.of(14), Color.BLACK);
            c.setBlendMode(BlendMode.DESTINATION_OUT);
            c.fillCircle(w * 0.5f, h * 0.8f, h * 0.1f, Color.BLACK);
        };
    }

    /** Frame {@code k}'s colour: opaque, and different in every channel from frame {@code k - 1}'s. */
    static int colour(int k) {
        return ((k * 53) & 0xFF) << 16 | ((k * 97 + 40) & 0xFF) << 8 | ((k * 151 + 80) & 0xFF);
    }

    static MappedByteBuffer map(Path file, int width, int height) throws java.io.IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE,
                StandardOpenOption.CREATE)) {
            return channel.map(FileChannel.MapMode.READ_WRITE, 0, HEADER + (long) SLOTS * width * height * 4);
        }
    }

    static ByteBuffer slot(MappedByteBuffer file, int k, int width, int height) {
        int bytes = width * height * 4;
        return file.slice(HEADER + (k % SLOTS) * bytes, bytes);
    }

    private CanvasSurfaceProducer() {
    }

    public static void main(String[] args) throws Exception {
        Path path = Path.of(args[0]);
        boolean scene = args[1].equals("scene");
        String[] size = args[2].split("x");
        int width = Integer.parseInt(size[0]);
        int height = Integer.parseInt(size[1]);
        int count = scene ? 1 : Integer.parseInt(args[3]);
        MappedByteBuffer file = map(path, width, height);
        LwjglBackend backend = new LwjglBackend("Canvas surface producer");
        try {
            CanvasSurface surface;
            try {
                surface = CanvasSurfaces.create(width, height);
            } catch (IllegalStateException none) {
                System.out.println("no picture can be drawn off screen: " + none.getMessage());
                return;
            }
            long deadline = System.nanoTime() + 60_000_000_000L;
            for (int k = 1; k <= count; k++) {
                while ((int) INT.getAcquire(file, TAKEN) < k - SLOTS) {
                    if (System.nanoTime() > deadline) {
                        throw new IllegalStateException("the other side never took frame " + (k - SLOTS));
                    }
                    Thread.onSpinWait();
                }
                int rgb = colour(k);
                surface.paint(1, scene ? scene(width, height) : c -> c.fillRect(0, 0, width, height, Color.rgb(rgb)));
                surface.readPixels(slot(file, k, width, height));
                INT.setRelease(file, PUBLISHED, k);
            }
            surface.dispose();
            System.out.println("OK " + count + " frames");
        } finally {
            backend.close();
        }
    }
}
