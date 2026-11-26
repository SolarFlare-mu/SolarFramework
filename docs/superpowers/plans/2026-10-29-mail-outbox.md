# Mail Outbox Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `queue()` beside `send()` on the mailer: returns at once, keeps the email on disk (or in a Kafka topic) until the SMTP server takes it, retries forever, sets aside refused addresses, and `resume()` retries now.

**Architecture:** `MailerAPI` gains the `IMailOutbox` store interface, a `QueuedMail` record, an `OutboxSettings` record and an `IMailOutboxFactory` SPI. `MailerImpl` gains `FileMailOutbox` (one JSON file per email, one worker thread) and `MailManager` picks the store from `config/mail/outbox.json`, finding a non-file store through `java.util.ServiceLoader`. The new `MailerKafkaImpl` module provides the Kafka store and registers its factory in `META-INF/services`. MauCareers' `tell()` switches to `queue`.

**Tech Stack:** Java 25, Spring Framework 7 (`org.springframework.core.retry.RetryTemplate`/`RetryPolicy`, `org.springframework.util.backoff.ExponentialBackOff`), Spring Kafka 4.1 (managed by `spring-boot-starter-parent` 4.1.0), Gson through `JSONItem.SimpleGSON`, JUnit 5, `spring-kafka-test`'s `EmbeddedKafkaKraftBroker`.

**Spec:** `docs/superpowers/specs/2026-10-29-mail-outbox-design.md` — read it first; this plan argues from it.

## Global Constraints

- **Never commit, push or use `gh` in SolarFramework** (`.claude/CLAUDE.md`, enforced by deny rules). There are no commit steps; changes stay in the working tree for the user.
- **Edit files with the Edit/Write tools, never the shell** (`hooks/no-shell-edits.sh`).
- **No Spring stereotype on any new class**; everything is built with `new`. No new `@Configuration` is needed: `MailConfig` already builds the `MailManager`, which picks the store.
- `MailerAPI` and `MailerImpl` must not depend on Kafka. Only `MailerKafkaImpl` does.
- **`send()` is unchanged.** Sign-up, password reset, account deletion and the contact form keep using it.
- **Logs name recipient and subject only, never the body** (as `MailService.send` does).
- Paths go through `SolarHome.pathTo`: settings `config/mail/outbox.json`, waiting emails `config/mail/outbox/`, refused ones `config/mail/outbox/failed/`.
- Back-off: from 1 minute, doubling, capped at 30 minutes, unlimited attempts. Kafka main-topic retention is **7 days** (`retention.ms=604800000`).
- The `MailerKafkaImpl` artifactId is `mailer-kafka-impl` (lowercase kebab case; GitHub Packages refuses capitals).
- Code style per `.claude/CLAUDE.md` *Code Efficiency Rules*: single-line code on one line, short names, no comments explaining the obvious, minimal imports. Names per `.claude/NAMING.md`: a method that creates something says so, and a yes/no value starts with `is`/`has`/`can`.
- Build with the wrapper, offline, for changed modules plus dependents only, never the full reactor: `./mvnw.cmd -o clean install -pl <modules> -amd`. The concurrent SolarERP/MauCareers session builds against `mailer-impl:1.0` from `.m2`; every change here is additive (default methods, new classes), so installing is safe. Say so if anything stops being additive.
- Every module touched has its `README.md` updated in the same task; add a `CHANGELOG.md` line under "Not released yet" for each change a host would notice.
- Worklog: create `.claude/work/DONE/2026-10-29<next letter>-mail-outbox-queued-mail-with-and-without-kafka.md` at the end of Task 1 and update it after every task (format in `.claude/CLAUDE.md` *Worklog*).

## Review Focus

1. **French text and line breaks in a body** (`é`, `’`, `\n`) must come back byte-for-byte from a file and from Kafka. Tests: `bodyWithAccentsAndNewlinesSurvivesTheFile` (Task 2) and `bodyWithAccentsSurvivesKafka` (Task 4).
2. **A damaged or half-written file in `outbox/`** (unparsable JSON, a stray `.tmp`) must not stop the worker or loop forever. Expected: an unparsable `.json` moves to `failed/` with `.corrupt` added to its name and a warning; `.tmp` files are ignored. Test: `damagedFileIsSetAsideAndTheRestStillSend` (Task 2).
3. **Many `queue()` calls at once.** `tellOfficers` emails every officer in a loop, and requests run in parallel. Expected: 50 parallel `add`s leave 50 distinct files and none is lost. Test: `parallelAddsLoseNothing` (Task 2).
4. **A new email must not wait behind another mailbox's back-off.** Mailbox A is backing off 30 minutes; an email queued on B goes out at once. Test: `emailOnHealthyMailboxIsNotHeldBySomeoneElsesBackOff` (Task 3, real worker thread).
5. **A blank or null recipient** can never be sent, so `queue` refuses it at once with `IllegalArgumentException` instead of storing it forever. Test: `blankRecipientIsRefusedAtOnce` (Task 1).

