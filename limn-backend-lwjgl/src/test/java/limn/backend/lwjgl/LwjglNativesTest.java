package limn.backend.lwjgl;

import limn.backend.Platform;
import limn.testfixtures.ChildOutput;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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

    /**
     * Signed again in its jar, a library keeps the checksum LWJGL shipped beside it: two applications,
     * one signed and one not, do not share a directory, where each would overwrite the other's.
     */
    @Test
    void aLibraryChangedInItsJarHasAnotherIdentity() throws Exception {
        Map<String, String> library = Map.of("liblwjgl.so", "linux/x64/org/lwjgl/liblwjgl.so");
        List<String> identities = new ArrayList<>();
        for (String bytes : List.of("as shipped", "signed now", "as shipped")) {
            Path jar = directory.resolve(identities.size() + ".jar");
            try (var out = new java.util.jar.JarOutputStream(Files.newOutputStream(jar))) {
                out.putNextEntry(new java.util.zip.ZipEntry("linux/x64/org/lwjgl/liblwjgl.so"));
                out.write(bytes.getBytes(StandardCharsets.US_ASCII));
                out.putNextEntry(new java.util.zip.ZipEntry("META-INF/linux/x64/org/lwjgl/liblwjgl.so.sha1"));
                out.write("0123456789".getBytes(StandardCharsets.US_ASCII));
            }
            try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
                identities.add(LwjglNatives.identity(loader, library));
            }
        }
        assertNotEquals(identities.get(0), identities.get(1));
        assertEquals(identities.get(0), identities.get(2));
    }

    @Test
    void processesStartingTogetherAllLoadThem() throws Exception {
        allLoad(PROCESSES, "load");
        oneCopyUnder(temporary());
        nothingOfLwjglsOwn();
    }

    /** What a machine that lost its power leaves: every name there, and nothing in the files. */
    @Test
    void aDamagedCopyIsReplacedBeforeAnyProcessLoadsIt() throws Exception {
        allLoad(1, "load");
        Path copy = oneCopyUnder(temporary());
        List<Path> files;
        try (var listed = Files.list(copy)) {
            files = listed.toList();
        }
        List<Long> sizes = new ArrayList<>();
        for (Path file : files) {
            sizes.add(Files.size(file));
            Files.write(file, new byte[0]);
        }
        allLoad(PROCESSES, "load");
        assertEquals(copy, oneCopyUnder(temporary()));
        for (int i = 0; i < files.size(); i++) {
            assertEquals(sizes.get(i), Files.size(files.get(i)), files.get(i).toString());
        }
        nothingOfLwjglsOwn();
    }

    /** With no temporary directory to write to, the user's cache directory holds the one copy. */
    @Test
    void whereTheTemporaryDirectoryCannotBeWrittenToTheUsersCacheIs() throws Exception {
        Path temporary = temporary();
        Assumptions.assumeTrue(Files.getFileStore(temporary).supportsFileAttributeView("posix"));
        Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("r-x------"));
        try {
            Assumptions.assumeFalse(Files.isWritable(temporary), "an account that may write anywhere");
            allLoad(PROCESSES, "load");
        } finally {
            Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rwx------"));
        }
        try (var none = Files.list(temporary)) {
            assertEquals(List.of(), none.toList());
        }
        Path home = directory.resolve("home");
        oneCopyUnder(home.resolve(Platform.current().isMacOs() ? "Library/Caches/limn" : ".cache/limn"));
        nothingOfLwjglsOwn();
    }

    /** The backend itself, and not only the test, has them extracted before LWJGL would. */
    @Test
    void theBackendExtractsThemBeforeItUsesLwjgl() throws Exception {
        allLoad(1, "backend");
        oneCopyUnder(temporary());
        nothingOfLwjglsOwn();
        if (Platform.current().isLinux()) {
            // And the two of HarfBuzz, whole and under the name they are loaded by.
            try (var all = Files.walk(temporary())) {
                List<String> renamed = all.filter(Files::isRegularFile)
                        .filter(file -> file.getParent().getParent().getFileName().toString()
                                .startsWith("limn-harfbuzz-"))
                        .map(file -> file.getFileName().toString()).sorted().toList();
                assertEquals(List.of(HarfBuzzNatives.RASTER, HarfBuzzNatives.OWN_NAME), renamed);
            }
        }
    }

    /** An application that says where LWJGL is to extract to has them there and nowhere else. */
    @Test
    void thePlaceAnApplicationChoseIsKept() throws Exception {
        Path chosen = directory.resolve("chosen");
        allLoad(1, "load", "-Dorg.lwjgl.system.SharedLibraryExtractPath=" + chosen);
        assertTrue(Files.isDirectory(chosen));
        try (var none = Files.list(temporary())) {
            assertEquals(List.of(), none.toList());
        }
    }

    /** A process stopped while it holds the lock holds the others up a moment, and stops none. */
    @Test
    void aHeldLockIsWaitedForAndNotForEver() throws Exception {
        allLoad(1, "load");
        long alone = Long.parseLong(log(0).lines().filter(line -> line.startsWith("prepared in ")).findFirst()
                .orElseThrow().substring("prepared in ".length()));
        Path lock = oneCopyUnder(temporary()).resolveSibling("loading.lock");
        try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.WRITE); FileLock held = channel.lock()) {
            assertTrue(held.isValid());
            allLoad(1, "load");
        }
        long waited = Long.parseLong(log(0).lines().filter(line -> line.startsWith("prepared in ")).findFirst()
                .orElseThrow().substring("prepared in ".length()));
        assertTrue(waited >= 900, "it waited: " + waited + " ms, and " + alone + " with nobody there");
        assertTrue(waited < 8000, "and went on: " + waited + " ms");
    }

    private Path temporary() throws IOException {
        return Files.createDirectories(directory.resolve("tmp"));
    }

    /** The one directory of libraries in this user's own under {@code root}. */
    private static Path oneCopyUnder(Path root) throws IOException {
        Path own;
        try (var left = Files.list(root)) {
            // Beside it on Linux, once text is used: HarfBuzz under a name of its own, which is
            // not LWJGL's set and is looked at where it is asked about (HarfBuzzNatives).
            List<Path> found = left.filter(each -> !each.getFileName().toString().startsWith("limn-harfbuzz-"))
                    .toList();
            assertEquals(1, found.size(), found.toString());
            own = found.get(0);
        }
        assertTrue(own.getFileName().toString().startsWith("limn-lwjgl-"), own.toString());
        try (var copies = Files.list(own)) {
            List<Path> found = copies.filter(Files::isDirectory).toList();
            assertEquals(1, found.size(), found.toString());
            return found.get(0);
        }
    }

    /** LWJGL's places outside the temporary directory, in the user's home and the working directory. */
    private void nothingOfLwjglsOwn() {
        assertFalse(Files.exists(directory.resolve("home/.lwjgl")));
        assertFalse(Files.exists(directory.resolve("work/.lwjgl")));
    }

    /** Starts {@code count} processes, lets them go at once when all are up, and has every one succeed. */
    private void allLoad(int count, String mode, String... options) throws Exception {
        // Their own home and working directory: where LWJGL falls back to, and not the developer's.
        Path home = Files.createDirectories(directory.resolve("home"));
        Path work = Files.createDirectories(directory.resolve("work"));
        Path go = directory.resolve("go");
        Files.deleteIfExists(go);
        List<Process> children = new ArrayList<>();
        try {
            for (int i = 0; i < count; i++) {
                Files.deleteIfExists(directory.resolve("ready" + i));
                List<String> command = new ArrayList<>();
                command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
                if (Platform.current().isMacOs()) {
                    command.add("-XstartOnFirstThread");
                }
                command.addAll(List.of("-Djava.io.tmpdir=" + directory.resolve("tmp"), "-Duser.home=" + home,
                        "-Dlimn.backend.headless=true"));
                command.addAll(Arrays.asList(options));
                command.addAll(List.of("-cp", System.getProperty("java.class.path"), Loading.class.getName(),
                        directory.resolve("ready" + i).toString(), go.toString(), mode));
                ProcessBuilder builder = new ProcessBuilder(command).directory(work.toFile())
                        .redirectErrorStream(true).redirectOutput(directory.resolve(i + ".log").toFile());
                builder.environment().remove("XDG_CACHE_HOME");
                children.add(builder.start());
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            for (int i = 0; i < count; i++) {
                while (!Files.exists(directory.resolve("ready" + i)) && children.get(i).isAlive()
                        && System.nanoTime() < deadline) {
                    Thread.sleep(5);
                }
            }
            Files.createFile(go);
            for (int i = 0; i < count; i++) {
                assertTrue(children.get(i).waitFor(60, TimeUnit.SECONDS), "process " + i + " never finished");
                assertEquals(0, children.get(i).exitValue(), "process " + i + ":\n" + log(i));
            }
        } finally {
            children.forEach(Process::destroyForcibly);
        }
    }

    private String log(int process) {
        try {
            return ChildOutput.read(directory.resolve(process + ".log"));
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
            long start = System.nanoTime();
            if (args[2].equals("backend")) {
                new LwjglBackend();
            } else {
                LwjglNatives.prepare();
            }
            System.out.println("prepared in " + (System.nanoTime() - start) / 1_000_000);
            for (String uses : Arrays.asList("org.lwjgl.glfw.GLFW", "org.lwjgl.stb.STBTruetype",
                    "org.lwjgl.util.harfbuzz.HarfBuzz", "org.lwjgl.util.tinyfd.TinyFileDialogs")) {
                Class.forName(uses);
            }
            System.exit(0);
        }
    }
}
