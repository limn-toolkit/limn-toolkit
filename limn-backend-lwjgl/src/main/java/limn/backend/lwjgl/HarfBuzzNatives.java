package limn.backend.lwjgl;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import limn.backend.Platform;
import limn.io.internal.NativeExtraction;
import org.lwjgl.system.Configuration;
import org.lwjgl.system.Library;

/**
 * On Linux, has LWJGL load its HarfBuzz under a name of its own, so that it and the system's
 * HarfBuzz are two libraries in a process and neither is taken for the other.
 *
 * <p>LWJGL's {@code libharfbuzz.so} says it is {@code libharfbuzz.so.0}, which is what the system's
 * says too, and its rasterizer asks for its HarfBuzz by that name. A process holds one library of a
 * name: whichever is there first answers for both. On a Wayland desktop GLFW loads the library that
 * draws a window's frame, which on GNOME brings GTK, Pango and the system's HarfBuzz with it. So:
 *
 * <ul>
 *   <li><b>a window first</b>, as an application does: the rasterizer is given the system's
 *       HarfBuzz, an older one on every distribution measured (8.3.0 on Ubuntu 24.04), and does not
 *       load ({@code undefined symbol: hb_free}). A variable face is then drawn at its default
 *       instance, whatever weight was asked for;</li>
 *   <li><b>text first</b>: Pango is given LWJGL's HarfBuzz, which is built without FreeType, and
 *       the frame's plugin does not load ({@code undefined symbol: hb_ft_face_create}). The window
 *       has no frame.</li>
 * </ul>
 *
 * <p>Neither order is right, so the name is what changes. The two libraries are extracted here as
 * every native payload of the toolkit is ({@link NativeExtraction}), with the one string
 * {@value #SHARED_NAME} written over by {@value #OWN_NAME}, of the same length, where the shaper
 * names itself and where the rasterizer names the shaper; LWJGL is then told to load those two
 * files. Nothing else in them is touched. LWJGL would write its own copy back over a file it
 * extracted and found changed, which is why they lie in a directory of their own and not in its.
 *
 * <p>Left alone, as {@link LwjglNatives} leaves them: an application that told LWJGL which HarfBuzz
 * to load, and one whose natives do not come in jars. Other systems have no such collision: a
 * library there is found by where it lies.
 */
final class HarfBuzzNatives {

    /** What LWJGL's HarfBuzz and the system's both call themselves. */
    static final String SHARED_NAME = "libharfbuzz.so.0";

    /** What LWJGL's is called here instead; as long as {@link #SHARED_NAME}, so it fits where that stood. */
    static final String OWN_NAME = "liblimnhbuz.so.0";

    /** The rasterizer's file, which keeps its name: nothing on a system is called that. */
    static final String RASTER = "libharfbuzz-raster.so";

    private static final System.Logger LOG = System.getLogger(HarfBuzzNatives.class.getName());
    private static final NativeExtraction EXTRACTION =
            new NativeExtraction("limn-harfbuzz", LwjglNatives.CACHE_PROPERTY);

    private static boolean prepared;

    private HarfBuzzNatives() {
    }

    /**
     * Once in a process, and before LWJGL's HarfBuzz is first used: every class here that calls it
     * asks for this as it is loaded. Where the copies cannot be made LWJGL loads its own as it
     * always did, and a line in the log says so.
     */
    static synchronized void prepare() {
        if (prepared) {
            return;
        }
        prepared = true;
        Platform platform = Platform.current();
        if (platform.os() != Platform.Os.LINUX
                || Configuration.HARFBUZZ_LIBRARY_NAME.get() != null
                || Configuration.HARFBUZZ_RASTER_LIBRARY_NAME.get() != null) {
            return;
        }
        ClassLoader loader = Library.class.getClassLoader();
        try {
            Path directory = extract(loader, platform.arch());
            if (directory != null) {
                Configuration.HARFBUZZ_LIBRARY_NAME.set(directory.resolve(OWN_NAME).toString());
                Configuration.HARFBUZZ_RASTER_LIBRARY_NAME.set(directory.resolve(RASTER).toString());
            }
        } catch (IOException | UncheckedIOException unavailable) {
            LOG.log(System.Logger.Level.WARNING, "LWJGL's HarfBuzz is loaded under the name the system's has: where"
                    + " the system's is loaded too, a variable font is drawn at its default instance or a window"
                    + " has no frame", unavailable);
        }
    }