---

### Task 1: The API — `queue`, `resume`, the store interface and its records

**Files:**
- Create: `core-modules/MailerAPI/src/main/java/org/solarframework/mail/IMailOutbox.java`
- Create: `core-modules/MailerAPI/src/main/java/org/solarframework/mail/IMailOutboxFactory.java`
- Create: `core-modules/MailerAPI/src/main/java/org/solarframework/mail/dto/QueuedMail.java`
- Create: `core-modules/MailerAPI/src/main/java/org/solarframework/mail/dto/OutboxSettings.java`
- Modify: `core-modules/MailerAPI/src/main/java/org/solarframework/mail/IMailService.java` (two default methods)
- Modify: `core-modules/MailerAPI/src/main/java/org/solarframework/mail/IMailManager.java` (three methods)
- Test: `core-modules/MailerAPI/src/test/java/org/solarframework/mail/QueuedMailTest.java`
- Docs: `core-modules/MailerAPI/README.md`

**Interfaces:**
- Produces:
  - `record QueuedMail(String id, String mailbox, String to, String subject, String body, Instant queuedAt, int attempts, String lastError)`. `mailbox` may be null, meaning the default. `static QueuedMail createFor(String mailbox, String to, String subject, String body)` makes `id` a random UUID string, `queuedAt` now, `attempts` 0 and `lastError` null, and throws `IllegalArgumentException` when `to` is null or blank. `QueuedMail withFailedAttempt(String error)` returns a copy with `attempts + 1` and `lastError = error`.
  - `record OutboxSettings(String store, String bootstrapServers, String topic)` with `public static final String FILE = "file", KAFKA = "kafka"`. The compact constructor turns a null or blank `store` into `FILE`.
  - `interface IMailOutbox extends AutoCloseable { void add(QueuedMail mail); void resume(String mailbox); void start(); @Override void close(); }`. `resume(null)` means every mailbox. `add` never throws for a server or broker problem.
  - `interface IMailOutboxFactory { String store(); IMailOutbox createFor(OutboxSettings settings, IMailManager manager, IMailOutbox fallback); }`
  - `IMailManager`: `void queue(String mailbox, String to, String subject, String body);`, `void resume();` (every mailbox), `IMailOutbox getOutbox();`
  - `IMailService`: `default void queue(String to, String subject, String body)` delegates to `MailRegistry.SolarMailManager.queue(getName(), …)`. `default void resume()` delegates to `SolarMailManager.getOutbox().resume(getName())`. Both throw `IllegalStateException("No mail manager is registered, so there is nowhere to keep a queued email")` when `SolarMailManager` is null. That is the spec's "not a silent drop" for a bare `MailService`.

- [ ] **Step 1: Write the failing tests** in `QueuedMailTest`:
  - `createForFillsIdTimeAndNoAttempts`: `createFor("notices", "a@b.c", "S", "B")` has a non-blank `id`, `attempts == 0`, `lastError == null`, a `queuedAt` within 5 s of now, and two calls give different ids.
  - `blankRecipientIsRefusedAtOnce`: `assertThrows(IllegalArgumentException.class, …)` for `to` = `null`, `""` and `"  "`.
  - `withFailedAttemptCountsAndKeepsTheRest`: after `withFailedAttempt("timeout")`, `attempts == 1`, `lastError == "timeout"`, and `id`, `to`, `body` are unchanged.
  - `settingsDefaultToTheFileStore`: `new OutboxSettings(null, null, null).store()` and `new OutboxSettings(" ", …).store()` equal `OutboxSettings.FILE`.
  - `queueWithNoManagerIsRefusedNotDropped`: with `MailRegistry.SolarMailManager = null`, an anonymous `IMailService` stub's `queue("a@b.c", "S", "B")` throws `IllegalStateException`. `MailerAPI` has no `MailService`, so the stub implements every method with trivial bodies.
- [ ] **Step 2: Run them and see them fail**: `./mvnw.cmd -o test -pl core-modules/MailerAPI`. Expected: compilation failure (types missing).
- [ ] **Step 3: Implement the four new types and the interface methods** exactly as in *Interfaces*. Each new type gets a one-line javadoc in the house style.
- [ ] **Step 4: Run them and see them pass**: same command. Expected: `QueuedMailTest` 5/5. `MailerImpl` will not compile until Task 3 adds `MailManager`'s three methods, so don't install yet.
- [ ] **Step 5: Docs.** Add `queue`/`resume` to `MailerAPI/README.md` beside `send`, and say when to use which (a caller who must know at once uses `send`). Also list `IMailOutbox`, `IMailOutboxFactory`, `QueuedMail` and `OutboxSettings`. Create the worklog entry.

