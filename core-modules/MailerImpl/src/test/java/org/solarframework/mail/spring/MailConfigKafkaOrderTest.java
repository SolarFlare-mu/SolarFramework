package org.solarframework.mail.spring;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.solarframework.core.util.SolarHome;
import org.solarframework.kafka.IKafkaService;
import org.solarframework.kafka.spring.KafkaRegistry;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.solarframework.mail.spring.MailRegistry.SolarMailManager;

/** Spring creates unrelated beans in whatever order it likes; the mailboxes must not load before the host's Kafka service exists. */
class MailConfigKafkaOrderTest {
    private Path home;
    private String previousHome;

    @BeforeEach void kafkaStoreChosen() throws Exception {
        previousHome = System.getProperty(SolarHome.PROPERTY);
        home = Files.createTempDirectory("mail-kafka-order");
        System.setProperty(SolarHome.PROPERTY, home.toString());
        SolarHome.forgetDataFolder();
        Files.createDirectories(home.resolve(MailConfig.OUTBOX_FILE).getParent());
        Files.writeString(home.resolve(MailConfig.OUTBOX_FILE), "{\"store\":\"kafka\",\"topic\":\"app.mail\"}");
        KafkaRegistry.SolarKafka = null;
    }
    @AfterEach void cleanUp() throws Exception {
        KafkaRegistry.SolarKafka = null;
        try (Stream<Path> all = Files.walk(home)) { all.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
        if (previousHome == null) System.clearProperty(SolarHome.PROPERTY);
        else System.setProperty(SolarHome.PROPERTY, previousHome);
        SolarHome.forgetDataFolder();
    }

    @Test void mailboxesRegisteredBeforeKafkaStillGetTheKafkaStore() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(MailConfig.class, HostKafka.class); // the mail bean first: the order that used to fail
            context.refresh();
            assertInstanceOf(KafkaMailOutbox.class, SolarMailManager.getOutbox());
        }
    }

    /** What KafkaImpl's KafkaConfig does: build the service and put it in SolarKafka. */
    @Configuration static class HostKafka {
        @Bean IKafkaService solarKafka() { return KafkaRegistry.SolarKafka = new InMemoryKafka(); }
    }
}
