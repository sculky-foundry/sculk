package io.sculk.patcher.patch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(value = 10, unit = TimeUnit.SECONDS)
final class PatchPlanResolverJUnitTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void resolvesOverridesOrderingOriginsAndVersionSubstitutions() throws Exception {
        Path patchSetRoot = this.temporaryDirectory.resolve(Path.of("patches", "client", "26.3"));
        Path templatePath = this.temporaryDirectory.resolve(Path.of("patches", "templates", "base.json"));
        Files.createDirectories(patchSetRoot);
        Files.createDirectories(templatePath.getParent());

        JSONValue.JSONObject root = object("""
            {
              "inherits": "patches/templates/base.json",
              "stepOverrides": [
                {
                  "id": "first",
                  "description": "{{minecraftDisplayVersion}}",
                  "target": "assets/{{clientBrandSourceDirectory}}/sculk.png",
                  "expectedTargetSha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                }
              ],
              "steps": [
                {
                  "id": "declared",
                  "type": "stripSignatures",
                  "description": "{{officialSourceVersion}}"
                }
              ]
            }
            """);
        JSONValue.JSONObject template = object("""
            {
              "schemaVersion": 1,
              "steps": [
                {
                  "id": "first",
                  "type": "copyOwnedFile",
                  "source": "base.png",
                  "target": "assets/base.png",
                  "description": "base"
                },
                {
                  "id": "second",
                  "type": "stripSignatures",
                  "description": "{{minecraftVersion}}"
                }
              ]
            }
            """);
        PatchSetHeader header = new PatchSetHeader(
            "26.3",
            "26.3-rc-1",
            RuntimeTarget.CLIENT,
            RuntimeComponent.CLIENT_FRONTEND,
            "1".repeat(40),
            "client-26.3",
            1L
        );

        List<PatchPlanResolver.ResolvedStep> resolved = new PatchPlanResolver(
            new WorkspacePathValidator()
        ).resolve(
            this.temporaryDirectory,
            patchSetRoot,
            root,
            header,
            path -> {
                assertEquals(templatePath.toAbsolutePath().normalize(), path);
                return template;
            }
        );

        assertEquals(List.of("first", "second", "declared"), resolved.stream()
            .map(step -> step.object().requiredString("id"))
            .toList());
        assertEquals(
            List.of("overridden:patches/templates/base.json", "inherited:patches/templates/base.json", "declared"),
            resolved.stream().map(PatchPlanResolver.ResolvedStep::origin).toList()
        );
        assertEquals("26.3 Preview", resolved.get(0).object().requiredString("description"));
        assertEquals(
            "assets/client-brand-preview/sculk.png",
            resolved.get(0).object().requiredString("target")
        );
        assertEquals(
            "a".repeat(64),
            resolved.get(0).object().requiredString("expectedTargetSha256")
        );
        assertEquals("26.3", resolved.get(1).object().requiredString("description"));
        assertEquals("26.3-rc-1", resolved.get(2).object().requiredString("description"));
        assertEquals(templatePath.getParent().toAbsolutePath().normalize(), resolved.get(0).sourceRoot());
        assertEquals(patchSetRoot.toAbsolutePath().normalize(), resolved.get(2).sourceRoot());
    }

    @Test
    void explicitRemovalsPreserveOrderAndRejectMissingOrRepeatedInheritedIds() throws Exception {
        Path root = this.temporaryDirectory.resolve("patches/client/26.4");
        Files.createDirectories(root);
        JSONValue.JSONObject template = object("""
            {"schemaVersion":1,"steps":[
              {"id":"obsolete","type":"stripSignatures"},
              {"id":"kept","type":"stripSignatures"}
            ]}
            """);
        PatchSetHeader header = new PatchSetHeader("26.4", "26.4-snapshot-5", RuntimeTarget.CLIENT,
            RuntimeComponent.CLIENT_FRONTEND, "1".repeat(40), "client-26.4", 1L);
        PatchPlanResolver resolver = new PatchPlanResolver(new WorkspacePathValidator());
        var resolved = resolver.resolve(this.temporaryDirectory, root, object("""
            {"inherits":"patches/templates/base.json","removedSteps":["obsolete"],
             "steps":[{"id":"replacement","type":"stripSignatures"}]}
            """), header, ignored -> template);
        assertEquals(List.of("kept", "replacement"), resolved.stream()
            .map(step -> step.object().requiredString("id")).toList());
        for (String removed : List.of("\"missing\"", "\"obsolete\",\"obsolete\"")) {
            assertThrows(PatcherException.class, () -> resolver.resolve(this.temporaryDirectory, root,
                object("{\"inherits\":\"patches/templates/base.json\",\"removedSteps\":[" + removed + "]}"),
                header, ignored -> template));
        }
    }

    @Test
    void unknownInheritedOverrideFailsClosed() throws Exception {
        Path patchSetRoot = this.temporaryDirectory.resolve(Path.of("patches", "client", "26.2"));
        Path templatePath = this.temporaryDirectory.resolve(Path.of("patches", "templates", "base.json"));
        Files.createDirectories(patchSetRoot);
        Files.createDirectories(templatePath.getParent());
        JSONValue.JSONObject root = object("""
            {
              "inherits": "patches/templates/base.json",
              "stepOverrides": [{"id": "missing", "description": "unknown"}]
            }
            """);
        JSONValue.JSONObject template = object("""
            {
              "schemaVersion": 1,
              "steps": [{"id": "known", "type": "stripSignatures"}]
            }
            """);
        PatchSetHeader header = new PatchSetHeader(
            "26.2",
            "26.2",
            RuntimeTarget.CLIENT,
            RuntimeComponent.CLIENT_FRONTEND,
            "1".repeat(40),
            "client-26.2",
            1L
        );

        PatcherException failure = assertThrows(
            PatcherException.class,
            () -> new PatchPlanResolver(new WorkspacePathValidator()).resolve(
                this.temporaryDirectory,
                patchSetRoot,
                root,
                header,
                ignored -> template
            )
        );
        assertEquals("Patch-set override references unknown inherited step: missing", failure.getMessage());
    }

    private static JSONValue.JSONObject object(final String json) {
        return JSONParser.parse(json).asObject();
    }
}