### Task 2: `FileMailOutbox` — files, the per-mailbox back-off, refused addresses, `resume`

**Files:**
- Create: `core-modules/MailerImpl/src/main/java/org/solarframework/mail/spring/MailFailures.java`
- Create: `core-modules/MailerImpl/src/main/java/org/solarframework/mail/spring/FileMailOutbox.java`
- Modify: `core-modules/MailerImpl/src/main/java/org/solarframework/mail/spring/MailConfig.java` (two constants)
- Test: `core-modules/MailerImpl/src/test/java/org/solarframework/mail/spring/MailFailuresTest.java`
- Test: `core-modules/MailerImpl/src/test/java/org/solarframework/mail/spring/FileMailOutboxTest.java`
- Test helper: `core-modules/MailerImpl/src/test/java/org/solarframework/mail/spring/ScriptedMailService.java`

**Interfaces:**
- Consumes: Task 1's `IMailOutbox`, `QueuedMail`.
- Produces:
  - `public final class MailFailures { public static boolean isPermanent(Throwable e) }`. It walks the cause chain. **Permanent:** `org.springframework.mail.MailParseException`; a `jakarta.mail.SendFailedException` whose `getInvalidAddresses()` is non-empty; an `org.eclipse.angus.mail.smtp.SMTPAddressFailedException` with a return code ≥ 500. Everything else is temporary, including `MailAuthenticationException`, `MailSendException` with no invalid addresses, timeouts, and 4xx codes. When unsure, it's temporary.
  - `MailConfig.OUTBOX_FILE = "config/mail/outbox.json"`, `MailConfig.OUTBOX_FOLDER = "config/mail/outbox"`.
  - `public class FileMailOutbox implements IMailOutbox`:
    - `public FileMailOutbox(Path folder, Function<String, IMailService> mailboxes, BackOff backOff, RetryPolicy burst, Clock clock)`
    - `public FileMailOutbox(Function<String, IMailService> mailboxes)`: folder `SolarHome.pathTo(MailConfig.OUTBOX_FOLDER)`; `ExponentialBackOff` initial 60 000 ms, multiplier 2, max interval 1 800 000 ms, no attempt limit; burst `RetryPolicy.builder().maxRetries(2).delay(Duration.ofSeconds(2)).predicate(e -> !MailFailures.isPermanent(e)).build()`; `Clock.systemUTC()`.
    - package-private `void sendDue()`: one pass over every waiting email that is due, oldest first. Tests call it directly, without `start()`.
    - `add`, `resume`, `start`, `close` from `IMailOutbox`.
  - `ScriptedMailService extends MailService` (test only): overrides `send` to throw the next scripted `RuntimeException`, or record `(to, subject, body)` in a public `List<String[]> sent` once its script is empty. Built with `scriptedMailService(String name, RuntimeException... failures)`.

Decisions the signature doesn't make:
- **File name** `<queuedAt epoch millis>-<id>.json`, so sorting by name is oldest first. Written as a `.tmp` sibling and moved into place, the same as `JSONItem.Write`, with `JSONItem.SimpleGSON`, UTF-8.
- **Mailbox lookup**: `mailboxes.apply(mail.mailbox())`. With `MailManager::getService` that already falls back to the default. A `null` result (no mailbox at all) leaves the email waiting. Back-off state is keyed by the **resolved** service's `getName()`.
- **Per-mailbox state** lives in memory: a `Map<String, …>` holding the mailbox's `BackOffExecution` and its next-attempt `Instant`. It is cleared by a successful send and by `resume`. A restart therefore retries everything at once, which is what we want. The file stores `attempts` and `lastError` for diagnostics only.
- **One attempt** = `new RetryTemplate(burst).execute(...)`, unwrapping the `RetryException` cause before classifying. On success the file is deleted. On a permanent failure the file is rewritten via `withFailedAttempt` into `failed/`, with a warning naming recipient and subject, and the pass carries on. On a temporary failure the file is rewritten via `withFailedAttempt` in place, the mailbox's next attempt is set to `clock.instant() + nextBackOff()`, and the pass **skips the rest of that mailbox only**.
- `resume(mailbox)` moves that mailbox's files from `failed/` back to `outbox/`, matched on the **stored** `mailbox` field, where `null` matches every file, and clears that mailbox's back-off state. `resume(null)` does it for all of them.
- **Lock**: `start()` takes `FileChannel.tryLock()` on `<folder>/.lock`, treating `OverlappingFileLockException` as "not got". Without the lock, `add` still writes files, but the worker never sends. It logs once at info level: `"Another process is sending the mail in {folder}; this one only queues"`. `sendDue()` called directly in tests ignores the lock.

