package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.bytecode.ClassFileHookInjector;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.manifest.SupportedVersion;
import io.sculk.patcher.manifest.SupportedVersionsLoader;
import io.sculk.patcher.patch.PatchSetManifestLoader;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Instruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Tag("unit")
@Timeout(30)
final class ChatFormattingPatchLinkageJUnitTest {
    private static final String HARNESS_CLASS = "fixture/ChatHarness.class";
    private static final String HARNESS_DESCRIPTOR = "(Ljava/lang/String;Lnet/minecraft/network/chat/Component;"
        + "Lnet/minecraft/network/chat/Component;)Lnet/minecraft/network/chat/Component;";
    private static final String FORMATTER_CLASS = "io.sculk.overlay.chat.SculkChatFormatting";

    @TempDir
    Path temporaryDirectory;

    @Test
    void everyStableClientAndServerChatHookLinksToTheOwnedFormatter() throws Exception {
        Path workspace = Path.of("").toAbsolutePath().normalize();
        var versions = new SupportedVersionsLoader().load(
            workspace.resolve("manifests/supported-versions.json")
        );
        var manifestLoader = new PatchSetManifestLoader(new WorkspacePathValidator());

        for (RuntimeTarget target : RuntimeTarget.values()) {
            Path classes = compileFixture(workspace, target);
            Path harnessClass = classes.resolve(HARNESS_CLASS);
            byte[] original = Files.readAllBytes(harnessClass);
            int checkedVersions = 0;
            for (SupportedVersion version : versions.versions()) {
                if (!version.releaseOnly()) {
                    continue;
                }
                checkedVersions++;
                RuntimeComponent component = target == RuntimeTarget.CLIENT
                    ? RuntimeComponent.CLIENT_FRONTEND
                    : RuntimeComponent.DEDICATED_LOGICAL_SERVER;
                Path patchSet = version.compositionFor(target).stream()
                    .filter(candidate -> candidate.component() == component)
                    .findFirst().orElseThrow().patchSet();
                String stepId = target.id() + "-player-chat-colon-format";
                JSONValue.JSONObject step = manifestLoader.resolveContract(workspace, patchSet)
                    .steps().stream()
                    .map(PatchSetManifestLoader.ResolvedPatchContract.Step::object)
                    .filter(candidate -> stepId.equals(candidate.requiredString("id")))
                    .findFirst().orElseThrow();

                int offset = invocationOffset(original, step);
                byte[] transformed = new ClassFileHookInjector().replaceExactInvocation(
                    original,
                    new ClassFileHookInjector.InvocationReplacementRequest(
                        "display",
                        HARNESS_DESCRIPTOR,
                        Optional.empty(),
                        0xB8,
                        step.requiredString("expectedInvokeOwner"),
                        step.requiredString("expectedInvokeName"),
                        step.requiredString("expectedInvokeDescriptor"),
                        offset,
                        step.requiredString("replacementStaticOwner"),
                        step.requiredString("replacementStaticName"),
                        step.requiredString("replacementStaticDescriptor"),
                        false,
                        Optional.empty()
                    )
                );
                Files.write(harnessClass, transformed);
                assertPatchedBehavior(classes, step, version.id() + " " + target.id());
            }
            assertTrue(checkedVersions > 0, "No stable " + target.id() + " versions were checked");
        }
    }

