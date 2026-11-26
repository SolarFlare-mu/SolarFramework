package org.solarframework.kafka.spring;

import org.solarframework.kafka.IKafkaService;

/**
 * Where the running implementation lives, mirroring {@code DatabaseRegistry} and {@code MailRegistry}.
 * <pre>
 * import static org.solarframework.kafka.spring.KafkaRegistry.SolarKafka;
 * SolarKafka.publish("orders.created", order);
 * List&lt;Vacancy&gt; open = SolarKafka.requestList("data.requests", question, Vacancy.class, Duration.ofSeconds(10));
 * </pre>
 */
public class KafkaRegistry {

    public static IKafkaService SolarKafka;
}