- [ ] **Step 1: Write the failing `MailFailuresTest`**: `parseExceptionIsPermanent`; `invalidAddressIsPermanent` (a `MailSendException` wrapping `new SendFailedException("x", null, null, new Address[]{new InternetAddress("bad@x")})`); `wrongPasswordIsTemporary` (`MailAuthenticationException`); `connectionTroubleIsTemporary` (`MailSendException("timeout")` with no cause); `unknownIsTemporary` (`new RuntimeException()`).
- [ ] **Step 2: Write the failing `FileMailOutboxTest`.** Use a `@TempDir` folder, a mutable test `Clock`, `ExponentialBackOff(60_000, 2)` with max interval 1 800 000, and `RetryPolicy.withMaxRetries(0)`, so each `sendDue` makes exactly one attempt per email. `mailboxes` is a `Map<String, IMailService>` lookup that falls back to `"Default"`:
  - `addWritesOneFileAndSendDeletesIt`: after `add`, one `.json` file exists. After `sendDue`, `sent` has it and the folder holds no `.json`.
  - `temporaryFailureKeepsTheFileAndBacksOff`: the script holds one `MailSendException("down")`. The first `sendDue` leaves the file with `attempts == 1`. A second `sendDue` at the same clock time sends nothing. Moving the clock 61 s on and running `sendDue` sends it.
  - `backOffDoublesAndStopsAtThirtyMinutes`: the script holds ten temporary failures. After each failure, advance the clock exactly to the next attempt, and check the gaps are 60, 120, 240, 480, 960, 1800, 1800 … seconds.
  - `refusedAddressGoesToFailedAndTheNextOneStillSends`: two emails on one mailbox. The first gets a permanent failure. After one `sendDue` the first is in `failed/` and the second is in `sent`.
  - `oneMailboxDownDoesNotHoldUpAnother`: `"A"` fails temporarily and `"B"` succeeds. One `sendDue` sends B's email.
  - `resumeRetriesNowAndBringsBackRefusedOnes`: one email backing off and one in `failed/`, both on `"A"`. After `resume("A")` and `sendDue` at the same clock time, both are sent.
  - `removedMailboxFallsBackToDefault`: an email queued on `"gone"`, with only `"Default"` registered, is sent by `"Default"`.
  - `noMailboxAtAllKeepsItWaiting`: the lookup returns `null`. `sendDue` leaves the file, and nothing goes to `failed/`.
  - `leftoversFromAnEarlierRunAreSent`: `add` on one instance; a **new** instance on the same folder sends it on `sendDue`.
  - `secondProcessOnlyQueues`: two instances on one folder, both `start()`ed. Only the first holds the lock (expose `boolean isSending()`, package-private). Close both.
  - Review Focus `bodyWithAccentsAndNewlinesSurvivesTheFile`: body `"Réponse de l’agence\nLigne 2"` arrives in `sent` unchanged.
  - Review Focus `damagedFileIsSetAsideAndTheRestStillSend`: write `outbox/1-bad.json` = `"{not json"` and `outbox/2-x.json.tmp`, then `add` a good one. After `sendDue`, the good one is sent, `failed/1-bad.json.corrupt` exists, and the `.tmp` file is untouched.
  - Review Focus `parallelAddsLoseNothing`: 50 `add`s from 50 virtual threads leave 50 `.json` files.
- [ ] **Step 3: Run them and see them fail**: `./mvnw.cmd -o test -pl core-modules/MailerImpl -am`. Expected: compilation failure.
- [ ] **Step 4: Implement `MailFailures`, the two constants and `FileMailOutbox`** per *Interfaces* and *Decisions*. Before anything else, give `MailManager` Task 1's three new `IMailManager` methods as `throw new UnsupportedOperationException("Task 3")` stubs, so `MailerImpl` compiles. Task 3 replaces them. `start()` launches one virtual thread named `"mail-outbox"`. It runs `sendDue()`, then waits on a monitor until the earliest next attempt of any mailbox with waiting mail (or indefinitely if none), until `add`/`resume` notifies it, or until `close()` happens. `close()` stops the thread, waits up to 10 s, and releases the lock.
- [ ] **Step 5: Run them and see them pass**: same command. Expected: `MailFailuresTest` 5/5, `FileMailOutboxTest` 13/13, and `MailConfigFileTest` still green.

### Task 3: `MailManager` picks and runs the store

**Files:**
- Create: `core-modules/MailerImpl/src/main/java/org/solarframework/mail/spring/OutboxSettingsFile.java`
- Modify: `core-modules/MailerImpl/src/main/java/org/solarframework/mail/spring/MailManager.java`
- Modify: `core-modules/MailerImpl/src/test/java/org/solarframework/mail/spring/MailConfigFileTest.java` (cleanup only)
- Test: `core-modules/MailerImpl/src/test/java/org/solarframework/mail/spring/MailManagerOutboxTest.java`
- Docs: `core-modules/MailerImpl/README.md`, `CHANGELOG.md`

