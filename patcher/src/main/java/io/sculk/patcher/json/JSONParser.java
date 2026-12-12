package io.sculk.patcher.json;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import io.sculk.patcher.PatcherException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class JSONParser {
    static final int MAX_INPUT_CHARACTERS = 16 * 1024 * 1024;
    static final int MAX_NESTING_DEPTH = 128;
    static final int MAX_STRING_LENGTH = 2 * 1024 * 1024;
    static final int MAX_NUMBER_LENGTH = 1_000;

    private static final JsonFactory FACTORY = JsonFactory.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .streamReadConstraints(StreamReadConstraints.builder()
            .maxNestingDepth(MAX_NESTING_DEPTH)
            .maxStringLength(MAX_STRING_LENGTH)
            .maxNumberLength(MAX_NUMBER_LENGTH)
            .build())
        .build();

    private JSONParser() {
    }

    public static JSONValue parse(final String input) {
        if (input == null) {
            throw new PatcherException("JSON input is required");
        }
        if (input.length() > MAX_INPUT_CHARACTERS) {
            throw new PatcherException(
                "JSON input exceeds " + MAX_INPUT_CHARACTERS + " characters at path $"
            );
        }

        StrictReader reader = null;
        try (com.fasterxml.jackson.core.JsonParser jacksonParser = FACTORY.createParser(input)) {
            reader = new StrictReader(jacksonParser);
            JsonToken first = reader.nextToken("$");
            if (first == null) {
                throw reader.error("Expected JSON value", "$", jacksonParser.currentLocation());
            }
            JSONValue value = reader.readValue(first, "$", 0);
            JsonToken trailing = reader.nextToken("$");
            if (trailing != null) {
                throw reader.error(
                    "Unexpected trailing JSON content",
                    "$",
                    jacksonParser.currentTokenLocation()
                );
            }
            return value;
        } catch (PatcherException exception) {
            throw exception;
        } catch (JsonProcessingException exception) {
            String path = reader == null ? "$" : reader.diagnosticPath();
            throw invalidJson(exception.getOriginalMessage(), path, exception.getLocation(), exception);
        } catch (IOException exception) {
            String path = reader == null ? "$" : reader.currentPath();
            throw invalidJson(exception.getMessage(), path, null, exception);
        }
    }

    private static PatcherException invalidJson(
        final String message,
        final String path,
        final JsonLocation location,
        final Throwable cause
    ) {
        String locationText = location == null
            ? ""
            : " at line " + location.getLineNr() + ", column " + location.getColumnNr();
        return new PatcherException(
            "Invalid JSON at path " + path + locationText + ": " + message,
            cause
        );
    }

    private static final class StrictReader {
        private final com.fasterxml.jackson.core.JsonParser parser;
        private String currentPath = "$";

        private StrictReader(final com.fasterxml.jackson.core.JsonParser parser) {
            this.parser = parser;
        }

        private String currentPath() {
            return this.currentPath;
        }

        private String diagnosticPath() {
            String fieldName;
            try {
                fieldName = this.parser.currentName();
            } catch (IOException ignored) {
                return this.currentPath;
            }
            if (fieldName == null) {
                return this.currentPath;
            }
            String fieldPath = childPath(this.currentPath, fieldName);
            return this.currentPath.endsWith("." + fieldName)
                || this.currentPath.endsWith("['" + fieldName + "']")
                ? this.currentPath
                : fieldPath;
        }

        private JsonToken nextToken(final String path) throws IOException {
            this.currentPath = path;
            return this.parser.nextToken();
        }

        private JSONValue readValue(
            final JsonToken token,
            final String path,
            final int depth
        ) throws IOException {
            this.currentPath = path;
            if (depth > MAX_NESTING_DEPTH) {
                throw this.error(
                    "JSON nesting exceeds " + MAX_NESTING_DEPTH,
                    path,
                    this.parser.currentTokenLocation()
                );
            }
            return switch (token) {
                case START_OBJECT -> this.readObject(path, depth + 1);
                case START_ARRAY -> this.readArray(path, depth + 1);
                case VALUE_STRING -> new JSONValue.JSONString(
                    validatedUnicode(this.parser.getText(), path, this.parser.currentTokenLocation())
                );
                case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT ->
                    new JSONValue.JSONNumber(this.parser.getText());
                case VALUE_TRUE -> new JSONValue.JSONBoolean(true);
                case VALUE_FALSE -> new JSONValue.JSONBoolean(false);
                case VALUE_NULL -> JSONValue.JSONNull.INSTANCE;
                default -> throw this.error(
                    "Expected JSON value but found " + token,
                    path,
                    this.parser.currentTokenLocation()
                );
            };
        }

        private JSONValue.JSONObject readObject(
            final String path,
            final int depth
        ) throws IOException {
            Map<String, JSONValue> values = new LinkedHashMap<>();
            while (true) {
                JsonToken token = this.nextToken(path);
                if (token == JsonToken.END_OBJECT) {
                    return new JSONValue.JSONObject(values);
                }
                if (token != JsonToken.FIELD_NAME) {
                    throw this.error(
                        "Expected object field name",
                        path,
                        this.parser.currentTokenLocation()
                    );
                }
                String key = validatedUnicode(
                    this.parser.currentName(),
                    path,
                    this.parser.currentTokenLocation()
                );
                String childPath = childPath(path, key);
                JsonToken valueToken = this.nextToken(childPath);
                if (valueToken == null) {
                    throw this.error(
                        "Unexpected end of JSON after object field",
                        childPath,
                        this.parser.currentLocation()
                    );
                }
                JSONValue previous = values.put(
                    key,
                    this.readValue(valueToken, childPath, depth)
                );
                if (previous != null) {
                    throw this.error(
                        "Duplicate object field " + key,
                        childPath,
                        this.parser.currentTokenLocation()
                    );
                }
            }
        }

        private JSONValue.JSONArray readArray(
            final String path,
            final int depth
        ) throws IOException {
            List<JSONValue> values = new ArrayList<>();
            int index = 0;
            while (true) {
                String childPath = path + "[" + index + "]";
                JsonToken token = this.nextToken(childPath);
                if (token == JsonToken.END_ARRAY) {
                    return new JSONValue.JSONArray(values);
                }
                if (token == null) {
                    throw this.error(
                        "Unexpected end of JSON array",
                        childPath,
                        this.parser.currentLocation()
                    );
                }
                values.add(this.readValue(token, childPath, depth));
                index++;
            }
        }

        private PatcherException error(
            final String message,
            final String path,
            final JsonLocation location
        ) {
            return invalidJson(message, path, location, null);
        }
    }

    private static String childPath(final String parent, final String key) {
        if (key.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            return parent + "." + key;
        }
        return parent + "['" + key.replace("'", "\\'") + "']";
    }

    private static String validatedUnicode(
        final String value,
        final String path,
        final JsonLocation location
    ) {
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isHighSurrogate(character)) {
                if (index + 1 >= value.length()
                    || !Character.isLowSurrogate(value.charAt(index + 1))) {
                    throw invalidJson("Unpaired high surrogate", path, location, null);
                }
                index++;
            } else if (Character.isLowSurrogate(character)) {
                throw invalidJson("Unpaired low surrogate", path, location, null);
            }
        }
        return value;
    }
}
