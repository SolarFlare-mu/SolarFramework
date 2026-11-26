package org.solarframework.kafka.spring;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.common.config.ConfigResource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.solarframework.kafka.Request;
import org.solarframework.kafka.Sent;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.apache.kafka.clients.admin.AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG;
import static org.junit.jupiter.api.Assertions.*;

/** The methods for messages that must not be lost: a send that says whether the broker took it, and a subscription that commits only what its handler finished. */
class KafkaServiceDeliveryTest {
    private static EmbeddedKafkaKraftBroker broker;
    private KafkaService kafka;
    private String topic;

    @BeforeAll static void startBroker() {
        broker = new EmbeddedKafkaKraftBroker(1, 3);
        broker.afterPropertiesSet();
    }
    @AfterAll static void stopBroker() { broker.destroy(); }
    @BeforeEach void client() {
        kafka = new KafkaService(broker.getBrokersAsString(), "delivery-" + UUID.randomUUID()); // the broker binds a random port, never 9092
        topic = "t-" + UUID.randomUUID();
    }
    @AfterEach void closeClient() { kafka.close(); }

    @Test void sendConfirmsWhenTheBrokerTookIt() {
        assertTrue(kafka.send(topic, "k", "v", Duration.ofSeconds(10)));
        assertEquals(Map.of("k", "v"), kafka.readAll(topic, Duration.ofSeconds(10)));
    }

    @Test void sendIsFalseWhenNoBrokerAnswers() {
        KafkaService down = new KafkaService("localhost:1", "nobody");
        try {
            assertTimeout(Duration.ofSeconds(15), () -> assertFalse(down.send(topic, "k", "v", Duration.ofSeconds(3))));
            assertTimeout(Duration.ofSeconds(15), () -> assertFalse(down.createTopic(topic, 1, Map.of())));
            assertTimeout(Duration.ofSeconds(15), () -> assertTrue(down.readAll(topic, Duration.ofSeconds(3)).isEmpty()));
        } finally {
            down.close();
        }
    }

    @Test void aTombstoneRemovesTheKeyFromReadAll() {
        assertTrue(kafka.createTopic(topic, 1, Map.of("cleanup.policy", "compact")));
        assertTrue(kafka.send(topic, "a", "1", Duration.ofSeconds(10)));
        assertTrue(kafka.send(topic, "b", "2", Duration.ofSeconds(10)));
        assertTrue(kafka.send(topic, "a", null, Duration.ofSeconds(10)));
        assertEquals(Map.of("b", "2"), kafka.readAll(topic, Duration.ofSeconds(10)));
    }

    @Test void createTopicKeepsItsPartitionsAndSettings() throws Exception {
        assertTrue(kafka.createTopic(topic, 3, Map.of("retention.ms", "604800000")));
        assertTrue(kafka.createTopic(topic, 3, Map.of("retention.ms", "604800000")), "a topic that exists already is not a failure");
        try (Admin admin = Admin.create(Map.of(BOOTSTRAP_SERVERS_CONFIG, broker.getBrokersAsString()))) {
            assertEquals(3, admin.describeTopics(List.of(topic)).allTopicNames().get().get(topic).partitions().size());
            ConfigResource resource = new ConfigResource(ConfigResource.Type.TOPIC, topic);
            assertEquals("604800000", admin.describeConfigs(List.of(resource)).all().get().get(resource).get("retention.ms").value());
        }
    }

    @Test void aHandlerThatThrowsIsRetriedUntilItSucceeds() throws Exception {
        AtomicInteger tries = new AtomicInteger();
        List<String> handled = new CopyOnWriteArrayList<>();
        kafka.subscribeUntilHandled(topic, "g", 1, (key, value) -> {
            if (tries.incrementAndGet() < 3) throw new IllegalStateException("not yet");
            handled.add(key + "=" + value);
        }, Duration.ofMillis(100), Duration.ofMillis(400));
        assertTrue(kafka.send(topic, "k", "v", Duration.ofSeconds(10)));
        waitUntil(() -> handled.size() == 1);
        assertEquals(List.of("k=v"), handled);
        assertEquals(3, tries.get());
    }

    @Test void aRecordIsNotCommittedUntilItsHandlerFinished() throws Exception {
        AtomicInteger tries = new AtomicInteger();
        kafka.subscribeUntilHandled(topic, "g", 1, (key, value) -> { tries.incrementAndGet(); throw new IllegalStateException("server down"); }, Duration.ofMillis(100), Duration.ofMillis(100));
        assertTrue(kafka.send(topic, "k", "v", Duration.ofSeconds(10)));
        waitUntil(() -> tries.get() >= 2);
        kafka.close();
        kafka = new KafkaService(broker.getBrokersAsString(), "delivery-" + UUID.randomUUID());
        List<String> handled = new CopyOnWriteArrayList<>();
        kafka.subscribeUntilHandled(topic, "g", 1, (key, value) -> handled.add(value), Duration.ofMillis(100), Duration.ofMillis(100));
        waitUntil(() -> handled.size() == 1);
        assertEquals(List.of("v"), handled, "the next member of the group must get the record nobody finished");
    }