**Interfaces:**
- Consumes: Task 1 (`IMailManager.queue/resume/getOutbox`, `IMailOutboxFactory`, `OutboxSettings`) and Task 2 (`FileMailOutbox`, `MailConfig.OUTBOX_FILE`).
- Produces:
  - `class OutboxSettingsFile extends JSONItem<OutboxSettingsFile>`: `file()` returns `MailConfig.OUTBOX_FILE`; it holds the three `OutboxSettings` fields and has `OutboxSettings settings()`.
  - `MailManager.getOutbox()` (synchronized, lazy):
    1. Read settings with `JSONItem.ReadOrCreate(OutboxSettingsFile.class, <file-store default>)`.
    2. Build `FileMailOutbox(this::getService)`.
    3. If the store is `KAFKA`, find the factory with `ServiceLoader.load(IMailOutboxFactory.class, MailManager.class.getClassLoader())` where `store()` equals `"kafka"`. If none, throw `IllegalStateException("config/mail/outbox.json names the kafka store, but mailer-kafka-impl is not on the classpath")`. Otherwise use `factory.createFor(settings, this, file)`.
    4. Call `start()` on the file store always (it drains Kafka's fallback files too) and on the chosen store if it's a different one.
  - `queue(mailbox, to, subject, body)` → `getOutbox().add(QueuedMail.createFor(mailbox, to, subject, body))`. `resume()` → `getOutbox().resume(null)`.
  - `LoadFromFile()` ends with `getOutbox()`, so the leftovers of the last run go out at start-up. `close()` also closes the outbox(es) and forgets them.
  - **Where the worker starts (a plan decision that refines the spec):** the spec says the worker is "started by `new MailManager()`". It starts lazily instead: in `LoadFromFile()`, which both `MailConfig` and a plain host call, or on the first `queue`/`resume`/`getOutbox`. Otherwise every bare `new MailManager()`, such as the ones in `MailConfigFileTest`, would start a thread, take a lock and write `outbox.json`. Write the same reasoning into `MailerImpl/README.md`.

- [ ] **Step 1: Write the failing `MailManagerOutboxTest`.** Use a temp `solar.home`, set and restored the way `MailConfigFileTest` does it. Register `ScriptedMailService` mailboxes with `addService`, and always `close()` the manager in `@AfterEach`:
  - `noSettingsFileMeansTheFileStore`: `getOutbox()` is a `FileMailOutbox`, and `config/mail/outbox.json` now exists with `"store": "file"`.
  - `kafkaNamedWithoutTheModuleFailsClearly`: write `{"store":"kafka","topic":"t"}` first; `getOutbox()` throws `IllegalStateException` whose message contains `mailer-kafka-impl`.
  - `queuedEmailIsSentByTheWorker`: `queue(null, "a@b.c", "S", "B")`; within 5 s (poll every 50 ms), the default mailbox's `sent` holds it, and `config/mail/outbox/` holds no `.json`.
  - `queueWorksBeforeAnyMailboxExists`: with no mailbox registered, `queue(null, …)` returns without throwing and leaves one file. After `addService(default)` and `resume()`, it is sent within 5 s.
  - `serviceQueueAndResumeGoThroughTheManager`: `getService("notices").queue(…)` stores an email whose `mailbox` is `"notices"`.
  - Review Focus `emailOnHealthyMailboxIsNotHeldBySomeoneElsesBackOff`: `"A"` scripted with 100 temporary failures and `"B"` healthy, both queued. B's email is in `sent` within 5 s while A's file is still waiting.
- [ ] **Step 2: Run them and see them fail**: `./mvnw.cmd -o test -pl core-modules/MailerImpl -am`.
- [ ] **Step 3: Implement `OutboxSettingsFile` and the `MailManager` changes** per *Interfaces*.
- [ ] **Step 4: Fix `MailConfigFileTest`'s cleanup.** `LoadFromFile` now also writes `outbox.json` and `outbox/`, so the hand-listed `deleteIfExists` calls would fail on a non-empty folder. Close each manager the test makes before cleanup (on Windows, the `.lock` file can't be deleted while it's held), then delete the temp home recursively.
- [ ] **Step 5: Run them and see them pass**, then install: `./mvnw.cmd -o clean install -pl core-modules/MailerAPI,core-modules/MailerImpl -amd`. Expected: BUILD SUCCESS, with every `MailerImpl` test green (`MailConfigFileTest` included) and dependents compiled.
- [ ] **Step 6: Docs.** In `MailerImpl/README.md`, describe the outbox folder and `failed/`, `outbox.json`, retry-forever and refused addresses, `resume`, the lock (one process sends per folder), and duplicates being possible after a crash. Add a `CHANGELOG.md` line: "`queue()`/`resume()` on `IMailService`, `queue()` on `IMailManager`: mail that waits on disk until the server takes it". Update the worklog.

### Task 4R: the Kafka store through KafkaAPI (replaces Task 4 below, user's decision mid-run)

The user: "the mailer could use Kafka API in case it exists". No `MailerKafkaImpl`. The Kafka plumbing stays in the existing `KafkaAPI`/`KafkaImpl` pair, owned by the SolarERP session, which agreed to these additions. The mail logic lives in `MailerImpl`, which depends on `kafka-api` only, as `<optional>`.

**Files:**
- Modify: `core-modules/KafkaAPI/src/main/java/org/solarframework/kafka/IKafkaService.java` (new methods only)
- Modify: `core-modules/KafkaImpl/src/main/java/org/solarframework/kafka/spring/KafkaService.java` (new methods only; the new containers are closed in `close()`)
- Modify: `core-modules/KafkaImpl/pom.xml` (`spring-kafka-test`, test scope)
- Test: `core-modules/KafkaImpl/src/test/java/org/solarframework/kafka/spring/KafkaServiceDeliveryTest.java` (embedded KRaft broker; read `getBrokersAsString()`, never assume 9092)
- Modify: `core-modules/MailerImpl/pom.xml` (`kafka-api`, `<optional>true</optional>`)
- Create: `core-modules/MailerImpl/src/main/java/org/solarframework/mail/spring/KafkaMailOutbox.java`, `KafkaMailOutboxFactory.java`, `src/main/resources/META-INF/services/org.solarframework.mail.IMailOutboxFactory`
- Test: `core-modules/MailerImpl/src/test/java/org/solarframework/mail/spring/KafkaMailOutboxTest.java` (against an in-memory `IKafkaService` fake, so no broker is needed)
- Modify: `OutboxSettings` and `OutboxSettingsFile` lose `bootstrapServers`, since the broker is `SolarKafka`'s.
- Docs: KafkaAPI and KafkaImpl READMEs (method lists), MailerImpl README, CHANGELOG lines.

**Interfaces (new on `IKafkaService`; no existing method changes):**
- `boolean send(String topic, String key, Object message, Duration timeout)`: true once the broker acknowledged (`acks=all`). A null message is a tombstone. Never throws.
- `void subscribeUntilHandled(String topic, String group, int threads, BiConsumer<String, String> handler, Duration firstWait, Duration longestWait)`: hands over `(key, value)`. A record is committed only after the handler returns (`AckMode.RECORD`). A handler that throws is retried forever (`DefaultErrorHandler` with an unlimited `ExponentialBackOff` from `firstWait`, doubling, capped at `longestWait`).
- `void retryNow(String topic)`: stop() and start() that topic's `subscribeUntilHandled` containers.
- `boolean createTopic(String topic, int partitions, Map<String, String> configs)`: creates the topic if missing; false when the broker is unreachable.
- `Map<String, String> readAll(String topic, Duration timeout)`: every key's latest value, read from the beginning to the end offsets with a group-less consumer, tombstoned keys dropped. Empty when unreachable.

**Mail side:** `KafkaMailOutbox(IKafkaService kafka, String topic, IMailManager manager, IMailOutbox fallback, Predicate<Throwable> isRefused)`:
- `add` = `send(topic, mailbox or "", json, 6 s)`, and on `false`, `fallback.add` plus a warning.
- `start` creates the topic (3 partitions, `retention.ms=604800000`) and `<topic>.failed` (1 partition, `cleanup.policy=compact`), then calls `subscribeUntilHandled(topic, topic + ".sender", 3, deliver, 1 min, 30 min)`.
- `deliver`:
  - An unreadable value is logged and skipped.
  - No mailbox throws, which means retry.
  - A refused address is `send(failed, id, json)`; if that returns false, it throws, so the record is retried rather than lost.
  - Any other failure is rethrown.
- `resume(mailbox)` calls `retryNow(topic)`, then for each matching email in `readAll(failed)`, does `send(topic, …)` followed by the tombstone `send(failed, id, null)`.
- The JSON is `JSONItem.SimpleGSON`, the same format as the files.

**Factory:** `KafkaMailOutboxFactory.createFor` needs a non-blank topic. It also needs `KafkaRegistry.SolarKafka` to be set; otherwise it throws `IllegalStateException`. It catches `NoClassDefFoundError` (kafka-api absent) and throws `IllegalStateException(... "add kafka-impl")`.

### Task 4 (superseded by 4R): `MailerKafkaImpl` — the Kafka store

**Files:**
- Create: `core-modules/MailerKafkaImpl/pom.xml`
- Create: `core-modules/MailerKafkaImpl/src/main/java/org/solarframework/mail/kafka/KafkaMailOutbox.java`
- Create: `core-modules/MailerKafkaImpl/src/main/java/org/solarframework/mail/kafka/KafkaMailOutboxFactory.java`
- Create: `core-modules/MailerKafkaImpl/src/main/resources/META-INF/services/org.solarframework.mail.IMailOutboxFactory` (one line: `org.solarframework.mail.kafka.KafkaMailOutboxFactory`)
- Create: `core-modules/MailerKafkaImpl/README.md`
- Modify: root `pom.xml` (`<module>core-modules/MailerKafkaImpl</module>` after `MailerImpl`; a `dependencyManagement` entry for `mailer-kafka-impl` at `1.0`)
- Test: `core-modules/MailerKafkaImpl/src/test/java/org/solarframework/mail/kafka/KafkaMailOutboxTest.java`
- Docs: root `README.md` (module table row and artifactId list), `.claude/CLAUDE.md` (module layout line), `CHANGELOG.md`

**Interfaces:**
- Consumes: Task 1 (`IMailOutbox`, `IMailOutboxFactory`, `OutboxSettings`, `QueuedMail`), Task 2 (`MailFailures.isPermanent`), Task 3 (`MailManager.getService` fallback; `getOutbox()` finds this factory). The test reuses `ScriptedMailService`: copy it into this module's test folder, since test classes aren't shared between modules.
- Produces:
  - `KafkaMailOutboxFactory implements IMailOutboxFactory`: `store()` returns `"kafka"`. `createFor` throws `IllegalStateException("config/mail/outbox.json must name a topic when the store is kafka")` for a blank topic, and `IllegalStateException` naming `bootstrapServers` when that is blank.
  - `KafkaMailOutbox(OutboxSettings settings, IMailManager manager, IMailOutbox fallback)`.
- pom: parent `solar-framework` 1.0, `relativePath ../../pom.xml`. Depends on `mailer-api`, `mailer-impl`, `org.springframework.kafka:spring-kafka`; test: `spring-kafka-test`, `junit-jupiter`. Versions are managed by the Boot parent.

Decisions:
- **Records**: value = `QueuedMail` as JSON through `JSONItem.SimpleGSON` (String serializer, UTF-8). Main-topic key = `mailbox`, or `""` for null. **Failed-topic key = `id`** (compaction needs one key per email).
- **Topics** are created at `start()` via `new KafkaAdmin(Map.of(BOOTSTRAP_SERVERS_CONFIG, …)).createOrModifyTopics(...)`: the main topic with 3 partitions and `retention.ms=604800000`; `<topic>.failed` with 1 partition and `cleanup.policy=compact`. If the broker is unreachable, warn and carry on, since the fallback covers `add`.
- **Producer**: `DefaultKafkaProducerFactory` with `acks=all`, `max.block.ms=3000`, `request.timeout.ms=3000`, `delivery.timeout.ms=5000`. `add` = `template.send(topic, key, json).get(6, SECONDS)`. Any exception means `fallback.add(mail)` plus a warning `"Kafka unreachable, kept {subject} to {to} on disk instead"`. It never throws.
- **Listener**: `ConcurrentMessageListenerContainer` with concurrency 3 (one consumer per partition, so a back-off blocks one partition, not the whole topic), group `<topic>.sender`, `AckMode.RECORD`, `auto.offset.reset=earliest`. Delivery:
  1. Look up `manager.getService(mail.mailbox())`. If it's null, throw `IllegalStateException("no mailbox")`, which counts as temporary.
  2. Call `send`.
  3. On an exception, rethrow it wrapped in a private `MailRefusedException` when `MailFailures.isPermanent`, otherwise rethrow as is.
- **Error handler**: `DefaultErrorHandler(recoverer, ExponentialBackOff(60_000, 2)` with max interval 1 800 000 and no limit), plus `addNotRetryableExceptions(MailRefusedException.class)`. The recoverer is a lambda that sends `(id, value)` to `<topic>.failed` synchronously and logs a warning with recipient and subject. **Not** `DeadLetterPublishingRecoverer`: it keeps the original key, and compaction would then keep only one refused email per mailbox.
- **`resume(mailbox)`**:
  1. Stop and start the container, which ends the back-off sleep and re-seeks the uncommitted record.
  2. Read `<topic>.failed` from the beginning to its end offsets with a group-less `KafkaConsumer` (`assign` + `seekToBeginning`), keeping the latest value per key and dropping keys whose latest value is a tombstone.
  3. For each matching email (`mailbox` null matches all), produce it to the main topic, then a tombstone `(id, null)` to the failed topic.

