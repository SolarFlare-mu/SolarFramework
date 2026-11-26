package org.solarframework.mail.spring;

import org.solarframework.json.JSONItem;
import org.solarframework.mail.dto.OutboxSettings;

/** Where queued letters wait, as stored in `config/mail/outbox.json`. Written with the file store on a first run, so a host sees what it can change. */
class OutboxSettingsJSON implements JSONItem<OutboxSettingsJSON> {
    private String store = OutboxSettings.FILE;
    private String topic = "";

    @Override public String file() { return MailConfig.OUTBOX_FILE; }
    public OutboxSettings settings() { return new OutboxSettings(store, topic); }
}
