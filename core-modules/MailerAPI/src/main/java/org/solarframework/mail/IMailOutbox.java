package org.solarframework.mail;

import org.solarframework.mail.dto.QueuedMail;

/** Where queued email waits until its server takes it: retried for as long as it takes, set aside only when the server refuses the address. */
public interface IMailOutbox extends AutoCloseable {
    /** Never throws for a server or broker problem: the email is kept either way. */
    void add(QueuedMail mail);
    /** Tries the mailbox's waiting email now and gives its refused email another chance; null means every mailbox. */
    void resume(String mailbox);
    void start();
    @Override void close();
}
