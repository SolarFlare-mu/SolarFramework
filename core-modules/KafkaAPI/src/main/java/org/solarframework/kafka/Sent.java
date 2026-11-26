package org.solarframework.kafka;

/** Where the broker put a message: what Spring's {@code SendResult} says, without a Kafka type, so this module stays library-free. */
public record Sent(String topic, int partition, long offset) {}
