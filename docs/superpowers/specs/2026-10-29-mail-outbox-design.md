# Mail outbox — queued mail that survives a mail server being down (MailerAPI / MailerImpl / MailerKafkaImpl)

Date: 29 October 2026
Status: design approved in chat, not built

## Purpose

`IMailService.send()` posts on the caller's thread and throws when the server refuses. That is right for a caller who
must know at once (ERP sign-up keeps no account whose verification email failed, `AuthController:74`; the contact form
tells the reader to try again, `ContactController:52`), and wrong for a notification nobody waits on.

MauCareers already hit the second case: `ApplicationService.tell()` (line ~552) found that "a slow mail server took 15 s
per click when the page waited for it", and now posts on a fire-and-forget virtual thread that logs a warning and
**loses the email** when the server is down. This design gives the framework a proper way to say "send this eventually":
it returns at once, the email is kept on disk until it goes out, and it is retried for as long as it takes.

It is also the user's way of learning where Kafka fits, so the same outbox has two stores: files (default, no broker)
and a Kafka topic (opt-in module). Callers never see which one is in use.

## Goals

- `queue(to, subject, body)` beside `send()` on `IMailService`: returns immediately, never throws for a server problem.
- A queued email survives a restart of the app and an outage of any length of the SMTP server.
- `resume()`: try everything waiting now, instead of waiting out the back-off.
- Works with no Spring context (the framework rule: every stack also runs inside a PF4J plugin), and as a bean through
  `MailConfig` for a Spring host.
- A file store with no new dependency, and a Kafka store in its own module so a host that never uses Kafka never pulls
  `spring-kafka`.

## Non-goals

- `send()` does not change. Sign-up, password reset, account deletion and the contact form keep using it.
- No screen in this pass (no "waiting/failed emails" page). `resume()` is the hook a screen or button can call later.
- No HTML mail, attachments or several recipients: `queue` takes exactly what `send` takes.
- The framework never starts a Kafka broker. The host or the installer runs one.
- No exactly-once delivery (see *Duplicates*).

## Anti-goals (a failure even if it works)

- An email queued and then silently lost. Every email ends either sent or in `failed/` (or the failed topic) with a
  warning in the log. The one accepted exception is the Kafka store's 7-day retention (below).
- A permanently refused email blocking the ones behind it.
- An email body written to a log line. `MailService.send` already logs only recipient and subject; keep that.
- `MailerImpl` or `MailerAPI` gaining a Kafka dependency.

## Decided

### API (`MailerAPI`)

- `IMailService` gains `void queue(String to, String subject, String body)` and `void resume()`. `resume()` is the
  user's name and place ("a function called resume() in the service"). On a mailbox it acts on **that mailbox's**
  waiting and failed emails; the manager's whole-outbox variant is the builder's call (see *Left to the builder*).
- A new interface for the store, in `MailerAPI`, so the two implementations are interchangeable. Name it per
  `NAMING.md` (working name `IMailOutbox`).
- **`IMailManager` gains `queue(String mailbox, String to, String subject, String body)`** (null mailbox = the
  default), and `IMailService.queue` delegates to it with its own name. The manager-level call works **even when no
  mailbox exists yet**: the email is stored and waits for one. *(Claude's call, from the builder check:
  `MailRegistry.DefaultMailService` is null when no mailbox is configured, so a caller going through it would throw on
  the request thread or, with a null check, drop the email.)* Callers that must not fail use
  `MailRegistry.SolarMailManager.queue(null, …)`.
- `queue()` with no store configured (a host that built a bare `MailService` with no manager) must still not lose the
  email: the builder decides between falling back to the file store under the default folder and throwing at once —
  but not a silent drop.

### Behaviour, both stores

- **Retry forever on a temporary failure**: connection refused, timeout, authentication failure (a wrong password is
  fixed by a person, then `resume()`), any SMTP 4xx. Back-off doubles from about 1 minute to a cap of about 30 minutes,
  then stays at the cap. The exact numbers are the builder's.
- **Set aside on a permanent refusal**: the server rejects the address itself (SMTP 5xx on the recipient, Spring's
  `MailSendException` carrying a `SendFailedException` with invalid addresses) or the address cannot be parsed
  (`MailParseException`). The email moves to the failed place, a warning names recipient and subject, and the queue
  moves on.
- **`resume()`** resets the back-off, tries every waiting email of the mailbox now, and puts that mailbox's failed
  emails back in the queue (somebody may have corrected something).
- **Each email remembers the mailbox it was queued on** (by name). It is sent through
  `IMailManager.getService(name)`, which already falls back to the default when the name no longer exists — the same
  rule `send` callers get ("a caller naming a mailbox somebody removed still posts"). Only when there is no mailbox at
  all does the email stay waiting.
