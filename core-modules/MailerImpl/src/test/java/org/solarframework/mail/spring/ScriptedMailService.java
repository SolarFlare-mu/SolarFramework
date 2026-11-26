package org.solarframework.mail.spring;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A mailbox that throws its scripted failures in order, then accepts every letter into {@link #sent}: an SMTP server's answers with no server. */
class ScriptedMailService extends MailService {
    final List<String[]> sent = new CopyOnWriteArrayList<>();
    private final Deque<RuntimeException> failures = new ArrayDeque<>();

    static ScriptedMailService scriptedMailService(String name, RuntimeException... failures) {
        ScriptedMailService s = new ScriptedMailService();
        s.setName(name);
        s.failures.addAll(List.of(failures));
        return s;
    }

    synchronized void script(RuntimeException... more) { failures.addAll(List.of(more)); }
    synchronized void succeedFromNowOn() { failures.clear(); }

    @Override public void send(String to, String subject, String body) {
        RuntimeException next;
        synchronized (this) { next = failures.poll(); }
        if (next != null) throw next;
        sent.add(new String[]{to, subject, body});
    }
}
