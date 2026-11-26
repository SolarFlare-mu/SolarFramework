package org.solarframework.mail.dto;

import java.time.Instant;
import java.util.UUID;

/** One email waiting for its server. A null mailbox means the default one, resolved when it is sent rather than when it is queued. */
public record QueuedMail(String id, String mailbox, String to, String subject, String body, Instant queuedAt, int attempts, String lastError) {

    /** Refuses a blank recipient here, since an email with nobody to go to would otherwise wait forever. */
    public static QueuedMail createFor(String mailbox, String to, String subject, String body) {
        if (to == null || to.isBlank()) throw new IllegalArgumentException("A queued email needs a recipient");
        return new QueuedMail(UUID.randomUUID().toString(), mailbox, to, subject, body, Instant.now(), 0, null);
    }

    public QueuedMail withFailedAttempt(String error) { return new QueuedMail(id, mailbox, to, subject, body, queuedAt, attempts + 1, error); }
}