    @Test void retryNowEndsTheWait() throws Exception {
        AtomicInteger tries = new AtomicInteger();
        List<String> handled = new CopyOnWriteArrayList<>();
        kafka.subscribeUntilHandled(topic, "g", 1, (key, value) -> {
            if (tries.incrementAndGet() == 1) throw new IllegalStateException("server down");
            handled.add(value);
        }, Duration.ofMinutes(1), Duration.ofMinutes(1));
        assertTrue(kafka.send(topic, "k", "v", Duration.ofSeconds(10)));
        waitUntil(() -> tries.get() == 1);
        kafka.retryNow(topic);
        waitUntil(() -> handled.size() == 1); // well inside the minute the back-off would have waited
    }


    @Test void sendAsyncCompletesWithWhereTheRecordLanded() throws Exception {
        Sent sent = kafka.sendAsync(topic, "k", "v").get(10, TimeUnit.SECONDS);
        assertEquals(topic, sent.topic());
        assertTrue(sent.partition() >= 0 && sent.offset() >= 0);
        assertEquals(Map.of("k", "v"), kafka.readAll(topic, Duration.ofSeconds(10)));
    }

    @Test void sendAsyncFailsWhenNoBrokerAnswers() {
        KafkaService down = new KafkaService("localhost:1", "nobody");
        try {
            CompletableFuture<Sent> sent = assertTimeout(Duration.ofSeconds(5), () -> down.sendAsync(topic, "k", "v"), "handing it over must not wait for the broker");
            assertThrows(ExecutionException.class, () -> sent.get(15, TimeUnit.SECONDS));
        } finally {
            down.close();
        }
    }

    @Test void requestAsyncHandsBackTheAnswerLater() throws Exception {
        String questions = "q-" + UUID.randomUUID();
        kafka.answer(questions, "answerers", 1, q -> "re:" + q);
        CompletableFuture<Optional<String>> answer = assertTimeout(Duration.ofSeconds(2), () -> kafka.requestAsync(questions, "hi", Duration.ofSeconds(20)), "even the first request, which starts the reply listener, must not block the caller");
        assertEquals(Optional.of("re:hi"), answer.get(40, TimeUnit.SECONDS));
    }

    @Test void requestOneAndListAsyncReadRecords() throws Exception {
        String one = "q-" + UUID.randomUUID(), list = "q-" + UUID.randomUUID();
        kafka.answer(one, "answerers", 1, _ -> "{\"name\":\"x\"}");
        kafka.answer(list, "answerers", 1, _ -> "[{\"name\":\"a\"},{\"name\":\"b\"}]");
        assertEquals(Optional.of(new Item("x")), kafka.requestOneAsync(one, "?", Item.class, Duration.ofSeconds(20)).get(40, TimeUnit.SECONDS));
        assertEquals(List.of(new Item("a"), new Item("b")), kafka.requestListAsync(list, "?", Item.class, Duration.ofSeconds(20)).get(40, TimeUnit.SECONDS));
    }

    @Test void requestAsyncOnABrokerThatIsDownCompletesEmpty() throws Exception {
        KafkaService down = new KafkaService("localhost:1", "nobody");
        try {
            assertTrue(down.requestAsync("questions", "hi", Duration.ofSeconds(1)).get(30, TimeUnit.SECONDS).isEmpty(), "empty, like request, never an exception");
        } finally {
            down.close();
        }
    }

    @Test void requestAllAsyncKeepsTheOrderOfTheRequestsNotOfTheAnswers() throws Exception {
        String slow = "q-" + UUID.randomUUID(), fast = "q-" + UUID.randomUUID(), silent = "q-" + UUID.randomUUID();
        kafka.answer(slow, "answerers", 1, q -> { sleep(1500); return "slow:" + q; });
        kafka.answer(fast, "answerers", 1, q -> "fast:" + q);
        List<Request> batch = List.of(new Request(slow, "1"), new Request(fast, "2"), new Request(silent, "3"), new Request(slow, "4"));
        List<Optional<String>> answers = kafka.requestAllAsync(batch, Duration.ofSeconds(20)).get(60, TimeUnit.SECONDS);
        assertEquals(List.of(Optional.of("slow:1"), Optional.of("fast:2"), Optional.empty(), Optional.of("slow:4")), answers, "the fast answer arrives first, the unanswered one stays in its place");
    }

