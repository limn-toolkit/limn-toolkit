package limn.backend.lwjgl;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;
import limn.backend.Platform;
import limn.io.internal.NativeExtraction;
import org.lwjgl.Version;
import org.lwjgl.system.Configuration;
import org.lwjgl.system.Library;

/**
 * Puts LWJGL's native libraries where every process of this user can load them at once, and loads
 * the first one.
 *
 * <p>Left to itself LWJGL copies each library out of its jar the first time it is used, straight to
 * the path it then loads it from, and takes its lock on the file only after writing it. Two
 * processes starting together on a machine that has none of them yet (an application's first start,
 * or the first after the temporary directory was cleaned) so delete and rewrite each other's: one
 * loads a file half written, or finds none, and does not start. Four started together failed about
 * one time in six, in any of the libraries.
 *
 * <p>So the libraries are extracted here first, whole and renamed into place as every native payload
 * of the toolkit is ({@link NativeExtraction}), and LWJGL is pointed at that directory. It finds each
 * file there with the checksum it expects, and writes none. What is left is the test of its own that
 * it can write there, a file every process makes and deletes under one name when it loads its first
 * library: that load happens here too, one process at a time.
 *
 * <p>An application that tells LWJGL where to extract to keeps what it chose, and one whose natives do
 * not come in jars (a library path, files unpacked beside the application) is left alone.
 */
final class LwjglNatives {

    /** Where to extract to, and nowhere else: {@link NativeExtraction} picks a place otherwise. */
    static final String CACHE_PROPERTY = "limn.lwjgl.cache";

    private static final System.Logger LOG = System.getLogger(LwjglNatives.class.getName());
    private static final NativeExtraction EXTRACTION = new NativeExtraction("limn-lwjgl", CACHE_PROPERTY);
    /**
     * Past what loading one library takes, several times over. A process stopped while it holds the
     * lock is not waited out: this is the start of an application, on its first thread, and going
     * ahead risks at worst LWJGL's own extraction.
     */
    private static final long LOCK_WAIT_NANOS = 1_000_000_000L;

    private static boolean prepared;

    private LwjglNatives() {
    }

    /**
     * Extracts the libraries and loads LWJGL's own, once in a process and before anything else of
     * LWJGL is used. What cannot be extracted is left to LWJGL, as if this had not been called.
     *
     * @throws UnsatisfiedLinkError when LWJGL's own library does not load
     */
    static synchronized void prepare() {
        if (prepared) {
            return;
        }
        prepared = true;
        if (Configuration.SHARED_LIBRARY_EXTRACT_PATH.get() == null
                && Configuration.SHARED_LIBRARY_EXTRACT_DIRECTORY.get() == null) {
            ClassLoader loader = Library.class.getClassLoader();
            Map<String, String> libraries = libraries(Platform.current(), loader);
            if (!libraries.isEmpty()) {
                try {
                    Path directory = EXTRACTION.extract(loader, libraries, identity(loader, libraries));
                    Configuration.SHARED_LIBRARY_EXTRACT_PATH.set(directory.toString());
                    loadAlone(directory.resolveSibling("loading.lock"));
                } catch (IOException unavailable) {
                    LOG.log(System.Logger.Level.WARNING, "LWJGL extracts its native libraries itself, and processes"
                            + " that start together may fail to load them: set " + CACHE_PROPERTY
                            + " to a directory that can be written to", unavailable);
                }
            }
        }
        Library.initialize();
    }

    /**
     * What names the set without the four megabytes of it being read at every start: the checksum each
     * library has in its jar's index, since an application may sign the libraries again where they lie
     * and leave the checksum LWJGL ships beside each as it was; and that one, for a build whose
     * libraries lie in no jar. LWJGL still compares each file with its own before loading it.
     */
    static String identity(ClassLoader loader, Map<String, String> libraries) throws IOException {
        StringBuilder all = new StringBuilder(Version.getVersion());
        for (Map.Entry<String, String> library : libraries.entrySet()) {
            all.append('\n').append(library.getKey()).append(' ');
            try (InputStream in = loader.getResourceAsStream("META-INF/" + library.getValue() + ".sha1")) {
                all.append(in == null ? "unnamed" : new String(in.readAllBytes(), StandardCharsets.US_ASCII).trim());
            }
            URL url = loader.getResource(library.getValue());
            if (url != null && url.openConnection() instanceof JarURLConnection jar) {
                all.append(' ').append(jar.getJarEntry().getCrc());
            }
        }
        return all.toString();
    }

    /** Loads LWJGL's own library while no other process does, or beside it where {@code file} cannot be locked. */
    private static void loadAlone(Path file) {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock held = NativeExtraction.lock(channel, LOCK_WAIT_NANOS)) {
            if (held == null) {
                LOG.log(System.Logger.Level.INFO, "{0} is held by another process, or cannot be locked; loading beside"
                        + " any other", file);
            }
            Library.initialize();
        } catch (IOException unlockable) {
            LOG.log(System.Logger.Level.DEBUG, "cannot lock " + file + "; loading beside any other process", unlockable);
        }
    }

    /**
     * The libraries of this backend's LWJGL modules on {@code platform}, file name to resource, LWJGL's
     * own first: those {@code loader} has, so a build that leaves one out extracts the others. Empty
     * where LWJGL would extract none: its own is not on the class path, or lies there as a file, which
     * LWJGL loads where it is.
     */
    static Map<String, String> libraries(Platform platform, ClassLoader loader) {
        String os = switch (platform.os()) {
            case MACOS -> "macos";
            case WINDOWS -> "windows";
            case LINUX -> "linux";
            case OTHER -> null;
        };
        String arch = switch (platform.arch()) {
            case "x86_64" -> "x64";
            case "aarch64" -> "arm64";
            default -> null;
        };
        Map<String, String> found = new LinkedHashMap<>();
        if (os == null || arch == null) {
            return found;
        }
        boolean windows = platform.os() == Platform.Os.WINDOWS;
        String[][] modules = {{"", "lwjgl"}, {"glfw/", "glfw"}, {"opengl/", "lwjgl_opengl"},
            {"opengles/", "lwjgl_opengles"}, {"stb/", "lwjgl_stb"}, {"harfbuzz/", "harfbuzz"},
            {"openal/", windows ? "OpenAL" : "openal"}, {"tinyfd/", "lwjgl_tinyfd"}};
        for (String[] module : modules) {
            String file = windows ? module[1] + ".dll"
                    : "lib" + module[1] + (platform.os() == Platform.Os.MACOS ? ".dylib" : ".so");
            String resource = os + "/" + arch + "/org/lwjgl/" + module[0] + file;
            URL url = loader.getResource(resource);
            if (url != null && !"file".equals(url.getProtocol())) {
                found.put(file, resource);
            } else if (found.isEmpty()) {
                return found;
            }
        }
        return found;
    }
}
