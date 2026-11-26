package org.solarframework.kafka.spring;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.solarframework.kafka.IKafkaService;
import org.solarframework.kafka.Request;
import org.solarframework.kafka.Sent;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.MessageListener;
import org.springframework.kafka.requestreply.ReplyingKafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.support.TopicPartitionOffset;
import org.springframework.util.backoff.ExponentialBackOff;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import static org.apache.kafka.clients.consumer.ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG;
import static org.apache.kafka.clients.consumer.ConsumerConfig.AUTO_OFFSET_RESET_CONFIG;
import static org.apache.kafka.clients.consumer.ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG;
import static org.apache.kafka.clients.consumer.ConsumerConfig.GROUP_ID_CONFIG;
import static org.apache.kafka.clients.consumer.ConsumerConfig.MAX_POLL_INTERVAL_MS_CONFIG;
import static org.apache.kafka.clients.producer.ProducerConfig.ACKS_CONFIG;
import static org.apache.kafka.clients.producer.ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG;
import static org.apache.kafka.clients.producer.ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG;
import static org.apache.kafka.clients.producer.ProducerConfig.BOOTSTRAP_SERVERS_CONFIG;
import static org.apache.kafka.clients.producer.ProducerConfig.MAX_BLOCK_MS_CONFIG;

/**
 * Spring Kafka's templates and listener containers, put together by hand so the service runs with or without an
 * application context. Serializers are passed as instances: Kafka would otherwise look a class name up through the
 * thread's class loader, which inside a plugin may not see it.
 */
