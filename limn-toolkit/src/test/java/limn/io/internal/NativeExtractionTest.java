package limn.io.internal;

import limn.backend.Platform;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Extraction finding a directory a cleaner of temporary files has been through. */
class NativeExtractionTest {

    private static final String CACHE = "limn.test.extraction.cache";
    private static final List<String> NAMES = List.of("liblimn.so", "libdependency.so");

    @TempDir
    Path payload;
    @TempDir
    Path cache;

    private URLClassLoader loader;
    private NativeExtraction extraction;

    @BeforeEach
    void setUp() throws Exception {
        Path root = Files.createDirectories(payload.resolve("limn/test/native"));
        Files.writeString(root.resolve("liblimn.so"), "the library");
        Files.writeString(root.resolve("libdependency.so"), "what it loads");
        loader = new URLClassLoader(new URL[] {payload.toUri().toURL()}, null);
        System.setProperty(CACHE, cache.toString());
        extraction = new NativeExtraction("limn-test", CACHE);
    }

    @AfterEach
    void tearDown() throws Exception {
        System.clearProperty(CACHE);
        loader.close();
    }

    private Path extract() throws Exception {
        return extraction.extract(loader, "limn/test/native/", NAMES, "");
    }

    /** Emptied and left as a directory: what was seen on a Windows guest, where SVG then never loaded. */
    @Test
    void anEmptiedDirectoryIsExtractedAgain() throws Exception {
        Path first = extract();
        for (String name : NAMES) {
            Files.delete(first.resolve(name));
        }

        Path second = extract();

        assertEquals(first, second);
        assertEquals("the library", Files.readString(second.resolve("liblimn.so")));
        assertEquals("what it loads", Files.readString(second.resolve("libdependency.so")));
    }

    /** The first library is still there and a dependency is not: reusing it would fail at load. */
    @Test
    void aDirectoryMissingADependencyIsExtractedAgain() throws Exception {
        Path first = extract();
        Files.delete(first.resolve("libdependency.so"));

        Path second = extract();

        assertTrue(Files.isRegularFile(second.resolve("libdependency.so")));
    }

    /** Every name there and one of the files cut short, as a machine that lost its power can leave it. */
    @Test
    void aFileOfAnotherLengthIsExtractedAgain() throws Exception {
        Path first = extract();
        Files.writeString(first.resolve("libdependency.so"), "what");

        Path second = extract();

        assertEquals(first, second);
        assertEquals("what it loads", Files.readString(second.resolve("libdependency.so")));
    }

    /** The temporary directory is a file here, so nothing can be made in it: the user's cache takes over. */
    @Test
    void withNoTemporaryDirectoryTheUsersCacheIsUsed() throws Exception {
        String temporary = System.getProperty("java.io.tmpdir");
        String home = System.getProperty("user.home");
        Path own = Files.createDirectory(cache.resolve("home"));
        System.clearProperty(CACHE);
        System.setProperty("java.io.tmpdir", Files.createFile(cache.resolve("tmp")).toString());
        System.setProperty("user.home", own.toString());
        try {
            org.junit.jupiter.api.Assumptions.assumeTrue(System.getenv("XDG_CACHE_HOME") == null
                    && System.getenv("LOCALAPPDATA") == null, "the cache is not under the home here");
            Path extracted = extract();
            assertTrue(extracted.startsWith(own), extracted.toString());
            assertEquals("the library", Files.readString(extracted.resolve("liblimn.so")));

            System.setProperty(CACHE, cache.resolve("tmp").toString());
            assertThrows(java.io.IOException.class, this::extract, "a place the application named is the only one");
        } finally {
            System.setProperty("java.io.tmpdir", temporary);
            System.setProperty("user.home", home);
        }
    }

    @Test
    void theUsersCacheIsWhereEachSystemKeepsIt() {
        Path home = Path.of("/home/somebody");
        assertEquals(home.resolve("Library/Caches"), NativeExtraction.userCache(Platform.Os.MACOS, home, Map.of()));
        assertEquals(home.resolve("AppData/Local"), NativeExtraction.userCache(Platform.Os.WINDOWS, home, Map.of()));
        assertEquals(Path.of("local"),
                NativeExtraction.userCache(Platform.Os.WINDOWS, home, Map.of("LOCALAPPDATA", "local")));
        assertEquals(home.resolve(".cache"), NativeExtraction.userCache(Platform.Os.LINUX, home, Map.of()));
        assertEquals(Path.of("/var/cached"),
                NativeExtraction.userCache(Platform.Os.LINUX, home, Map.of("XDG_CACHE_HOME", "/var/cached")));
        assertEquals(home.resolve(".cache"),
                NativeExtraction.userCache(Platform.Os.LINUX, home, Map.of("XDG_CACHE_HOME", "relative")));
    }

    /** Libraries of different folders, known by what names them: another name, another directory. */
    @Test
    void librariesNamedByTheirChecksumsLieTogether() throws Exception {
        Files.createDirectories(payload.resolve("other/place"));
        Files.writeString(payload.resolve("other/place/libthird.so"), "from elsewhere");
        Map<String, String> resources = new LinkedHashMap<>();
        resources.put("liblimn.so", "limn/test/native/liblimn.so");
        resources.put("libthird.so", "other/place/libthird.so");

        Path first = extraction.extract(loader, resources, "a1 b2");

        assertEquals("the library", Files.readString(first.resolve("liblimn.so")));
        assertEquals("from elsewhere", Files.readString(first.resolve("libthird.so")));
        assertEquals(first, extraction.extract(loader, resources, "a1 b2"));
        assertNotEquals(first, extraction.extract(loader, resources, "a1 c3"));
    }

    /** The directory set aside goes, and so does the staging one. */
    @Test
    void nothingIsLeftBesideTheExtraction() throws Exception {
        Path first = extract();
        Files.delete(first.resolve("liblimn.so"));

        Path second = extract();

        try (var entries = Files.list(second.getParent())) {
            assertEquals(List.of(second), entries.filter(Files::isDirectory).toList());
        }
    }
}
