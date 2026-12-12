package io.sculk.patcher.adapter;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.json.JSONValue;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public record ResolvedPatchContractSummary(
    int stepCount,
    Map<String, Integer> stepTypeCounts,
    List<Step> steps
) {
    public ResolvedPatchContractSummary {
        if (stepCount <= 0 || stepCount != steps.size()) {
            throw new PatcherException("Resolved patch-contract summary has an invalid step count");
        }
        stepTypeCounts = Map.copyOf(new LinkedHashMap<>(stepTypeCounts));
        steps = List.copyOf(steps);
    }

    public static ResolvedPatchContractSummary from(final List<JSONValue.JSONObject> contracts) {
        Map<String, Integer> counts = new TreeMap<>();
        List<Step> entries = new ArrayList<>();
        for (JSONValue.JSONObject contract : contracts) {
            String id = contract.requiredString("id");
            String type = contract.requiredString("type");
            counts.merge(type, 1, Integer::sum);
            entries.add(new Step(
                id,
                type,
                optionalString(contract, "targetClass"),
                optionalString(contract, "methodName"),
                optionalString(contract, "methodDescriptor"),
                optionalString(contract, "containerJar")
            ));
        }
        return new ResolvedPatchContractSummary(contracts.size(), counts, entries);
    }

    private static String optionalString(final JSONValue.JSONObject object, final String key) {
        return object.optional(key).map(JSONValue::asString).orElse("");
    }

    public record Step(
        String id,
        String type,
        String targetClass,
        String methodName,
        String methodDescriptor,
        String containerJar
    ) {
        public Step {
            if (id.isBlank() || type.isBlank()) {
                throw new PatcherException("Resolved patch-contract steps require non-blank id and type");
            }
        }
    }
}