public class KafkaService implements IKafkaService {
    private static final Logger log = LoggerFactory.getLogger(KafkaService.class);
    private static final ObjectMapper JSON = JsonMapper.builder().addModule(new JavaTimeModule()).disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_PROPERTIES).build(); // records read whatever case the sender's columns are in
    private static final Duration BROKER_WAIT = Duration.ofSeconds(2); // a broker that is down is told within this, rather than after Kafka's own minute
    private static final Duration ASSIGNMENT_WAIT = Duration.ofSeconds(10);
    private static final String BATCH = "solar-batch"; // the header that marks a record as several questions in one, for answer()

    private final String servers;
    private final String replyTopic; // one per client: two clients reading one would each take the other's answers
    private final ExecutorService publisher = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("kafka-publish").daemon().factory()); // one thread keeps messages in the order published
    private final ExecutorService asking = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("kafka-ask-", 0).factory()); // each question on a thread of its own, so none waits behind another
    private final DefaultKafkaProducerFactory<String, String> producers;
    private final KafkaTemplate<String, String> kafka;
    // A record not confirmed within the delivery timeout is not sent behind the caller's back later, while publish keeps Kafka's own patience.
    private final DefaultKafkaProducerFactory<String, String> confirmedProducers;
    private final KafkaTemplate<String, String> confirmed;
    private final List<ConcurrentMessageListenerContainer<String, String>> subscriptions = new CopyOnWriteArrayList<>();
    private final Map<String, List<ConcurrentMessageListenerContainer<String, String>>> untilHandled = new ConcurrentHashMap<>(); // by topic, for retryNow and unsubscribe
    private volatile ReplyingKafkaTemplate<String, String, String> requests; // started by the first request that finds the broker

    public KafkaService(String servers, String clientName) {
        this.servers = servers;
        this.replyTopic = clientName + ".replies";
        this.producers = new DefaultKafkaProducerFactory<>(Map.of(BOOTSTRAP_SERVERS_CONFIG, servers, MAX_BLOCK_MS_CONFIG, (int) BROKER_WAIT.toMillis()), new StringSerializer(), new StringSerializer());
        this.kafka = new KafkaTemplate<>(producers);
        this.confirmedProducers = new DefaultKafkaProducerFactory<>(Map.of(BOOTSTRAP_SERVERS_CONFIG, servers, ACKS_CONFIG, "all", MAX_BLOCK_MS_CONFIG, (int) BROKER_WAIT.toMillis(), REQUEST_TIMEOUT_MS_CONFIG, 3000, DELIVERY_TIMEOUT_MS_CONFIG, 5000), new StringSerializer(), new StringSerializer());
        this.confirmed = new KafkaTemplate<>(confirmedProducers);
        KafkaRegistry.SolarKafka = this;
    }


    @Override
    public void publish(String topic, Object message) {
        publisher.execute(() -> {
            try {
                kafka.send(topic, textOf(message)).whenComplete((sent, e) -> { if (e != null) log.warn("A message to {} did not reach Kafka: {}", topic, e.getMessage()); });
            } catch (Exception e) {
                log.warn("A message to {} was not sent to Kafka: {}", topic, e.getMessage());
            }
        });
    }
    /** The blocking requests wait on their futures, which never complete exceptionally, so there is one way a question goes out. */
    @Override
    public Optional<String> request(String topic, Object message, Duration timeout) {
        return requestAsync(topic, message, timeout).join();
    }
    @Override
    public <T> List<T> requestList(String topic, Object message, Class<T> type, Duration timeout) {
        return requestListAsync(topic, message, type, timeout).join();
    }
    @Override
    public <T> Optional<T> requestOne(String topic, Object message, Class<T> type, Duration timeout) {
        return requestOneAsync(topic, message, type, timeout).join();
    }


    @Override
    public void subscribe(String topic, String group, Consumer<String> handler) {
        listen(topic, group, 1, (MessageListener<String, String>) message -> handler.accept(message.value()));
    }
    /** A record marked as a batch is a JSON list of questions, answered one by one into one list; any other is one question, as always. */
    @Override
    public void answer(String topic, String group, int threads, UnaryOperator<String> responder) {
        listen(topic, group, threads, (MessageListener<String, String>) question -> reply(question, question.headers().lastHeader(BATCH) == null ? responder.apply(question.value()) : answerEach(question.value(), responder)));
    }
    /** A question that throws answers blank, as a null answer does, so the rest of its batch is still answered. */
    private String answerEach(String batch, UnaryOperator<String> responder) {
        List<String> answers = new ArrayList<>();
        for (String q : this.<List<String>>read(batch, JSON.getTypeFactory().constructCollectionType(List.class, String.class)).orElse(List.of())) {
            try {
                String a = responder.apply(q);
                answers.add(a == null ? "" : a);
            } catch (RuntimeException e) {
                log.warn("{} of a batch could not be answered: {}", describe(q), e.getMessage());
                answers.add("");
            }
        }
        try {
            return JSON.writeValueAsString(answers);
        } catch (Exception e) {
            return "[]";
        }
    }
    private void listen(String topic, String group, int threads, MessageListener<String, String> listener) {
        ContainerProperties properties = new ContainerProperties(topic);
        properties.setMessageListener(listener);
        started(new ConcurrentMessageListenerContainer<>(consumers(group, "earliest", Map.of()), properties), threads);
    }
    private ConcurrentMessageListenerContainer<String, String> started(ConcurrentMessageListenerContainer<String, String> container, int threads) {
        container.setConcurrency(threads);
        container.start();
        subscriptions.add(container);
        return container;
    }
    private void reply(ConsumerRecord<String, String> question, String answer) { // to the topic and correlation id a ReplyingKafkaTemplate stamps on its question
        Header to = question.headers().lastHeader(KafkaHeaders.REPLY_TOPIC);
        if (to == null) return; // nobody is waiting
        ProducerRecord<String, String> reply = new ProducerRecord<>(new String(to.value(), StandardCharsets.UTF_8), answer == null ? "" : answer); // never nothing: the asker would wait out its timeout
        Header id = question.headers().lastHeader(KafkaHeaders.CORRELATION_ID);
        if (id != null) reply.headers().add(KafkaHeaders.CORRELATION_ID, id.value());
        kafka.send(reply);
    }


    private ReplyingKafkaTemplate<String, String, String> startedRequests() throws InterruptedException {
        if (requests == null) synchronized (this) {
            if (requests == null) requests = startRequests();
        }
        return requests;
    }
    private ReplyingKafkaTemplate<String, String, String> startRequests() throws InterruptedException {
        if (!createTopic(replyTopic, 1, Map.of())) throw new IllegalStateException("The reply topic " + replyTopic + " could not be created");
        // The partition is assigned, not joined through a group: the topic is this client's alone, and a join waits out every stale member a stopped run left behind (45 s each). From the end, since an answer to a question asked before this start is of no use.
        KafkaMessageListenerContainer<String, String> replies = new KafkaMessageListenerContainer<>(consumers(replyTopic, "latest", Map.of()), new ContainerProperties(new TopicPartitionOffset(replyTopic, 0, TopicPartitionOffset.SeekPosition.END)));
        ReplyingKafkaTemplate<String, String, String> template = new ReplyingKafkaTemplate<>(producers, replies);
        template.setSharedReplyTopic(true); // a second copy of the same app reads every answer too: one it did not ask for is skipped quietly, not logged as an error
        template.start();
        if (template.waitForAssignment(ASSIGNMENT_WAIT)) return template;
        template.stop(); // a question sent before the reply topic is ours would never hear back
        throw new IllegalStateException("The reply topic " + replyTopic + " was not assigned in time");
    }
    private DefaultKafkaConsumerFactory<String, String> consumers(String group, String startFrom, Map<String, Object> more) {
        Map<String, Object> settings = new HashMap<>(Map.of(BOOTSTRAP_SERVERS_CONFIG, servers, GROUP_ID_CONFIG, group, AUTO_OFFSET_RESET_CONFIG, startFrom));
        settings.putAll(more);
        return new DefaultKafkaConsumerFactory<>(settings, new StringDeserializer(), new StringDeserializer());
    }


    private static String textOf(Object message) throws Exception {
        return message instanceof String text ? text : JSON.writeValueAsString(message);
    }
    private static String describe(Object message) { // what the log names a request by: its toString, so a message type decides what it shows and keeps its secrets out
        String text = String.valueOf(message);
        return text.length() > 160 ? text.substring(0, 160) + "..." : text;
    }
    /** The warning names the type and the length, never the text: a message may carry a letter's body or somebody's data. */
    private <T> Optional<T> read(String text, JavaType type) {
        if (text == null || text.isBlank()) return Optional.empty(); // null: a tombstone
        try {
            return Optional.ofNullable(JSON.readValue(text, type));
        } catch (Exception e) {
            log.warn("A message of {} characters could not be read as {} ({})", text.length(), type, e.getClass().getSimpleName());
            return Optional.empty();
        }
    }


    /**
     * Handed over on the publishing thread, so the caller never waits for a broker that is down and messages to one key
     * keep their order; its own producer, so a confirmation gives up within seconds while {@link #publish} keeps Kafka's own patience.
     */
    @Override
    public CompletableFuture<Sent> sendAsync(String topic, String key, Object message) {
        try {
            String text = message == null ? null : textOf(message);
            return CompletableFuture.supplyAsync(() -> confirmed.send(new ProducerRecord<>(topic, key, text)), publisher).thenCompose(f -> f).thenApply(r -> new Sent(r.getRecordMetadata().topic(), r.getRecordMetadata().partition(), r.getRecordMetadata().offset()));
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e);
        }
    }
    /** The question goes out from a thread of its own, since the first one starts the reply listener and waits for its partition. */
    @Override
    public CompletableFuture<Optional<String>> requestAsync(String topic, Object message, Duration timeout) {
        if (asking.isShutdown()) return CompletableFuture.completedFuture(Optional.empty()); // closed: empty, as for a broker that is down, not a RejectedExecutionException
        long startedAt = System.currentTimeMillis();
        return CompletableFuture.supplyAsync(() -> {
                    try {
                        return startedRequests().sendAndReceive(new ProducerRecord<>(topic, UUID.randomUUID().toString(), textOf(message)), timeout);
                    } catch (Exception e) {
                        throw new CompletionException(e);
                    }
                }, asking).thenCompose(f -> f).thenApply(answer -> {
                    log.debug("{} answered in {} ms ({})", describe(message), System.currentTimeMillis() - startedAt, topic);
                    return Optional.ofNullable(answer.value());
                })
                .exceptionally(e -> {
                    log.warn("{} got no answer from {} after {} ms: {}", describe(message), topic, System.currentTimeMillis() - startedAt, e.getMessage());
                    return Optional.empty();
                });
    }
    /**
     * One message per topic: the questions to a topic travel together and come back as one list. A topic asked only
     * once gets a plain request, so a responder that does not know batches (SolarERP's @KafkaListener) still answers it.
     */
    @Override
    public CompletableFuture<List<Optional<String>>> requestAllAsync(List<Request> requests, Duration timeout) {
        Map<String, List<Integer>> byTopic = new LinkedHashMap<>();
        for (int i = 0; i < requests.size(); i++) byTopic.computeIfAbsent(requests.get(i).topic(), _ -> new ArrayList<>()).add(i);
        List<Optional<String>> answers = new ArrayList<>(Collections.nCopies(requests.size(), Optional.<String>empty()));
        List<CompletableFuture<Void>> topics = byTopic.entrySet().stream().map(t -> {
            List<Integer> places = t.getValue();
            if (places.size() == 1) return requestAsync(t.getKey(), requests.get(places.getFirst()).message(), timeout).thenAccept(a -> answers.set(places.getFirst(), a));
            return askTogether(t.getKey(), places.stream().map(i -> requests.get(i).message()).toList(), timeout).thenAccept(got -> { for (int j = 0; j < got.size() && j < places.size(); j++) answers.set(places.get(j), got.get(j)); });
        }).toList();
        return CompletableFuture.allOf(topics.toArray(CompletableFuture[]::new)).thenApply(_ -> List.copyOf(answers));
    }
    private CompletableFuture<List<Optional<String>>> askTogether(String topic, List<Object> messages, Duration timeout) {
        if (asking.isShutdown()) return CompletableFuture.completedFuture(List.of());
        long startedAt = System.currentTimeMillis();
        return CompletableFuture.supplyAsync(() -> {
                    try {
                        List<String> texts = new ArrayList<>();
                        for (Object m : messages) texts.add(textOf(m));
                        ProducerRecord<String, String> batch = new ProducerRecord<>(topic, UUID.randomUUID().toString(), JSON.writeValueAsString(texts));
                        batch.headers().add(BATCH, new byte[]{1});
                        return startedRequests().sendAndReceive(batch, timeout);
                    } catch (Exception e) {
                        throw new CompletionException(e);
                    }
                }, asking).thenCompose(f -> f)
                .thenApply(answer -> this.<List<String>>read(answer.value(), JSON.getTypeFactory().constructCollectionType(List.class, String.class)).orElse(List.of()).stream().map(Optional::ofNullable).toList())
                .exceptionally(e -> {
                    log.warn("A batch of {} to {} got no answer after {} ms: {}", messages.size(), topic, System.currentTimeMillis() - startedAt, e.getMessage());
                    return List.of();
                });
    }
    @Override
    public <T> CompletableFuture<List<T>> requestListAsync(String topic, Object message, Class<T> type, Duration timeout) {
        return requestAsync(topic, message, timeout).thenApply(a -> a.flatMap(answer -> this.<List<T>>read(answer, JSON.getTypeFactory().constructCollectionType(List.class, type))).orElse(List.of()));
    }
    @Override
    public <T> CompletableFuture<Optional<T>> requestOneAsync(String topic, Object message, Class<T> type, Duration timeout) {
        return requestAsync(topic, message, timeout).thenApply(a -> a.flatMap(answer -> read(answer, JSON.constructType(type))));
    }


    @Override
    public boolean send(String topic, String key, Object message, Duration timeout) {
        try {
            sendAsync(topic, key, message).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            log.warn("A message to {} was not confirmed by Kafka: {}", topic, e.getMessage());
            return false;
        }
    }
    /**
     * Every exception is retried, including the ones Spring Kafka would otherwise drop the record for, and the consumer
     * may stay away from the broker for the longest wait plus five minutes: a back-off longer than Kafka's poll interval
     * would otherwise get it thrown out of its group and the record handed to another member mid-wait.
     */
    @Override
    public void subscribeUntilHandled(String topic, String group, int threads, BiConsumer<String, String> handler, Duration firstWait, Duration longestWait) {
        ContainerProperties properties = new ContainerProperties(topic);
        properties.setAckMode(ContainerProperties.AckMode.RECORD);
        properties.setMessageListener((MessageListener<String, String>) r -> handler.accept(r.key(), r.value()));
        ExponentialBackOff backOff = new ExponentialBackOff(firstWait.toMillis(), 2);
        backOff.setMaxInterval(longestWait.toMillis());
        DefaultErrorHandler retryForever = new DefaultErrorHandler(backOff);
        retryForever.setClassifications(Map.of(), true);
        ConcurrentMessageListenerContainer<String, String> container = new ConcurrentMessageListenerContainer<>(consumers(group, "earliest", Map.of(MAX_POLL_INTERVAL_MS_CONFIG, (int) Math.min(Integer.MAX_VALUE, longestWait.plusMinutes(5).toMillis()))), properties);
        container.setCommonErrorHandler(retryForever);
        untilHandled.computeIfAbsent(topic, _ -> new CopyOnWriteArrayList<>()).add(started(container, threads));
    }
    @Override
    public <T> void subscribeUntilHandled(String topic, String group, int threads, Class<T> type, Consumer<T> handler, Duration firstWait, Duration longestWait) {
        subscribeUntilHandled(topic, group, threads, (key, value) -> read(value, JSON.constructType(type)).<T>map(type::cast).ifPresent(handler), firstWait, longestWait);
    }
    @Override
    public <T> void subscribe(String topic, String group, int threads, Class<T> type, Consumer<T> handler) {
        listen(topic, group, threads, (MessageListener<String, String>) r -> read(r.value(), JSON.constructType(type)).<T>map(type::cast).ifPresent(handler));
    }
    /** A stop wakes the back-off's sleep; the start seeks to the last commit, which is the record that was waiting. */
    @Override
    public void retryNow(String topic) {
        for (ConcurrentMessageListenerContainer<String, String> c : untilHandled.getOrDefault(topic, List.of())) {
            c.stop();
            c.start();
        }
    }
    @Override
    public void unsubscribe(String topic) {
        for (ConcurrentMessageListenerContainer<String, String> c : untilHandled.getOrDefault(topic, List.of())) {
            c.stop();
            subscriptions.remove(c);
        }
        untilHandled.remove(topic);
    }
    /** The broker's own replication factor, so a cluster keeps its copies and a single test broker still gets one. */
    @Override
    public boolean createTopic(String topic, int partitions, Map<String, String> configs) {
        try (Admin admin = Admin.create(Map.of(BOOTSTRAP_SERVERS_CONFIG, servers, "request.timeout.ms", (int) BROKER_WAIT.toMillis(), "default.api.timeout.ms", (int) BROKER_WAIT.toMillis()))) {
            admin.createTopics(List.of(new NewTopic(topic, Optional.of(partitions), Optional.empty()).configs(configs))).all().get(BROKER_WAIT.toMillis() * 2, TimeUnit.MILLISECONDS);
            return true;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof TopicExistsException) return true;
            log.warn("The topic {} could not be created: {}", topic, e.getCause().getMessage());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            log.warn("The topic {} could not be created: {}", topic, e.getMessage());
            return false;
        }
    }
    /** A consumer of no group, so reading leaves no committed position behind, and no topic is created by asking about it. */
    @Override
    public Map<String, String> readAll(String topic, Duration timeout) {
        Map<String, String> latest = new LinkedHashMap<>();
        long until = System.nanoTime() + timeout.toNanos();
        try (KafkaConsumer<String, String> reader = new KafkaConsumer<>(Map.of(BOOTSTRAP_SERVERS_CONFIG, servers, ENABLE_AUTO_COMMIT_CONFIG, false, ALLOW_AUTO_CREATE_TOPICS_CONFIG, false, "default.api.timeout.ms", (int) BROKER_WAIT.toMillis()), new StringDeserializer(), new StringDeserializer())) {
            List<TopicPartition> partitions = reader.partitionsFor(topic, timeout).stream().map(p -> new TopicPartition(topic, p.partition())).toList();
            reader.assign(partitions);
            reader.seekToBeginning(partitions);
            Map<TopicPartition, Long> ends = reader.endOffsets(partitions, timeout);
            while (partitions.stream().anyMatch(p -> reader.position(p) < ends.get(p)) && System.nanoTime() < until) {
                for (ConsumerRecord<String, String> r : reader.poll(Duration.ofMillis(200))) {
                    if (r.value() == null) latest.remove(r.key());
                    else latest.put(r.key(), r.value());
                }
            }
            return latest;
        } catch (Exception e) {
            log.warn("The topic {} could not be read: {}", topic, e.getMessage());
            return Map.of();
        }
    }


    @Override
    public String getServers() {
        return servers;
    }
    @Override
    public void close() {
        publisher.shutdown();
        try {
            publisher.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        asking.shutdown();
        subscriptions.forEach(ConcurrentMessageListenerContainer::stop);
        untilHandled.clear();
        if (requests != null) requests.stop();
        producers.destroy();
        confirmedProducers.destroy();
    }
}
