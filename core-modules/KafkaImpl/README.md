# KafkaImpl

`org.solarframework.mu:kafka-impl` — [`KafkaAPI`](../KafkaAPI/README.md) built on Spring Kafka's templates and listener containers. It needs a running broker; it does not start one.

- **`KafkaService`** — `new KafkaService(servers, clientName)`, which puts itself in `SolarKafka`, like every other registry's service. A plain object: no class carries a Spring stereotype, so it also runs inside a plugin. The client name names its reply topic, `<clientName>.replies`, created on the first `request`. **Two clients must not share a name**, or each reads the other's answers.
- **`KafkaConfig`** — the Spring way in: one `IKafkaService` bean from `spring.kafka.bootstrap-servers` (default `localhost:9092`), named after `spring.application.name`, built every time like `DatabaseManager`'s bean. **A host that had to call Kafka before Spring started (to check that its server is up) must `close()` that service first**: the bean's replaces it in `SolarKafka`, but the old one would keep its threads and read the same `<name>.replies` topic, taking the bean's answers.

```java
new KafkaService("localhost:9092", "maucareers");   // without a context, the whole setup: SolarKafka is filled
```

Traps:
- **A broker that is down costs about two seconds, not an exception and not Kafka's own minute**: producers and the admin client wait `BROKER_WAIT`, and `request` answers empty. `publish` sends from a thread of its own, so the caller never waits at all.
- **Serializers are passed as instances, never as class names**: Kafka looks a class name up through the thread's class loader, which inside a plugin may not see it.
- `request` starts the reply listener on first use. **Its partition is assigned, never joined through a consumer group**: a group join waits out every member a stopped run of the same app left behind (45 s each, again on every retry), which held MauCareers' start-up in a join-and-give-up loop on 29 Oct 2026. The listener reads from the end, and the topic is marked shared, so a second running copy of the app skips the answers to the other's questions quietly instead of logging an error for each.
- The JSON reader is Jackson 2 with dates and case-insensitive names, and ignores unknown fields: what an app reading SolarERP's records relied on before.
- `answer` always replies, with `""` for a null answer, because a missing reply leaves the asker waiting out its timeout.

**For messages that must not be lost** (the mailer's Kafka store uses these):
- `send(topic, key, message, timeout)` uses **a producer of its own** (`acks=all`, a 5 s delivery timeout), so a `false` really means "not sent" and the record does not slip out later behind the caller's back. `publish`'s producer keeps Kafka's own patience.
- `subscribeUntilHandled` commits per record (`AckMode.RECORD`) and **retries every exception**, including the ones Spring Kafka would otherwise drop the record for (`setClassifications(Map.of(), true)`). **Its consumers may stay away for the longest wait plus five minutes** (`max.poll.interval.ms`): a back-off longer than Kafka's poll interval would get the consumer thrown out of its group mid-wait and the record handed to another member.
- `retryNow` is a stop and start of that topic's containers: the stop wakes the back-off's sleep, the start seeks to the last commit. `unsubscribe` stops them for good, so a stale member does not hold the partitions a new one needs.
- **`sendAsync` hands the record over on `publish`'s single thread**, so the caller never waits (not even the two seconds of a broker that is down) and messages to one key keep their order; `send` is `sendAsync` waited on. **`requestAsync` asks from a virtual thread of its own**, because the first request starts the reply listener and waits up to ten seconds for its partition; a request is never answered by an exception, only by empty, as `request`.
- **The blocking `request`, `requestList` and `requestOne` wait on their `…Async` futures**, so a question has one path and one set of log lines. After `close()` every request answers empty at once, never a `RejectedExecutionException`.
- **A message that cannot be read is logged by its length and the type it was not, never its text**: records may carry a letter's body or somebody's data. A request is named in the log by its `toString`, cut at 160 characters, so a message type decides what it shows.
- **`requestAllAsync` sends one record per topic** (a JSON list, header `solar-batch`), and `answer` replies with one list; a question that throws answers `""` so the rest of its batch still does. A topic asked once goes as a plain request. **The bundled record is only understood by `answer()`**, not by a responder of its own (SolarERP's `@KafkaListener`).
- `createTopic` leaves the replication factor to the broker, so a cluster keeps its copies and a single test broker still gets one. `readAll` reads with a consumer of no group and `allow.auto.create.topics=false`, so it leaves no position behind and creates nothing by asking.

Tests: `KafkaServiceTest` (no broker: a down broker answers empty within seconds). `KafkaServiceDeliveryTest` (an in-JVM KRaft broker from `spring-kafka-test`, test scope; it binds a random port, read `getBrokersAsString()`, never assume 9092): confirmed send, tombstones, topic settings, retry until handled, nothing committed before the handler finished, `retryNow`, `unsubscribe`. `KafkaServiceLiveTest` (`-Plive`, a broker on `localhost:9092`, such as the one SolarERP starts): a question answered and read as records, a published message reaching its subscriber. `Kafka_PlainMain` is the no-context setup, run by hand against the same broker: it asks itself a question and answers it.
