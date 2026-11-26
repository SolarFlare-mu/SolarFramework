package org.solarframework.mail.spring;

import org.solarframework.kafka.IKafkaService;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * The delivery contract of {@link IKafkaService} with no broker: a record waits until its handler returns, a throw
 * leaves it first in line, and {@link #retryNow} hands it over again. One line per topic, as one partition would be.
 */
class InMemoryKafka implements IKafkaService {
    final Map<String, List<String[]>> log = new ConcurrentHashMap<>();
    final Map<String, Map<String, String>> created = new ConcurrentHashMap<>();
    final Set<String> unreachable = ConcurrentHashMap.newKeySet();
    private final Map<String, Deque<String[]>> waiting = new ConcurrentHashMap<>();
    private final Map<String, BiConsumer<String, String>> handlers = new ConcurrentHashMap<>();

    @Override public synchronized boolean send(String topic, String key, Object message, Duration timeout) {
        if (unreachable.contains(topic)) return false;
        String[] r = {key, message == null ? null : message.toString()};
        log.computeIfAbsent(topic, _ -> new ArrayList<>()).add(r);
        if (r[1] != null) waiting.computeIfAbsent(topic, _ -> new ArrayDeque<>()).add(r);
        deliver(topic);
        return true;
    }
    @Override public synchronized void subscribeUntilHandled(String topic, String group, int threads, BiConsumer<String, String> handler, Duration firstWait, Duration longestWait) {
        handlers.put(topic, handler);
        deliver(topic);
    }
    @Override public synchronized void retryNow(String topic) { deliver(topic); }
    @Override public synchronized void unsubscribe(String topic) { handlers.remove(topic); }
    @Override public boolean createTopic(String topic, int partitions, Map<String, String> configs) {
        if (unreachable.contains(topic)) return false;
        Map<String, String> settings = new HashMap<>(configs);
        settings.put("partitions", String.valueOf(partitions));
        created.put(topic, settings);
        return true;
    }
    @Override public synchronized Map<String, String> readAll(String topic, Duration timeout) {
        Map<String, String> latest = new LinkedHashMap<>();
        for (String[] r : log.getOrDefault(topic, List.of())) {
            if (r[1] == null) latest.remove(r[0]);
            else latest.put(r[0], r[1]);
        }
        return latest;
    }
    synchronized int waitingOn(String topic) { return waiting.getOrDefault(topic, new ArrayDeque<>()).size(); }

    private void deliver(String topic) {
        BiConsumer<String, String> handler = handlers.get(topic);
        Deque<String[]> line = waiting.get(topic);
        if (handler == null || line == null) return;
        while (!line.isEmpty()) {
            String[] r = line.peek();
            try {
                handler.accept(r[0], r[1]);
            } catch (RuntimeException e) {
                return; // first in line until the next retry, as the real one seeks back to it
            }
            line.poll();
        }
    }

    @Override public void publish(String topic, Object message) { throw new UnsupportedOperationException(); }
    @Override public Optional<String> request(String topic, Object message, Duration timeout) { throw new UnsupportedOperationException(); }
    @Override public <T> List<T> requestList(String topic, Object message, Class<T> type, Duration timeout) { throw new UnsupportedOperationException(); }
    @Override public <T> Optional<T> requestOne(String topic, Object message, Class<T> type, Duration timeout) { throw new UnsupportedOperationException(); }
    @Override public void subscribe(String topic, String group, Consumer<String> handler) { throw new UnsupportedOperationException(); }
    @Override public void answer(String topic, String group, int threads, UnaryOperator<String> responder) { throw new UnsupportedOperationException(); }
    @Override public String getServers() { return "in-memory"; }
    @Override public void close() {}
}
