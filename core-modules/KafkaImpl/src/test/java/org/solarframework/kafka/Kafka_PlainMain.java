package org.solarframework.kafka;

import org.solarframework.kafka.spring.KafkaService;

import java.time.Duration;
import java.time.LocalDateTime;

import static org.solarframework.kafka.spring.KafkaRegistry.SolarKafka;

/**
 * Kafka with no application context anywhere - building the service is the whole of the setup, which is what a plugin
 * carrying this module does too. Asks itself a question and answers it. Needs a broker on localhost:9092.
 */
public class Kafka_PlainMain {

    static void main(String[] args) {
        new KafkaService("localhost:9092", "plain-demo");
        SolarKafka.answer("demo.time", "plain-demo", 1, _ -> LocalDateTime.now().toString());
        System.out.println(SolarKafka.request("demo.time", "now?", Duration.ofSeconds(10)).orElse("no answer"));
        SolarKafka.close();
    }
}
