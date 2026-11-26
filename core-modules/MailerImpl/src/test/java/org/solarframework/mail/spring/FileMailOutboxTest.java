package org.solarframework.mail.spring;

import jakarta.mail.Address;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.InternetAddress;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.solarframework.mail.IMailService;
import org.solarframework.json.JSONItem;
import org.solarframework.mail.dto.QueuedMail;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.mail.MailSendException;
import org.springframework.util.backoff.ExponentialBackOff;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.solarframework.mail.spring.ScriptedMailService.scriptedMailService;

/** The file store driven by hand: {@code sendDue} is one pass of the worker, and the clock only moves when a test moves it. */
class FileMailOutboxTest {
    @TempDir Path folder;
    private final MovableClock clock = new MovableClock();
    private final Map<String, IMailService> boxes = new ConcurrentHashMap<>();
    private final ScriptedMailService main = scriptedMailService(IMailService.DEFAULT);

    @BeforeEach void defaultMailbox() { boxes.put(IMailService.DEFAULT, main); }

    @Test void addWritesOneFileAndSendDeletesIt() throws Exception {
        FileMailOutbox outbox = outbox();
        outbox.add(QueuedMail.createFor(null, "a@b.c", "S", "B"));
        assertEquals(1, waiting().size());
        outbox.sendDue();
        assertEquals(1, main.sent.size());
        assertEquals(0, waiting().size(), "a sent letter must not stay on disk");
    }

    @Test void temporaryFailureKeepsTheFileAndBacksOff() throws Exception {
        FileMailOutbox outbox = outbox();
        main.script(down());
        outbox.add(QueuedMail.createFor(null, "a@b.c", "S", "B"));
        outbox.sendDue();
        assertEquals(1, read(waiting().getFirst()).attempts());
        outbox.sendDue();
        assertTrue(main.sent.isEmpty(), "the mailbox is backing off");
        clock.move(Duration.ofSeconds(61));
        outbox.sendDue();
        assertEquals(1, main.sent.size());
    }

