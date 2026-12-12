package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.assets.AssetsPackage;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.patch.PatchSetManifestLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;

final class PreviewMenuButtonContractJUnitTest {
    private static final Path PATCH_ROOT = Path.of("patches", "client", "26.3");
    private static final Path TYPOGRAPHY_SOURCE = Path.of(
        "overlays", "shared-client", "src", "main", "java", "io", "sculk", "overlay", "client",
        "ui", "SculkMenuTypography.java"
    );

    @Test
    void exactReleaseEmbedsAFilteredStandalonePackWithoutOverwritingVanillaAssets() throws Exception {
        JSONValue.JSONArray steps = patchSteps("26.3");

        assertFalse(hasStep(steps, "client-standard-menu-button-renderer"));
        assertFalse(hasStep(steps, "client-standard-menu-slider-background-renderer"));
        assertFalse(hasStep(steps, "client-default-pack-sculk-description"));

        JSONValue.JSONObject classStep = step(steps, "inject-client-menu-typography-class");
        assertEquals("copyOwnedClass", classStep.requiredString("type"));
        assertEquals(
            "io/sculk/overlay/client/ui/SculkMenuTypography.class",
            classStep.requiredString("target")
        );
        JSONValue.JSONObject activeTextCompatibility = step(
            steps,
            "inject-client-active-text-compatibility-class"
        );
        assertEquals("copyOwnedClass", activeTextCompatibility.requiredString("type"));
        assertEquals(
            "io/sculk/overlay/client/ui/SculkActiveTextCompatibility.class",
            activeTextCompatibility.requiredString("target")
        );

        JSONValue.JSONObject resourcePack = step(steps, "inject-client-default-resource-pack");
        assertEquals("copyOwnedFile", resourcePack.requiredString("type"));
        assertFalse(resourcePack.optionalBoolean("optionalSource", false));
        assertFalse(resourcePack.optional("source").isPresent());
        assertEquals("client/26.3/Sculk.zip", resourcePack.requiredString("asset"));
        assertEquals(
            "META-INF/sculk/client-resource-pack.zip",
            resourcePack.requiredString("target")
        );
        assertFalse(steps.values().stream().map(JSONValue::asObject).anyMatch(candidate ->
            candidate.optional("target")
                .map(JSONValue::asString)
                .filter(target -> target.startsWith("assets/minecraft/textures/gui/sprites/"))
                .isPresent()
        ));

        String typography = Files.readString(TYPOGRAPHY_SOURCE);
        assertTrue(typography.contains("graphics.text(font, withMenuFont(Component.literal(label))"));
        assertFalse(typography.contains("RenderPipeline"));
        assertFalse(typography.contains("blitMenuSprite"));
        assertFalse(typography.contains("graphics.fill"));
        assertFalse(typography.contains("defaultPackDescription"));
    }

