package org.solarframework.kafka.spring;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class KafkaServiceTest {

    @Test
    void aBrokerThatIsDownCostsSecondsNotAnException() { // a caller checking for its server at start-up retries on this; Kafka's own wait is a minute
        KafkaService kafka = new KafkaService("localhost:1", "nobody");
        try {
            assertTimeout(Duration.ofSeconds(15), () -> {
                assertTrue(kafka.request("questions", Map.of("a", 1), Duration.ofSeconds(1)).isEmpty());
                assertTrue(kafka.requestList("questions", "plain text", String.class, Duration.ofSeconds(1)).isEmpty());
                kafka.publish("events", Map.of("a", 1)); // must return, not block the caller
            });
        } finally {
            kafka.close();
        }
    }
}
