package org.solarframework.mail.spring;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.solarframework.mail.IMailService;
import org.solarframework.core.util.SolarHome;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.solarframework.mail.spring.MailRegistry.DefaultMailService;
import static org.solarframework.mail.spring.MailRegistry.SolarMailManager;

/** The mailboxes must survive the round trip through the config file, since that file is what an installation actually posts from after its first run. */
class MailConfigFileTest {

    private Path home, file;
    private String previousHome;

    @BeforeEach void makeFile() throws Exception {
        previousHome = System.getProperty(SolarHome.PROPERTY);
        home = Files.createTempDirectory("mail-config");
        System.setProperty(SolarHome.PROPERTY, home.toString());
        SolarHome.forgetDataFolder();
        file = home.resolve(MailConfig.FILE);
    }
    /** Loading also starts the outbox, whose worker holds a lock file Windows will not delete, and writes outbox.json beside the mailboxes. */
    @AfterEach void removeFile() throws Exception {
        if (SolarMailManager instanceof MailManager last) last.close();
        try (Stream<Path> all = Files.walk(home)) { all.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
        if (previousHome == null) System.clearProperty(SolarHome.PROPERTY);
        else System.setProperty(SolarHome.PROPERTY, previousHome);
        SolarHome.forgetDataFolder();
    }


    @Test void savesAndReloadsEveryMailbox() {
        MailManager manager = new MailManager();
        manager.makeNewService(IMailService.DEFAULT, "smtp.example.com", 587, "agency@example.com", "secret", "no-reply@example.com").setStartTls(false);
        manager.makeNewService("notices", "smtp.other.com", 25, "notices@other.com", "pass", null);
        manager.SaveAsFile();

        MailManager reloaded = new MailManager();
        reloaded.LoadFromFile();
        assertEquals(2, reloaded.getServices().size());
        assertTrue(reloaded.getDefaultService().isDefault(), "the mailbox named Default must still be the default one");
        assertEquals("smtp.other.com", reloaded.getService("notices").getHost());
        assertEquals(25, reloaded.getService("notices").getPort());
        assertEquals("no-reply@example.com", reloaded.getDefaultService().getFrom());
        assertFalse(reloaded.getDefaultService().isStartTls(), "a setting turned off must not come back on");
    }

    /** A mailbox removed on a managing screen must not return on the next start - which is why loading clears first. */
    @Test void aRemovedMailboxDoesNotComeBack() {
        MailManager manager = new MailManager();
        manager.makeNewService(IMailService.DEFAULT, "smtp.example.com", 587, "agency@example.com", "secret", null);
        manager.makeNewService("notices", "smtp.other.com", 25, "notices@other.com", "pass", null);
        manager.SaveAsFile();

        manager.removeService("notices");
        manager.SaveAsFile();
        manager.LoadFromFile();
        assertFalse(manager.hasService("notices"));
        assertEquals(1, manager.getServices().size());
    }

    /** No file yet is the ordinary first run: it is written from what the manager holds rather than emptying it. */
    @Test void aMissingFileIsWrittenFromWhatIsAlreadyThere() {
        MailManager manager = new MailManager();
        manager.makeNewService(IMailService.DEFAULT, "smtp.example.com", 587, "agency@example.com", "secret", null);
        manager.LoadFromFile();
        assertNotNull(MailConfig.mailboxFiles().fileOf(IMailService.DEFAULT));
        assertEquals(1, manager.getServices().size());
        assertEquals("smtp.example.com", manager.getDefaultService().getHost());
    }

    /** What an installation already wrote in the one shared file must come across, and that file must survive under another name. */
    @Test void theOldSharedFileIsImportedOnceAndKept() throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"mailboxes\":[{\"name\":\"notices\",\"host\":\"smtp.other.com\",\"port\":25,\"username\":\"n@other.com\",\"password\":\"pass\",\"from\":\"n@other.com\",\"auth\":true,\"startTls\":false}]}");

        MailManager manager = new MailManager();
        manager.LoadFromFile();

        assertEquals("smtp.other.com", manager.getService("notices").getHost());
        assertFalse(manager.getService("notices").isStartTls());
        assertFalse(Files.exists(file));
        assertTrue(Files.exists(home.resolve(MailConfig.FILE + ".imported")));
    }

    /** The default falls to whatever is left, so a caller naming no mailbox never gets null while one still exists. */
    @Test void removingTheDefaultPromotesAnother() {
        MailManager manager = new MailManager();
        manager.makeNewService(IMailService.DEFAULT, "smtp.example.com", 587, "agency@example.com", "secret", null);
        manager.makeNewService("notices", "smtp.other.com", 25, "notices@other.com", "pass", null);
        manager.removeService(IMailService.DEFAULT);
        assertEquals("notices", manager.getDefaultService().getName());
        assertSame(manager.getDefaultService(), manager.getService("nobody registered this"));
    }

    @Test void closingRemovesTheManagersRegistrations() {
        MailManager manager = new MailManager();
        manager.makeNewService(IMailService.DEFAULT, "smtp.example.com", 587, "agency@example.com", "secret", null);

        manager.close();
        manager.close();

        assertTrue(manager.getServices().isEmpty());
        assertNull(manager.getDefaultService());
        assertNull(SolarMailManager);
        assertNull(DefaultMailService);
    }
}
