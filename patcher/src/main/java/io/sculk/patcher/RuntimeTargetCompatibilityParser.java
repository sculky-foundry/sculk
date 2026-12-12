package io.sculk.patcher;

import java.util.Locale;
import java.util.Optional;

public final class RuntimeTargetCompatibilityParser {
    public static final String REMOVAL_VERSION = "Sculk 1.1.0";

    private RuntimeTargetCompatibilityParser() {
    }

    public static ParseResult parse(final String value) {
        String normalized = value.toLowerCase(Locale.ROOT);
        try {
            return new ParseResult(RuntimeTarget.parse(normalized), Optional.empty());
        } catch (IllegalArgumentException ignored) {
            RuntimeTarget mapped = switch (normalized) {
                case "dedicated-server" -> RuntimeTarget.SERVER;
                case "client-integrated-server", "integrated-server" -> RuntimeTarget.CLIENT;
                default -> throw new IllegalArgumentException("Unsupported Sculk runtime target: " + value);
            };
            return new ParseResult(
                mapped,
                Optional.of(
                    "Deprecated Sculk target '"
                        + value
                        + "' maps to '"
                        + mapped.id()
                        + "' and will be removed in "
                        + REMOVAL_VERSION
                        + "."
                )
            );
        }
    }

    public record ParseResult(RuntimeTarget target, Optional<String> deprecationDiagnostic) {
        public ParseResult {
            deprecationDiagnostic = deprecationDiagnostic == null
                ? Optional.empty()
                : deprecationDiagnostic;
        }

        public boolean deprecated() {
            return this.deprecationDiagnostic.isPresent();
        }
    }
}
