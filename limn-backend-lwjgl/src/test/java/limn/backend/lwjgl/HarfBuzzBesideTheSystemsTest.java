package limn.backend.lwjgl;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import limn.backend.Platform;
import limn.testfixtures.ChildOutput;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * On Linux, LWJGL's HarfBuzz and the system's are in one process together, in either order, and
 * each is used by what came with it.
 *
 * <p>In a process of its own each time, because the order libraries enter a process in is the whole
 * question and a process has one. The system's own libraries are loaded here by their paths, which
 * is what a Wayland desktop does to an application through the library that draws its window's
 * frame; so this says the same on a desktop that would not have loaded them, and under no desktop.
 */
class HarfBuzzBesideTheSystemsTest {

    @TempDir
    Path directory;

    /**
     * An application's order: its window first, and with it the system's HarfBuzz. The rasterizer,
     * which asks for a HarfBuzz by name, was given that one and did not load.
     */
    @Test
    void withTheSystemsLoadedFirstTheRasterizerLoadsAndDrawsWithItsOwn() throws Exception {
        Path systems = systemLibrary("libharfbuzz.so.0");
        String output = child("systems-first", systems);
        assertTrue(output.contains("rasterizer ready: true"), output);
        assertTrue(output.contains("mapped: " + HarfBuzzNatives.OWN_NAME), "LWJGL's, under its own name: " + output);
        assertTrue(output.contains("mapped: libharfbuzz.so.0"), "and the system's beside it: " + output);
    }

    /**
     * The other order: text first. What needs the system's HarfBuzz, Pango with FreeType here, was
     * given LWJGL's, which is built without FreeType, and did not load; on a desktop that is the
     * plugin that draws a window's frame.
     */
    @Test
    void withLwjglsLoadedFirstWhatNeedsTheSystemsStillLoads() throws Exception {
        Path pango = systemLibrary("libpangoft2-1.0.so.0");
        String output = child("lwjgls-first", pango);
        assertTrue(output.contains("rasterizer ready: true"), output);
        assertTrue(output.contains("loaded " + pango), output);
        assertTrue(output.contains("mapped: " + HarfBuzzNatives.OWN_NAME), output);
        assertTrue(output.contains("mapped: libharfbuzz.so.0"), "Pango brought the system's own: " + output);
    }

    private static Path systemLibrary(String name) {
        assumeTrue(Platform.current().isLinux(), "only Linux finds a library by a name it shares");
        for (String folder : List.of("/usr/lib/aarch64-linux-gnu", "/usr/lib/x86_64-linux-gnu", "/usr/lib64",
                "/usr/lib", "/lib64", "/lib")) {
            Path library = Path.of(folder, name);
            if (Files.isRegularFile(library)) {
                return library;
            }
        }
        return Assumptions.abort("this system has no " + name);
    }

    private String child(String order, Path library) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-XX:ErrorFile=" + directory.resolve("hs_err_pid%p.log"));
        // A place of its own, so the libraries are extracted from the jars by this very process.
        command.add("-D" + LwjglNatives.CACHE_PROPERTY + "=" + directory.resolve("cache"));
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(Child.class.getName());
        command.add(order);
        command.add(library.toString());
        Path log = directory.resolve("child.log");
        Process child = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean finished = child.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            child.destroyForcibly().waitFor();
        }
        String output = ChildOutput.read(log);
        assertTrue(finished, "the child never finished:\n" + output);
        assertEquals(0, child.exitValue(), "the child failed:\n" + output);
        return output;
    }

    /** Loads the two HarfBuzz in the order named and says which are in the process. */
    public static final class Child {

        private Child() {
        }

        public static void main(String[] args) throws Exception {
            boolean ready;
            if (args[0].equals("systems-first")) {
                System.load(args[1]);
                ready = HarfBuzzGlyphs.ready();
            } else {
                ready = HarfBuzzGlyphs.ready();
                System.load(args[1]);
            }
            System.out.println("loaded " + args[1]);
            System.out.println("rasterizer ready: " + ready);
            for (String line : Files.readAllLines(Path.of("/proc/self/maps"))) {
                String file = line.substring(line.lastIndexOf('/') + 1);
                if (file.startsWith("libharfbuzz.so.0") || file.equals(HarfBuzzNatives.OWN_NAME)) {
                    System.out.println("mapped: " + file);
                }
            }
        }
    }
}