    @Test void requestAllAsyncSendsOneMessagePerTopic() throws Exception {
        String a = "q-" + UUID.randomUUID(), b = "q-" + UUID.randomUUID();
        kafka.answer(a, "answerers", 1, q -> "a:" + q);
        kafka.answer(b, "answerers", 1, q -> "b:" + q);
        AtomicInteger onA = new AtomicInteger(), onB = new AtomicInteger();
        kafka.subscribe(a, "counter", _ -> onA.incrementAndGet()); // another group sees every message the answerers get
        kafka.subscribe(b, "counter", _ -> onB.incrementAndGet());
        List<Request> batch = new ArrayList<>();
        for (int i = 0; i < 50; i++) batch.add(new Request(i % 10 == 0 ? b : a, "q" + i));
        List<Optional<String>> answers = kafka.requestAllAsync(batch, Duration.ofSeconds(20)).get(60, TimeUnit.SECONDS);
        for (int i = 0; i < 50; i++) assertEquals(Optional.of((i % 10 == 0 ? "b:" : "a:") + "q" + i), answers.get(i));
        waitUntil(() -> onA.get() == 1 && onB.get() == 1);
        Thread.sleep(500);
        assertEquals(1, onA.get(), "45 questions to one topic travel as one message");
        assertEquals(1, onB.get());
    }

    @Test void aBatchQuestionThatFailsLeavesTheOthersAnswered() throws Exception {
        String a = "q-" + UUID.randomUUID();
        kafka.answer(a, "answerers", 1, q -> { if (q.equals("bad")) throw new IllegalStateException("no"); return "ok:" + q; });
        List<Optional<String>> answers = kafka.requestAllAsync(List.of(new Request(a, "1"), new Request(a, "bad"), new Request(a, "3")), Duration.ofSeconds(20)).get(60, TimeUnit.SECONDS);
        assertEquals(List.of(Optional.of("ok:1"), Optional.of(""), Optional.of("ok:3")), answers, "a failed question answers blank, as a null answer does");
    }

    @Test void requestAllAsyncOfNothingIsAnEmptyList() throws Exception {
        assertEquals(List.of(), kafka.requestAllAsync(List.of(), Duration.ofSeconds(1)).get(5, TimeUnit.SECONDS));
    }

    private static void sleep(long millis) {
        try { Thread.sleep(millis); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    @Test void typedSubscribeHandsOverRecordsAndSkipsWhatIsNotThatType() throws Exception {
        List<Item> items = new CopyOnWriteArrayList<>();
        kafka.subscribe(topic, "g", 3, Item.class, items::add);
        assertTrue(kafka.send(topic, "k", "not json", Duration.ofSeconds(10)));
        assertTrue(kafka.send(topic, "k", new Item("x"), Duration.ofSeconds(10)));
        waitUntil(() -> items.size() == 1);
        assertEquals(List.of(new Item("x")), items);
    }

    @Test void typedSubscribeUntilHandledRetriesTheRecordAsItsType() throws Exception {
        AtomicInteger tries = new AtomicInteger();
        List<Item> handled = new CopyOnWriteArrayList<>();
        kafka.subscribeUntilHandled(topic, "g", 3, Item.class, item -> {
            if (tries.incrementAndGet() == 1) throw new IllegalStateException("not yet");
            handled.add(item);
        }, Duration.ofMillis(100), Duration.ofMillis(100));
        assertTrue(kafka.send(topic, "k", new Item("y"), Duration.ofSeconds(10)));
        waitUntil(() -> handled.size() == 1);
        assertEquals(List.of(new Item("y")), handled);
    }

    @Test void aRequestAfterCloseAnswersEmptyNotAnException() {
        KafkaService closed = new KafkaService(broker.getBrokersAsString(), "closed-" + UUID.randomUUID());
        closed.close();
        assertTimeout(Duration.ofSeconds(5), () -> assertTrue(closed.request("questions", "hi", Duration.ofSeconds(1)).isEmpty()));
        assertTrue(closed.requestAllAsync(List.of(new Request("q", "1"), new Request("q", "2")), Duration.ofSeconds(1)).join().stream().allMatch(Optional::isEmpty));
    }

    record Item(String name) {}

    @Test void unsubscribeLetsAnotherMemberTakeOver() throws Exception {
        AtomicInteger tries = new AtomicInteger();
        kafka.subscribeUntilHandled(topic, "g", 1, (key, value) -> { tries.incrementAndGet(); throw new IllegalStateException("closed"); }, Duration.ofMillis(100), Duration.ofMillis(100));
        assertTrue(kafka.send(topic, "k", "v", Duration.ofSeconds(10)));
        waitUntil(() -> tries.get() >= 1);
        kafka.unsubscribe(topic);
        List<String> handled = new CopyOnWriteArrayList<>();
        kafka.subscribeUntilHandled(topic, "g", 1, (key, value) -> handled.add(value), Duration.ofMillis(100), Duration.ofMillis(100));
        waitUntil(() -> handled.size() == 1);
        int afterwards = tries.get();
        Thread.sleep(500);
        assertEquals(afterwards, tries.get(), "the unsubscribed handler must not be called again");
    }


    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long until = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > until) fail("not within 30 s");
            Thread.sleep(50);
        }
    }
}
