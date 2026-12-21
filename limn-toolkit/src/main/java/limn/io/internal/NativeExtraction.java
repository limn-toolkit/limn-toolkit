package limn.io.internal;

import limn.backend.Platform;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Copies native libraries a jar carries out to a directory they can be loaded from, safely: the
 * one way every Limn module that loads a native of its own payload does it, the FFmpeg decoder and
 * the SVG renderer alike.
 *
 * <p>The directory is named after a digest of the libraries themselves, so two builds never share
 * one and a directory left by an older version is never consulted again. It lies inside a directory
 * of this user's own under the cache root, created owner-only and verified before anything is
 * loaded out of it, because the cache root is shared ({@code /tmp} on most Unix systems) and the
 * digest is taken over bytes another account can read. Files are staged in a temporary directory
 * and renamed into place, so two applications extracting at once is ordinary and the loser uses
 * the winner's copy.
 *
 * <p>The cache root is the temporary directory. Where nothing can be written there, or on Linux no
 * library loaded from there (a {@code /tmp} mounted {@code noexec}), it is the user's own cache
 * directory instead; a root the application named is the only one tried.
 */
public final class NativeExtraction {

    private final String prefix;
    private final String cacheProperty;

    /** Past what extracting the largest payload takes; a process stopped meanwhile is not waited out. */
    private static final long EXTRACTING_NANOS = 10_000_000_000L;

    /**
     * @param prefix        the start of this user's directory's name, such as {@code "limn-ffmpeg"}
     * @param cacheProperty the system property that names the cache root, instead of the temporary
     *                      directory and the user's cache directory after it
     */
    public NativeExtraction(String prefix, String cacheProperty) {
        this.prefix = prefix;
        this.cacheProperty = cacheProperty;
    }

    /**
     * Extracts the named resources under {@code root} to a directory of their own, or finds them
     * extracted already.
     *
     * @param loader        what the resources are read through
     * @param root          the resources' folder, ending in {@code /}
     * @param names         the files, the first being the one whose presence marks a complete
     *                      extraction
     * @param salt          more text the directory's digest covers, such as a manifest
     * @return the directory the files lie in
     * @throws IOException naming what failed: a resource missing, a directory not this user's own
     */
    public Path extract(ClassLoader loader, String root, List<String> names, String salt) throws IOException {
        Map<String, String> resources = new LinkedHashMap<>();
        for (String name : names) {
            resources.put(name, root + name);
        }
        return extractTo(digestOf(loader, root, names, salt), loader, resources);
    }

    /**
     * Extracts libraries whose contents something shorter already names, such as the checksums shipped
     * beside them, or finds them extracted already. Unlike
     * {@link #extract(ClassLoader, String, List, String)} it does not read them to know which they
     * are, which at every start of an application costs more than finding them does.
     *
     * @param loader    what the resources are read through
     * @param resources the resource behind each file name, in order, the first being the one whose
     *                  presence marks a complete extraction; they may lie in different folders
     * @param identity  text that differs whenever any of the libraries does
     * @return the directory the files lie in
     * @throws IOException naming what failed: a resource missing, a directory not this user's own
     */
    public Path extract(ClassLoader loader, Map<String, String> resources, String identity) throws IOException {
        return extractTo(HexFormat.of().formatHex(sha256().digest(identity.getBytes(StandardCharsets.UTF_8)), 0, 10),
                loader, resources);
    }

    private Path extractTo(String digest, ClassLoader loader, Map<String, String> resources) throws IOException {
        Path barred = null;
        IOException refused = null;
        for (Path root : cacheRoots()) {
            try {
                Path directory = extractUnder(privateBase(root), digest, loader, resources);
                if (loadsFrom(Platform.current().os(), directory.resolve(resources.keySet().iterator().next()))) {
                    return directory;
                }
                barred = barred == null ? directory : barred;
            } catch (IOException unusable) {
                if (refused == null) {
                    refused = unusable;
                } else {
                    refused.addSuppressed(unusable);
                }
            }
        }
        if (barred != null) {
            return barred; // no better place: the loader says what is wrong with it, if anything is
        }
        throw refused != null ? refused : new IOException("nowhere to extract to");
    }

