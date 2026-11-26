package org.solarframework.kafka.spring;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Tag("live")
class KafkaServiceLiveTest { // a broker on localhost:9092, e.g. the one SolarERP starts
    private static final String SERVERS = "localhost:9092";

    @Test
    void aQuestionIsAnsweredAndItsAnswerReadAsRecords() {
        assumeTrue(brokerIsUp());
        String topic = "live-test.questions." + UUID.randomUUID();
        KafkaService answerer = new KafkaService(SERVERS, "live-answerer"), asker = new KafkaService(SERVERS, "live-asker-" + UUID.randomUUID());
        try {
            answerer.answer(topic, "live-test", 1, question -> question.contains("one") ? "{\"Name\":\"Ada\",\"age\":36}" : "[{\"name\":\"Ada\",\"Age\":36}]");
            Optional<Person> one = asker.requestOne(topic, Map.of("ask", "one"), Person.class, Duration.ofSeconds(20)); // the first question waits for the answerer's partitions
            List<Person> all = asker.requestList(topic, Map.of("ask", "all"), Person.class, Duration.ofSeconds(10));
            assertEquals(Optional.of(new Person("Ada", 36)), one); // field case differs from the record's: read regardless
            assertEquals(List.of(new Person("Ada", 36)), all);
        } finally {
            answerer.close();
            asker.close();
        }
    }
    @Test
    void aPublishedMessageReachesItsSubscriber() throws Exception {
        assumeTrue(brokerIsUp());
        String topic = "live-test.events." + UUID.randomUUID();
        BlockingQueue<String> received = new ArrayBlockingQueue<>(1);
        KafkaService kafka = new KafkaService(SERVERS, "live-events");
        try {
            kafka.subscribe(topic, "live-test-" + UUID.randomUUID(), received::add);
            kafka.publish(topic, Map.of("event", "created"));
            assertEquals("{\"event\":\"created\"}", received.poll(30, TimeUnit.SECONDS));
        } finally {
            kafka.close();
        }
    }

    private static boolean brokerIsUp() {
        try (Socket ignored = new Socket("localhost", 9092)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }
    record Person(String name, int age) {}
}
