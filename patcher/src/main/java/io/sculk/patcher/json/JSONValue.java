package io.sculk.patcher.json;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

public sealed interface JSONValue
    permits JSONValue.JSONObject, JSONValue.JSONArray, JSONValue.JSONString, JSONValue.JSONNumber, JSONValue.JSONBoolean, JSONValue.JSONNull {

    default JSONObject asObject() {
        if (this instanceof JSONObject object) {
            return object;
        }

        throw new IllegalStateException("Expected JSON object");
    }

    default JSONArray asArray() {
        if (this instanceof JSONArray array) {
            return array;
        }

        throw new IllegalStateException("Expected JSON array");
    }

    default String asString() {
        if (this instanceof JSONString string) {
            return string.value();
        }

        throw new IllegalStateException("Expected JSON string");
    }

    default long asLong() {
        if (this instanceof JSONNumber number) {
            return Long.parseLong(number.value());
        }

        throw new IllegalStateException("Expected JSON number");
    }

    default boolean asBoolean() {
        if (this instanceof JSONBoolean bool) {
            return bool.value();
        }

        throw new IllegalStateException("Expected JSON boolean");
    }

    record JSONObject(Map<String, JSONValue> values) implements JSONValue {
        public JSONObject {
            Objects.requireNonNull(values, "values");
            values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }

        public void requireOnlyFields(final Set<String> allowed, final String path) {
            for (String key : this.values.keySet()) {
                if (!allowed.contains(key)) {
                    throw new IllegalStateException(
                        "Unknown JSON field at " + path + ": " + key
                    );
                }
            }
        }

        public JSONValue required(final String key) {
            JSONValue value = this.values.get(key);
            if (value == null) {
                throw new IllegalStateException("Missing JSON field: " + key);
            }

            return value;
        }

        public Optional<JSONValue> optional(final String key) {
            return Optional.ofNullable(this.values.get(key));
        }

        public String requiredString(final String key) {
            return this.required(key).asString();
        }

        public long requiredLong(final String key) {
            return this.required(key).asLong();
        }

        public boolean optionalBoolean(final String key, final boolean defaultValue) {
            return this.optional(key).map(JSONValue::asBoolean).orElse(defaultValue);
        }

        public long optionalLong(final String key, final long defaultValue) {
            return this.optional(key).map(JSONValue::asLong).orElse(defaultValue);
        }

        public JSONObject requiredObject(final String key) {
            return this.required(key).asObject();
        }

        public JSONArray requiredArray(final String key) {
            return this.required(key).asArray();
        }
    }

    record JSONArray(List<JSONValue> values) implements JSONValue {
        public JSONArray {
            values = List.copyOf(values);
        }
    }

    record JSONString(String value) implements JSONValue {
        public JSONString {
            Objects.requireNonNull(value, "value");
        }
    }

    record JSONNumber(String value) implements JSONValue {
        public JSONNumber {
            Objects.requireNonNull(value, "value");
        }
    }

    record JSONBoolean(boolean value) implements JSONValue {
    }

    enum JSONNull implements JSONValue {
        INSTANCE
    }
}
