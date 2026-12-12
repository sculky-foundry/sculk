package io.sculk.patcher.json;

import java.util.Map;

public final class JSONWriter {
    private JSONWriter() {
    }

    public static String write(final JSONValue value) {
        StringBuilder builder = new StringBuilder();
        writeValue(builder, value, 0);
        builder.append(System.lineSeparator());
        return builder.toString();
    }

    public static String writeCompact(final JSONValue value) {
        StringBuilder builder = new StringBuilder();
        writeCompactValue(builder, value);
        return builder.toString();
    }

    private static void writeValue(final StringBuilder builder, final JSONValue value, final int indent) {
        switch (value) {
            case JSONValue.JSONObject object -> writeObject(builder, object, indent);
            case JSONValue.JSONArray array -> writeArray(builder, array, indent);
            case JSONValue.JSONString string -> builder.append('"').append(escape(string.value())).append('"');
            case JSONValue.JSONNumber number -> builder.append(number.value());
            case JSONValue.JSONBoolean bool -> builder.append(bool.value());
            case JSONValue.JSONNull ignored -> builder.append("null");
        }
    }

    private static void writeObject(final StringBuilder builder, final JSONValue.JSONObject object, final int indent) {
        builder.append('{');
        if (!object.values().isEmpty()) {
            int index = 0;
            for (Map.Entry<String, JSONValue> entry : object.values().entrySet()) {
                builder.append(System.lineSeparator());
                indent(builder, indent + 2);
                builder.append('"').append(escape(entry.getKey())).append("\": ");
                writeValue(builder, entry.getValue(), indent + 2);
                if (++index < object.values().size()) {
                    builder.append(',');
                }
            }
            builder.append(System.lineSeparator());
            indent(builder, indent);
        }
        builder.append('}');
    }

    private static void writeArray(final StringBuilder builder, final JSONValue.JSONArray array, final int indent) {
        builder.append('[');
        if (!array.values().isEmpty()) {
            for (int i = 0; i < array.values().size(); i++) {
                builder.append(System.lineSeparator());
                indent(builder, indent + 2);
                writeValue(builder, array.values().get(i), indent + 2);
                if (i + 1 < array.values().size()) {
                    builder.append(',');
                }
            }
            builder.append(System.lineSeparator());
            indent(builder, indent);
        }
        builder.append(']');
    }

    private static void writeCompactValue(final StringBuilder builder, final JSONValue value) {
        switch (value) {
            case JSONValue.JSONObject object -> {
                builder.append('{');
                int index = 0;
                for (Map.Entry<String, JSONValue> entry : object.values().entrySet()) {
                    if (index++ > 0) {
                        builder.append(',');
                    }
                    builder.append('"').append(escape(entry.getKey())).append("\":");
                    writeCompactValue(builder, entry.getValue());
                }
                builder.append('}');
            }
            case JSONValue.JSONArray array -> {
                builder.append('[');
                for (int index = 0; index < array.values().size(); index++) {
                    if (index > 0) {
                        builder.append(',');
                    }
                    writeCompactValue(builder, array.values().get(index));
                }
                builder.append(']');
            }
            case JSONValue.JSONString string -> builder.append('"').append(escape(string.value())).append('"');
            case JSONValue.JSONNumber number -> builder.append(number.value());
            case JSONValue.JSONBoolean bool -> builder.append(bool.value());
            case JSONValue.JSONNull ignored -> builder.append("null");
        }
    }

    private static void indent(final StringBuilder builder, final int indent) {
        builder.append(" ".repeat(indent));
    }

    private static String escape(final String value) {
        StringBuilder builder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            switch (current) {
                case '"' -> builder.append("\\\"");
                case '\\' -> builder.append("\\\\");
                case '\b' -> builder.append("\\b");
                case '\f' -> builder.append("\\f");
                case '\n' -> builder.append("\\n");
                case '\r' -> builder.append("\\r");
                case '\t' -> builder.append("\\t");
                default -> {
                    if (current < 0x20) {
                        builder.append("\\u%04x".formatted((int) current));
                    } else {
                        builder.append(current);
                    }
                }
            }
        }
        return builder.toString();
    }
}
