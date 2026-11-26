# MailerAPI

`org.solarframework.mu:mailer-api` — the mail interfaces, with no mail library attached. The implementation is [`MailerImpl`](../MailerImpl/README.md); add both.

- **`IMailService`** — one mailbox: one SMTP endpoint, one sender address, and every letter posted through it — the mail counterpart of a data source. `send(to, subject, body)`, `queue(to, subject, body)`, `resume()`, `isAvailable()`, host/port/credentials/`auth`/`startTls`/`from` getters and setters.
- **`IMailManager`** — every mailbox the installation posts from, read and written as one JSON file (`LoadFromFile` / `SaveAsFile`), as `IDatabaseManager` holds its data sources. Also `queue(mailbox, to, subject, body)`, `resume()` and `getOutbox()`.
- **`IMailOutbox`** — where queued letters wait: `add`, `resume(mailbox)`, `start`, `close`. The file store is `MailerImpl`'s; another store is found through **`IMailOutboxFactory`** and `java.util.ServiceLoader` (`MailerImpl` registers the Kafka one, which goes through `KafkaAPI` when it is on the classpath).
- **`QueuedMail`** — one waiting letter (`createFor` refuses a blank recipient). **`OutboxSettings`** — `config/mail/outbox.json`: `store` (`file` by default, or `kafka`) and, for Kafka, `topic`; the broker is `KafkaRegistry.SolarKafka`'s.
- **`MailboxDefinition`** — one mailbox flattened for that file.
- **`MailRegistry`** — `DefaultMailService` and `SolarMailManager`.

```java
import static org.solarframework.mail.spring.MailRegistry.DefaultMailService;
import static org.solarframework.mail.spring.MailRegistry.SolarMailManager;
DefaultMailService.send("someone@example.com", "Subject", "Body");          // waits, and throws if the server refuses
SolarMailManager.queue(null, "someone@example.com", "Subject", "Body");      // returns at once; sent when the server takes it
```

**`send` or `queue`?** `send` when the caller must know at once — sign-up keeps no account whose verification email failed, a form tells the reader to try again. `queue` for everything nobody waits on: it never throws for a server that is down, and the letter is retried for as long as it takes. Go through `SolarMailManager.queue` rather than `DefaultMailService.queue` where a mailbox may not be configured yet: `DefaultMailService` is null then, while the manager still keeps the letter. With no manager registered at all, `IMailService.queue` throws rather than drop the letter.