- [ ] **Step 1: Write the failing `KafkaMailOutboxTest`.** It uses `new EmbeddedKafkaKraftBroker(1, 3)`, started in `@BeforeAll` and destroyed in `@AfterAll`, the same as `KafkaDemo`'s `KafkaServerConfig`. Each test gets a fresh topic name (`"mail-" + UUID`), a `MailManager` holding a `ScriptedMailService` `"Default"`, and a `FileMailOutbox` on a `@TempDir` as the fallback. Tests create the outbox through `ServiceLoader`, which proves the registration, and `close()` everything afterwards. Assertions poll for at most 20 s.
  - `factoryIsFoundThroughServiceLoader`: a factory with `store() == "kafka"` is found.
  - `topicIsRequired`: a blank topic → `IllegalStateException` whose message contains `"must name a topic"`.
  - `queuedEmailIsSentAndCommitted`: `add` → it appears in `sent`. After `close` and a new outbox on the same topic, nothing is sent twice.
  - `temporaryFailureIsRetried`: two scripted temporary failures, then success, with the error handler's back-off overridden for the test to `ExponentialBackOff(100, 2)` via a package-private constructor overload taking a `BackOff`. It ends up in `sent` exactly once.
  - `refusedAddressGoesToTheFailedTopicKeyedById`: a permanent failure → `<topic>.failed` holds one record whose key equals the email's `id`, and the next email still sends.
  - `resumeBringsBackRefusedOnesAndTombstonesThem`: after the step above, make the script succeed and call `resume(null)`. It's sent, and re-reading the failed topic as `resume` does yields no live keys.
  - `brokerDownFallsBackToFiles`: settings `bootstrapServers = "localhost:1"`. `add` returns within 10 s and the fallback folder holds one `.json`.
  - Review Focus `bodyWithAccentsSurvivesKafka`: body `"Réponse de l’agence\nLigne 2"` arrives unchanged.