    @Test void backOffDoublesAndStopsAtThirtyMinutes() {
        FileMailOutbox outbox = outbox();
        for (int i = 0; i < 10; i++) main.script(down());
        outbox.add(QueuedMail.createFor(null, "a@b.c", "S", "B"));
        List<Long> gaps = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Instant before = clock.instant();
            outbox.sendDue();
            Instant next = outbox.nextAttemptOf(IMailService.DEFAULT);
            gaps.add(Duration.between(before, next).toSeconds());
            clock.set(next);
        }
        assertEquals(List.of(60L, 120L, 240L, 480L, 960L, 1800L, 1800L, 1800L), gaps);
    }

    @Test void refusedAddressGoesToFailedAndTheNextOneStillSends() throws Exception {
        FileMailOutbox outbox = outbox();
        main.script(refused());
        outbox.add(mail(null, 1, "bad@x.example"));
        outbox.add(mail(null, 2, "good@x.example"));
        outbox.sendDue();
        assertEquals(1, failedFiles().size());
        assertEquals("good@x.example", main.sent.getFirst()[0]);
    }

    @Test void oneMailboxDownDoesNotHoldUpAnother() {
        FileMailOutbox outbox = outbox();
        ScriptedMailService a = scriptedMailService("A", down()), b = scriptedMailService("B");
        boxes.put("A", a);
        boxes.put("B", b);
        outbox.add(mail("A", 1, "a@x.example"));
        outbox.add(mail("B", 2, "b@x.example"));
        outbox.sendDue();
        assertEquals(1, b.sent.size());
        assertTrue(a.sent.isEmpty());
    }

    @Test void resumeRetriesNowAndBringsBackRefusedOnes() throws Exception {
        FileMailOutbox outbox = outbox();
        ScriptedMailService a = scriptedMailService("A", refused(), down());
        boxes.put("A", a);
        outbox.add(mail("A", 1, "refused@x.example"));
        outbox.add(mail("A", 2, "waiting@x.example"));
        outbox.sendDue();
        assertEquals(1, failedFiles().size());
        assertEquals(1, waiting().size());
        outbox.resume("A");
        outbox.sendDue();
        assertEquals(2, a.sent.size(), "resume must not wait out the back-off, and must give the refused one another chance");
        assertEquals(0, failedFiles().size());
    }

    @Test void removedMailboxFallsBackToDefault() {
        FileMailOutbox outbox = outbox();
        outbox.add(QueuedMail.createFor("gone", "a@b.c", "S", "B"));
        outbox.sendDue();
        assertEquals(1, main.sent.size());
    }

    @Test void noMailboxAtAllKeepsItWaiting() throws Exception {
        boxes.clear();
        FileMailOutbox outbox = outbox();
        outbox.add(QueuedMail.createFor(null, "a@b.c", "S", "B"));
        outbox.sendDue();
        assertEquals(1, waiting().size());
        assertEquals(0, failedFiles().size(), "no mailbox is not a refusal");
    }

    @Test void leftoversFromAnEarlierRunAreSent() {
        outbox().add(QueuedMail.createFor(null, "a@b.c", "S", "B"));
        outbox().sendDue();
        assertEquals(1, main.sent.size());
    }

    @Test void secondProcessOnlyQueues() {
        FileMailOutbox first = outbox(), second = outbox();
        try {
            first.start();
            second.start();
            assertTrue(first.isSending());
            assertFalse(second.isSending(), "two workers draining one folder would send every letter twice");
        } finally {
            first.close();
            second.close();
        }
    }

    @Test void bodyWithAccentsAndNewlinesSurvivesTheFile() {
        FileMailOutbox outbox = outbox();
        outbox.add(QueuedMail.createFor(null, "a@b.c", "Réponse", "Réponse de l’agence\nLigne 2"));
        outbox().sendDue();
        assertEquals("Réponse de l’agence\nLigne 2", main.sent.getFirst()[2]);
        assertEquals("Réponse", main.sent.getFirst()[1]);
    }

    @Test void damagedFileIsSetAsideAndTheRestStillSend() throws Exception {
        FileMailOutbox outbox = outbox();
        Files.writeString(folder.resolve("1-bad.json"), "{not json");
        Files.writeString(folder.resolve("2-x.json.tmp"), "half");
        outbox.add(mail(null, 3, "good@x.example"));
        outbox.sendDue();
        assertEquals(1, main.sent.size());
        assertTrue(Files.exists(folder.resolve("failed").resolve("1-bad.json.corrupt")));
        assertTrue(Files.exists(folder.resolve("2-x.json.tmp")), "a half-written file belongs to a writer still at work");
    }

    @Test void parallelAddsLoseNothing() throws Exception {
        FileMailOutbox outbox = outbox();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 50; i++) threads.add(Thread.ofVirtual().start(() -> outbox.add(QueuedMail.createFor(null, "a@b.c", "S", "B"))));
        for (Thread t : threads) t.join();
        assertEquals(50, waiting().size());
    }


    private FileMailOutbox outbox() {
        Function<String, IMailService> lookup = name -> boxes.getOrDefault(name == null ? IMailService.DEFAULT : name, boxes.get(IMailService.DEFAULT));
        ExponentialBackOff backOff = new ExponentialBackOff(60_000, 2);
        backOff.setMaxInterval(1_800_000);
        return new FileMailOutbox(folder, lookup, backOff, RetryPolicy.withMaxRetries(0), clock);
    }
    private static QueuedMail mail(String mailbox, long queuedAt, String to) {
        return new QueuedMail(UUID.randomUUID().toString(), mailbox, to, "S", "B", Instant.ofEpochMilli(queuedAt), 0, null);
    }
    private static MailSendException down() { return new MailSendException("Mail server connection failed"); }
    private static MailSendException refused() {
        try {
            return new MailSendException("Failed messages", new SendFailedException("550 no such user", null, null, null, new Address[]{new InternetAddress("bad@x.example")}));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
    private List<Path> waiting() throws Exception { return jsonIn(folder); }
    private List<Path> failedFiles() throws Exception { return Files.isDirectory(folder.resolve("failed")) ? jsonIn(folder.resolve("failed")) : List.of(); }
    private static List<Path> jsonIn(Path dir) throws Exception {
        try (Stream<Path> files = Files.list(dir)) { return files.filter(f -> f.toString().endsWith(".json")).sorted().toList(); }
    }
    private static QueuedMail read(Path file) throws Exception { return JSONItem.SimpleGSON.fromJson(Files.readString(file), QueuedMail.class); }

    static final class MovableClock extends Clock {
        private volatile Instant now = Instant.parse("2026-10-29T08:00:00Z");
        void move(Duration by) { now = now.plus(by); }
        void set(Instant to) { now = to; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
