package org.solarframework.mail.spring;

import jakarta.mail.Address;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.InternetAddress;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.solarframework.kafka.spring.KafkaRegistry;
import org.solarframework.mail.IMailOutbox;
import org.solarframework.mail.IMailOutboxFactory;
import org.solarframework.mail.IMailService;
import org.solarframework.mail.dto.OutboxSettings;
import org.solarframework.mail.dto.QueuedMail;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.mail.MailSendException;
import org.springframework.util.backoff.FixedBackOff;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.solarframework.mail.spring.ScriptedMailService.scriptedMailService;

/** The Kafka store against the delivery contract of KafkaAPI, with no broker: what reaches the server, what waits, what is set aside. */
class KafkaMailOutboxTest {
    private static final String TOPIC = "mail.outgoing", FAILED = TOPIC + ".failed";
    @TempDir Path folder;
    private final InMemoryKafka kafka = new InMemoryKafka();
    private MailManager manager;
    private ScriptedMailService main;
    private FileMailOutbox fallback;
    private KafkaMailOutbox outbox;

    @BeforeEach void start() {
        manager = new MailManager();
        main = scriptedMailService(IMailService.DEFAULT);
        manager.addService(main);
        fallback = new FileMailOutbox(folder, manager::getService, new FixedBackOff(), RetryPolicy.withMaxRetries(0), Clock.systemUTC());
        outbox = new KafkaMailOutbox(kafka, TOPIC, manager, fallback, MailFailures::isPermanent);
        outbox.start();
    }
    @AfterEach void stop() {
        outbox.close();
        manager.close();
        KafkaRegistry.SolarKafka = null;
    }

    @Test void queuedEmailIsSent() {
        outbox.add(QueuedMail.createFor(null, "a@b.c", "S", "B"));
        assertEquals("a@b.c", main.sent.getFirst()[0]);
    }

    @Test void topicsKeepSevenDaysAndRefusedOnesAreCompacted() {
        assertEquals("604800000", kafka.created.get(TOPIC).get("retention.ms"));
        assertEquals("3", kafka.created.get(TOPIC).get("partitions"));
        assertEquals("compact", kafka.created.get(FAILED).get("cleanup.policy"));
    }

    @Test void serverDownIsRetriedNotLost() {
        main.script(new MailSendException("down"));
        outbox.add(QueuedMail.createFor(null, "a@b.c", "S", "B"));
        assertTrue(main.sent.isEmpty());
        assertEquals(1, kafka.waitingOn(TOPIC), "the record must stay uncommitted");
        outbox.resume(null);
        assertEquals(1, main.sent.size());
    }

    @Test void refusedAddressGoesToTheFailedTopicKeyedById() {
        main.script(refused());
        QueuedMail bad = QueuedMail.createFor(null, "bad@x.example", "S", "B");
        outbox.add(bad);
        outbox.add(QueuedMail.createFor(null, "good@x.example", "S", "B"));
        assertEquals(Set.of(bad.id()), kafka.readAll(FAILED, null).keySet(), "keyed by id, or compaction would keep one refused letter per mailbox");
        assertEquals("good@x.example", main.sent.getFirst()[0]);
    }

    @Test void resumeBringsBackRefusedOnesAndTombstonesThem() {
        main.script(refused());
        outbox.add(QueuedMail.createFor(null, "bad@x.example", "S", "B"));
        outbox.resume(null);
        assertEquals(1, main.sent.size());
        assertTrue(kafka.readAll(FAILED, null).isEmpty());
    }

    @Test void resumeOfOneMailboxLeavesTheOthersSetAside() {
        manager.addService(scriptedMailService("A", refused()));
        manager.addService(scriptedMailService("B", refused()));
        outbox.add(QueuedMail.createFor("A", "a@x.example", "S", "B"));
        outbox.add(QueuedMail.createFor("B", "b@x.example", "S", "B"));
        outbox.resume("A");
        assertEquals(1, ((ScriptedMailService) manager.getService("A")).sent.size());
        assertEquals(1, kafka.readAll(FAILED, null).size(), "B's letter is still set aside");
    }

    @Test void brokerDownFallsBackToFiles() throws Exception {
        kafka.unreachable.add(TOPIC);
        assertDoesNotThrow(() -> outbox.add(QueuedMail.createFor(null, "a@b.c", "S", "B")));
        try (Stream<Path> files = Files.list(folder)) { assertEquals(1, files.filter(f -> f.toString().endsWith(".json")).count()); }
    }

    @Test void noMailboxIsRetriedNotRefused() {
        manager.removeService(IMailService.DEFAULT);
        outbox.add(QueuedMail.createFor(null, "a@b.c", "S", "B"));
        assertEquals(1, kafka.waitingOn(TOPIC));
        assertTrue(kafka.readAll(FAILED, null).isEmpty());
    }

    @Test void refusedWhileTheFailedTopicIsUnreachableIsNotLost() {
        kafka.unreachable.add(FAILED);
        main.script(refused());
        outbox.add(QueuedMail.createFor(null, "bad@x.example", "S", "B"));
        assertEquals(1, kafka.waitingOn(TOPIC), "with nowhere to set it aside, it must stay where it is");
    }

    @Test void bodyWithAccentsSurvivesKafka() {
        outbox.add(QueuedMail.createFor(null, "a@b.c", "S", "Réponse de l’agence\nLigne 2"));
        assertEquals("Réponse de l’agence\nLigne 2", main.sent.getFirst()[2]);
    }

    @Test void closeUnsubscribes() {
        outbox.close();
        kafka.send(TOPIC, "", "{}", null);
        assertEquals(1, kafka.waitingOn(TOPIC), "a closed outbox must leave its records to the next member");
    }

    @Test void factoryIsFoundThroughServiceLoader() {
        assertTrue(ServiceLoader.load(IMailOutboxFactory.class).stream().anyMatch(p -> OutboxSettings.KAFKA.equals(p.get().store())));
    }

    @Test void factoryNeedsATopic() {
        KafkaRegistry.SolarKafka = kafka;
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> new KafkaMailOutboxFactory().createFor(new OutboxSettings("kafka", " "), manager, fallback, MailFailures::isPermanent));
        assertTrue(e.getMessage().contains("must name a topic"), e.getMessage());
    }

    @Test void factoryNeedsSolarKafka() {
        KafkaRegistry.SolarKafka = null;
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> new KafkaMailOutboxFactory().createFor(new OutboxSettings("kafka", TOPIC), manager, fallback, MailFailures::isPermanent));
        assertTrue(e.getMessage().contains("SolarKafka") && e.getMessage().contains("kafka-impl"), e.getMessage());
    }

    @Test void factoryBuildsTheKafkaStoreOnSolarKafka() {
        KafkaRegistry.SolarKafka = kafka;
        IMailOutbox built = new KafkaMailOutboxFactory().createFor(new OutboxSettings("kafka", "other.topic"), manager, fallback, MailFailures::isPermanent);
        assertInstanceOf(KafkaMailOutbox.class, built);
    }


    private static MailSendException refused() {
        try {
            return new MailSendException("Failed messages", new SendFailedException("550 no such user", null, null, null, new Address[]{new InternetAddress("bad@x.example")}));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
