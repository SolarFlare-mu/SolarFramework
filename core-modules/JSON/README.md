# JSON

`org.solarframework.mu:json` — **`JSONItem<T>`**, the base of a single config file (`BackupSettingsJSON`, `ProxyDomainsJSON`...), and **`JSONFolder<T>`**, a list kept as one JSON file per item.

**Which to use:** settings are one `JSONItem`; a list of items is a `JSONFolder`, so a damaged file costs that item and no other. Its real subfolders, one level deep, are the only record of where an item is filed. `new JSONFolder<>("config/mail/mailboxes", MailboxDefinition.class, MailboxDefinition::name)` works for records too. `all()`, `byName`, `save(item, oldName)` (a changed name moves the file, an item keeps its folder), `saveAll` (leaves a file it could not read alone), `delete`, `move`, `folders`, `changeFolder`. A file is named after its item, so ask `problemNaming(name, oldName)` before saving a name a person typed. `imported(oldFile, field)` brings in a list from one shared file once and keeps that file as `*.imported`.

A subclass names its file with `file()` (a path under `SolarHome`) and gets `Write()` / `Write(path)`, `ReadJSON(...)` and `ReadOrCreate(clazz, fallback)`; `beforeWrite()` / `afterWrite()` are its hooks. The Gson it uses carries adapters for `LocalDate`, `LocalTime`, `LocalDateTime`, `OffsetDateTime`, `ZonedDateTime` and `Instant`, written in ISO form.

```java
public class Settings extends JSONItem<Settings> {
    String theme = "dark";
    @Override public String file() { return "config/app/settings.json"; }
}
Settings s = JSONItem.ReadOrCreate(Settings.class, new Settings());
s.Write();
```
