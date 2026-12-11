package org.solarframework.json;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.solarframework.core.util.SolarHome;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class JSONFolderTest {
    record Note(String name, String text) implements JSONItem<Note> {}

    private Path home, root;
    private String previousHome;
    private JSONFolder<Note> notes;

    @BeforeEach void setUp() throws IOException {
        previousHome = System.getProperty(SolarHome.PROPERTY);
        home = Files.createTempDirectory("json-folder");
        System.setProperty(SolarHome.PROPERTY, home.toString());
        SolarHome.forgetDataFolder();
        notes = new JSONFolder<>("config/notes", Note.class, Note::name);
        root = SolarHome.pathTo("config/notes");
        notes.save(new Note("Top", "a"));
        notes.save(new Note("Leave sheet", "b"));
        assertNull(notes.changeFolder("add", null, "HR"));
        notes.move("Leave sheet", "HR");
    }
    @AfterEach void tearDown() {
        if (previousHome == null) System.clearProperty(SolarHome.PROPERTY);
        else System.setProperty(SolarHome.PROPERTY, previousHome);
        SolarHome.forgetDataFolder();
    }


    @Test void anItemIsFoundInItsFolderAndItsFolderIsReadFromTheDisk() {
        assertEquals(root.resolve("HR/leave-sheet.json"), notes.fileOf("Leave sheet"));
        assertEquals("b", notes.byName("Leave sheet").text());
        assertEquals("HR", notes.folderOf("Leave sheet"));
        assertEquals("", notes.folderOf("Top"));
        assertEquals(Map.of("Leave sheet", "HR"), notes.placement());
        assertEquals(List.of("Leave sheet", "Top"), notes.all().stream().map(Note::name).toList());
    }
    @Test void savingKeepsItsFolderAndARenameLeavesNoOldFile() {
        assertTrue(notes.save(new Note("Leave sheet", "changed")));
        assertEquals("HR", notes.folderOf("Leave sheet"));
        assertTrue(notes.save(new Note("Days off", "renamed"), "Leave sheet"));
        assertEquals("HR", notes.folderOf("Days off"));
        assertNull(notes.fileOf("Leave sheet"));
    }
    @Test void aRenameTouchingOnlyTheCaseDoesNotDeleteTheFile() {
        assertTrue(notes.save(new Note("LEAVE sheet", "b"), "Leave sheet"));
        assertEquals("LEAVE sheet", notes.byName("LEAVE sheet").name());
    }
    @Test void aNameWithNoLetterOrDigitIsRefused() {
        assertFalse(notes.save(new Note("!!!", "x")));
    }
    @Test void savingTheWholeListRemovesWhatLeftItButNotADamagedFile() throws IOException {
        Files.writeString(root.resolve("damaged.json"), "{ not json");
        notes.saveAll(List.of(new Note("Top", "kept")));
        assertNull(notes.fileOf("Leave sheet"));
        assertEquals("kept", notes.byName("Top").text());
        assertTrue(Files.exists(root.resolve("damaged.json")));
    }
    @Test void movingToAnUnknownFolderMeansTheTop() throws IOException {
        notes.move("Leave sheet", "../outside");
        assertEquals("", notes.folderOf("Leave sheet"));
        assertFalse(Files.exists(root.resolve("../outside")));
    }
    @Test void aNameThatWouldLoseAnItemIsRefusedBeforeSaving() {
        assertNotNull(notes.problemNaming("!!!", null), "no letter or digit means no file name");
        assertNotNull(notes.problemNaming(null, null));
        assertNotNull(notes.problemNaming("leave-sheet", null), "shares the file of Leave sheet");
        assertNotNull(notes.problemNaming("leave-sheet", "Top"), "and a rename may not take it either");
        assertNull(notes.problemNaming("LEAVE sheet", "Leave sheet"), "its own file is no clash");
        assertNull(notes.problemNaming("Fresh", null));
        assertNotNull(notes.problemNaming("Fresh\nline", null), "a line break would sit inside a file name");
        assertNotNull(notes.problemNaming("Fresh\ttab", null));
    }
    @Test void aFileDeeperThanOneFolderIsNotPartOfTheList() throws IOException {
        Files.writeString(Files.createDirectory(root.resolve("HR/Old")).resolve("deep.json"), "{\"name\":\"deep\"}");
        assertNull(notes.fileOf("deep"));
    }
    @Test void aPathLeavingTheListIsNeverAFolderOfIt() throws IOException {
        Files.createDirectories(home.resolve("config/outside"));
        assertTrue(notes.holds("HR"));
        for (String escape : List.of("../outside", "..", ".", "HR/..", home.toString(), "a*b\0")) assertFalse(notes.holds(escape), escape);
    }
    @Test void aFolderNameThatCouldEscapeOrClashIsRefused() throws IOException {
        for (String bad : List.of("../outside", "a/b", ".hidden", "HR", "")) assertNotNull(notes.changeFolder("add", null, bad), bad);
        assertFalse(Files.exists(root.resolve("../outside")));
        assertNull(notes.changeFolder("add", null, "  Finance Team "));
        assertTrue(notes.holds("Finance Team"));
    }
    @Test void renamingAFolderKeepsWhatItHolds() throws IOException {
        assertNull(notes.changeFolder("rename", "HR", "People"));
        assertEquals("People", notes.folderOf("Leave sheet"));
        assertNotNull(notes.changeFolder("rename", "Gone", "Other"));
    }
    @Test void onlyAnEmptyFolderCanBeRemoved() throws IOException {
        assertNotNull(notes.changeFolder("remove", "HR", null));
        notes.move("Leave sheet", "");
        assertNull(notes.changeFolder("remove", "HR", null));
        assertFalse(notes.holds("HR"));
    }
    /** The reason for keeping one file per item: damage stays in the item it hit. */
    @Test void oneDamagedFileCostsThatItemAndNoOther() throws IOException {
        Files.writeString(root.resolve("top.json"), "{ not json");
        assertEquals(List.of("Leave sheet"), notes.all().stream().map(Note::name).toList());
        assertEquals("b", notes.byName("Leave sheet").text());
        assertNull(notes.byName("Top"));
    }
    @Test void anImportNeverOverwritesADifferentItemSharingItsFileName() throws IOException {
        Files.writeString(home.resolve("config/shared.json"), "{\"notes\":[{\"name\":\"a/b\",\"text\":\"first\"},{\"name\":\"a-b\",\"text\":\"second\"}]}");
        notes.importFrom("config/shared.json", "notes");
        assertEquals("first", notes.byName("a/b").text());
        assertNull(notes.byName("a-b"));
    }
    @Test void aDamagedOldFileImportsNothingAndDoesNotThrow() throws IOException {
        Files.writeString(home.resolve("config/shared.json"), "{ not json");
        notes.importFrom("config/shared.json", "notes");
        assertEquals(2, notes.all().size());
    }
    @Test void aListInOneSharedFileIsImportedOnceAndTheFileKept() throws IOException {
        Path old = home.resolve("config/shared.json");
        Files.writeString(old, "{\"notes\":[{\"name\":\"Imported\",\"text\":\"c\"}],\"other\":[]}");
        notes.importFrom("config/shared.json", "notes");
        JSONFolder.retire("config/shared.json");
        assertEquals("c", notes.byName("Imported").text());
        assertFalse(Files.exists(old));
        assertTrue(Files.exists(home.resolve("config/shared.json.imported")));
        notes.importFrom("config/shared.json", "notes"); // nothing there any more, so nothing happens
        JSONFolder.retire("config/shared.json");
        assertTrue(Files.exists(home.resolve("config/shared.json.imported")));
    }
}
