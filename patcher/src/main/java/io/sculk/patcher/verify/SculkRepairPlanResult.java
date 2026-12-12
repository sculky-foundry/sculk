package io.sculk.patcher.verify;

import java.util.List;

public record SculkRepairPlanResult(List<Action> actions) {
    public SculkRepairPlanResult {
        actions = List.copyOf(actions);
    }

    public String describe() {
        StringBuilder builder = new StringBuilder();
        builder.append("Sculk repair plan").append(System.lineSeparator());
        builder.append("writes=false").append(System.lineSeparator());
        if (this.actions.isEmpty()) {
            builder.append("PASS component=repair-plan reason=no repair actions needed expected=clean actual=clean")
                .append(System.lineSeparator());
            return builder.toString();
        }

        for (Action action : this.actions) {
            builder.append(action.severity())
                .append(" version=").append(action.version())
                .append(" target=").append(action.target())
                .append(" action=").append(action.action())
                .append(" reason=").append(action.reason())
                .append(System.lineSeparator());
        }
        return builder.toString();
    }

    public record Action(
        VerificationSeverity severity,
        String version,
        String target,
        String action,
        String reason
    ) {
    }
}
