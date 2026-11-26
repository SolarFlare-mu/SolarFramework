package org.solarframework.mail;

import org.junit.jupiter.api.Test;
import org.solarframework.mail.dto.MailboxDefinition;
import org.solarframework.mail.dto.OutboxSettings;
import org.solarframework.mail.dto.QueuedMail;
import org.solarframework.mail.spring.MailRegistry;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

/** A queued email is a value that travels to disk or a topic and back, so what it is made with and what it refuses matter more than how it is stored. */
class QueuedMailTest {

    @Test void createForFillsIdTimeAndNoAttempts() {
        QueuedMail mail = QueuedMail.createFor("notices", "a@b.c", "S", "B");
        assertFalse(mail.id().isBlank());
        assertEquals(0, mail.attempts());
        assertNull(mail.lastError());
        assertTrue(Duration.between(mail.queuedAt(), Instant.now()).abs().toSeconds() < 5);
        assertNotEquals(mail.id(), QueuedMail.createFor("notices", "a@b.c", "S", "B").id(), "two emails must never share an id");
    }

    @Test void blankRecipientIsRefusedAtOnce() {
        assertThrows(IllegalArgumentException.class, () -> QueuedMail.createFor(null, null, "S", "B"));
        assertThrows(IllegalArgumentException.class, () -> QueuedMail.createFor(null, "", "S", "B"));
        assertThrows(IllegalArgumentException.class, () -> QueuedMail.createFor(null, "  ", "S", "B"));
    }

    @Test void withFailedAttemptCountsAndKeepsTheRest() {
        QueuedMail mail = QueuedMail.createFor("notices", "a@b.c", "S", "B");
        QueuedMail failed = mail.withFailedAttempt("timeout");
        assertEquals(1, failed.attempts());
        assertEquals("timeout", failed.lastError());
        assertEquals(mail.id(), failed.id());
        assertEquals(mail.to(), failed.to());
        assertEquals(mail.body(), failed.body());
    }

    @Test void settingsDefaultToTheFileStore() {
        assertEquals(OutboxSettings.FILE, new OutboxSettings(null, null).store());
        assertEquals(OutboxSettings.FILE, new OutboxSettings(" ", null).store());
    }

    @Test void queueWithNoManagerIsRefusedNotDropped() {
        IMailManager previous = MailRegistry.SolarMailManager;
        MailRegistry.SolarMailManager = null;
        try {
            assertThrows(IllegalStateException.class, () -> mailbox().queue("a@b.c", "S", "B"));
        } finally {
            MailRegistry.SolarMailManager = previous;
        }
    }

    private static IMailService mailbox() {
        return new IMailService() {
            @Override public String getName() { return DEFAULT; }
            @Override public void setName(String name) {}
            @Override public String getHost() { return null; }
            @Override public void setHost(String host) {}
            @Override public int getPort() { return 0; }
            @Override public void setPort(int port) {}
            @Override public String getUsername() { return null; }
            @Override public void setUsername(String username) {}
            @Override public String getPassword() { return null; }
            @Override public void setPassword(String password) {}
            @Override public boolean isAuth() { return false; }
            @Override public void setAuth(boolean auth) {}
            @Override public boolean isStartTls() { return false; }
            @Override public void setStartTls(boolean startTls) {}
            @Override public String getFrom() { return null; }
            @Override public void setFrom(String from) {}
            @Override public void send(String to, String subject, String body) {}
            @Override public boolean isAvailable() { return false; }
            @Override public MailboxDefinition definition() { return null; }
        };
    }
}
