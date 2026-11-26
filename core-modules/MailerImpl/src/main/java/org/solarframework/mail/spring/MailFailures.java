package org.solarframework.mail.spring;

import jakarta.mail.SendFailedException;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailSendException;

/**
 * Tells a letter no retry can deliver from a server that is only unavailable. Only a refused or unreadable address is
 * permanent; anything unclear is temporary, because retrying a refused letter costs a log line while dropping a
 * deliverable one loses it.
 */
public final class MailFailures {
    private MailFailures() {}

    public static boolean isPermanent(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof MailParseException) return true;
            if (t instanceof SMTPAddressFailedException a) return a.getReturnCode() >= 500; // a 4xx on one address is the server asking to try later
            if (t instanceof SendFailedException s && s.getInvalidAddresses() != null && s.getInvalidAddresses().length > 0) return true;
            if (t instanceof MailSendException m) for (Exception f : m.getFailedMessages().values()) if (isPermanent(f)) return true; // JavaMailSenderImpl reports per letter here, not as the cause
        }
        return false;
    }
}
