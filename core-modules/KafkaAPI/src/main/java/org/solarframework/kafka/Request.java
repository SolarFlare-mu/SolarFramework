package org.solarframework.kafka;

/** One question of a batch for {@link IKafkaService#requestAllAsync}: the topic it goes to and the message, sent as {@link IKafkaService#request} sends it. */
public record Request(String topic, Object message) {}
