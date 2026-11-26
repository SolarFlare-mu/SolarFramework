package org.solarframework.mail.spring;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.solarframework.core.util.SolarHome;
import org.solarframework.mail.IMailOutbox;
import org.solarframework.mail.IMailService;
import org.solarframework.mail.dto.QueuedMail;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;
import org.springframework.util.backoff.ExponentialBackOff;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.solarframework.json.JSONItem.SimpleGSON;

/**
 * Queued letters as one JSON file each in {@code config/mail/outbox/}, sent by one worker thread and deleted the moment
 * the server takes them, so a body stays on disk no longer than it has to. A server that is down is retried for as
 * long as it takes, each mailbox on its own back-off; a refused address moves the letter to {@code failed/}.
 */
public class FileMailOutbox implements IMailOutbox {
    private static final Logger log = LoggerFactory.getLogger(FileMailOutbox.class);
    private static final String JSON = ".json";

    private final Path folder, failed;
    private final Function<String, IMailService> mailboxes;
    private final BackOff backOff;
    private final RetryPolicy burst;
    private final Clock clock;
    private final Map<String, Waiting> backingOff = new ConcurrentHashMap<>(); // per mailbox: in memory, so a restart tries everything at once
    private final Object wake = new Object();
    private boolean isWoken;
    private volatile boolean isClosed;
    private Thread worker;
    private FileChannel lockFile;
    private FileLock lock;

    private record Waiting(BackOffExecution execution, Instant next) {}

    public FileMailOutbox(Function<String, IMailService> mailboxes) {
        this(SolarHome.pathTo(MailConfig.OUTBOX_FOLDER), mailboxes, defaultBackOff(), RetryPolicy.builder().maxRetries(2).delay(Duration.ofSeconds(2)).predicate(e -> !MailFailures.isPermanent(e)).build(), Clock.systemUTC());
    }
    /** {@code burst} absorbs a blip within one attempt; {@code backOff} spaces the attempts of a mailbox whose server stays down. */
    public FileMailOutbox(Path folder, Function<String, IMailService> mailboxes, BackOff backOff, RetryPolicy burst, Clock clock) {
        this.folder = folder;
        this.failed = folder.resolve("failed");
        this.mailboxes = mailboxes;
        this.backOff = backOff;
        this.burst = burst;
        this.clock = clock;
    }
    private static ExponentialBackOff defaultBackOff() {
        ExponentialBackOff b = new ExponentialBackOff(Duration.ofMinutes(1).toMillis(), 2);
        b.setMaxInterval(Duration.ofMinutes(30).toMillis());
        return b;
    }


    @Override public void add(QueuedMail mail) {
        write(folder, mail);
        signal();
    }
    @Override public synchronized void resume(String mailbox) {
        for (Path f : jsonIn(failed)) {
            QueuedMail m = read(f);
            if (m == null || (mailbox != null && !mailbox.equals(m.mailbox()))) continue;
            write(folder, m);
            delete(f);
        }
        if (mailbox == null) backingOff.clear();
        else {
            backingOff.remove(mailbox);
            IMailService resolved = mailboxes.apply(mailbox);
            if (resolved != null) backingOff.remove(resolved.getName());
        }
        signal();
    }

    /** One pass over every waiting letter, oldest first. A mailbox whose server is down is skipped until its back-off ends; the others carry on. */
    synchronized void sendDue() {
        Set<String> down = new HashSet<>();
        for (Path f : jsonIn(folder)) {
            QueuedMail m = read(f);
            if (m == null) {
                setAsideDamaged(f);
                continue;
            }
            IMailService box = mailboxes.apply(m.mailbox());
            if (box == null || down.contains(box.getName()) || !isDue(box.getName())) continue; // no mailbox at all: it waits for one
            try {
                new RetryTemplate(burst).execute(() -> { box.send(m.to(), m.subject(), m.body()); return null; });
                delete(f);
                backingOff.remove(box.getName());
            } catch (RetryException e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                String reason = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
                if (MailFailures.isPermanent(cause)) {
                    write(failed, m.withFailedAttempt(reason));
                    delete(f);
                    log.warn("The server refused \"{}\" to {} through {} ({}); kept in {} until resumed", m.subject(), m.to(), box.getName(), reason, failed);
                } else {
                    write(folder, m.withFailedAttempt(reason));
                    down.add(box.getName());
                    Instant next = backOffFrom(box.getName());
                    log.warn("Could not send \"{}\" to {} through {} ({}); trying again at {}", m.subject(), m.to(), box.getName(), reason, next);
                }
            }
        }
    }
    private boolean isDue(String mailbox) {
        Waiting w = backingOff.get(mailbox);
        return w == null || !clock.instant().isBefore(w.next());
    }
    private Instant backOffFrom(String mailbox) {
        Waiting w = backingOff.get(mailbox);
        BackOffExecution execution = w == null ? backOff.start() : w.execution();
        Instant next = clock.instant().plusMillis(execution.nextBackOff());
        backingOff.put(mailbox, new Waiting(execution, next));
        return next;
    }
    Instant nextAttemptOf(String mailbox) {
        Waiting w = backingOff.get(mailbox);
        return w == null ? null : w.next();
    }


