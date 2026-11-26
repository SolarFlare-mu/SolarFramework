package org.solarframework.mail.spring;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.solarframework.core.util.SolarHome;
import org.solarframework.mail.IMailService;
import org.springframework.mail.MailSendException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.solarframework.mail.spring.ScriptedMailService.scriptedMailService;

/** The manager is how hosts reach the outbox: it picks the store from outbox.json, runs the worker, and keeps a letter even before a mailbox exists. */
class MailManagerOutboxTest {
    private Path home;
    private String previousHome;
    private MailManager manager;

    @BeforeEach void useTemporaryHome() throws Exception {
        previousHome = System.getProperty(SolarHome.PROPERTY);
        home = Files.createTempDirectory("mail-outbox");
        System.setProperty(SolarHome.PROPERTY, home.toString());
        SolarHome.forgetDataFolder();
        manager = new MailManager();
    }
    @AfterEach void closeAndRemove() throws Exception {
        manager.close();
        try (Stream<Path> all = Files.walk(home)) { all.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
        if (previousHome == null) System.clearProperty(SolarHome.PROPERTY);
        else System.setProperty(SolarHome.PROPERTY, previousHome);
        SolarHome.forgetDataFolder();
    }

    @Test void noSettingsFileMeansTheFileStore() throws Exception {
        assertInstanceOf(FileMailOutbox.class, manager.getOutbox());
        assertTrue(Files.readString(home.resolve(MailConfig.OUTBOX_FILE)).contains("\"file\""), "the settings file is written so a host can see what to change");
    }

    @Test void kafkaNamedWithoutTheModuleFailsClearly() throws Exception {
        Files.createDirectories(home.resolve(MailConfig.OUTBOX_FILE).getParent());
        Files.writeString(home.resolve(MailConfig.OUTBOX_FILE), "{\"store\":\"kafka\",\"topic\":\"t\"}");
        IllegalStateException e = assertThrows(IllegalStateException.class, manager::getOutbox);
        assertTrue(e.getMessage().contains("kafka-impl"), e.getMessage());
    }

    @Test void queuedEmailIsSentByTheWorker() throws Exception {
        ScriptedMailService main = scriptedMailService(IMailService.DEFAULT);
        manager.addService(main);
        manager.queue(null, "a@b.c", "S", "B");
        waitUntil(() -> main.sent.size() == 1);
        assertEquals(0, waiting().size());
    }

    @Test void queueWorksBeforeAnyMailboxExists() throws Exception {
        manager.queue(null, "a@b.c", "S", "B");
        assertEquals(1, waiting().size());
        ScriptedMailService main = scriptedMailService(IMailService.DEFAULT);
        manager.addService(main);
        manager.resume();
        waitUntil(() -> main.sent.size() == 1);
    }

    @Test void serviceQueueAndResumeGoThroughTheManager() throws Exception {
        manager.addService(scriptedMailService(IMailService.DEFAULT, new MailSendException("down")));
        ScriptedMailService notices = scriptedMailService("notices", new MailSendException("down"), new MailSendException("down"), new MailSendException("down")); // one more than the burst absorbs, so the attempt counts as failed
        manager.addService(notices);
        notices.queue("a@b.c", "S", "B");
        waitUntil(() -> {
            try { return !waiting().isEmpty() && Files.readString(waiting().getFirst()).contains("\"attempts\": 1"); } catch (Exception e) { return false; }
        });
        assertTrue(Files.readString(waiting().getFirst()).contains("\"mailbox\": \"notices\""));
        notices.resume();
        waitUntil(() -> notices.sent.size() == 1);
    }

    @Test void emailOnHealthyMailboxIsNotHeldBySomeoneElsesBackOff() throws Exception {
        ScriptedMailService a = scriptedMailService("A"), b = scriptedMailService("B");
        for (int i = 0; i < 100; i++) a.script(new MailSendException("down"));
        manager.addService(a);
        manager.addService(b);
        manager.queue("A", "a@x.example", "S", "B");
        manager.queue("B", "b@x.example", "S", "B");
        waitUntil(() -> b.sent.size() == 1);
        assertTrue(a.sent.isEmpty());
        assertEquals(1, waiting().size());
    }


    private List<Path> waiting() throws Exception {
        Path folder = home.resolve(MailConfig.OUTBOX_FOLDER);
        if (!Files.isDirectory(folder)) return List.of();
        try (Stream<Path> files = Files.list(folder)) { return files.filter(f -> f.toString().endsWith(".json")).toList(); }
    }
    /** 15 s, not less: the real outbox retries a failing send twice, 2 s apart, before it counts the attempt as failed. */
    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long until = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > until) fail("not within 15 s");
            Thread.sleep(50);
        }
    }
}
