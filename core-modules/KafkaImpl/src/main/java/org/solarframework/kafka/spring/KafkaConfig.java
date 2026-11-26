package org.solarframework.kafka.spring;

import org.solarframework.kafka.IKafkaService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.solarframework.kafka.spring.KafkaRegistry.SolarKafka;

/**
 * The Spring way in, reading the broker from Spring Boot's own property. The application's name names its reply topic.
 * Built every time, like the database manager: a host that had to talk to Kafka before Spring started (to check its
 * server is up) closes that service first, or it keeps running and reads this one's reply topic.
 */
@Configuration
public class KafkaConfig {

    @Bean(destroyMethod = "close")
    public IKafkaService solarKafka(@Value("${spring.kafka.bootstrap-servers:localhost:9092}") String servers, @Value("${spring.application.name:solar}") String applicationName) {
        return new KafkaService(servers, applicationName.toLowerCase());
    }
}
