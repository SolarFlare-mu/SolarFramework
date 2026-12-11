package org.solarframework.json;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.solarframework.core.util.SolarHome;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.solarframework.core.util.StringUtils.isBlank;
import static org.solarframework.core.util.StringUtils.slug;

/** A list kept as one JSON file per item, in real folders one level under its root: the folder a file sits in is the only record of where the item is filed. An item's file name is unique across every folder, because other records point at an item by name alone. */
public class JSONFolder<T extends JSONItem<T>> {
    private static final Logger log = LoggerFactory.getLogger(JSONFolder.class);
    private static final Pattern FOLDER_NAME = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} _-]{0,39}");
    private static final DateTimeFormatter MODIFIED = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final Path root;
    private final Class<T> type;
    private final Function<T, String> nameOf;

    public JSONFolder(String path, Class<T> type, Function<T, String> nameOf) {
        this.root = SolarHome.pathTo(path);
        this.type = type;
        this.nameOf = nameOf;
    }


    private List<Path> files() { // the root's own files and those of the folders in it
        List<Path> found = new ArrayList<>(jsonIn(ensureRoot()));
        folders().forEach(folder -> found.addAll(jsonIn(root.resolve(folder))));
        return found;
    }
    private List<Path> jsonIn(Path folder) { // listed rather than walked: a walk throws when a save swaps a file under it, and these are read on request threads
        try (Stream<Path> found = Files.list(folder)) {
            return found.filter(file -> file.toString().endsWith(".json") && Files.isRegularFile(file)).toList();
        } catch (IOException | UncheckedIOException e) {
            return List.of();
        }
    }
    private T read(Path file) { // one damaged file costs that item, not the whole list
        try {
            return JSONItem.ReadJSON(file.toString(), type);
        } catch (RuntimeException e) {
            log.error("Could not read {}: {}", file, e.getMessage());
            return null;
        }
    }
    private String fileName(String name) { return slug(name) + ".json"; }
    private String folderOf(Path file) { return file.getParent().equals(root) ? "" : file.getParent().getFileName().toString(); }
    private Path ensureRoot() {
        try {
            return Files.createDirectories(root);
        } catch (IOException e) {
            return root;
        }
    }


    public List<T> all() {
        return files().stream().map(this::read).filter(item -> item != null && nameOf.apply(item) != null).sorted(Comparator.comparing(nameOf, String.CASE_INSENSITIVE_ORDER)).toList();
    }
    public Path fileOf(String name) { // wherever it sits, or null when nothing has this name
        if (name == null || slug(name).isBlank()) return null;
        return files().stream().filter(file -> file.getFileName().toString().equalsIgnoreCase(fileName(name))).findFirst().orElse(null);
    }
    public T byName(String name) {
        Path file = fileOf(name);
        T item = file == null ? null : read(file);
        return item != null && name.equals(nameOf.apply(item)) ? item : null;
    }
    public String folderOf(String name) {
        Path file = fileOf(name);
        return file == null ? "" : folderOf(file);
    }
    /** Why an item cannot take this name, or null. Its file is named after it, so a name with no letter or digit, or one sharing another item's file, would lose an item; {@code oldName} is its own current name. */
    public String problemNaming(String name, String oldName) {
        if (name == null || slug(name).isBlank()) return "Give it a name with at least one letter or digit.";
        if (name.chars().anyMatch(Character::isISOControl)) return "A name cannot hold a line break or tab. Type it on one line."; // it is also a file name
        Path taken = fileOf(name);
        return taken == null || taken.equals(fileOf(oldName)) ? null : "The name " + name + " is taken: names that differ only by capitals or punctuation count as the same.";
    }
    public Map<String, String> placement() { // every item in a folder, by name
        return files().stream().filter(file -> !file.getParent().equals(root)).map(file -> Map.entry(file, read(file))).filter(entry -> entry.getValue() != null).collect(Collectors.toMap(entry -> nameOf.apply(entry.getValue()), entry -> folderOf(entry.getKey()), (first, second) -> first, LinkedHashMap::new));
    }
    public String modifiedOf(String name) {
        try {
            Path file = fileOf(name);
            return file == null ? null : MODIFIED.format(Files.getLastModifiedTime(file).toInstant());
        } catch (IOException e) {
            return null;
        }
    }


    public boolean save(T item) { return save(item, nameOf.apply(item)); }
    public boolean save(T item, String oldName) { // keeps the folder it was in; a changed name moves the file, which is only removed once the new one is written
        String name = nameOf.apply(item);
        if (name == null || slug(name).isBlank()) return false;
        Path old = fileOf(oldName), current = old != null ? old : fileOf(name), target = current != null ? current.resolveSibling(fileName(name)) : root.resolve(fileName(name));
        if (!JSONItem.WriteJSON(item, target)) return false;
        try {
            if (old != null && !old.equals(target)) Files.deleteIfExists(old);
            return true;
        } catch (IOException e) {
            log.error("Could not remove {}: {}", old, e.getMessage());
            return false;
        }
    }
    public void saveAll(List<T> items) { // the list as it stands now; a file that could not be read is left alone, since nothing here knows what it held
        Set<String> kept = items.stream().map(item -> slug(nameOf.apply(item))).collect(Collectors.toSet());
        items.forEach(this::save);
        all().stream().map(nameOf).filter(name -> !kept.contains(slug(name))).forEach(this::delete);
    }
    public boolean delete(String name) {
        try {
            Path file = fileOf(name);
            return file != null && Files.deleteIfExists(file);
        } catch (IOException e) {
            return false;
        }
    }
    public void move(String name, String folder) throws IOException { // a folder that is not a real one means the top of the list
        Path file = fileOf(name);
        Path target = file == null ? null : (holds(folder) ? root.resolve(folder) : root).resolve(file.getFileName());
        if (file != null && !file.equals(target)) Files.move(file, target);
    }


    public List<String> folders() {
        try (Stream<Path> found = Files.list(ensureRoot())) {
            return found.filter(Files::isDirectory).map(folder -> folder.getFileName().toString()).sorted(String.CASE_INSENSITIVE_ORDER).toList();
        } catch (IOException e) {
            return List.of();
        }
    }
    public boolean holds(String folder) { // normalised first, so "..", "a/b" and an absolute path never count as a folder of this list
        try {
            return !isBlank(folder) && root.normalize().equals(root.resolve(folder).normalize().getParent()) && Files.isDirectory(root.resolve(folder));
        } catch (InvalidPathException e) { // a typed value may hold characters Windows refuses in a path
            return false;
        }
    }
    /** The sentence saying why this cannot be done, or null once it is done: {@code add} a folder called {@code name}, {@code rename} {@code folder} to {@code name}, or {@code remove} {@code folder}. */
    public String changeFolder(String action, String folder, String name) throws IOException {
        if (!action.equals("add") && !holds(folder)) return "That folder no longer exists.";
        if (action.equals("remove")) return removeFolder(folder);
        if (action.equals("rename") && folder.equals(name == null ? null : name.trim())) return null;
        String problem = problemNamingFolder(name);
        if (problem != null) return problem;
        if (action.equals("add")) Files.createDirectory(root.resolve(name.trim()));
        else Files.move(root.resolve(folder), root.resolve(name.trim()));
        return null;
    }
    private String removeFolder(String folder) throws IOException {
        try {
            Files.delete(root.resolve(folder));
            return null;
        } catch (DirectoryNotEmptyException e) {
            return "This folder still holds items. Move them out first, then remove it.";
        }
    }
    private String problemNamingFolder(String name) {
        if (name == null || !FOLDER_NAME.matcher(name.trim()).matches()) return "Name a folder with up to 40 letters, digits, spaces, hyphens or underscores, starting with a letter or digit.";
        return Files.exists(ensureRoot().resolve(name.trim())) ? "A folder called " + name.trim() + " already exists." : null;
    }


    /** Brings in a list that used to be one shared file, then retires that file; a host can write {@code new JSONFolder<>(...).imported(file, field)}. */
    public JSONFolder<T> imported(String oldFile, String field) {
        importFrom(oldFile, field);
        retire(oldFile);
        return this;
    }
    /** {@link #imported} for a file that feeds two lists: the file is left for {@link #retire} once both have read it. */
    public void importFrom(String oldFile, String field) {
        try {
            JsonObject old = JSONItem.ReadJSON(oldFile, JsonObject.class);
            if (old == null || !old.has(field)) return;
            for (JsonElement entry : old.getAsJsonArray(field)) importItem(JSONItem.SimpleGSON.fromJson(entry, type));
        } catch (JsonParseException e) { // what was read so far is kept, and the old file survives for a person to look at
            log.error("Could not import {} from {}: {}", field, oldFile, e.getMessage());
        }
    }
    private void importItem(T item) { // two names can share one file name; the second is left in the old file rather than overwriting the first
        String name = nameOf.apply(item);
        Path taken = fileOf(name);
        T there = taken == null ? null : read(taken);
        if (there == null || name.equals(nameOf.apply(there))) save(item);
        else log.error("{} was not imported: its file name is already taken by {}", name, nameOf.apply(there));
    }
    public static void retire(String oldFile) { // kept under another name, so nothing is lost and it is never imported twice
        try {
            Path old = SolarHome.pathTo(oldFile);
            if (Files.exists(old)) Files.move(old, old.resolveSibling(old.getFileName() + ".imported"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            log.error("Could not retire {}: {}", oldFile, e.getMessage());
        }
    }
}