    /**
     * Whether a library lying at {@code file} can be loaded, as far as the system says without loading
     * it. Linux refuses to map code out of a file system mounted {@code noexec}, and answers no there
     * to whether any file can be run. Elsewhere that answer is about starting a program and not about
     * loading a library: a Mac loads one from such a file system, and inside a sandbox that lets a
     * process map libraries but start nothing, where the answer is no as well.
     */
    static boolean loadsFrom(Platform.Os os, Path file) {
        return os != Platform.Os.LINUX || Files.isExecutable(file);
    }

    private static Path extractUnder(Path base, String digest, ClassLoader loader, Map<String, String> resources)
            throws IOException {
        Path target = base.resolve(digest);
        if (complete(target, loader, resources)) {
            return target;
        }
        // One process at a time from here: two that found the same incomplete directory would each set
        // it aside, and the second would take away the good one the first had put there and was loading
        // from. A process that cannot lock goes on as it is; the rename still keeps a new one whole.
        try (FileChannel channel = FileChannel.open(base.resolve("extracting.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock held = lock(channel, EXTRACTING_NANOS)) {
            return complete(target, loader, resources) ? target : stage(base, target, loader, resources);
        }
    }

    /**
     * Locks {@code channel}'s file against other processes, waiting for one that holds it, and against
     * another class loader's copy of this class in this process.
     *
     * @param channel   the file, open for writing
     * @param waitNanos how long to wait
     * @return the lock, or null when it was not had: held for longer than that, the thread
     *         interrupted, or a file system that locks nothing
     */
    public static @Nullable FileLock lock(FileChannel channel, long waitNanos) {
        long deadline = System.nanoTime() + waitNanos;
        while (true) {
            try {
                FileLock held = channel.tryLock();
                if (held != null) {
                    return held;
                }
            } catch (OverlappingFileLockException sameProcess) {
                // Waited for as another process is.
            } catch (IOException unlockable) {
                return null;
            }
            if (System.nanoTime() - deadline >= 0) {
                return null;
            }
            try {
                Thread.sleep(2);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
    }

    private static Path stage(Path base, Path target, ClassLoader loader, Map<String, String> resources)
            throws IOException {
        List<String> names = List.copyOf(resources.keySet());
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            setAside(base, target);
        }
        Path staging = Files.createTempDirectory(base, "staging-");
        try {
            for (String name : names) {
                try (InputStream in = loader.getResourceAsStream(resources.get(name))) {
                    if (in == null) {
                        throw new IOException(name + " is named but is not in this build");
                    }
                    Files.copy(in, staging.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                }
                // The whole set is made executable: a dependency without the bit fails to map on
                // some hardened Linux configurations, and the failure names the library that
                // loaded it rather than the file that actually lacked it.
                staging.resolve(name).toFile().setExecutable(true, true);
            }
            moveIntoPlace(staging, target, names.get(0));
            if (!complete(target, loader, resources)) {
                throw new IOException(target + " is damaged, and a process that uses it keeps it from being replaced");
            }
            return target;
        } finally {
            deleteQuietly(staging);
        }
    }

    /**
     * Whether {@code target} is a directory holding every one of {@code resources}, each as long as it
     * is in the build: a machine that loses its power soon after an extraction can keep the files'
     * names and lose their contents.
     */
    private static boolean complete(Path target, ClassLoader loader, Map<String, String> resources) {
        if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        for (Map.Entry<String, String> entry : resources.entrySet()) {
            try {
                BasicFileAttributes file = Files.readAttributes(target.resolve(entry.getKey()),
                        BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                long length = lengthOf(loader, entry.getValue());
                if (!file.isRegularFile() || length >= 0 && file.size() != length) {
                    return false;
                }
            } catch (IOException missing) {
                return false;
            }
        }
        return true;
    }

    /** The resource's length as its jar's index or its file has it, without reading it; -1 where not known. */
    private static long lengthOf(ClassLoader loader, String resource) throws IOException {
        URL url = loader.getResource(resource);
        if (url == null) {
            return -1;
        }
        java.net.URLConnection connection = url.openConnection();
        try {
            return connection.getContentLengthLong();
        } finally {
            // A connection to a file in a directory opens the file to answer and keeps it open
            // until it is collected: Windows then lets nobody delete or replace that file, and a
            // process that looks often runs out of files anywhere. Its stream is that open file.
            if ("file".equals(url.getProtocol())) {
                try {
                    connection.getInputStream().close();
                } catch (IOException alreadyGone) {
                    // nothing was open
                }
            }
        }
    }

    /**
     * Moves an incomplete directory at {@code target} out of the way and deletes it, so that the
     * staged one can be renamed there.
     *
     * <p>A directory is only ever renamed to its target whole, so one that is there and incomplete
     * was emptied afterwards, and the usual hand is a cleaner of temporary files: Windows' own
     * deletes files it judges old and leaves their directories. Left in place it fails every later
     * extraction's rename, since a directory cannot be renamed onto an existing one, and the native
     * never loads again for this user. It lies in this user's private directory, so nobody else
     * could have made it.
     *
     * <p>Renaming it first, rather than deleting it where it is, means a rename that fails leaves it
     * whole: on Windows that is a directory a running process still holds a library open in, and
     * the move that follows reports the collision as it always did.
     */
    private static void setAside(Path base, Path target) {
        try {
            Path aside = Files.createTempDirectory(base, "stale-");
            Files.delete(aside);
            Files.move(target, aside, StandardCopyOption.ATOMIC_MOVE);
            deleteQuietly(aside);
        } catch (IOException held) {
            // Left for moveIntoPlace, which reports it unless a complete copy is there by then.
        }
    }

    /**
     * Renames the staged directory into place, treating "somebody got there first" as success.
     *
     * <p>Two of this user's applications extracting at once is ordinary, and the loser of the
     * rename uses the winner's copy: the digest is taken over the content, so both directories
     * hold the same bytes. What decides that a failed move was that race is <b>the directory being
     * there and complete afterwards</b>, not the class of the exception. Every plausible spelling
     * turned up in practice: a rename onto an existing non-empty directory is {@code ENOTEMPTY} on
     * Unix, which the JDK does not map to {@link DirectoryNotEmptyException}; it arrives as a bare
     * {@link java.nio.file.FileSystemException} whose only distinguishing mark is a message no code
     * should read. Anything else is rethrown, so a full disk still reports a full disk.
     *
     * <p>The nesting is the other half. The fallback for a file system that cannot rename
     * atomically is a second move, and it loses the same race; one catch around both is what stops
     * it from reporting a missing native while a complete extraction sits at {@code target}.
     *
     * @param staging the directory the files were copied into
     * @param target  where they belong
     * @param marker  a file the winner's directory must hold for it to count as a complete
     *                extraction, the same one the reuse path looks for
     * @throws IOException when the move failed and no complete extraction is at {@code target}
     */
    public static void moveIntoPlace(Path staging, Path target, String marker) throws IOException {
        try {
            try {
                Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException notAtomic) {
                Files.move(staging, target);
            }
        } catch (IOException collided) {
            if (!(Files.isDirectory(target) && Files.isRegularFile(target.resolve(marker)))) {
                throw collided;
            }
            // The winner's directory stays; this one's staging goes in the caller's finally.
        }
    }

    /** Where to extract to, the first that can be used: the property's alone, when the application set it. */
    private List<Path> cacheRoots() {
        String configured = System.getProperty(cacheProperty);
        if (configured != null && !configured.isBlank()) {
            return List.of(Path.of(configured));
        }
        List<Path> roots = new ArrayList<>(2);
        roots.add(Path.of(System.getProperty("java.io.tmpdir", ".")));
        String home = System.getProperty("user.home", "");
        if (!home.isBlank() && !home.equals("?")) { // what the JVM says for an account that has none
            roots.add(userCache(Platform.current().os(), Path.of(home), System.getenv()).resolve("limn"));
        }
        return roots;
    }

    /** The directory the system keeps for what this user's applications can make again. */
    static Path userCache(Platform.Os os, Path home, Map<String, String> environment) {
        return switch (os) {
            case MACOS -> home.resolve("Library/Caches");
            case WINDOWS -> {
                String local = environment.get("LOCALAPPDATA");
                yield local != null && !local.isBlank() ? Path.of(local) : home.resolve("AppData/Local");
            }
            default -> {
                // The desktop's rule for this variable: a path that is not absolute is ignored.
                String cache = environment.get("XDG_CACHE_HOME");
                yield cache != null && cache.startsWith("/") ? Path.of(cache) : home.resolve(".cache");
            }
        };
    }

    /**
     * The directory the digest-named ones are extracted into: one of this user's own, under the
     * cache root, created owner-only and verified before anything is loaded out of it.
     *
     * <p>Nothing is written to the cache root itself. It is shared ({@code /tmp} on most Unix
     * systems), and the digest is taken over bytes that ship in the application, so another
     * account can compute the extraction path offline, create it first and have its own libraries
     * loaded into this process. The private directory is what makes the rest of extraction, and
     * the race between two extractions, a question about this user's own processes only.
     *
     * @return this user's own directory under the first cache root
     * @throws IOException when it cannot be made, or is not this user's alone
     */
    public Path privateBase() throws IOException {
        return privateBase(cacheRoots().get(0));
    }

    private Path privateBase(Path root) throws IOException {
        Files.createDirectories(root);
        UserPrincipal user = self(root);
        Path base = root.resolve(prefix + "-" + ownerTag(user));
        try {
            Files.createDirectory(base, ownerOnly(root));
        } catch (FileAlreadyExistsException existing) {
            // This user's own directory from an earlier run, ordinarily. Or somebody else's,
            // which is what the check below is for.
        }
        requirePrivateDirectory(base, user);
        return base;
    }

    /**
     * Refuses a directory another account could have planted, or could still write into.
     *
     * @param directory the directory to check
     * @param user      this user, as {@code Files.getOwner} names a file this process made
     * @throws IOException naming what is wrong with it, so a loader's failure can say
     */
    public static void requirePrivateDirectory(Path directory, UserPrincipal user) throws IOException {
        // NOFOLLOW on every question: a symbolic link left at this path is the attack, and asking
        // about its target instead would answer about a directory that is indeed fine.
        BasicFileAttributes attributes = Files.readAttributes(directory, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory()) {
            throw new IOException(directory + " is not a directory");
        }
        if (!Files.getOwner(directory, LinkOption.NOFOLLOW_LINKS).equals(user)) {
            throw new IOException(directory + " belongs to another account");
        }
        if (directory.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Set<PosixFilePermission> permissions =
                    Files.getPosixFilePermissions(directory, LinkOption.NOFOLLOW_LINKS);
            if (permissions.contains(PosixFilePermission.GROUP_WRITE)
                    || permissions.contains(PosixFilePermission.OTHERS_WRITE)) {
                throw new IOException(directory + " is writable by other accounts");
            }
        }
    }

    /**
     * The owner of a file this process has just made: this user, however the platform spells it.
     * Looking {@code user.name} up in the file system's principal service instead would have to
     * guess at Windows' domain-qualified form and at what an identity-mapped mount reports, and
     * a wrong guess refuses a directory that is perfectly this user's own.
     */
    private static UserPrincipal self(Path writable) throws IOException {
        Path probe = Files.createTempFile(writable, "limn-owner-", "");
        try {
            return Files.getOwner(probe);
        } finally {
            Files.deleteIfExists(probe);
        }
    }

    /**
     * A directory name for the principal that is about to own it, ASCII and short whatever the
     * account is called.
     *
     * <p><b>Taken from the owner and not from {@code user.name}</b>, because the owner is what
     * {@link #requirePrivateDirectory} compares against and the two must not be able to disagree
     * about who this is. On Windows they can: a process holding an elevated token creates its
     * objects owned by the Administrators group rather than by the person, so one run of an
     * application and a differently-elevated run of the same application by the same user arrive
     * with two different owners. Naming the directory after the owner gives each of them one of
     * its own, which is what lets the check stay strict; the mismatch stops arising instead of
     * having to be tolerated. {@code user.name} could not do that: it is a system property, it is
     * identical across both runs, and it is settable on the command line.
     *
     * <p>The readable half is a convenience and the digest is the identity, so two principals
     * whose names sanitise alike still get separate directories rather than queueing behind one.
     * The ownership check, never the name, remains what makes either of them safe.
     *
     * <p>A principal name is localized on Windows ({@code BUILTIN\Administrators} is
     * {@code BUILTIN\Administradores} on a Portuguese install), and that costs nothing here,
     * because the directory only has to be stable on this machine. Changing the system language
     * orphans the previous one, which spends disk and not correctness.
     *
     * @param owner the principal that is about to own the directory
     * @return the directory's name
     * @throws IOException when no SHA-256 is available
     */
    public static String ownerTag(UserPrincipal owner) throws IOException {
        String name = owner.getName();
        StringBuilder tag = new StringBuilder();
        for (int i = 0; i < name.length() && tag.length() < 24; i++) {
            char c = name.charAt(i);
            boolean plain = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9');
            tag.append(plain ? c : '_');
        }
        if (tag.isEmpty()) {
            tag.append("user");
        }
        return tag + "-"
                + HexFormat.of().formatHex(sha256().digest(name.getBytes(StandardCharsets.UTF_8)), 0, 6);
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("no SHA-256", impossible);
        }
    }

    /** {@code rwx------} where the file system understands it, nothing where it does not. */
    private static FileAttribute<?>[] ownerOnly(Path where) {
        if (!where.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            // Windows: the temporary directory is already per-user there, and an ACL set here
            // would be a second mechanism to get wrong for no ground it does not already cover.
            return new FileAttribute<?>[0];
        }
        return new FileAttribute<?>[] {
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
        };
    }

    /**
     * A digest of every library's bytes, so the directory name changes whenever the content does.
     * Naming the directory after a version instead would leave an application that was rebuilt
     * without a version bump loading the previous library for as long as the temporary directory
     * survived, which is exactly the bug that is hardest to believe while looking at it.
     */
    private static String digestOf(ClassLoader loader, String root, List<String> names, String salt)
            throws IOException {
        MessageDigest sha = sha256();
        sha.update(salt.getBytes(StandardCharsets.UTF_8));
        byte[] chunk = new byte[64 * 1024];
        for (String name : names) {
            try (InputStream in = loader.getResourceAsStream(root + name)) {
                if (in == null) {
                    throw new IOException(name + " is named but is not in this build");
                }
                int read;
                while ((read = in.read(chunk)) > 0) {
                    sha.update(chunk, 0, read);
                }
            }
        }
        return HexFormat.of().formatHex(sha.digest(), 0, 10);
    }

    private static void deleteQuietly(Path directory) {
        if (!Files.exists(directory)) {
            return;
        }
        try (var entries = Files.walk(directory)) {
            entries.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // A leftover staging directory in the temporary directory is litter, not a
                    // failure, and reporting it would replace a working load with an error.
                }
            });
        } catch (IOException ignored) {
            // Same.
        }
    }
}
