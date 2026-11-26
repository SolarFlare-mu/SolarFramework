package org.solarframework.mail;

import org.solarframework.mail.spring.MailManager;

import static org.solarframework.mail.spring.MailRegistry.SolarMailManager;

/**
 * The mailer with no application context anywhere - building the manager and naming one mailbox is the whole of the
 * setup, which is what a plugin carrying this module does too. Needs an SMTP server on localhost:1025 (Mailpit, MailHog).
 */
public class Mail_PlainMain {

    static void main(String[] args) {
        IMailService mailbox = new MailManager().makeNewService(IMailService.DEFAULT, "localhost", 1025, "demo", "demo", "demo@localhost");
        mailbox.setAuth(false);
        mailbox.setStartTls(false);
        SolarMailManager.getDefaultService().send("loic@localhost", "Hello", "Sent with no application context.");
    }
}
