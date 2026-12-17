package limn.backend.lwjgl;

import limn.backend.Platform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Processes that start together with none of LWJGL's native libraries extracted yet: every one loads
 * them. Extracted by LWJGL itself, about one process in six found a library half written or gone.
 */
class LwjglNativesTest {

    private static final int PROCESSES = 6;

    @TempDir
    Path directory;

    @Test
    void theLibrariesOfEveryDesktopPlatformAreFound() {
        ClassLoader loader = getClass().getClassLoader();
        for (Platform.Os os : List.of(Platform.Os.MACOS, Platform.Os.WINDOWS, Platform.Os.LINUX)) {
            for (String arch : List.of("x86_64", "aarch64")) {
                Map<String, String> found = LwjglNatives.libraries(new Platform(os, arch), loader);
                assertEquals(8, found.size(), os + " " + arch + ": " + found.keySet());
                assertTrue(found.keySet().iterator().next().contains("lwjgl."), "LWJGL's own first: " + found);
            }
        }
    }

    /** A library that lies on the class path as a file is loaded from there, and no copy made. */
    @Test
    void librariesThatAreFilesAlreadyAreLeftAlone() throws Exception {
        Path file = directory.resolve("linux/x64/org/lwjgl/liblwjgl.so");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "a library");
        try (URLClassLoader loader = new URLClassLoader(new URL[] {directory.toUri().toURL()}, null)) {
            assertEquals(Map.of(), LwjglNatives.libraries(new Platform(Platform.Os.LINUX, "x86_64"), loader));
        }
    }

    @Test
    void processesStartingTogetherAllLoadThem() throws Exception {
        Path temporary = Files.createDirectory(directory.resolve("tmp"));
        Path go = directory.resolve("go");
        List<Process> children = new ArrayList<>();
        try {
            for (int i = 0; i < PROCESSES; i++) {
                children.add(new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-Djava.io.tmpdir=" + temporary, "-cp", System.getProperty("java.class.path"),
                        Loading.class.getName(), directory.resolve("ready" + i).toString(), go.toString())
                        .redirectErrorStream(true).redirectOutput(directory.resolve(i + ".log").toFile()).start());
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            for (int i = 0; i < PROCESSES; i++) {
                while (!Files.exists(directory.resolve("ready" + i)) && children.get(i).isAlive()
                        && System.nanoTime() < deadline) {
                    Thread.sleep(5);
                }
            }
            Files.createFile(go);
            for (int i = 0; i < PROCESSES; i++) {
                assertTrue(children.get(i).waitFor(60, TimeUnit.SECONDS), "process " + i + " never finished");
                assertEquals(0, children.get(i).exitValue(), "process " + i + ":\n" + log(i));
            }
        } finally {
            children.forEach(Process::destroyForcibly);
        }
        // LWJGL's own places hold nothing: each process loaded the toolkit's copy, and one copy is there.
        try (var left = Files.list(temporary)) {
            List<String> names = left.map(path -> path.getFileName().toString()).toList();
            assertEquals(1, names.size(), names.toString());
            assertTrue(names.get(0).startsWith("limn-lwjgl-"), names.toString());
        }
        try (var copies = Files.list(Files.list(temporary).findFirst().orElseThrow())) {
            List<String> names = copies.filter(Files::isDirectory).map(Path::toString).toList();
            assertEquals(1, names.size(), names.toString());
        }
    }

    private String log(int process) {
        try {
            return new String(Files.readAllBytes(directory.resolve(process + ".log")),
                    java.nio.charset.Charset.forName(System.getProperty("native.encoding", "UTF-8")));
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }

    /** One process: says it is up, waits for the others, and loads libraries that need no display. */
    static final class Loading {
        public static void main(String[] args) throws Exception {
            Files.createFile(Path.of(args[0]));
            while (!Files.exists(Path.of(args[1]))) {
                Thread.onSpinWait();
            }
            LwjglNatives.prepare();
            for (String uses : Arrays.asList("org.lwjgl.glfw.GLFW", "org.lwjgl.stb.STBTruetype",
                    "org.lwjgl.util.harfbuzz.HarfBuzz", "org.lwjgl.util.tinyfd.TinyFileDialogs")) {
                Class.forName(uses);
            }
        }
    }
}
