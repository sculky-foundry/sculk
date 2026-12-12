package io.sculk.patcher.verify;

import java.util.List;

public record SculkRemovePlanResult(List<Entry> entries) {
    public SculkRemovePlanResult {
        entries = List.copyOf(entries);
    }

    public String describe() {
        StringBuilder builder = new StringBuilder();
        builder.append("Sculk remove dry run").append(System.lineSeparator());
        builder.append("writes=false").append(System.lineSeparator());
        builder.append("worldsTouched=false").append(System.lineSeparator());
        builder.append("vanillaProfilesTouched=false").append(System.lineSeparator());
        for (Entry entry : this.entries) {
            builder.append(entry.action())
                .append(" scope=").append(entry.scope())
                .append(" name=").append(entry.name())
                .append(" reason=").append(entry.reason())
                .append(System.lineSeparator());
        }
        return builder.toString();
    }

    public record Entry(String action, String scope, String name, String reason) {
    }
}
