package org.solarframework.core.util;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * One folder opened to somebody outside the program, such as a page that lists, reads and changes its files. Every path
 * is given relative to the folder, with forward slashes, and none can leave it: a refused path is an
 * {@link IllegalArgumentException} whose message is a plain sentence the caller can show.
 */
public record SafeFolder(Path root) {
    public static final int EDITABLE = 262144; // 256 KB: the largest file handed over as text, since that is a settings file and never a program

    /** One file or folder directly inside a listed folder; {@code path} is what is handed back to open, read or delete it. */
    public record Entry(String path, String name, boolean folder, long size, long modified) {}

    public SafeFolder {
        root = root.toAbsolutePath().normalize();
    }

    /** The folder itself for an empty path. Leading slashes are dropped, so "/x" is x inside the folder and not the disk's root. */
    public Path at(String path) {
        try {
            Path target = root.resolve(path == null ? "" : path.replace('\\', '/').replaceAll("^/+", "")).normalize();
            if (!target.startsWith(root)) throw new IllegalArgumentException("That path is outside the folder.");
            return target;
        } catch (InvalidPathException e) { // the JDK's own sentence names an index and a character code
            throw new IllegalArgumentException("A file name holds a character that a file name cannot have. Rename it and try again.");
        }
    }
    private Path inside(String path) {
        Path target = at(path);
        if (target.equals(root)) throw new IllegalArgumentException("Choose a file or a folder first."); // the folder itself is never written over or deleted
        return target;
    }
    private Entry entry(Path file) {
        return new Entry(root.relativize(file).toString().replace('\\', '/'), file.getFileName().toString(), Files.isDirectory(file), file.toFile().length(), file.toFile().lastModified());
    }


    /** What sits directly in one folder, folders first and then by name; one level only, so a huge dependency tree costs nothing until it is opened. */
    public List<Entry> list(String path) throws IOException {
        try (Stream<Path> found = Files.list(at(path))) {
            return found.map(this::entry).sorted(Comparator.comparing(Entry::folder).reversed().thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER)).toList();
        }
    }
    /** Refuses a file over {@link #EDITABLE} or one holding a zero byte, which no text file does. */
    public String readText(String path) throws IOException {
        Path file = inside(path);
        if (Files.size(file) > EDITABLE) throw new IllegalArgumentException("That file is too large to open here.");
        byte[] content = Files.readAllBytes(file);
        for (byte b : content) if (b == 0) throw new IllegalArgumentException("That file is not text, so it cannot be opened here.");
        return new String(content, StandardCharsets.UTF_8);
    }
    public void writeText(String path, String content) throws IOException {
        add(path, new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
    }
    /** Puts a file at the path, making the folders above it and replacing a file already there. */
    public void add(String path, InputStream content) throws IOException {
        Path target = inside(path);
        Files.createDirectories(target.getParent());
        Files.copy(content, target, StandardCopyOption.REPLACE_EXISTING);
    }
    /** A file, or a folder with everything in it. */
    public void delete(String path) throws IOException {
        Path target = inside(path);
        if (Files.isDirectory(target) ? !FileUtils.deleteTree(target) : !Files.deleteIfExists(target)) throw new IOException("Could not delete " + path);
    }
}