- [ ] **Step 2: Run them and see them fail**: `./mvnw.cmd -o test -pl core-modules/MailerKafkaImpl -am` (drop `-o` once if `spring-kafka-test` isn't in `.m2` yet). Expected: compilation failure.
- [ ] **Step 3: Implement the pom, root pom entries, the two classes and the services file** per *Interfaces* and *Decisions*.
- [ ] **Step 4: Run them and see them pass**, then install: `./mvnw.cmd -o clean install -pl core-modules/MailerKafkaImpl`. Expected: `KafkaMailOutboxTest` 8/8 and BUILD SUCCESS. Because the root pom changed, the CLAUDE.md rule says a full build is the right check: **ask the user before running it** (it takes ~10 min).
- [ ] **Step 5: Docs.** `MailerKafkaImpl/README.md` opens on its coordinates, then covers the `outbox.json` fields, the **7-day retention**: sent bodies stay a week, and waiting ones are lost after a week-long outage, stated plainly. Also: the required topic and why (two apps on one broker), the failed topic and `resume`, fallback to files when the broker is down, a back-off blocking one partition (shared by the mailboxes hashed to it), and that the framework never starts a broker. Add the root README row and artifactId (`mailer-kafka-impl`), the CLAUDE.md module line, and a CHANGELOG line. Update the worklog.

### Task 5: MauCareers — `tell()` queues instead of a fire-and-forget thread

**Files:**
- Modify: `D:\Programming\Project\Java\University\MauCareers\src\main\java\org\maucareers\mu\service\ApplicationService.java` (`tell`, around lines 547–558 on `master`)
- Docs: MauCareers `.claude/work/DONE/` entry (that repo's `CLAUDE.md` gives the format)

**Interfaces:**
- Consumes: Task 3's `IMailManager.queue(String mailbox, String to, String subject, String body)` through `MailRegistry.SolarMailManager`.

- [ ] **Step 1: Work in a separate worktree.** MauCareers' main checkout is on another session's `experiment/kafka` branch, so run `git worktree add -b feature/mail-outbox ../MauCareers-mail-outbox master` in the MauCareers repo and do everything below there. Read that repo's `.claude/CLAUDE.md` first.
- [ ] **Step 2: Change `tell()`.** Inside `ifPresent(to -> …)`, the `Thread.ofVirtual().start(...)` and its `try/catch` become a single `SolarMailManager.queue(null, to, title, <the same body expression as today>)`. Replace the inline comment with one saying why: the email waits on disk until the server takes it, so neither a slow server nor a down one holds up the request. Swap the `DefaultMailService` import for `SolarMailManager` only if nothing else in the file still uses it.
- [ ] **Step 3: Build and run the existing tests**: in the worktree, `mvn -o test` with the Maven named in SolarERP's `CLAUDE.md` (`~/.m2/wrapper/dists/apache-maven-3.9.11/*/bin/mvn.cmd`). Expected: BUILD SUCCESS and `ApplicationServiceTest` green. No test covers `tell()` itself, because it reads accounts over the ERP's HTTP API. Say so in the hand-over.
- [ ] **Step 4: Worklog.** Add the MauCareers worklog entry. Don't commit; the user decides.

---

## Hand-over checklist (end of execution)

- Report what was and wasn't verified: module tests run, whether the full reactor build ran (only with the user's go-ahead), and that `tell()` has no automated test.
- Point out that nothing is committed (a SolarFramework rule), and that the MauCareers change sits in `../MauCareers-mail-outbox` on `feature/mail-outbox`.
- The running ERP and MauCareers are unaffected until they're rebuilt against the installed `mailer-impl`.
