package org.solarframework.mail.spring;

import org.solarframework.kafka.IKafkaService;
import org.solarframework.kafka.spring.KafkaRegistry;
import org.solarframework.mail.IMailManager;
import org.solarframework.mail.IMailOutbox;
import org.solarframework.mail.IMailOutboxFactory;
import org.solarframework.mail.dto.OutboxSettings;

import java.util.function.Predicate;

/**
 * The Kafka store, on the broker the host already gave {@code KafkaRegistry.SolarKafka}. kafka-api is optional here:
 * without it on the classpath, naming the kafka store is an error that says what to add, never a fall-back to files.
 */
public class KafkaMailOutboxFactory implements IMailOutboxFactory {
    @Override public String store() { return OutboxSettings.KAFKA; }

    @Override public IMailOutbox createFor(OutboxSettings settings, IMailManager manager, IMailOutbox fallback, Predicate<Throwable> isRefused) {
        if (settings.topic() == null || settings.topic().isBlank()) throw new IllegalStateException(MailConfig.OUTBOX_FILE + " must name a topic when the store is kafka: two apps on one broker sharing one would each send the other's mail");
        try {
            IKafkaService kafka = KafkaRegistry.SolarKafka;
            if (kafka == null) throw new IllegalStateException(MailConfig.OUTBOX_FILE + " names the kafka store, but KafkaRegistry.SolarKafka is not set: add kafka-impl (its KafkaConfig sets it), or set it before the mailboxes load");
            return new KafkaMailOutbox(kafka, settings.topic().trim(), manager, fallback, isRefused);
        } catch (NoClassDefFoundError e) {
            throw new IllegalStateException(MailConfig.OUTBOX_FILE + " names the kafka store, but kafka-api is not on the classpath: add kafka-impl", e);
        }
    }
}
