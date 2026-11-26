package org.solarframework.mail.spring;

import jakarta.mail.Address;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.InternetAddress;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailSendException;

import static org.junit.jupiter.api.Assertions.*;

/** Only a refusal that no retry can change is permanent; when unsure it is temporary, since dropping a deliverable letter is worse than retrying a refused one. */
class MailFailuresTest {

    @Test void parseExceptionIsPermanent() { assertTrue(MailFailures.isPermanent(new MailParseException("bad address"))); }

    @Test void invalidAddressIsPermanent() throws Exception {
        SendFailedException refused = new SendFailedException("550 no such user", null, null, null, new Address[]{new InternetAddress("bad@x.example")});
        assertTrue(MailFailures.isPermanent(new MailSendException("Failed messages", refused)));
    }

    @Test void wrongPasswordIsTemporary() { assertFalse(MailFailures.isPermanent(new MailAuthenticationException("535 bad credentials"))); }

    @Test void connectionTroubleIsTemporary() { assertFalse(MailFailures.isPermanent(new MailSendException("timeout"))); }

    @Test void unknownIsTemporary() { assertFalse(MailFailures.isPermanent(new RuntimeException())); }
}
