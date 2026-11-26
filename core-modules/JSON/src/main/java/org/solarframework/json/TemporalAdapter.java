package org.solarframework.json;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;

import java.lang.reflect.Type;
import java.util.function.Function;

/** Shares text conversion while the public adapters in {@link JSONItem} retain their concrete method signatures. */
class TemporalAdapter<T> implements JsonSerializer<T>, JsonDeserializer<T> {
    private final Function<T, String> formatter;
    private final Function<String, T> parser;

    TemporalAdapter(Function<T, String> formatter, Function<String, T> parser) {
        this.formatter = formatter;
        this.parser = parser;
    }
    @Override public JsonElement serialize(T value, Type type, JsonSerializationContext context) {
        return value == null ? JsonNull.INSTANCE : new JsonPrimitive(formatter.apply(value));
    }
    @Override public T deserialize(JsonElement json, Type type, JsonDeserializationContext context) throws JsonParseException {
        return json == null || json.isJsonNull() ? null : parser.apply(json.getAsString());
    }
}
