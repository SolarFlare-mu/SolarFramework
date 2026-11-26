package org.solarframework.mail;

import org.solarframework.mail.dto.MailboxDefinition;

import java.util.List;
import java.util.Set;

/** Every mailbox the installation posts from, read and written as one JSON file, as {@code IDatabaseManager} holds its data sources. */
public interface IMailManager {

    /** The one named "Default" if there is one, otherwise the first registered, otherwise null. */
    IMailService getDefaultService();

    /** An unknown name falls back to the default, so a caller naming a mailbox somebody removed still posts. */
    IMailService getService(String name);

    boolean hasService(String name);
    Set<IMailService> getServices();
    boolean addService(IMailService service);
    boolean removeService(String name);
    boolean renameService(String oldName, String newName);
    List<MailboxDefinition> getMailboxDefinitions();

    /** Copies the default's port, authentication and TLS, which is all a second mailbox on the same server needs. */
    IMailService makeNewService(String name, String host, String username, String password, String from);

    IMailService makeNewService(String name, String host, int port, String username, String password, String from);

    /** The file becomes the whole truth: a mailbox it does not name stops existing. */
    void LoadFromFile();
    void SaveAsFile();
    /** Keeps the letter until the mailbox's server takes it, even before any mailbox exists. A null mailbox means the default; a removed one falls back to it, as {@link #getService} does. */
    void queue(String mailbox, String to, String subject, String body);
    /** Tries every waiting letter now, and gives every refused one another chance. */
    void resume();
    IMailOutbox getOutbox();
}
