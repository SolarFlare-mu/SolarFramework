package org.solarframework.mail;

import org.solarframework.mail.dto.OutboxSettings;

import java.util.function.Predicate;

/** A store other than files, found through {@link java.util.ServiceLoader} so the mailer never depends on the module that provides it. */
public interface IMailOutboxFactory {
    /** The value of {@code store} in {@code outbox.json} that picks this one. */
    String store();
    /** The fallback keeps an email this store cannot take right now; isRefused tells a refused address from a server that is only down, which only the mail implementation can. */
    IMailOutbox createFor(OutboxSettings settings, IMailManager manager, IMailOutbox fallback, Predicate<Throwable> isRefused);
}
