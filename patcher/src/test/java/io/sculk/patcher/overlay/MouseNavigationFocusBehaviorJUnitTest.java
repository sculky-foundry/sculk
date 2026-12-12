package io.sculk.patcher.overlay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.bytecode.ClassFileHookInjector;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class MouseNavigationFocusBehaviorJUnitTest {
    private static final Set<String> LEGACY_SCREEN_FIELD_VERSIONS = Set.of("26.1", "26.1.1", "26.1.2");
    private static final String CONTAINER = "net/minecraft/client/gui/components/events/ContainerEventHandler";
    private static final String LISTENER = "net/minecraft/client/gui/components/events/GuiEventListener";
    private static final String MOUSE_CLICKED_DESCRIPTOR = "(Lnet/minecraft/client/input/MouseButtonEvent;Z)Z";
    private static final String SET_FOCUSED_DESCRIPTOR = "(L" + LISTENER + ";)V";
    private static final String ADAPTER = "io/sculk/overlay/client/ui/SculkMouseFocus";
    private static final String ADAPTER_DESCRIPTOR = "(L" + CONTAINER + ";L" + LISTENER + ";)V";

    @TempDir
    Path temporaryDirectory;

    @ParameterizedTest(name = "{0}: transformed mouse dispatch preserves navigation-focus contract")
    @ValueSource(strings = {"26.1", "26.1.1", "26.1.2", "26.2", "26.3"})
    void transformedMouseDispatchPreservesNavigationFocusContract(final String version) throws Exception {
        Path repository = locateRepositoryRoot();
        Path workspace = Files.createDirectories(this.temporaryDirectory.resolve(version));
        createSourceRoots(workspace, version);
        copy(
            repository.resolve(Path.of(
                "overlays", "shared-client", "src", "main", "java", "io", "sculk", "overlay",
                "client", "ui", "SculkMouseFocus.java"
            )),
            workspace.resolve(Path.of(
                "overlays", "shared-client", "src", "main", "java", "io", "sculk", "overlay",
                "client", "ui", "SculkMouseFocus.java"
            ))
        );
        copy(
            repository.resolve(Path.of(
                "overlays", "client", version, "src", "main", "java", "io", "sculk", "overlay",
                "client", "ui", "SculkActiveScreenAccess.java"
            )),
            workspace.resolve(Path.of(
                "overlays", "client", version, "src", "main", "java", "io", "sculk", "overlay",
                "client", "ui", "SculkActiveScreenAccess.java"
            ))
        );
        Files.writeString(
            workspace.resolve(Path.of(
                "overlays", "shared-client", "src", "main", "java", "io", "sculk", "overlay",
                "client", "ui", "MouseFocusBehaviorHarness.java"
            )),
            behaviorHarnessSource(version)
        );

        List<Path> outputs = OverlayCompilerTestSupport.create(workspace).compile(
            workspace,
            version,
            Set.of(RuntimeTarget.CLIENT),
            workspace.resolve(Path.of("_", "sessions", "mouse-focus-contract"))
        );
        Path clientOutput = outputs.stream()
            .filter(output -> Files.isRegularFile(output.resolve(Path.of(
                "io", "sculk", "overlay", "client", "ui", "MouseFocusBehaviorHarness.class"
            ))))
            .findFirst()
            .orElseThrow();

        assertExactActiveScreenAccess(version, clientOutput);
        assertFocusOwnerAdapter(clientOutput);
        transformSyntheticVanillaDispatcher(repository, version, clientOutput);
        try (URLClassLoader loader = new URLClassLoader(
            new java.net.URL[] {clientOutput.toUri().toURL()},
            ClassLoader.getPlatformClassLoader()
        )) {
            Class.forName(
                "io.sculk.overlay.client.ui.MouseFocusBehaviorHarness",
                true,
                loader
            ).getMethod("verify").invoke(null);
        }
    }

    private static void transformSyntheticVanillaDispatcher(
        final Path repository,
        final String version,
        final Path clientOutput
    ) throws Exception {
        Path classFile = clientOutput.resolve(Path.of(
            "net", "minecraft", "client", "gui", "components", "events", "ContainerEventHandler.class"
        ));
        byte[] original = Files.readAllBytes(classFile);
        List<LocatedInstruction> originalInstructions = locatedInstructions(
            original,
            "mouseClicked",
            MOUSE_CLICKED_DESCRIPTOR
        );
        int childClick = invocationIndex(
            originalInstructions,
            LISTENER,
            "mouseClicked",
            MOUSE_CLICKED_DESCRIPTOR
        );
        int focusPolicy = invocationIndex(
            originalInstructions,
            LISTENER,
            "shouldTakeFocusAfterInteraction",
            "()Z"
        );
        int focusWrite = invocationIndex(
            originalInstructions,
            CONTAINER,
            "setFocused",
            SET_FOCUSED_DESCRIPTOR
        );
        assertTrue(childClick >= 0, version + " fixture must dispatch the child mouse click");
        assertTrue(focusPolicy > childClick, version + " fixture must query focus policy after the click callback");
        assertTrue(focusWrite > focusPolicy, version + " fixture must write the focus owner after that policy");

        JSONValue.JSONObject patch = focusPatch(repository, version);
        assertEquals("invokeinterface", patch.requiredString("expectedInvokeOpcode"));
        assertEquals(CONTAINER, patch.requiredString("expectedInvokeOwner"));
        assertEquals("setFocused", patch.requiredString("expectedInvokeName"));
        assertEquals(SET_FOCUSED_DESCRIPTOR, patch.requiredString("expectedInvokeDescriptor"));
        assertEquals(ADAPTER, patch.requiredString("replacementStaticOwner"));
        assertEquals("setFocusedAfterMouseInteraction", patch.requiredString("replacementStaticName"));
        assertEquals(ADAPTER_DESCRIPTOR, patch.requiredString("replacementStaticDescriptor"));

        int syntheticFocusOffset = originalInstructions.get(focusWrite).offset();
        byte[] transformed = new ClassFileHookInjector().replaceExactInvocation(
            original,
            new ClassFileHookInjector.InvocationReplacementRequest(
                patch.requiredString("methodName"),
                patch.requiredString("methodDescriptor"),
                Optional.of(sha256(original)),
                Opcode.INVOKEINTERFACE.bytecode(),
                patch.requiredString("expectedInvokeOwner"),
                patch.requiredString("expectedInvokeName"),
                patch.requiredString("expectedInvokeDescriptor"),
                syntheticFocusOffset,
                patch.requiredString("replacementStaticOwner"),
                patch.requiredString("replacementStaticName"),
                patch.requiredString("replacementStaticDescriptor"),
                false,
                Optional.empty()
            )
        );
        List<LocatedInstruction> transformedInstructions = locatedInstructions(
            transformed,
            "mouseClicked",
            MOUSE_CLICKED_DESCRIPTOR
        );
        int replacement = invocationIndex(
            transformedInstructions,
            ADAPTER,
            "setFocusedAfterMouseInteraction",
            ADAPTER_DESCRIPTOR
        );
        assertTrue(replacement > focusPolicy, version + " transformed dispatcher must invoke the owned adapter");
        InvokeInstruction replacementInvoke = (InvokeInstruction) transformedInstructions.get(replacement).instruction();
        assertEquals(Opcode.INVOKESTATIC, replacementInvoke.opcode());
        assertEquals(
            -1,
            invocationIndex(transformedInstructions, CONTAINER, "setFocused", SET_FOCUSED_DESCRIPTOR),
            version + " transformed dispatcher must not retain the stale vanilla write"
        );
        Files.write(classFile, transformed);
    }

    private static JSONValue.JSONObject focusPatch(final Path repository, final String version) throws Exception {
        JSONValue.JSONArray steps = JSONParser.parse(Files.readString(repository.resolve(Path.of(
            "patches", "client", version, "patch-set.json"
        )))).asObject().requiredArray("steps");
        return steps.values().stream()
            .map(JSONValue::asObject)
            .filter(step -> "client-mouse-navigation-focus-owner".equals(step.requiredString("id")))
            .findFirst()
            .orElseThrow();
    }

    private static void assertExactActiveScreenAccess(final String version, final Path clientOutput) throws Exception {
        List<Instruction> instructions = instructions(
            clientOutput.resolve(Path.of(
                "io", "sculk", "overlay", "client", "ui", "SculkActiveScreenAccess.class"
            )),
            "isActive",
            "(Lnet/minecraft/client/gui/screens/Screen;)Z"
        );
        boolean readsLegacyScreen = instructions.stream()
            .filter(FieldInstruction.class::isInstance)
            .map(FieldInstruction.class::cast)
            .anyMatch(field -> field.owner().asInternalName().equals("net/minecraft/client/Minecraft")
                && field.name().equalsString("screen")
                && field.type().stringValue().equals("Lnet/minecraft/client/gui/screens/Screen;"));
        boolean readsGui = instructions.stream()
            .filter(FieldInstruction.class::isInstance)
            .map(FieldInstruction.class::cast)
            .anyMatch(field -> field.owner().asInternalName().equals("net/minecraft/client/Minecraft")
                && field.name().equalsString("gui")
                && field.type().stringValue().equals("Lnet/minecraft/client/gui/Gui;"));
        boolean callsGuiScreen = instructions.stream()
            .filter(InvokeInstruction.class::isInstance)
            .map(InvokeInstruction.class::cast)
            .anyMatch(invoke -> invoke.owner().asInternalName().equals("net/minecraft/client/gui/Gui")
                && invoke.name().equalsString("screen")
                && invoke.type().stringValue().equals("()Lnet/minecraft/client/gui/screens/Screen;"));

        if (LEGACY_SCREEN_FIELD_VERSIONS.contains(version)) {
            assertTrue(readsLegacyScreen, version + " must use its exact Minecraft.screen ABI");
            assertFalse(readsGui, version + " must not guess the later Gui ABI");
            assertFalse(callsGuiScreen, version + " must not guess the later Gui.screen ABI");
        } else {
            assertFalse(readsLegacyScreen, version + " must not retain the removed Minecraft.screen ABI");
            assertTrue(readsGui, version + " must read Minecraft.gui");
            assertTrue(callsGuiScreen, version + " must use its exact Gui.screen() ABI");
        }
    }

    private static void assertFocusOwnerAdapter(final Path clientOutput) throws Exception {
        List<Instruction> instructions = instructions(
            clientOutput.resolve(Path.of(
                "io", "sculk", "overlay", "client", "ui", "SculkMouseFocus.class"
            )),
            "setFocusedAfterMouseInteraction",
            ADAPTER_DESCRIPTOR
        );
        assertTrue(instructions.stream()
            .filter(InvokeInstruction.class::isInstance)
            .map(InvokeInstruction.class::cast)
            .anyMatch(invoke -> invoke.opcode() == Opcode.INVOKESTATIC
                && invoke.owner().asInternalName().equals("io/sculk/overlay/client/ui/SculkActiveScreenAccess")
                && invoke.name().equalsString("isActive")));
        assertTrue(instructions.stream()
            .filter(InvokeInstruction.class::isInstance)
            .map(InvokeInstruction.class::cast)
            .anyMatch(invoke -> invoke.opcode() == Opcode.INVOKEINTERFACE
                && invoke.owner().asInternalName().equals(CONTAINER)
                && invoke.name().equalsString("setFocused")
                && invoke.type().stringValue().equals(SET_FOCUSED_DESCRIPTOR)));
    }

    private static List<Instruction> instructions(
        final Path classFile,
        final String methodName,
        final String methodDescriptor
    ) throws Exception {
        return locatedInstructions(Files.readAllBytes(classFile), methodName, methodDescriptor).stream()
            .map(LocatedInstruction::instruction)
            .toList();
    }

    private static List<LocatedInstruction> locatedInstructions(
        final byte[] classBytes,
        final String methodName,
        final String methodDescriptor
    ) {
        List<LocatedInstruction> located = new ArrayList<>();
        int offset = 0;
        for (CodeElement element : ClassFile.of().parse(classBytes).methods().stream()
            .filter(method -> method.methodName().equalsString(methodName)
                && method.methodType().equalsString(methodDescriptor))
            .findFirst()
            .orElseThrow()
            .code()
            .orElseThrow()
            .elementList()) {
            if (element instanceof Instruction instruction) {
                located.add(new LocatedInstruction(offset, instruction));
                offset = Math.addExact(offset, instruction.sizeInBytes());
            }
        }
        return List.copyOf(located);
    }

    private static int invocationIndex(
        final List<LocatedInstruction> instructions,
        final String owner,
        final String name,
        final String descriptor
    ) {
        for (int index = 0; index < instructions.size(); index++) {
            if (instructions.get(index).instruction() instanceof InvokeInstruction invoke
                && invoke.owner().asInternalName().equals(owner)
                && invoke.name().equalsString(name)
                && invoke.type().stringValue().equals(descriptor)) {
                return index;
            }
        }
        return -1;
    }

    private static void createSourceRoots(final Path workspace, final String version) throws Exception {
        for (Path root : List.of(
            Path.of("overlays", "shared-client-core", "src", "main", "java"),
            Path.of("overlays", "shared-client", "src", "main", "java"),
            Path.of("overlays", "client", version, "src", "main", "java"),
            Path.of(
                "overlays", "adapters", "client", "chunk",
                "26.3".equals(version) ? "packet-data" : "legacy-buffer",
                "src", "main", "java"
            ),
            Path.of("overlays", "shared-logical-server", "src", "main", "java"),
            Path.of("overlays", "shared-logical-server-minecraft", "src", "main", "java"),
            Path.of("overlays", "shared-integrated-server", "src", "main", "java"),
            Path.of("overlays", "components", "integrated-logical-server", version, "src", "main", "java")
        )) {
            Files.createDirectories(workspace.resolve(root));
        }
    }

    private static void copy(final Path source, final Path target) throws Exception {
        Files.createDirectories(target.getParent());
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
    }

    private static Path locateRepositoryRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        while (current != null && !Files.isRegularFile(current.resolve("settings.gradle.kts"))) {
            current = current.getParent();
        }
        if (current == null) {
            throw new IllegalStateException("Cannot locate the Sculk repository root");
        }
        return current;
    }

    private static String sha256(final byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static String behaviorHarnessSource(final String version) {
        boolean legacy = LEGACY_SCREEN_FIELD_VERSIONS.contains(version);
        String setActiveScreen = legacy
            ? "Minecraft.getInstance().setScreen(screen);"
            : "Minecraft.getInstance().gui.setScreen(screen);";
        String activeScreen = legacy
            ? "return Minecraft.getInstance().screen;"
            : "return Minecraft.getInstance().gui.screen();";
        return """
            package io.sculk.overlay.client.ui;

            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.components.events.ContainerEventHandler;
            import net.minecraft.client.gui.components.events.GuiEventListener;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.client.input.MouseButtonEvent;

            public final class MouseFocusBehaviorHarness {
                private static final int ENTER = 257;
                private static final int SPACE = 32;

                private MouseFocusBehaviorHarness() {
                }

                public static void verify() {
                    verifyRepeatedMouseNavigation(false);
                    verifyRepeatedMouseNavigation(true);
                    verifyKeyboardControllerHoverAndNarrationPaths();
                    verifySameScreenMouseFocusRemainsVanilla();
                    verifyNestedContainerMouseFocusRemainsVanilla();
                }

                private static void verifyRepeatedMouseNavigation(final boolean clearOutgoingFocus) {
                    TestScreen parent = new TestScreen();
                    TestScreen child = new TestScreen();
                    TestButton attribution = new TestButton();
                    parent.add(attribution);
                    attribution.action = () -> {
                        if (clearOutgoingFocus) {
                            parent.clearFocus();
                        }
                        setActiveScreen(child);
                    };
                    setActiveScreen(parent);

                    for (int cycle = 0; cycle < 6; cycle++) {
                        require(parent.getFocused() == null, "A mouse-open cycle must begin without keyboard focus");
                        require(parent.mouseClicked(new MouseButtonEvent(), false), "Attribution click must be handled");
                        require(activeScreen() == child, "Attribution mouse activation must open the child");
                        setActiveScreen(parent);
                        require(activeScreen() == parent, "Closing the child must restore the same parent instance");
                        require(parent.getFocused() == null, "Returned parent must not retain Attribution as focused child");
                        require(!attribution.isFocused(), "Attribution must not remain keyboard-focused after return");
                        require(attribution.narrationPriority() == 0, "Returned Attribution must not narrate as focused");
                    }
                }

                private static void verifyKeyboardControllerHoverAndNarrationPaths() {
                    TestScreen parent = new TestScreen();
                    TestButton attribution = new TestButton();
                    parent.add(attribution);
                    setActiveScreen(parent);

                    parent.focusByTab(attribution);
                    require(parent.getFocused() == attribution, "Tab must store Attribution in the parent focus owner");
                    require(attribution.isFocused(), "Tab must focus Attribution");
                    require(attribution.narrationPriority() == 2, "Keyboard focus must retain focused narration priority");
                    int focusChanges = attribution.focusChanges;

                    parent.mouseMoved(40.0D, 20.0D);
                    require(attribution.hovered, "Mouse movement must retain ordinary hover state");
                    require(parent.getFocused() == attribution, "Mouse movement must not change keyboard focus");
                    require(attribution.isFocused(), "Mouse movement must not clear keyboard focus");
                    require(attribution.focusChanges == focusChanges, "Hover must not synthesize focus changes");
                    require(attribution.narrationPriority() == 2, "Hover must not replace focused narration priority");

                    int activations = attribution.activations;
                    require(parent.keyPressed(ENTER), "Enter must be handled by the keyboard-focused button");
                    require(parent.keyPressed(SPACE), "Space must be handled by the keyboard-focused button");
                    require(parent.controllerActivate(), "Controller selection must reach the focused button");
                    require(attribution.activations == activations + 3, "Enter, Space, and controller selection must activate it");
                    require(parent.getFocused() == attribution, "Keyboard/controller activation must retain vanilla focus");
                }

                private static void verifySameScreenMouseFocusRemainsVanilla() {
                    TestScreen parent = new TestScreen();
                    TestButton ordinary = new TestButton();
                    parent.add(ordinary);
                    setActiveScreen(parent);
                    require(parent.mouseClicked(new MouseButtonEvent(), false), "Same-screen click must be handled");
                    require(parent.getFocused() == ordinary, "A same-screen mouse interaction must store vanilla focus");
                    require(ordinary.isFocused(), "A same-screen mouse interaction must focus its child");
                    require(ordinary.focusChanges == 1, "The vanilla focus/narration state change must remain observable");
                }

                private static void verifyNestedContainerMouseFocusRemainsVanilla() {
                    TestScreen active = new TestScreen();
                    TestContainer nested = new TestContainer();
                    TestButton child = new TestButton();
                    nested.children.add(child);
                    setActiveScreen(active);
                    require(nested.mouseClicked(new MouseButtonEvent(), false), "Nested click must be handled");
                    require(nested.getFocused() == child, "Non-Screen containers must keep vanilla focus ownership");
                    require(child.isFocused(), "Nested child focus must remain vanilla");
                }

                private static void setActiveScreen(final Screen screen) {
                    %s
                }

                private static Screen activeScreen() {
                    %s
                }

                private static void require(final boolean condition, final String message) {
                    if (!condition) {
                        throw new AssertionError(message);
                    }
                }

                private static final class TestScreen extends Screen {
                    private final List<GuiEventListener> children = new ArrayList<>();
                    void add(final GuiEventListener child) { this.children.add(child); }
                    void focusByTab(final GuiEventListener child) { this.setFocused(child); }
                    @Override public List<? extends GuiEventListener> children() { return this.children; }
                }

                private static final class TestContainer implements ContainerEventHandler {
                    private final List<GuiEventListener> children = new ArrayList<>();
                    private GuiEventListener focused;
                    @Override public List<? extends GuiEventListener> children() { return this.children; }
                    @Override public GuiEventListener getFocused() { return this.focused; }
                    @Override public void setFocused(final GuiEventListener child) {
                        if (this.focused != null) { this.focused.setFocused(false); }
                        this.focused = child;
                        if (child != null) { child.setFocused(true); }
                    }
                    @Override public void setFocused(final boolean focused) {
                        if (!focused) { this.setFocused((GuiEventListener) null); }
                    }
                    @Override public boolean isFocused() { return this.focused != null; }
                }

                private static final class TestButton implements GuiEventListener {
                    private Runnable action = () -> { };
                    private boolean focused;
                    private boolean hovered;
                    private int activations;
                    private int focusChanges;

                    @Override
                    public boolean mouseClicked(final MouseButtonEvent event, final boolean doubleClick) {
                        this.activations++;
                        this.action.run();
                        return true;
                    }

                    @Override
                    public boolean keyPressed(final int key) {
                        if (this.focused && (key == ENTER || key == SPACE)) {
                            this.activations++;
                            return true;
                        }
                        return false;
                    }

                    @Override
                    public boolean controllerActivate() {
                        if (this.focused) {
                            this.activations++;
                            return true;
                        }
                        return false;
                    }

                    @Override
                    public void mouseMoved(final double x, final double y) {
                        this.hovered = true;
                    }

                    @Override
                    public void setFocused(final boolean focused) {
                        if (this.focused != focused) {
                            this.focused = focused;
                            this.focusChanges++;
                        }
                    }

                    @Override
                    public boolean isFocused() {
                        return this.focused;
                    }

                    int narrationPriority() {
                        return this.focused ? 2 : this.hovered ? 1 : 0;
                    }
                }
            }
            """.formatted(setActiveScreen, activeScreen);
    }

    private record LocatedInstruction(int offset, Instruction instruction) {
    }
}
