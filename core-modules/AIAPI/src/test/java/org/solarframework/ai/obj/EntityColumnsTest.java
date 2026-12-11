package org.solarframework.ai.obj;

import jakarta.persistence.Column;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EntityColumnsTest { // CreatedAt and UpdatedAt come from the record base class: declaring them again listed each twice in the data dictionary

    private static List<String> columnsOf(Class<?> entity) {
        List<String> columns = new ArrayList<>();
        for (Class<?> type = entity; type != null; type = type.getSuperclass())
            Stream.of(type.getDeclaredFields()).map(field -> field.getAnnotation(Column.class)).filter(column -> column != null).forEach(column -> columns.add(column.name()));
        return columns;
    }

    @Test
    void noColumnIsMappedTwiceOnAConversationOrAMessage() {
        for (Class<?> entity : List.of(Conversation.class, ChatMessage.class)) {
            List<String> columns = columnsOf(entity);
            assertEquals(columns.stream().distinct().toList(), columns, entity.getSimpleName() + " maps a column twice");
        }
    }
}
