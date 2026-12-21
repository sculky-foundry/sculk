package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import java.util.Locale;
import java.util.regex.Pattern;

final class PatchContractVerifier {
    private static final Pattern SHA1_PATTERN = Pattern.compile("[0-9a-fA-F]{40}");
    private static final Pattern SHA256_PATTERN = Pattern.compile("[0-9a-fA-F]{64}");

    void validateOfficialJarSha1(final String expectedSha1, final String context) {
        if (!SHA1_PATTERN.matcher(expectedSha1).matches()) {
            throw new PatcherException("Invalid expected official jar SHA-1 in " + context);
        }
    }

    String normalizeSha256(final String value, final String invalidMessage) {
        String normalized = value.toLowerCase(Locale.ROOT);
        if (!SHA256_PATTERN.matcher(normalized).matches()) {
            throw new PatcherException(invalidMessage);
        }
        return normalized;
    }

    void validateJarEntryTarget(final String target) {
        if (target.isBlank()) {
            throw new PatcherException("Patch target entry must not be blank");
        }

        if (target.indexOf('\0') >= 0 || target.indexOf('\\') >= 0 || target.startsWith("/") || target.endsWith("/")) {
            throw new PatcherException("Unsafe patch target entry: " + target);
        }

        for (String segment : target.split("/")) {
            if (segment.isBlank() || ".".equals(segment) || "..".equals(segment)) {
                throw new PatcherException("Patch target entry escapes the jar root: " + target);
            }
        }
    }

    void validateClassTarget(final String target) {
        if (!isClassPath(target)) {
            throw new PatcherException("copyOwnedClass target must end in .class: " + target);
        }
    }

    void validateInternalClassName(final String internalName) {
        if (internalName.isBlank()
            || internalName.endsWith(".class")
            || internalName.startsWith("/")
            || internalName.contains("\\")
            || internalName.contains("..")) {
            throw new PatcherException("Unsafe internal hook class name: " + internalName);
        }

        this.validateJarEntryTarget(internalName + ".class");
    }

    void validateMethodReference(final String methodName, final String descriptor, final String role) {
        if (methodName.isBlank()) {
            throw new PatcherException("bytecodeHook " + role + " method name must not be blank");
        }

        if (descriptor.isBlank() || !descriptor.startsWith("(")) {
            throw new PatcherException("bytecodeHook " + role + " method descriptor is invalid: " + descriptor);
        }
    }

    void validateFieldDescriptor(final String descriptor, final String role) {
        if (descriptor.isBlank() || descriptor.startsWith("(") || "V".equals(descriptor)) {
            throw new PatcherException(
                "bytecodeReplaceExactFieldAccess " + role + " descriptor is invalid: " + descriptor
            );
        }
    }

    int parseInvokeOpcode(final String value) {
        return switch (value) {
            case "invokevirtual" -> 0xB6;
            case "invokespecial" -> 0xB7;
            case "invokestatic" -> 0xB8;
            case "invokeinterface" -> 0xB9;
            default -> throw new PatcherException("Unsupported invoke opcode: " + value);
        };
    }

    int parseFieldAccessOpcode(final String value) {
        return switch (value) {
            case "getstatic" -> 0xB2;
            case "getfield" -> 0xB4;
            default -> throw new PatcherException("Unsupported field access opcode: " + value);
        };
    }

    int parseIntConstantOpcode(final String value) {
        return switch (value) {
            case "iconst_m1" -> 0x02;
            case "iconst_0" -> 0x03;
            case "iconst_1" -> 0x04;
            case "iconst_2" -> 0x05;
            case "iconst_3" -> 0x06;
            case "iconst_4" -> 0x07;
            case "iconst_5" -> 0x08;
            case "bipush" -> 0x10;
            case "sipush" -> 0x11;
            case "ldc" -> 0x12;
            default -> throw new PatcherException("Unsupported integer constant opcode: " + value);
        };
    }

    int parseBytecodeOpcode(final String value) {
        return switch (value) {
            case "aload_0" -> 0x2A;
            case "aload_1" -> 0x2B;
            case "aload_2" -> 0x2C;
            case "aload_3" -> 0x2D;
            case "return" -> 0xB1;
            case "getstatic" -> 0xB2;
            case "invokestatic" -> 0xB8;
            case "invokevirtual" -> 0xB6;
            case "invokeinterface" -> 0xB9;
            default -> throw new PatcherException("Unsupported bytecodeHookAtOffset expected opcode: " + value);
        };
    }

    boolean isClassPath(final String path) {
        return path.replace('\\', '/').endsWith(".class");
    }
}