    @Test
    void exactPreviewUsesSmallClearMinecraftFiveRegularAndPlainGroupHeaders() throws Exception {
        JSONValue.JSONArray steps = patchSteps("26.3");

        JSONValue.JSONObject fontDefinition = step(steps, "inject-client-menu-font-definition");
        assertEquals("font/menu_button.json", fontDefinition.requiredString("source"));
        assertEquals("assets/sculk/font/menu_button.json", fontDefinition.requiredString("target"));

        JSONValue.JSONObject fontBinary = step(steps, "inject-client-menu-font-binary");
        assertFalse(fontBinary.optionalBoolean("optionalSource", false));
        assertFalse(fontBinary.optional("source").isPresent());
        assertEquals("client/font/MinecraftFive-Regular.ttf", fontBinary.requiredString("asset"));
        assertEquals("assets/sculk/font/minecraftfive-regular.ttf", fontBinary.requiredString("target"));

        JSONValue.JSONObject groupHeader = step(steps, "client-options-group-header-focusable-font");
        assertEquals("net/minecraft/client/gui/components/OptionsList$HeaderEntry.class",
            groupHeader.requiredString("targetClass"));
        assertEquals("menuGroupHeader", groupHeader.requiredString("replacementStaticName"));

        String font = Files.readString(PATCH_ROOT.resolve(Path.of("font", "menu_button.json")));
        assertTrue(font.contains("\"type\": \"ttf\""));
        assertTrue(font.contains("sculk:minecraftfive-regular.ttf"));
        assertTrue(font.contains("\"size\": 8"));
        assertTrue(font.contains("\"oversample\": 16.0"));
        assertTrue(font.contains("-0.5"));

        String typography = Files.readString(TYPOGRAPHY_SOURCE);
        assertTrue(typography.contains("style.withFont(MENU_FONT)"));
        assertTrue(typography.contains("style.withUnderlined(false)"));
        assertTrue(typography.contains("menuButtonLabel"));
        assertTrue(typography.contains("menuSliderLabel"));
        assertTrue(typography.contains("menuTabLabel"));
        assertTrue(typography.contains("menuInventoryTitle"));
        assertTrue(typography.contains("menuLanguageAccuracyWarning"));
        assertTrue(typography.contains("addMenuTitleHeader"));
        assertTrue(typography.contains("Component.literal(\"Sculk\").withColor(SCULK_BRIGHT)"));
        assertTrue(typography.contains("SCULK_BRIGHT = 0x20F8FF"));

        JSONValue.JSONObject packTitle = step(steps, "client-resource-pack-display-name");
        assertEquals("net/minecraft/server/packs/repository/FolderRepositorySource.class",
            packTitle.requiredString("targetClass"));
        assertEquals("resourcePackTitle", packTitle.requiredString("replacementStaticName"));

        JSONValue.JSONObject tabLabel = step(steps, "client-menu-tab-label-font");
        assertEquals("net/minecraft/client/gui/components/TabButton.class",
            tabLabel.requiredString("targetClass"));
        assertEquals("menuTabLabel", tabLabel.requiredString("replacementStaticName"));

        JSONValue.JSONObject inventoryLabel = step(steps, "client-inventory-title-label-white");
        assertEquals("net/minecraft/client/gui/screens/inventory/InventoryScreen.class",
            inventoryLabel.requiredString("targetClass"));
        assertEquals(-12566464L, inventoryLabel.requiredLong("expectedValue"));
        assertEquals(-1L, inventoryLabel.requiredLong("replacementValue"));

        JSONValue.JSONObject inventoryFont = step(steps, "client-inventory-title-label-font");
        assertEquals("menuInventoryTitle", inventoryFont.requiredString("replacementStaticName"));
        assertEquals(
            "(Lnet/minecraft/client/gui/screens/inventory/InventoryScreen;)Lnet/minecraft/network/chat/Component;",
            inventoryFont.requiredString("replacementStaticDescriptor")
        );
        assertEquals("menuLanguageAccuracyWarning", step(steps, "client-language-accuracy-warning-font")
            .requiredString("replacementStaticName"));

        assertEquals("menuStaticText", step(steps, "client-static-string-widget-render-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuStaticText", step(steps, "client-static-string-widget-max-width-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuStaticTextSequence", step(steps, "client-static-string-widget-initial-width-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuStaticTextSequence", step(steps, "client-static-string-widget-updated-width-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuFocusableText", step(steps, "client-generic-message-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuScreenTitleTranslation", step(steps, "client-title-screen-copyright-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuTitleVersionText", step(steps, "client-title-screen-version-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuScreenTitleTranslation", step(steps, "client-level-loading-message-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuScreenTranslation", step(steps, "client-delete-world-warning-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuDebugTextWidth", step(steps, "client-debug-text-width-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuDebugTextWidth", step(steps, "client-debug-text-placement-width-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuDebugText", step(steps, "client-debug-text-render-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuSplashTextWidth", step(steps, "client-splash-text-width-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuText", step(steps, "client-splash-text-render-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuEditHint", step(steps, "client-create-world-seed-hint-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuWhiteText", step(steps, "client-container-title-label-font-white")
            .requiredString("replacementStaticName"));
        assertEquals("menuWhiteText", step(steps, "client-container-inventory-label-font-white")
            .requiredString("replacementStaticName"));
        assertEquals("menuWhiteText", step(steps, "client-creative-category-label-font-white")
            .requiredString("replacementStaticName"));
        assertEquals("menuAvailablePackTitle", step(steps, "client-resource-pack-available-title-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuSelectedPackTitle", step(steps, "client-resource-pack-selected-title-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuComponentText", step(steps, "client-subtitle-label-render-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuCenteredText", step(steps, "client-game-mode-switcher-current-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuWhiteText", step(steps, "client-advancements-window-heading-font-white")
            .requiredString("replacementStaticName"));
        assertEquals("emptyMenuText", step(steps, "client-advancements-remove-sad-footer")
            .requiredString("replacementStaticName"));
        assertEquals("menuComponentText", step(steps, "client-statistics-general-label-font")
            .requiredString("replacementStaticName"));
        assertEquals("decorate", step(steps, "client-player-chat-colon-format")
            .requiredString("replacementStaticName"));
        assertEquals("menuFormattedTextWidth", step(steps, "client-selected-item-name-width-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuTextWithBackdrop", step(steps, "client-selected-item-name-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuItemTooltip", step(steps, "client-item-tooltip-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuSplitText", step(steps, "client-menu-tooltip-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuVisualOrderText", step(steps, "client-global-component-text-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuVisualOrderText", step(steps, "client-global-centered-component-text-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuStringFormattedText", step(steps, "client-global-string-text-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuWidgetText", step(steps, "client-global-multiline-text-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuText", step(steps, "client-book-page-number-font")
            .requiredString("replacementStaticName"));
        assertEquals(
            "(Lnet/minecraft/client/gui/TextAlignment;IILnet/minecraft/network/chat/Component;)V",
            step(steps, "client-book-page-number-font").requiredString("expectedInvokeDescriptor")
        );
        for (String splitTextStep : Set.of(
            "client-system-toast-font",
            "client-tutorial-toast-title-font",
            "client-tutorial-toast-message-font",
            "client-end-poem-font",
            "client-text-display-entity-font"
        )) {
            assertEquals("menuSplitText", step(steps, splitTextStep)
                .requiredString("replacementStaticName"));
        }
        assertEquals("menuVisualOrderText", step(steps, "client-end-credits-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuFormattedTextWidth", step(steps, "client-map-decoration-label-width-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuVisualOrderText", step(steps, "client-map-decoration-label-font")
            .requiredString("replacementStaticName"));
        for (String tooltipStep : Set.of(
            "client-rich-item-tooltip-font",
            "client-positioned-item-tooltip-font",
            "client-formatted-tooltip-font",
            "client-component-list-tooltip-font",
            "client-positioned-formatted-tooltip-font"
        )) {
            assertEquals("menuTooltipStream", step(steps, tooltipStep)
                .requiredString("replacementStaticName"));
        }
        JSONValue.JSONObject componentListTooltip = step(steps, "client-component-list-tooltip-font");
        assertEquals("setComponentTooltipForNextFrame", componentListTooltip.requiredString("methodName"));
        assertEquals(
            "(Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/resources/Identifier;)V",
            componentListTooltip.requiredString("methodDescriptor")
        );
        assertEquals(3L, componentListTooltip.requiredLong("expectedInvokeOffset"));
        assertEquals("menuEditHint", step(steps, "client-recipe-search-hint-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuTooltip", step(steps, "client-recipe-filter-tooltip-font")
            .requiredString("replacementStaticName"));
        assertTrue(step(steps, "client-recipe-filter-tooltip-font")
            .optionalBoolean("allowRepeatedTarget", false));
        assertEquals("menuComponentTooltip", step(steps, "client-creative-tab-tooltip-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuSplitText", step(steps, "client-advancement-toast-title-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuComponentTextWithShadowFlag",
            step(steps, "client-advancement-toast-type-single-line-font")
                .requiredString("replacementStaticName"));
        assertEquals("menuComponentTextWithShadowFlag",
            step(steps, "client-advancement-toast-type-multiline-font")
                .requiredString("replacementStaticName"));
        for (String removedOffset : Set.of(
            "client-hotbar-eight-pixel-offset",
            "client-hotbar-selection-eight-pixel-offset",
            "client-hotbar-selection-one-pixel-offset",
            "client-hotbar-offhand-left-eight-pixel-offset",
            "client-hotbar-offhand-right-eight-pixel-offset",
            "client-hotbar-main-items-eight-pixel-offset",
            "client-hotbar-offhand-item-eight-pixel-offset",
            "client-hotbar-attack-indicator-eight-pixel-offset",
            "client-player-vitals-eight-pixel-offset",
            "client-selected-item-name-eight-pixel-offset",
            "client-contextual-bar-eight-pixel-offset",
            "client-experience-level-eight-pixel-offset"
        )) {
            assertFalse(hasStep(steps, removedOffset));
        }
        assertEquals("menuPlainGroupHeader", step(steps, "client-world-options-general-header-font")
            .requiredString("replacementStaticName"));
        assertEquals("menuPlainGroupHeader", step(steps, "client-world-options-multiplayer-header-font")
            .requiredString("replacementStaticName"));

        assertTrue(typography.contains("Screen.getTooltipFromItem(minecraft, itemStack)"));
        assertTrue(typography.contains("label.toFlatList()"));
        assertTrue(typography.contains("style.withFont(MENU_FONT)"));
        assertTrue(typography.contains("sequence.accept((index, style, codePoint) ->"));
        assertFalse(typography.contains("selectedHotbarGuiHeight"));
    }

    @Test
    void release26_4UsesOneTooltipConversionHookAndTheExactGuiPipeline() throws Exception {
        JSONValue.JSONArray steps = patchSteps("26.4");
        JSONValue.JSONObject itemTooltip = step(steps, "client-rich-item-tooltip-font");
        assertEquals("createTooltipComponents", itemTooltip.requiredString("methodName"));
        assertEquals("(Ljava/util/List;Ljava/util/Optional;)Ljava/util/List;",
            itemTooltip.requiredString("methodDescriptor"));
        assertEquals("menuTooltipStream", itemTooltip.requiredString("replacementStaticName"));
        assertFalse(hasStep(steps, "client-positioned-item-tooltip-font"));

        for (String id : Set.of("client-startup-logo-pipeline-left", "client-startup-logo-pipeline-right")) {
            JSONValue.JSONObject logo = step(steps, id);
            assertEquals("net/minecraft/client/gui/GuiPipeline", logo.requiredString("expectedFieldOwner"));
            assertEquals("()Lnet/minecraft/client/gui/GuiPipeline;", logo.requiredString("replacementStaticDescriptor"));
        }
    }

    @Test
    void everyInstallSelectsThePackAboveOtherPacks() throws Exception {
        String installer = Files.readString(Path.of(
            "patcher", "src", "main", "java", "io", "sculk", "patcher", "launcher",
            "LauncherProfileInstaller.java"
        ));
        String resourceTransaction = Files.readString(Path.of(
            "patcher", "src", "main", "java", "io", "sculk", "patcher", "launcher",
            "LauncherResourcePackTransaction.java"
        ));
        assertTrue(installer.contains("LauncherResourcePackTransaction.prepare("));
        assertTrue(resourceTransaction.contains("file/Sculk.zip"));
        assertTrue(resourceTransaction.contains("values.removeIf(value -> PACK_ID.equals(value.asString()))"));
        assertTrue(resourceTransaction.contains("values.add(new JSONValue.JSONString(PACK_ID))"));
        assertTrue(resourceTransaction.contains("if (this.configureOptions)"));

        String distribution = Files.readString(Path.of("installer", "build.gradle.kts"));
        assertTrue(distribution.contains("exclude(\"client/*/resource-pack/**\")"));

        String runtime = Files.readString(PATCH_ROOT.resolve("runtime.properties"));
        assertTrue(runtime.contains("client.ui.sculk-menu-theme"));
        assertFalse(runtime.contains("client.ui.sculk-menu-buttons"));
    }

    @Test
    void stableReleasesUseTheSameFontAndExactCompatiblePackProcedure() throws Exception {
        Set<String> versions = Set.of("26.1", "26.1.1", "26.1.2", "26.2");

        for (String version : versions) {
            JSONValue.JSONArray steps = patchSteps(version);
            assertEquals("copyOwnedClass", step(steps, "inject-client-menu-typography-class")
                .requiredString("type"));
            assertEquals("client/" + version + "/Sculk.zip", step(steps, "inject-client-default-resource-pack")
                .requiredString("asset"));
            assertEquals("menuButtonLabel", step(steps, "client-standard-menu-button-label-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuTabLabel", step(steps, "client-menu-tab-label-font")
                .requiredString("replacementStaticName"));
            assertEquals(-1L, step(steps, "client-inventory-title-label-white")
                .requiredLong("replacementValue"));
            assertEquals("menuInventoryTitle", step(steps, "client-inventory-title-label-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuLanguageAccuracyWarning", step(steps, "client-language-accuracy-warning-font")
                .requiredString("replacementStaticName"));
            assertEquals("addMenuTitleHeader", step(steps, "client-options-subscreen-title-font")
                .requiredString("replacementStaticName"));
            assertEquals("bytecodeReplaceExactInstantiation", step(steps, "client-options-group-header-font")
                .requiredString("type"));
            assertEquals("menuTextWithBackdrop", step(steps, "client-selected-item-name-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuItemTooltip", step(steps, "client-item-tooltip-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuSplitText", step(steps, "client-menu-tooltip-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuVisualOrderText", step(steps, "client-global-component-text-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuVisualOrderText", step(steps, "client-global-centered-component-text-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuStringFormattedText", step(steps, "client-global-string-text-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuWidgetText", step(steps, "client-global-multiline-text-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuText", step(steps, "client-book-page-number-font")
                .requiredString("replacementStaticName"));
            assertEquals(
                "(Lnet/minecraft/client/gui/TextAlignment;IILnet/minecraft/network/chat/Component;)V",
                step(steps, "client-book-page-number-font").requiredString("expectedInvokeDescriptor")
            );
            assertEquals("menuSplitText", step(steps, "client-system-toast-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuSplitText", step(steps, "client-tutorial-toast-title-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuSplitText", step(steps, "client-tutorial-toast-message-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuSplitText", step(steps, "client-end-poem-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuVisualOrderText", step(steps, "client-end-credits-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuSplitText", step(steps, "client-text-display-entity-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuFormattedTextWidth", step(steps, "client-map-decoration-label-width-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuVisualOrderText", step(steps, "client-map-decoration-label-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuEditHint", step(steps, "client-recipe-search-hint-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuTooltip", step(steps, "client-recipe-filter-tooltip-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuComponentTooltip", step(steps, "client-creative-tab-tooltip-font")
                .requiredString("replacementStaticName"));
            assertEquals("menuSplitText", step(steps, "client-advancement-toast-title-font")
                .requiredString("replacementStaticName"));
            for (String removedOffset : Set.of(
                "client-hotbar-eight-pixel-offset",
                "client-hotbar-selection-eight-pixel-offset",
                "client-hotbar-selection-one-pixel-offset",
                "client-hotbar-offhand-left-eight-pixel-offset",
                "client-hotbar-offhand-right-eight-pixel-offset",
                "client-hotbar-main-items-eight-pixel-offset",
                "client-hotbar-offhand-item-eight-pixel-offset",
                "client-hotbar-attack-indicator-eight-pixel-offset",
                "client-player-vitals-eight-pixel-offset",
                "client-selected-item-name-eight-pixel-offset",
                "client-contextual-bar-eight-pixel-offset",
                "client-experience-level-eight-pixel-offset"
            )) {
                assertFalse(hasStep(steps, removedOffset));
            }

            Path releaseRoot = Path.of("patches", "client", version);
            String font = Files.readString(releaseRoot.resolve(Path.of("font", "menu_button.json")));
            assertTrue(font.contains("\"oversample\": 16.0"));
            assertTrue(font.contains("-0.5"));
            assertTrue(font.indexOf("sculk:minecraftfive-regular.ttf")
                < font.indexOf("minecraft:include/default"));
        }
    }

    @Test
    void allSixClientsRequireThePackagedFontAndTheirExactGuiPack() throws Exception {
        Map<String, byte[]> assets = AssetsPackage.read(Path.of("."));
        String font = "client/font/MinecraftFive-Regular.ttf";
        assertTrue(assets.get(font).length > 4);
        var formats = Map.of("26.1", new long[] {84, 0}, "26.1.1", new long[] {84, 0},
            "26.1.2", new long[] {84, 0}, "26.2", new long[] {88, 0},
            "26.3", new long[] {97, 1}, "26.4", new long[] {104, 0});
        for (var entry : formats.entrySet()) {
            String member = "client/" + entry.getKey() + "/Sculk.zip";
            var steps = patchSteps(entry.getKey());
            var guiStep = step(steps, "inject-client-default-resource-pack");
            var fontStep = step(steps, "inject-client-menu-font-binary");
            assertEquals(member, guiStep.requiredString("asset"));
            assertEquals(font, fontStep.requiredString("asset"));
            for (var assetStep : java.util.List.of(guiStep, fontStep)) {
                assertFalse(assetStep.optional("source").isPresent());
                assertFalse(assetStep.optionalBoolean("optionalSource", false));
            }
            Map<String, byte[]> packEntries = new HashMap<>();
            try (var zip = new ZipInputStream(new ByteArrayInputStream(assets.get(member)))) {
                for (var item = zip.getNextEntry(); item != null; item = zip.getNextEntry()) {
                    if (!item.isDirectory()) packEntries.put(item.getName(), zip.readAllBytes());
                }
            }
            assertTrue(packEntries.keySet().stream().anyMatch(name -> name.startsWith("assets/minecraft/textures/gui/")));
            assertTrue(packEntries.keySet().stream().allMatch(name ->
                name.equals("pack.mcmeta") || name.equals("pack.png") || name.startsWith("assets/minecraft/textures/gui/")));
            var metadata = JSONParser.parse(new String(packEntries.get("pack.mcmeta"), StandardCharsets.UTF_8)).asObject();
            var pack = metadata.requiredObject("pack");
            assertExactFormat(pack, "min_format", 84, 0);
            assertExactFormat(pack, "max_format", entry.getValue()[0], entry.getValue()[1]);
            assertPackDescription(pack);
            assertEquals("sculk-menu-theme", metadata.requiredObject("sculk").requiredString("id"));
            assertArrayEquals(assets.get("icons/launcher/sculk-launcher-icon.png"), packEntries.get("pack.png"));
        }
    }

    @Test
    void itemCountsUseTheSameFontForRightAlignmentAndDrawing() {
        for (String version : java.util.List.of("26.1", "26.1.1", "26.1.2", "26.2", "26.3", "26.4")) {
            JSONValue.JSONArray steps = patchSteps(version);
            JSONValue.JSONObject draw = step(steps, "client-global-string-text-font");
            JSONValue.JSONObject measure = step(steps, "client-item-count-width-font");
            assertEquals("net/minecraft/client/gui/GuiGraphicsExtractor.class", measure.requiredString("targetClass"));
            assertEquals("itemCount", measure.requiredString("methodName"));
            assertEquals("net/minecraft/client/gui/Font", measure.requiredString("expectedInvokeOwner"));
            assertEquals("width", measure.requiredString("expectedInvokeName"));
            assertEquals("(Ljava/lang/String;)I", measure.requiredString("expectedInvokeDescriptor"));
            assertEquals(45L, measure.requiredLong("expectedInvokeOffset"));
            assertEquals(draw.requiredString("replacementStaticOwner"), measure.requiredString("replacementStaticOwner"));
            assertEquals("menuStringFormattedText", draw.requiredString("replacementStaticName"));
            assertEquals("menuStringWidth", measure.requiredString("replacementStaticName"));
        }
    }

    private static JSONValue.JSONArray patchSteps(final String version) {
        var resolved = new PatchSetManifestLoader(new WorkspacePathValidator()).resolveContract(
            Path.of("."),
            Path.of("patches", "client", version)
        );
        return new JSONValue.JSONArray(
            resolved.stepContracts().stream().map(JSONValue.class::cast).toList()
        );
    }

    private static void assertExactFormat(
        final JSONValue.JSONObject pack,
        final String field,
        final long major,
        final long minor
    ) {
        JSONValue.JSONArray format = pack.requiredArray(field);
        assertEquals(major, format.values().get(0).asLong());
        assertEquals(minor, format.values().get(1).asLong());
    }

    private static void assertPackDescription(final JSONValue.JSONObject pack) {
        JSONValue.JSONObject description = pack.requiredObject("description");
        assertEquals("Looks like Sculk spreads across your interfaces!", description.requiredString("text"));
        assertEquals("white", description.requiredString("color"));
    }

    private static JSONValue.JSONObject step(final JSONValue.JSONArray steps, final String id) {
        return steps.values().stream()
            .map(JSONValue::asObject)
            .filter(candidate -> id.equals(candidate.requiredString("id")))
            .findFirst()
            .orElseThrow(() -> new AssertionError("Missing patch step " + id));
    }

    private static boolean hasStep(final JSONValue.JSONArray steps, final String id) {
        return steps.values().stream()
            .map(JSONValue::asObject)
            .anyMatch(candidate -> id.equals(candidate.requiredString("id")));
    }
}