    /**
     * Extracts the two libraries under their own name, or finds them extracted already.
     *
     * @param loader what LWJGL's natives are read through
     * @param arch   the processor, as {@link Platform#arch} names it
     * @return the directory holding {@value #OWN_NAME} and {@value #RASTER}, or {@code null} where
     *         {@code loader} has no such libraries in a jar
     * @throws IOException          when they cannot be written anywhere
     * @throws UncheckedIOException when one of them does not carry the name once, which is a build
     *                              of LWJGL this was not written for
     */
    static Path extract(ClassLoader loader, String arch) throws IOException {
        Map<String, String> libraries = libraries(arch, loader);
        if (libraries.isEmpty()) {
            return null;
        }
        return EXTRACTION.extract(renaming(loader), libraries,
                LwjglNatives.identity(loader, libraries) + "\nas " + OWN_NAME);
    }

    /**
     * The shaper and the rasterizer of LWJGL's HarfBuzz for Linux on {@code arch}: the file each is
     * written as, to its resource. Empty unless {@code loader} has both in a jar, for the reason
     * {@link LwjglNatives#libraries} gives.
     */
    static Map<String, String> libraries(String arch, ClassLoader loader) {
        Map<String, String> found = new LinkedHashMap<>();
        String folder = switch (arch) {
            case "x86_64" -> "linux/x64/org/lwjgl/harfbuzz/";
            case "aarch64" -> "linux/arm64/org/lwjgl/harfbuzz/";
            default -> null;
        };
        if (folder == null) {
            return found;
        }
        String[][] files = {{OWN_NAME, "libharfbuzz.so"}, {RASTER, RASTER}};
        for (String[] file : files) {
            URL url = loader.getResource(folder + file[1]);
            if (url == null || "file".equals(url.getProtocol())) {
                return new LinkedHashMap<>();
            }
            found.put(file[0], folder + file[1]);
        }
        return found;
    }

    /**
     * A view of {@code loader} whose libraries read as they are to be written: with the name
     * changed. Their lengths, which are what says an extraction is whole, are the ones in the jar.
     */
    private static ClassLoader renaming(ClassLoader loader) {
        return new ClassLoader(loader) {
            @Override
            public InputStream getResourceAsStream(String name) {
                // Asked of the loader itself and not of this view's superclass, which would open
                // the resource's address on its own: a loader that keeps count of what it opened,
                // as one over jars does, then lets go of the jar when it is closed.
                InputStream in = loader.getResourceAsStream(name);
                if (in == null) {
                    return null;
                }
                try (in) {
                    byte[] library = renamed(in.readAllBytes());
                    if (library == null) {
                        throw new IOException(name + " does not name " + SHARED_NAME + " exactly once");
                    }
                    return new ByteArrayInputStream(library);
                } catch (IOException unreadable) {
                    throw new UncheckedIOException(unreadable);
                }
            }
        };
    }

    /**
     * Writes {@value #OWN_NAME} over the one place {@code library} holds {@value #SHARED_NAME} as a
     * whole string, ended as a C string is.
     *
     * @param library a shared library's bytes, which are changed
     * @return {@code library}, or {@code null} and nothing changed when the name is not there
     *         exactly once: an ELF file names itself once and each library it needs once
     */
    static byte[] renamed(byte[] library) {
        byte[] shared = (SHARED_NAME + '\0').getBytes(StandardCharsets.US_ASCII);
        int at = indexOf(library, shared, 0);
        if (at < 0 || indexOf(library, shared, at + 1) >= 0) {
            return null;
        }
        byte[] own = OWN_NAME.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(own, 0, library, at, own.length);
        return library;
    }

    private static int indexOf(byte[] in, byte[] what, int from) {
        search:
        for (int at = from; at <= in.length - what.length; at++) {
            for (int i = 0; i < what.length; i++) {
                if (in[at + i] != what[i]) {
                    continue search;
                }
            }
            return at;
        }
        return -1;
    }
}
