package org.solarframework.mail.spring;

import org.solarframework.core.util.SolarHome;
import org.solarframework.json.JSONFolder;
import org.solarframework.mail.IMailManager;
import org.solarframework.mail.IMailService;
import org.solarframework.mail.dto.MailboxDefinition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationContext;
import org.springframework.util.ClassUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Files;

/**
 * The Spring way in. The properties seed the default mailbox on a first run; the file has the last word after that,
 * which is how a mailbox added on a screen survives a restart and a removed one stays removed.
 */
@Configuration
public class MailConfig {

    /** The one file the mailboxes used to share; {@link #mailboxFiles} imports it on the first load and keeps it under another name. */
    public static final String FILE = "config/mail/mailboxes.json";
    private static final String MAILBOXES = "config/mail/mailboxes"; // one folder per area under config/, so everything the mailboxes own is in config/mail/
    public static JSONFolder<MailboxDefinition> mailboxFiles() { return new JSONFolder<>(MAILBOXES, MailboxDefinition.class, MailboxDefinition::name); }
    /** Which store queued letters wait in; the letters themselves wait in the folder, and refused ones in its {@code failed/}. */
    public static final String OUTBOX_FILE = "config/mail/outbox.json", OUTBOX_FOLDER = "config/mail/outbox";
    private static final String KAFKA_SERVICE = "org.solarframework.kafka.IKafkaService";

    /** Seeding is gated on there being no file yet because {@link MailManager#LoadFromFile} clears and rebuilds from the file: on any later start the seeded mailbox is added and thrown away in the same breath. */
    @Bean(destroyMethod = "close")
    public IMailManager solarMailManager(@Value("${spring.mail.host:#{null}}") String host, @Value("${spring.mail.port:587}") int port, @Value("${spring.mail.username:#{null}}") String username, @Value("${spring.mail.password:#{null}}") String password, @Value("${spring.mail.properties.mail.smtp.auth:true}") boolean auth, @Value("${spring.mail.properties.mail.smtp.starttls.enable:true}") boolean startTls, ApplicationContext context) {
        // The Kafka store reads SolarKafka, which KafkaConfig's bean sets: asked for first, since Spring otherwise builds the two in any order. By name, as kafka-api is optional.
        if (ClassUtils.isPresent(KAFKA_SERVICE, MailConfig.class.getClassLoader())) context.getBeanProvider(ClassUtils.resolveClassName(KAFKA_SERVICE, MailConfig.class.getClassLoader())).ifAvailable(_ -> {});
        MailManager manager = new MailManager();
        if (host != null && Files.notExists(SolarHome.pathTo(FILE)) && Files.notExists(SolarHome.pathTo(MAILBOXES))) {
            IMailService seeded = manager.makeNewService(IMailService.DEFAULT, host, port, username, password, username);
            seeded.setAuth(auth);
            seeded.setStartTls(startTls);
        }
        manager.LoadFromFile();
        return manager;
    }
}
