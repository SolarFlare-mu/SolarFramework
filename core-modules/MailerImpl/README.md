# MailerImpl

`org.solarframework.mu:mailer-impl` — [`MailerAPI`](../MailerAPI/README.md) over Spring's `JavaMailSenderImpl` and Jakarta Mail.

Same shape as the database and AI stacks: **no stereotype**, so it also runs inside a plugin. `new MailManager()` is the whole setup with no context; `MailConfig` is the same object as a bean. `MailService` owns its own sender, as `DatabaseService` owns its Hikari pool, and reads no properties of its own.

**The file has the last word.** `MailConfig` seeds the default mailbox from `spring.mail.*` only on a first run — when `config/mail/mailboxes`, one `JSONFolder` file per mailbox (`MailConfig.mailboxFiles()`), and an older `config/mail/mailboxes.json` do not exist yet. After that the file wins, which is how a mailbox added on a screen survives a restart and a removed one stays removed.

## Queued mail (`queue`, `resume`)

`queue` returns at once and the letter waits until its server takes it. Which store it waits in is `config/mail/outbox.json` (`OutboxSettingsJSON`): `"store": "file"`, written on a first run, or `"kafka"` with `kafka-impl` on the classpath (see its README). Naming `kafka` without that module stops `getOutbox()` with an error saying so, never a silent fall-back.

- **`FileMailOutbox`** — one JSON file per letter in `config/mail/outbox/`, written beside its place and moved in. **Deleted the moment the server takes it**, so a body (a single-use link, somebody's own words) stays on disk no longer than it must. Logs name recipient and subject, never the body.
- **A server that is down is retried forever**: one attempt is up to three tries 2 s apart (`RetryTemplate`, Spring's own), then the mailbox backs off 1, 2, 4 … minutes up to 30, and stays there (`ExponentialBackOff`). **The back-off is per mailbox**: a wrong password on one does not hold up another. A wrong password is temporary too — a person fixes it, then calls `resume()`.
- **A refused address is set aside** in `outbox/failed/` with a warning, and the letters behind it carry on (`MailFailures`: an unparsable address, a 5xx on the recipient; anything unclear counts as temporary). An unreadable file goes there too, as `<name>.corrupt`.
- **`resume()`** tries everything now and moves refused letters back. `IMailService.resume()` does it for that mailbox only.
- A letter remembers its mailbox by name and is sent through `getService(name)`, so **a removed mailbox falls back to the default**, as for `send`. With no mailbox at all it waits, and `resume()` after adding one sends it.
- **One process sends per folder**: the worker locks `outbox/.lock`. A second process on the same folder still queues and logs that another one sends.
- **A crash between the server accepting and the file being deleted sends the letter again** on restart (at least once). Fine for notifications; that is why sign-up and password reset stay on `send`.
- **The worker starts on first use, not in the constructor**: `LoadFromFile()` (which `MailConfig` and a plain host both call) or the first `queue`/`resume`/`getOutbox`. A bare `new MailManager()` therefore starts no thread and writes no file, and the letters a previous run left behind go out as soon as an installation loads. `close()` stops it.

### The Kafka store (`KafkaMailOutbox`)

Picked by `{"store": "kafka", "topic": "<this app's topic>"}` in `outbox.json`. It goes through **`KafkaRegistry.SolarKafka`**, so the broker is the one the host already set up, and `kafka-api` is an **optional** dependency: a host that sends mail without Kafka never gets it, one that wants the Kafka store adds `kafka-impl`. Found through `ServiceLoader` (`KafkaMailOutboxFactory`, `META-INF/services`), so `MailManager` names no Kafka class.

- **The topic is required, with no default**: two apps on one broker sharing a topic would each send the other's mail, from the wrong address, since an unknown mailbox falls back to the default. No topic, no `SolarKafka`, or no `kafka-api` on the classpath stops start-up with a message saying which.
- A record is committed **only once the server took the letter**; a server that is down leaves it uncommitted and retried (1 minute doubling to 30, forever). A refused address goes to `<topic>.failed`, **compacted and keyed by the letter's id** (keyed by mailbox, compaction would keep one refused letter per mailbox); if that topic cannot be reached either, the record stays where it is rather than being lost.
- **Kafka does not take a letter** (broker down): it waits in the file store instead, which runs in Kafka mode too, so it still goes out.
- **Kafka keeps records for the topic's retention whether or not they were sent: 7 days** (`retention.ms`, the user's choice). So a sent body stays on the broker for a week, and a letter still waiting after a week-long mail outage is deleted unsent. Refused letters in the compacted topic stay until resumed. The file store has neither limit.
- **The back-off blocks a partition, not a mailbox**: the topic has three partitions keyed by mailbox name, so mailboxes sharing a partition wait for each other.
- `resume()` wakes the listener, then puts the refused letters back and writes a tombstone for each. `close()` unsubscribes, so a new manager in the same process takes over.

Tests: `KafkaMailOutboxTest` (against `InMemoryKafka`, the delivery contract of `IKafkaService` with no broker; the broker side is `KafkaImpl`'s `KafkaServiceDeliveryTest`), `MailConfigFileTest` (the file round trip), `FileMailOutboxTest` (the store pass by pass, with a clock the test moves), `MailFailuresTest`, `MailManagerOutboxTest` (the real worker thread). No SMTP server needed. `Mail_PlainMain` is the no-context setup, run by hand against an SMTP server on `localhost:1025` (Mailpit, MailHog).
