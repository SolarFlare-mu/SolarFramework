# KafkaAPI

`org.solarframework.mu:kafka-api` — the Kafka interface, with no Kafka library attached. The implementation is [`KafkaImpl`](../KafkaImpl/README.md); add both.

- **`IKafkaService`** — one broker and everything sent through it. A `String` message is sent as it is, anything else as JSON.
  - `publish(topic, message)` — returns at once and never throws; messages leave in the order published.
  - `request(topic, message, timeout)` — sends and waits for the one answer: `Optional<String>`, **empty when nothing answered in time**, never an exception. `requestList` and `requestOne` read the answer as JSON records (empty when it was not that shape).
  - `subscribe(topic, group, handler)` and `answer(topic, group, threads, responder)` — the receiving sides. A group reads each message once; `threads` above the topic's partition count sit idle.
  - `close()` — sends what is still queued, then stops everything.
  - **For messages that must not be lost:** `send(topic, key, message, timeout)` — `true` once the broker has it, `false` otherwise, never an exception; a null message is a tombstone. `subscribeUntilHandled(topic, group, threads, handler, firstWait, longestWait)` — commits a record only once the handler returned; a handler that throws gets it again, waiting `firstWait` doubling up to `longestWait`, forever, so **a record it can never take must be dealt with inside it**. `retryNow(topic)` ends that wait, `unsubscribe(topic)` stops it. `createTopic(topic, partitions, configs)` and `readAll(topic, timeout)` (every key's latest value, tombstones left out: what a compacted topic holds).
  - **Futures:** `sendAsync(topic, key, message)` completes with a **`Sent`** (topic, partition, offset — Spring's `SendResult` without a Kafka type) or exceptionally when the broker did not take it; `requestAsync`, `requestListAsync`, `requestOneAsync` complete as `request`, `requestList`, `requestOne` would return (empty on no answer, never exceptionally). **`requestAllAsync(List<Request>, timeout)`** sends a batch of **`Request(topic, message)`** all at once — the batch takes as long as its slowest answer, not the sum — and completes with the answers **in the order of the requests**, whichever came back first, an empty one in the place of a request nobody answered. Each is still its own Kafka message: a message belongs to one topic, though the producer packs the ones bound for one broker into one network call.
  - **Typed listeners:** `subscribe(topic, group, threads, Type.class, handler)` and `subscribeUntilHandled(topic, group, threads, Type.class, handler, firstWait, longestWait)` read each record as JSON into `Type`, on up to `threads` threads (one per partition at most); a record that is not that type is skipped with a warning. The handler gets the message only: no partition, offset or headers, and there is no batch listener.
  - **Bundling needs `answer()` on the other side.** `requestAllAsync` sends the questions to one topic as one record marked `solar-batch`, which only `IKafkaService.answer` unpacks. A responder written another way, such as SolarERP's `@KafkaListener` + `@SendTo` (`ErpRequestListener`), reads it as one malformed question: batch to such a topic only one question at a time (a topic asked once goes as a plain request).
  - **These are default methods** (the async requests default to the blocking ones run on another thread; the rest throw `UnsupportedOperationException`), so a test double of the interface (MauCareers has one) keeps compiling without them.

```java
SolarKafka.sendAsync("orders", order.customerId(), order).whenComplete((sent, e) -> {
    if (e == null) log.info("order at {}-{} offset {}", sent.topic(), sent.partition(), sent.offset());
    else log.warn("order not sent: {}", e.getMessage());
});
SolarKafka.requestListAsync("data.requests", question, Vacancy.class, Duration.ofSeconds(10)).thenAccept(page::show);
```
- **`KafkaRegistry`** — `SolarKafka`, the static way in, filled the same way with or without a Spring context.

```java
import static org.solarframework.kafka.spring.KafkaRegistry.SolarKafka;
SolarKafka.publish("orders.created", order);
List<Vacancy> open = SolarKafka.requestList("data.requests", question, Vacancy.class, Duration.ofSeconds(10));
```
