package org.solarframework.kafka;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * One Kafka broker and everything sent through it: messages published to a topic, questions sent with their answer
 * awaited, and the two receiving sides. A message that is a String is sent as it is; anything else is written as JSON.
 */
public interface IKafkaService {

    /** Returns at once and never throws: the message leaves from a thread of its own, in the order published, and a broker that is down costs a warning in the log. */
    void publish(String topic, Object message);

    /** Sends the message and waits for the one answer to it; empty when nothing answered in time. */
    Optional<String> request(String topic, Object message, Duration timeout);

    /** The answer read as a JSON list of {@code type}; empty when nothing answered, or the answer was not that list. */
    <T> List<T> requestList(String topic, Object message, Class<T> type, Duration timeout);

    /** The answer read as one JSON {@code type}; empty when nothing answered, the answer was blank, or it was not that object. */
    <T> Optional<T> requestOne(String topic, Object message, Class<T> type, Duration timeout);

    /** Every message on the topic is handed to the handler; a group reads each message once, wherever its members run. */
    void subscribe(String topic, String group, Consumer<String> handler);

    /** Answers each request on the topic with what the responder returns, on {@code threads} threads at most (one per partition). */
    void answer(String topic, String group, int threads, UnaryOperator<String> responder);

    String getServers();

    /** Sends what is still waiting to be published, then stops every subscription and lets go of the broker. */
    void close();

    // Futures, for a caller that reacts when the broker answers instead of waiting for it (whenComplete, thenApply, join).

    /** Completes with where the broker put the message, or exceptionally when it could not; handing it over waits at most the two seconds a broker that is down is given. */
    default CompletableFuture<Sent> sendAsync(String topic, String key, Object message) { return CompletableFuture.failedFuture(new UnsupportedOperationException(getClass().getSimpleName() + " cannot send asynchronously")); }

    /** {@link #request} as a future: completes with the answer, or empty when nothing answered in time, never exceptionally. The default runs the blocking one on another thread. */
    default CompletableFuture<Optional<String>> requestAsync(String topic, Object message, Duration timeout) { return CompletableFuture.supplyAsync(() -> request(topic, message, timeout)); }

    /** {@link #requestList} as a future, completing as it would return. */
    default <T> CompletableFuture<List<T>> requestListAsync(String topic, Object message, Class<T> type, Duration timeout) { return CompletableFuture.supplyAsync(() -> requestList(topic, message, type, timeout)); }

    /** {@link #requestOne} as a future, completing as it would return. */
    default <T> CompletableFuture<Optional<T>> requestOneAsync(String topic, Object message, Class<T> type, Duration timeout) { return CompletableFuture.supplyAsync(() -> requestOne(topic, message, type, timeout)); }

    /**
     * Every request sent at once, each with the timeout: completes when the last one is in, with the answers in the order
     * of the requests whichever came back first, and an empty one in the place of a request nobody answered. Never exceptionally.
     */
    default CompletableFuture<List<Optional<String>>> requestAllAsync(List<Request> requests, Duration timeout) {
        List<CompletableFuture<Optional<String>>> answers = requests.stream().map(r -> requestAsync(r.topic(), r.message(), timeout)).toList();
        return CompletableFuture.allOf(answers.toArray(CompletableFuture[]::new)).thenApply(_ -> answers.stream().map(CompletableFuture::join).toList());
    }

    // For messages that must not be lost. Default methods, so a test double of this interface keeps compiling without them.

    /** True once the broker has the message; false when it could not be sent within the timeout, never an exception. A null message is a tombstone, which removes the key from a compacted topic. */
    default boolean send(String topic, String key, Object message, Duration timeout) { throw new UnsupportedOperationException(getClass().getSimpleName() + " cannot send with confirmation"); }

    /**
     * Hands each record's key and value to the handler, and commits it only once the handler returned: a handler that
     * throws gets the same record again, waiting {@code firstWait}, then twice as long each time up to {@code longestWait},
     * for as long as it takes. A record the handler can never take must be dealt with inside it, not thrown.
     */
    default void subscribeUntilHandled(String topic, String group, int threads, BiConsumer<String, String> handler, Duration firstWait, Duration longestWait) { throw new UnsupportedOperationException(getClass().getSimpleName() + " cannot subscribe until handled"); }

    /** {@link #subscribeUntilHandled} with each record read as JSON into {@code type}; one that cannot be read as it is skipped with a warning, since no retry would change it. */
    default <T> void subscribeUntilHandled(String topic, String group, int threads, Class<T> type, Consumer<T> handler, Duration firstWait, Duration longestWait) { throw new UnsupportedOperationException(getClass().getSimpleName() + " cannot subscribe until handled"); }

    /** {@link #subscribe} on {@code threads} threads (one per partition at most), each record read as JSON into {@code type}; one that cannot be read as it is skipped with a warning. */
    default <T> void subscribe(String topic, String group, int threads, Class<T> type, Consumer<T> handler) { throw new UnsupportedOperationException(getClass().getSimpleName() + " cannot subscribe to records"); }

    /** Ends the wait of every {@link #subscribeUntilHandled} on the topic, so the record it was waiting on is tried now. */
    default void retryNow(String topic) { throw new UnsupportedOperationException(getClass().getSimpleName() + " cannot retry now"); }

    /** Stops every {@link #subscribeUntilHandled} on the topic, so a record it was waiting on goes to another member of its group. */
    default void unsubscribe(String topic) { throw new UnsupportedOperationException(getClass().getSimpleName() + " cannot unsubscribe"); }

    /** Creates the topic unless it exists, with these topic settings ({@code retention.ms}, {@code cleanup.policy}); false when the broker could not be reached. */
    default boolean createTopic(String topic, int partitions, Map<String, String> configs) { throw new UnsupportedOperationException(getClass().getSimpleName() + " cannot create topics"); }

    /** Every key's latest value on the topic, keys whose latest value is a tombstone left out: what a compacted topic holds. Empty when the broker could not be reached. */
    default Map<String, String> readAll(String topic, Duration timeout) { throw new UnsupportedOperationException(getClass().getSimpleName() + " cannot read a topic back"); }
}
