package limn.backend.lwjgl;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link HarfBuzzNatives}: LWJGL's HarfBuzz is written under a name of its own, and only where the
 * name stands once. On made-up libraries, so on any system; what the real ones do beside a
 * system's HarfBuzz is {@link HarfBuzzBesideTheSystemsTest}.
 */
class HarfBuzzNativesTest {

    @TempDir
    Path directory;

    private static byte[] library(String... strings) {
        StringBuilder all = new StringBuilder("\u007fELF....");
        for (String string : strings) {
            all.append(string).append('\0');
        }
        return all.append("....").toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    void theNameIsWrittenOverWhereItStandsAndNothingElseMoves() {
        assertEquals(HarfBuzzNatives.SHARED_NAME.length(), HarfBuzzNatives.OWN_NAME.length(),
                "it is written over the other, so it is as long");
        byte[] before = library("libm.so.6", "libharfbuzz.so.0", "hb_free");
        byte[] library = before.clone();
        assertSame(library, HarfBuzzNatives.renamed(library));
        assertArrayEquals(library("libm.so.6", "liblimnhbuz.so.0", "hb_free"), library);
        assertEquals(before.length, library.length);
    }

    @Test
    void aLibraryThatDoesNotNameItOnceIsNotTouched() {
        byte[] none = library("libm.so.6", "libharfbuzz.so.0.60830.0");
        byte[] untouched = none.clone();
        assertNull(HarfBuzzNatives.renamed(none), "a longer name that starts the same is another name");
        assertArrayEquals(untouched, none);

        byte[] twice = library("libharfbuzz.so.0", "x", "libharfbuzz.so.0");
        untouched = twice.clone();
        assertNull(HarfBuzzNatives.renamed(twice), "twice is a file this was not written for");
        assertArrayEquals(untouched, twice);
    }

    @Test
    void bothLibrariesInAJarAreExtractedUnderTheirOwnName() throws Exception {
        Path jar = jarOf(Map.of(
                "linux/arm64/org/lwjgl/harfbuzz/libharfbuzz.so", library("libc.so.6", "libharfbuzz.so.0"),
                "linux/arm64/org/lwjgl/harfbuzz/libharfbuzz-raster.so",
                library("libharfbuzz.so.0", "libharfbuzz-raster.so.0")));
        String before = System.getProperty(LwjglNatives.CACHE_PROPERTY);
        System.setProperty(LwjglNatives.CACHE_PROPERTY, directory.resolve("cache").toString());
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
            assertEquals(List.of(HarfBuzzNatives.OWN_NAME, HarfBuzzNatives.RASTER),
                    List.copyOf(HarfBuzzNatives.libraries("aarch64", loader).keySet()),
                    "the shaper is written as the name it is given, so the rasterizer finds it beside itself");
            assertTrue(HarfBuzzNatives.libraries("x86_64", loader).isEmpty(), "none for another processor");
            assertTrue(HarfBuzzNatives.libraries("riscv64", loader).isEmpty());
            assertNull(HarfBuzzNatives.extract(loader, "x86_64"), "and so nothing to extract");

            Path extracted = HarfBuzzNatives.extract(loader, "aarch64");
            assertTrue(extracted.startsWith(directory.resolve("cache")), extracted.toString());
            assertArrayEquals(library("libc.so.6", "liblimnhbuz.so.0"),
                    Files.readAllBytes(extracted.resolve(HarfBuzzNatives.OWN_NAME)), "the shaper names itself");
            assertArrayEquals(library("liblimnhbuz.so.0", "libharfbuzz-raster.so.0"),
                    Files.readAllBytes(extracted.resolve(HarfBuzzNatives.RASTER)),
                    "the rasterizer asks for the shaper by that name and keeps its own");
            assertEquals(extracted, HarfBuzzNatives.extract(loader, "aarch64"), "found again, not written again");
        } finally {
            if (before == null) {
                System.clearProperty(LwjglNatives.CACHE_PROPERTY);
            } else {
                System.setProperty(LwjglNatives.CACHE_PROPERTY, before);
            }
        }
    }

    @Test
    void aBuildThatLeavesTheRasterizerOutOrKeepsThemAsFilesIsLeftAlone() throws Exception {
        Path jar = jarOf(Map.of("linux/x64/org/lwjgl/harfbuzz/libharfbuzz.so", library("libharfbuzz.so.0")));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
            assertTrue(HarfBuzzNatives.libraries("x86_64", loader).isEmpty(), "one without the other is not renamed");
        }
        Path folder = Files.createDirectories(directory.resolve("classes/linux/x64/org/lwjgl/harfbuzz"));
        Files.write(folder.resolve("libharfbuzz.so"), library("libharfbuzz.so.0"));
        Files.write(folder.resolve("libharfbuzz-raster.so"), library("libharfbuzz.so.0"));
        try (URLClassLoader loader = new URLClassLoader(
                new URL[] {directory.resolve("classes").toUri().toURL()}, null)) {
            assertTrue(HarfBuzzNatives.libraries("x86_64", loader).isEmpty(), "files are loaded where they lie");
        }
    }

    @Test
    void aLibraryOfAnotherShapeFailsTheExtractionAndLeavesNothingHalfWritten() throws Exception {
        Path jar = jarOf(Map.of(
                "linux/x64/org/lwjgl/harfbuzz/libharfbuzz.so", library("libharfbuzz.so.1"),
                "linux/x64/org/lwjgl/harfbuzz/libharfbuzz-raster.so", library("libharfbuzz.so.0")));
        String before = System.getProperty(LwjglNatives.CACHE_PROPERTY);
        System.setProperty(LwjglNatives.CACHE_PROPERTY, directory.resolve("other").toString());
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
            java.io.UncheckedIOException refused = assertThrows(java.io.UncheckedIOException.class,
                    () -> HarfBuzzNatives.extract(loader, "x86_64"));
            assertTrue(refused.getMessage().contains("libharfbuzz.so does not name libharfbuzz.so.0 exactly once"),
                    refused.getMessage());
            try (var left = Files.walk(directory.resolve("other"))) {
                assertEquals(List.of(), left.filter(Files::isRegularFile)
                        .filter(file -> file.getFileName().toString().endsWith(".so")
                                || file.getFileName().toString().equals(HarfBuzzNatives.OWN_NAME))
                        .map(Path::toString).toList(), "no library is left where one could be loaded from");
            }
        } finally {
            if (before == null) {
                System.clearProperty(LwjglNatives.CACHE_PROPERTY);
            } else {
                System.setProperty(LwjglNatives.CACHE_PROPERTY, before);
            }
        }
    }

    private Path jarOf(Map<String, byte[]> entries) throws Exception {
        Path jar = Files.createTempFile(directory, "natives", ".jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (String name : entries.keySet().stream().sorted().toList()) {
                out.putNextEntry(new ZipEntry(name));
                out.write(entries.get(name));
                out.closeEntry();
            }
        }
        return jar;
    }
}