- **Back-off is per mailbox** *(Claude's call, from the builder check)*: mailboxes may be on different servers, and a
  wrong password on one must not hold up the others. Within a mailbox, oldest first; a temporary failure stops that
  mailbox's run (its server is down for all of them); a permanent refusal does not. An email that fell back to the
  default mailbox takes the default's back-off. `resume()` resets its own mailbox's back-off.
- **Duplicates**: at-least-once. A crash between the SMTP server accepting and the email being marked done sends it
  again on restart. Accepted for notifications; this is why the transactional emails stay on `send()`.

### File store (`MailerImpl`, the default)

- One JSON file per email in `config/mail/outbox/`, through `SolarHome.pathTo` like `mailboxes.json`; refused ones in
  `config/mail/outbox/failed/`. A file holds mailbox name, to, subject, body, queued-at, attempts, next-attempt-at.
  Written to a temp name and moved into place, so a crash never leaves half a file.
- **Deleted the moment the email is sent**: a body (which may carry a single-use link or somebody's own words) stays on
  disk only until it has gone out.
- One background worker per manager, started by `new MailManager()` and stopped by `close()`, so it works with and
  without a context. It picks up files left from a previous run at start.
- Only one process may drain a folder: the worker holds a lock on the folder (e.g. a `FileChannel` lock on
  `outbox/.lock`). Today ERP and MauCareers each have their own `config/mail/`, so this only guards a misconfiguration;
  a process that cannot get the lock still queues, and logs that another process is sending.
- **Retry with Spring's own `RetryTemplate`** (`org.springframework.core.retry`, spring-core 7, created with `new`, no
  context), so the back-off is not home-built. `spring-core` is already on `MailerImpl`'s path through
  `spring-context-support`. How it is combined with the persisted next-attempt time is the builder's.

### Kafka store (new module `core-modules/MailerKafkaImpl`)

- Depends on `MailerAPI`, `MailerImpl` (for `MailService`) and `spring-kafka`; nothing depends on it. Built with
  `new` (`DefaultKafkaProducerFactory`, `KafkaMessageListenerContainer`), with an optional `@Configuration` for a
  Spring host, same two paths as every stack.
- `queue()` produces to the host's topic, keyed by mailbox name. A listener sends and the offset is committed **only
  after** the SMTP server accepted. Temporary failure: not committed, retried with the same back-off forever
  (spring-kafka's `DefaultErrorHandler` with an unlimited back-off is the expected tool). Permanent refusal: published
  to `<topic>.failed` and committed.
- **Per-mailbox back-off on Kafka** blocks by partition, not by mailbox: two mailboxes hashed to one partition hold
  each other up. Accepted for this pass (an installation has a handful of mailboxes); the builder may pause per
  partition and give the topic enough partitions to make a clash unlikely.
- **The failed topic is compacted, keyed by an id per email** *(Claude's call, from the builder check)*: Kafka cannot
  delete one record, so `resume()` reads the failed topic, re-produces that mailbox's records to the main topic, and
  writes a tombstone for each, which compaction then removes. Bodies in the failed topic therefore stay until resumed.
- **Broker unreachable on `queue()`** *(Claude's call, from the builder check — follows from "never lost" and
  "returns at once")*: the producer's `max.block.ms` is kept short (a few seconds), and on failure the email is
  written to the file store instead, with a warning. The file worker runs in Kafka mode too, so those emails still go
  out. `queue()` never throws for a broker problem.
- **The topic name is required** in `outbox.json` when the store is Kafka, with no default; start-up fails with a
  clear message without it. The consumer group is derived from it (e.g. `<topic>.sender`). *(Claude's call, from the
  builder check: two apps on one broker sharing a default topic would each send the other's mail, from the wrong
  address since an unknown mailbox falls back to the default.)*
- Messages stay in the main topic for its retention period even after they are sent (Kafka does not delete on read).
  Retention: 7 days, see below.

### Choosing the store

- A new settings file `config/mail/outbox.json`, read and written like `mailboxes.json` (`JSONItem`): which store,
  and for Kafka the bootstrap servers and topic. Missing file = file store. The Kafka module is only used when the
  file names it **and** the module is on the classpath; naming Kafka without the module is a clear start-up error,
  not a silent fall-back to files.

### Consumers

- MauCareers `ApplicationService.tell()`: the virtual thread and its try/catch become one
  `SolarMailManager.queue(null, ...)` call. Nothing else in MauCareers or the ERP changes in this pass.

### Housekeeping

- Tests: both stores, with a fake `IMailService` that fails temporarily N times, refuses permanently, or succeeds —
  no SMTP server (as `MailConfigFileTest` needs none). Kafka store tests on spring-kafka's embedded KRaft broker.
- `MailerAPI`, `MailerImpl` READMEs; a new README for `MailerKafkaImpl`; root `README.md` module table and artifactId
  list (`mailer-kafka-impl`); root `pom.xml` module and dependency-management entries; `.claude/CLAUDE.md` module list;
  `CHANGELOG.md` line under "Not released yet"; a worklog entry in `.claude/work/DONE/`; MauCareers' own worklog for
  its change.

### Kafka main-topic retention (the user's decision)

**7 days.** Kafka deletes by age, sent or not, so this one setting is both how long *sent* bodies stay on the broker
and how long a mail outage the Kafka store survives before *waiting* emails are deleted unsent. The user accepted that
trade-off: a week-long outage is unlikely, and a sent body is on disk for a week at most. The module README must say
so plainly. The file store has neither limit (deleted on send, kept until sent).

## Left to the builder

- Class and file names (read `NAMING.md`), JSON field names, back-off numbers within the bounds above.
- Whether the manager also gets a whole-outbox `resume()` and a way to list waiting and failed emails (useful to a
  future screen; not required).
- How `RetryTemplate` and the persisted next-attempt time divide the work.
- Exact mapping of exceptions to temporary/permanent beyond the cases named above; when unsure, temporary (retrying a
  refused email is a nuisance, dropping a deliverable one is the anti-goal).
- The no-store fallback for `queue()` (see API).
- Build order: the file store and MauCareers change are useful on their own and may land before the Kafka module.