    private Path compileFixture(final Path workspace, final RuntimeTarget target) throws Exception {
        Path root = this.temporaryDirectory.resolve(target.id());
        Path sources = root.resolve("src");
        Path classes = root.resolve("classes");
        Path chatPackage = sources.resolve("net/minecraft/network/chat");
        Path fixturePackage = sources.resolve("fixture");
        Files.createDirectories(chatPackage);
        Files.createDirectories(fixturePackage);
        Files.createDirectories(classes);

        Path component = chatPackage.resolve("Component.java");
        Files.writeString(component, """
            package net.minecraft.network.chat;
            public interface Component {
                String text();
                static MutableComponent empty() { return new SimpleComponent(""); }
                static MutableComponent literal(String value) { return new SimpleComponent(value); }
                static MutableComponent translatable(String key, Object... arguments) {
                    return new SimpleComponent("translated:" + key + ":"
                        + ((Component) arguments[0]).text() + ":" + ((Component) arguments[1]).text());
                }
            }
            final class SimpleComponent implements MutableComponent {
                private final StringBuilder value;
                SimpleComponent(String value) { this.value = new StringBuilder(value); }
                public String text() { return this.value.toString(); }
                public MutableComponent append(String next) { this.value.append(next); return this; }
                public MutableComponent append(Component next) { this.value.append(next.text()); return this; }
            }
            """, StandardCharsets.UTF_8);
        Path mutable = chatPackage.resolve("MutableComponent.java");
        Files.writeString(mutable, """
            package net.minecraft.network.chat;
            public interface MutableComponent extends Component {
                MutableComponent append(String value);
                MutableComponent append(Component value);
            }
            """, StandardCharsets.UTF_8);
        Path harness = fixturePackage.resolve("ChatHarness.java");
        Files.writeString(harness, """
            package fixture;
            import net.minecraft.network.chat.Component;
            public final class ChatHarness {
                public static Component display(String key, Component sender, Component message) {
                    return Component.translatable(key, new Object[] { sender, message });
                }
            }
            """, StandardCharsets.UTF_8);

        Path formatter = workspace.resolve(target == RuntimeTarget.CLIENT
            ? "overlays/shared-client/src/main/java/io/sculk/overlay/chat/SculkChatFormatting.java"
            : "overlays/shared-logical-server-minecraft/src/main/java/io/sculk/overlay/chat/SculkChatFormatting.java");
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertTrue(compiler != null, "JDK compiler is required for chat-linkage verification");
        List<String> arguments = new ArrayList<>(List.of(
            "--release", "26", "-encoding", "UTF-8", "-classpath", classes.toString(),
            "-d", classes.toString()
        ));
        for (Path source : List.of(component, mutable, harness, formatter)) {
            arguments.add(source.toString());
        }
        assertEquals(0, compiler.run(null, null, null, arguments.toArray(String[]::new)));
        return classes;
    }

    private static int invocationOffset(final byte[] classBytes, final JSONValue.JSONObject step) {
        var method = ClassFile.of().parse(classBytes).methods().stream()
            .filter(candidate -> candidate.methodName().equalsString("display")
                && candidate.methodType().equalsString(HARNESS_DESCRIPTOR))
            .findFirst().orElseThrow();
        int offset = 0;
        for (CodeElement element : method.code().orElseThrow().elementList()) {
            if (element instanceof Instruction instruction) {
                if (instruction instanceof InvokeInstruction invoke
                    && invoke.owner().asInternalName().equals(step.requiredString("expectedInvokeOwner"))
                    && invoke.name().equalsString(step.requiredString("expectedInvokeName"))
                    && invoke.type().equalsString(step.requiredString("expectedInvokeDescriptor"))) {
                    return offset;
                }
                offset = Math.addExact(offset, instruction.sizeInBytes());
            }
        }
        throw new AssertionError("Synthetic chat fixture lacks the expected invocation");
    }

    private static void assertPatchedBehavior(
        final Path classes,
        final JSONValue.JSONObject step,
        final String identity
    ) throws Exception {
        try (URLClassLoader loader = new URLClassLoader(
            new URL[] { classes.toUri().toURL() }, ClassLoader.getPlatformClassLoader()
        )) {
            Class<?> component = loader.loadClass("net.minecraft.network.chat.Component");
            Class<?> mutable = loader.loadClass("net.minecraft.network.chat.MutableComponent");
            var replacement = loader.loadClass(FORMATTER_CLASS).getMethod(
                step.requiredString("replacementStaticName"), String.class, Object[].class
            );
            assertTrue(Modifier.isStatic(replacement.getModifiers()), identity);
            assertEquals(mutable, replacement.getReturnType(), identity);

            Object sender = component.getMethod("literal", String.class).invoke(null, "Alex");
            Object message = component.getMethod("literal", String.class).invoke(null, "Hello");
            var display = loader.loadClass("fixture.ChatHarness").getMethod(
                "display", String.class, component, component
            );
            Object playerChat = display.invoke(null, "chat.type.text", sender, message);
            Object otherChat = display.invoke(null, "chat.type.announcement", sender, message);
            assertEquals("Alex: Hello", component.getMethod("text").invoke(playerChat), identity);
            assertEquals("translated:chat.type.announcement:Alex:Hello",
                component.getMethod("text").invoke(otherChat), identity);
        }
    }
}
