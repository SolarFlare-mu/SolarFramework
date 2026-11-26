package org.solarframework.mail.spring;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.solarframework.kafka.IKafkaService;
import org.solarframework.mail.IMailManager;
import org.solarframework.mail.IMailOutbox;
import org.solarframework.mail.IMailService;
import org.solarframework.mail.dto.QueuedMail;

import java.time.Duration;
import java.util.Map;
import java.util.function.Predicate;

import static org.solarframework.json.JSONItem.SimpleGSON;

/**
 * Queued letters as records on a topic of {@code SolarKafka}'s broker, committed only once their server took them. A
 * server that is down leaves the record uncommitted and retried, waiting 1 minute, doubling up to 30; a refused address
 * goes to {@code <topic>.failed}, compacted and keyed by the letter's id. When Kafka does not take a letter it waits in
 * the file store instead. Kafka keeps a record for the topic's retention whether or not it was sent: seven days here.
 */
public class KafkaMailOutbox implements IMailOutbox {
    private static final Logger log = LoggerFactory.getLogger(KafkaMailOutbox.class);
    private static final Duration WAIT = Duration.ofSeconds(6);
    private static final String SEVEN_DAYS = String.valueOf(Duration.ofDays(7).toMillis());

    private final IKafkaService kafka;
    private final String topic, failed;
    private final IMailManager manager;
    private final IMailOutbox fallback;
    private final Predicate<Throwable> isRefused;

    public KafkaMailOutbox(IKafkaService kafka, String topic, IMailManager manager, IMailOutbox fallback, Predicate<Throwable> isRefused) {
        this.kafka = kafka;
        this.topic = topic;
        this.failed = topic + ".failed";
        this.manager = manager;
        this.fallback = fallback;
        this.isRefused = isRefused;
    }

    @Override public void add(QueuedMail mail) {
        if (kafka.send(topic, keyOf(mail), SimpleGSON.toJson(mail), WAIT)) return;
        log.warn("Kafka did not take \"{}\" to {}; kept on disk instead", mail.subject(), mail.to());
        fallback.add(mail);
    }
    /** Three partitions, so one mailbox backing off holds up only the mailboxes that share its partition. */
    @Override public void start() {
        kafka.createTopic(topic, 3, Map.of("retention.ms", SEVEN_DAYS));
        kafka.createTopic(failed, 1, Map.of("cleanup.policy", "compact"));
        kafka.subscribeUntilHandled(topic, topic + ".sender", 3, this::deliver, Duration.ofMinutes(1), Duration.ofMinutes(30));
    }
    /** Throwing is how a letter stays: the record is not committed and comes back after the back-off. */
    private void deliver(String key, String value) {
        QueuedMail m = read(value);
        if (m == null) {
            log.warn("A record on {} could not be read as a letter; skipped", topic);
            return;
        }
        IMailService box = manager.getService(m.mailbox());
        if (box == null) throw new IllegalStateException("No mailbox to send \"" + m.subject() + "\" through yet");
        try {
            box.send(m.to(), m.subject(), m.body());
        } catch (RuntimeException e) {
            if (!isRefused.test(e)) throw e;
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (!kafka.send(failed, m.id(), SimpleGSON.toJson(m.withFailedAttempt(reason)), WAIT)) throw new IllegalStateException("\"" + m.subject() + "\" was refused and could not be set aside in " + failed, e); // kept where it is rather than lost
            log.warn("The server refused \"{}\" to {} through {} ({}); kept in {} until resumed", m.subject(), m.to(), box.getName(), reason, failed);
        }
    }
    /** A tombstone follows each letter put back, so compaction drops it from the failed topic. */
    @Override public void resume(String mailbox) {
        kafka.retryNow(topic);
        for (Map.Entry<String, String> e : kafka.readAll(failed, WAIT).entrySet()) {
            QueuedMail m = read(e.getValue());
            if (m == null || (mailbox != null && !mailbox.equals(m.mailbox()))) continue;
            if (kafka.send(topic, keyOf(m), e.getValue(), WAIT)) kafka.send(failed, e.getKey(), null, WAIT);
        }
    }
    @Override public void close() { kafka.unsubscribe(topic); }

    private static String keyOf(QueuedMail m) { return m.mailbox() == null ? "" : m.mailbox(); }
    private static QueuedMail read(String json) {
        try {
            QueuedMail m = SimpleGSON.fromJson(json, QueuedMail.class);
            return m == null || m.id() == null || m.to() == null ? null : m;
        } catch (Exception e) {
            return null;
        }
    }
}