    /** Only one process drains a folder: without the lock this one still queues, and the holder sends. */
    @Override public synchronized void start() {
        if (worker != null || isClosed) return;
        try {
            Files.createDirectories(folder);
            lockFile = FileChannel.open(folder.resolve(".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            try { lock = lockFile.tryLock(); } catch (OverlappingFileLockException _) { lock = null; }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (lock == null) {
            log.info("Another process is sending the mail in {}; this one only queues", folder);
            closeLockFile();
            return;
        }
        worker = Thread.ofVirtual().name("mail-outbox").start(this::sendUntilClosed);
    }
    boolean isSending() { return lock != null && lock.isValid(); }
    private void sendUntilClosed() {
        while (!isClosed) {
            try {
                sendDue();
            } catch (RuntimeException e) {
                log.error("The mail outbox pass failed", e);
            }
            synchronized (wake) {
                try {
                    if (!isWoken && !isClosed) wake.wait(millisUntilNextAttempt());
                } catch (InterruptedException e) {
                    return;
                }
                isWoken = false;
            }
        }
    }
    /** Zero waits until woken: with no mailbox backing off, only a new letter or a resume gives the worker something to do. */
    private long millisUntilNextAttempt() {
        return backingOff.values().stream().map(Waiting::next).min(Comparator.naturalOrder()).map(n -> Math.max(1, Duration.between(clock.instant(), n).toMillis())).orElse(0L);
    }
    private void signal() {
        synchronized (wake) {
            isWoken = true;
            wake.notifyAll();
        }
    }
    @Override public void close() {
        isClosed = true;
        signal();
        Thread w;
        synchronized (this) { w = worker; }
        if (w != null) try { w.join(Duration.ofSeconds(10)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        synchronized (this) {
            worker = null;
            closeLockFile();
        }
    }
    private void closeLockFile() {
        try {
            if (lock != null) lock.release();
            if (lockFile != null) lockFile.close();
        } catch (IOException e) {
            log.warn("Could not release {}: {}", folder.resolve(".lock"), e.getMessage());
        }
        lock = null;
        lockFile = null;
    }


    /** Written beside its place and moved in, so a crash never leaves half a letter where a reader looks. */
    private static void write(Path dir, QueuedMail m) {
        Path target = dir.resolve(m.queuedAt().toEpochMilli() + "-" + m.id() + JSON), tmp = dir.resolve(target.getFileName() + ".tmp");
        try {
            Files.createDirectories(dir);
            Files.writeString(tmp, SimpleGSON.toJson(m), StandardCharsets.UTF_8);
            try { Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException _) { Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING); }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
    private static QueuedMail read(Path f) {
        try {
            QueuedMail m = SimpleGSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), QueuedMail.class);
            return m == null || m.id() == null || m.to() == null || m.queuedAt() == null ? null : m;
        } catch (Exception e) {
            return null;
        }
    }
    private void setAsideDamaged(Path f) {
        try {
            Files.createDirectories(failed);
            Files.move(f, failed.resolve(f.getFileName() + ".corrupt"), StandardCopyOption.REPLACE_EXISTING);
            log.warn("{} could not be read as a letter; moved to {}", f.getFileName(), failed);
        } catch (IOException e) {
            log.warn("{} could not be read as a letter, nor moved aside: {}", f, e.getMessage());
        }
    }
    private static void delete(Path f) {
        try { Files.deleteIfExists(f); } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    /** Oldest first by the time in the name, which a lexical sort gets wrong once the numbers differ in length. */
    private static List<Path> jsonIn(Path dir) {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(f -> f.getFileName().toString().endsWith(JSON)).sorted(Comparator.comparingLong(FileMailOutbox::queuedAtOf).thenComparing(Path::getFileName)).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
    private static long queuedAtOf(Path f) {
        String name = f.getFileName().toString();
        int dash = name.indexOf('-');
        try { return Long.parseLong(dash < 0 ? name : name.substring(0, dash)); } catch (NumberFormatException _) { return 0; }
    }
}
