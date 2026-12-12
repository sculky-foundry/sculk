package io.sculk.patcher.inspect;

import io.sculk.patcher.RuntimeSide;
import io.sculk.patcher.RuntimeTarget;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

public record TargetInspectionResult(String version, List<SideInspection> sides) {
    public TargetInspectionResult {
        sides = List.copyOf(sides.stream().sorted(Comparator.comparing(side -> side.target().id())).toList());
    }

    public String describe() {
        StringBuilder builder = new StringBuilder();
        builder.append("Sculk target inspection").append(System.lineSeparator());
        builder.append("version=").append(this.version).append(System.lineSeparator());
        for (SideInspection side : this.sides) {
            builder.append(System.lineSeparator());
            builder.append("target=").append(side.target().id()).append(System.lineSeparator());
            builder.append("mojangSide=").append(side.mojangSide().id()).append(System.lineSeparator());
            builder.append("officialJar=").append(side.officialJar()).append(System.lineSeparator());
            side.containerJar().ifPresent(container -> builder.append("containerJar=").append(container).append(System.lineSeparator()));
            builder.append("officialJarSha1=").append(side.officialJarSha1()).append(System.lineSeparator());
            side.report().ifPresent(report -> builder.append("report=").append(report).append(System.lineSeparator()));
            builder.append("classes=").append(side.classes().size()).append(System.lineSeparator());
            for (ClassInspector.ClassInfo classInfo : side.classes()) {
                builder.append("class ").append(classInfo.jarEntry())
                    .append(" name=").append(classInfo.className())
                    .append(" sha256=").append(classInfo.sha256())
                    .append(System.lineSeparator());
                for (ClassInspector.MethodInfo method : classInfo.methods()) {
                    builder.append("  method ")
                        .append(method.name())
                        .append(method.descriptor())
                        .append(" access=0x")
                        .append(String.format(java.util.Locale.ROOT, "%04x", method.accessFlags()))
                        .append(System.lineSeparator());
                    for (ClassInspector.InstructionInfo instruction : method.instructions()) {
                        builder.append("    ")
                            .append(instruction.offset())
                            .append(": ")
                            .append(instruction.opcode());
                        instruction.operand().ifPresent(operand -> builder.append(' ').append(operand));
                        builder.append(System.lineSeparator());
                    }
                }
            }
        }

        return builder.toString();
    }

    public record SideInspection(
        RuntimeTarget target,
        RuntimeSide mojangSide,
        Path officialJar,
        Optional<String> containerJar,
        String officialJarSha1,
        List<ClassInspector.ClassInfo> classes,
        Optional<Path> report
    ) {
        public SideInspection {
            classes = List.copyOf(classes);
        }
    }
}
