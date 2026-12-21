package limn.testfixtures;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * What a child process wrote to the file its output was redirected to.
 *
 * <p>A Java process whose output goes to a file writes it in the system's own encoding, not in
 * UTF-8, and its log lines are in the system's language: on a Windows in Portuguese a child's
 * first line is {@code INFORMAÇÕES} in windows-1252, which is not UTF-8 at all. A test that read
 * such a file as UTF-8 failed there before it looked at anything, with a
 * {@code MalformedInputException} in place of what the child had to say.
 */
public final class ChildOutput {

    private ChildOutput() {
    }

    /**
     * Reads the whole file in the encoding a child of this process wrote it in. Bytes that are no
     * character in that encoding come out as the replacement character and never as an exception:
     * what is read here is what a failing test shows, and it has to be shown.
     *
     * @param log the file the child's output was redirected to
     * @return what it holds
     * @throws IOException when the file cannot be read
     */
    public static String read(Path log) throws IOException {
        return new String(Files.readAllBytes(log), encoding());
    }

    /** The encoding a child of this process writes a redirected output in: the system's own. */
    static Charset encoding() {
        String name = System.getProperty("native.encoding");
        try {
            return name == null ? Charset.defaultCharset() : Charset.forName(name);
        } catch (IllegalArgumentException unknown) {
            return Charset.defaultCharset();
        }
    }
}
