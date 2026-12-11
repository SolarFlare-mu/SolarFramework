package org.solarframework.core.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SafeFolderTest {

    /** The path comes from a browser: climbing out with "..", naming another disk location, or naming the folder itself must all be refused before anything is touched. */
    @Test
    void aPathThatLeavesTheFolderIsRefused(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectory(dir.resolve("app")), secret = Files.writeString(dir.resolve("secret.txt"), "keep");
        SafeFolder folder = new SafeFolder(home);
        assertThrows(IllegalArgumentException.class, () -> folder.readText("../secret.txt"));
        assertThrows(IllegalArgumentException.class, () -> folder.writeText("sub/../../secret.txt", "gone"));
        assertThrows(IllegalArgumentException.class, () -> folder.delete(secret.toString()));
        assertThrows(IllegalArgumentException.class, () -> folder.delete(""));
        assertEquals("keep", Files.readString(secret));
        assertTrue(Files.isDirectory(home));
    }

    @Test
    void aNameTheFileSystemCannotHoldIsRefusedInPlainWords(@TempDir Path dir) {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> new SafeFolder(dir).readText("a\u0000b"));
        assertFalse(refused.getMessage().contains("index"));
    }

    /** A leading slash is the folder's own top, not the disk's, and a file is written with the folders above it. */
    @Test
    void filesAreWrittenReadListedAndDeletedInside(@TempDir Path dir) throws Exception {
        SafeFolder folder = new SafeFolder(dir);
        folder.writeText("/config/mail/box.json", "{}");
        folder.writeText("b.env", "KEY=1");
        folder.writeText("A.txt", "a");
        assertEquals("{}", folder.readText("config\\mail\\box.json"));
        assertEquals(List.of("config", "A.txt", "b.env"), folder.list("").stream().map(SafeFolder.Entry::name).toList());
        assertEquals("config/mail", folder.list("config").get(0).path());
        folder.delete("config");
        assertFalse(Files.exists(dir.resolve("config")));
    }

    @Test
    void aBinaryOrOversizedFileIsNotHandedOverAsText(@TempDir Path dir) throws Exception {
        Files.write(dir.resolve("app.jar"), new byte[]{80, 75, 0, 4});
        Files.write(dir.resolve("big.log"), new byte[SafeFolder.EDITABLE + 1]);
        SafeFolder folder = new SafeFolder(dir);
        assertThrows(IllegalArgumentException.class, () -> folder.readText("app.jar"));
        assertThrows(IllegalArgumentException.class, () -> folder.readText("big.log"));
    }
}
