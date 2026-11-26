package org.solarframework.mail.dto;

/** Where queued email waits, as stored in {@code config/mail/outbox.json}: the file store unless it names another. The Kafka store's broker is {@code SolarKafka}'s, so only its topic is here. */
public record OutboxSettings(String store, String topic) {
    public static final String FILE = "file", KAFKA = "kafka";

    public OutboxSettings { store = store == null || store.isBlank() ? FILE : store.trim(); }
}
