package net.bible.packaging;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/**
 * Moves the class path of a Linux jpackage app image out of {@code andbible.cfg} into the manifest of one jar
 * (GitHub #4348).
 *
 * <p>jpackage's Linux launcher passes the data of the .cfg file to itself through a pipe and reads it with one unchecked
 * {@code read()} (JDK-8380085). A new pipe can be small (8 kB or one 4 kB page, when the user is over
 * {@code fs.pipe-user-pages-soft}), and then the launcher segfaults before the JVM starts. About 120
 * {@code app.classpath} lines made that data 17 kB; with one line it is about 1.2 kB.
 *
 * <p>The command-line arguments go through the same pipe, which packaging cannot help: opening many files at once can
 * still crash the launcher on a small pipe (100 files needed 8.4 kB in a test; long paths need fewer).
 *
 * <p>This can go when the bundled JDK has the JDK-8380085 fix (in December 2026 it was only in OpenJDK mainline, not in
 * 17u, 21u, 25u or 26u).
 *
 * <p>The .deb is built by its own jpackage run, so packaging applies this twice. It is one source file with no
 * dependencies: the build runs it as {@code java LinuxClasspathJar.java pack|verify <app dir>}, and the desktopApp
 * tests compile it.
 */
public final class LinuxClasspathJar {
    public static final String JAR_NAME = "andbible-classpath.jar";

    private static final String CFG_NAME = "andbible.cfg";
    private static final String KEY = "app.classpath=";
    private static final String APPDIR = "$APPDIR/";
    private static final String PACKED_LINE = KEY + APPDIR + JAR_NAME;
    /**
     * The smallest pipe Linux gives is one page, 4096 bytes. The launcher data is bigger than the .cfg, as paths are
     * expanded: up to 2.6 times in tests (a .cfg full of {@code $APPDIR}; more with a longer install path, so this is a
     * margin, not a proof). The real .cfg is under 700 bytes.
     */
    private static final int MAX_CFG_BYTES = 1536;

    private LinuxClasspathJar() {}

    public static void main(String[] args) {
        if (args.length != 2 || !(args[0].equals("pack") || args[0].equals("verify"))) {
            throw new IllegalArgumentException("usage: LinuxClasspathJar pack|verify <app dir>");
        }
        File appDir = new File(args[1]);
        if (args[0].equals("pack")) pack(appDir);
        verify(appDir);
    }

    /** Writes {@link #JAR_NAME} with the .cfg's class path, in its order, and replaces those lines with that one jar. */
    public static void pack(File appDir) {
        File cfg = new File(appDir, CFG_NAME);
        List<String> entries = new ArrayList<>();
        StringBuilder out = new StringBuilder();
        // Split after each newline, so every other line is written back byte for byte.
        for (String line : read(cfg).split("(?<=\n)")) {
            if (!line.startsWith(KEY)) {
                out.append(line);
                continue;
            }
            String value = line.substring(KEY.length()).strip();
            check(value.startsWith(APPDIR), cfg + ": class path entry outside the app dir: " + value);
            String entry = value.substring(APPDIR.length());
            check(!entry.equals(JAR_NAME), cfg + " is already packed");
            check(new File(appDir, entry).isFile(), cfg + ": class path entry does not exist: " + entry);
            if (entries.isEmpty()) out.append(PACKED_LINE).append('\n');
            entries.add(entry);
        }
        check(!entries.isEmpty(), cfg + " has no app.classpath lines");

        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        List<String> urls = new ArrayList<>();
        for (String entry : entries) urls.add(toUrl(entry));
        manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, String.join(" ", urls));
        try {
            Path jarPath = new File(appDir, JAR_NAME).toPath();
            try (OutputStream file = Files.newOutputStream(jarPath);
                 JarOutputStream jar = new JarOutputStream(file, manifest)) {
                jar.finish();
            }
            // Not the builder's umask: an installed package is root's, and every user must be able to read the jar.
            if (jarPath.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Files.setPosixFilePermissions(jarPath, PosixFilePermissions.fromString("rw-r--r--"));
            }
            Files.writeString(cfg.toPath(), out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Fails unless the .cfg names only {@link #JAR_NAME}, stays small, and every entry of that jar exists. */
    public static void verify(File appDir) {
        File cfg = new File(appDir, CFG_NAME);
        String text = read(cfg);
        List<String> lines = text.lines().filter(line -> line.startsWith(KEY)).toList();
        check(lines.equals(List.of(PACKED_LINE)),
            cfg + " must have the single line " + PACKED_LINE + " (GitHub #4348), found " + lines.size() + " app.classpath lines");
        int size = text.getBytes(StandardCharsets.UTF_8).length;
        check(size <= MAX_CFG_BYTES,
            cfg + " is " + size + " bytes, over " + MAX_CFG_BYTES + ": the launcher crashes on small pipes (GitHub #4348)");

        File jarFile = new File(appDir, JAR_NAME);
        check(jarFile.isFile(), "Missing " + jarFile);
        try (JarFile jar = new JarFile(jarFile)) {
            String classPath = jar.getManifest().getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
            check(classPath != null && !classPath.isBlank(), jarFile + " has no Class-Path");
            URI base = appDir.getAbsoluteFile().toURI();
            for (String url : classPath.split(" ")) {
                File entry = new File(base.resolve(url));
                check(entry.isFile(), jarFile + " names an entry that does not exist: " + entry);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A manifest Class-Path entry is a relative URL: spaces, non-ASCII characters and the like are percent-encoded. */
    private static String toUrl(String path) {
        try {
            return new URI(null, null, path, null).toASCIIString();
        } catch (URISyntaxException e) {
            throw new IllegalStateException("Cannot make a URL of the class path entry " + path, e);
        }
    }

    private static String read(File file) {
        try {
            return Files.readString(file.toPath());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
}
