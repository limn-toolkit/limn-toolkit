package limn.testfixtures;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A child's output is read in the system's encoding, and is read whatever its bytes are. */
class ChildOutputTest {

    @TempDir
    Path directory;

    /** The first line a child logs on a Windows in Portuguese, as that Windows writes it. */
    @Test
    void bytesThatAreNotUtf8AreReadAndNotThrown() throws Exception {
        Path log = directory.resolve("child.log");
        byte[] informacoes = {'I', 'N', 'F', 'O', 'R', 'M', 'A', (byte) 0xC7, (byte) 0xD5, 'E', 'S', ':', ' ', 'o', 'k'};
        Files.write(log, informacoes);

        String read = ChildOutput.read(log);

        assertTrue(read.startsWith("INFORMA"), read);
        assertTrue(read.endsWith("ES: ok"), read);
    }

    @Test
    void whatTheSystemsEncodingWroteIsReadBackAsItWas() throws Exception {
        Path log = directory.resolve("child.log");
        String written = "glfw: window made\nexit 0\n";
        Files.write(log, written.getBytes(ChildOutput.encoding()));

        assertEquals(written, ChildOutput.read(log));
    }
}
