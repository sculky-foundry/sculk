package io.sculk.overlay.client.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.ToIntFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.FocusableTextWidget;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.tabs.MenuTabBar;
import net.minecraft.client.gui.screens.friends.FriendsOverlayTabButton;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;

/** Applies the local Minecraft Five Regular face without replacing vanilla widget rendering. */
public final class SculkMenuTypography {
    private static final int SCULK_BRIGHT = 0x20F8FF;
    private static final int LANGUAGE_ACCURACY_WARNING_COLOR = -4539718;
    private static final String SCULK_PACK_FILE_NAME = "Sculk.zip";
    private static final boolean MENU_FONT_AVAILABLE = SculkMenuTypography.class.getResource(
        "/assets/sculk/font/minecraftfive-regular.ttf") != null;
    private static final FontDescription MENU_FONT = new FontDescription.Resource(
        Identifier.fromNamespaceAndPath("sculk", "menu_button")
    );

    private SculkMenuTypography() {
    }

    public static Component menuButtonLabel(final AbstractButton button) {
        return withMenuFont(button.getMessage());
    }

    public static Component menuSliderLabel(final AbstractSliderButton slider) {
        return withMenuFont(slider.getMessage());
    }

    public static Component menuTabLabel(final MenuTabBar.MenuTabButton tab) {
        return withMenuFont(tab.getMessage());
    }

    public static Component menuCreativeTabTitle(final CreativeModeTab tab) {
        return withMenuFont(tab.getDisplayName());
    }

    public static Component menuFriendsTabLabel(final FriendsOverlayTabButton tab) {
        return withMenuFont(tab.getMessage());
    }

    public static Component menuInventoryTitle(final InventoryScreen screen) {
        return withMenuFont(screen.getTitle());
    }

    public static void menuEditHint(final EditBox editBox, final Component hint) {
        editBox.setHint(withMenuFont(hint));
    }

    public static Component menuAvailablePackTitle() {
        return withMenuFont(Component.translatable("pack.available.title"));
    }

    public static Component menuSelectedPackTitle() {
        return withMenuFont(Component.translatable("pack.selected.title"));
    }

    public static Component menuLanguageAccuracyWarning() {
        return withMenuFont(
            Component.translatable("options.languageAccuracyWarning")
                .withColor(LANGUAGE_ACCURACY_WARNING_COLOR)
        );
    }

    public static Component menuStaticText(final StringWidget widget) {
        return withMenuFont(widget.getMessage());
    }

    public static FormattedCharSequence menuStaticTextSequence(final Component label) {
        return withMenuFont(label).getVisualOrderText();
    }

    public static FormattedCharSequence menuVisualOrderText(final Component label) {
        return withMenuFont(label).getVisualOrderText();
    }

    public static FormattedText menuStringFormattedText(final String label) {
        return menuLiteral(label);
    }

    private static Component menuLiteral(final String label) {
        MutableComponent literal = Component.literal(label);
        return MENU_FONT_AVAILABLE ? literal.withStyle(style -> style.withFont(MENU_FONT)) : literal;
    }

    public static Component menuWidgetText(final MultiLineTextWidget widget) {
        return withMenuFont(widget.getMessage());
    }

    public static Stream<?> menuTooltipStream(final List<?> lines) {
        return lines.stream().map(SculkMenuTypography::menuTooltipLine);
    }

    public static FocusableTextWidget.Builder menuFocusableText(
        final Component label,
        final Font font,
        final int lineSpacing
    ) {
        return FocusableTextWidget.builder(withMenuFont(label), font, lineSpacing);
    }

    public static void menuTitleVersionText(
        final GuiGraphicsExtractor graphics,
        final Font font,
        final String label,
        final int x,
        final int y,
        final int color
    ) {
        graphics.text(font, withMenuFont(Component.literal(label)), x, y, color);
    }

    public static MutableComponent menuScreenTranslation(
        final String translationKey,
        final Object[] arguments
    ) {
        MutableComponent message = Component.translatable(translationKey, arguments);
        if (!MENU_FONT_AVAILABLE) {
            return message;
        }
        return message.withStyle(style -> style.withFont(MENU_FONT));
    }

    public static IntStream menuDebugLineWidths(
        final Stream<String> lines,
        final ToIntFunction<String> ignoredVanillaWidth
    ) {
        Font font = Minecraft.getInstance().font;
        return lines.mapToInt(label -> menuDebugTextWidth(font, label));
    }

    public static int menuDebugTextWidth(final Font font, final String label) {
        return menuStringWidth(font, label);
    }

    public static int menuStringWidth(final Font font, final String label) {
        return font.width(menuLiteral(label).getVisualOrderText());
    }

    public static int menuFormattedTextWidth(final Font font, final FormattedText label) {
        if (label instanceof Component component) {
            return font.width(withMenuFont(component).getVisualOrderText());
        }
        return font.width(label);
    }

    public static List<FormattedCharSequence> menuSplitText(
        final Font font,
        final FormattedText label,
        final int width
    ) {
        if (label instanceof Component component) {
            return font.split(withMenuFont(component), width);
        }
        return font.split(label, width);
    }

    public static void menuTextWithBackdrop(
        final GuiGraphicsExtractor graphics,
        final Font font,
        final Component label,
        final int x,
        final int y,
        final int width,
        final int color
    ) {
        graphics.textWithBackdrop(font, withMenuFont(label), x, y, width, color);
    }

    public static List<Component> menuItemTooltip(
        final Minecraft minecraft,
        final ItemStack itemStack
    ) {
        List<Component> vanillaTooltip = Screen.getTooltipFromItem(minecraft, itemStack);
        List<Component> menuTooltip = new ArrayList<>(vanillaTooltip.size());
        for (Component line : vanillaTooltip) {
            menuTooltip.add(withMenuFont(line));
        }
        return menuTooltip;
    }

    public static Tooltip menuTooltip(final Component label) {
        return Tooltip.create(withMenuFont(label));
    }

    public static Tooltip menuTooltip(final Component label, final Component narration) {
        return Tooltip.create(withMenuFont(label), narration);
    }

    public static void menuComponentTooltip(
        final GuiGraphicsExtractor graphics,
        final Font font,
        final Component label,
        final int x,
        final int y
    ) {
        graphics.setTooltipForNextFrame(font, withMenuFont(label), x, y);
    }

    public static void menuDebugText(
        final GuiGraphicsExtractor graphics,
        final Font font,
        final String label,
        final int x,
        final int y,
        final int color,
        final boolean dropShadow
    ) {
        graphics.text(font, withMenuFont(Component.literal(label)), x, y, color, dropShadow);
    }

    public static void menuStringText(
        final GuiGraphicsExtractor graphics,
        final Font font,
        final String label,
        final int x,
        final int y,
        final int color
    ) {
        graphics.text(font, withMenuFont(Component.literal(label)), x, y, color);
    }

    public static void menuComponentText(
        final GuiGraphicsExtractor graphics,
        final Font font,
        final Component label,
        final int x,
        final int y,
        final int color
    ) {
        graphics.text(font, withMenuFont(label), x, y, color);
    }

    public static void menuComponentTextWithShadowFlag(
        final GuiGraphicsExtractor graphics,
        final Font font,
        final Component label,
        final int x,
        final int y,
        final int color,
        final boolean dropShadow
    ) {
        graphics.text(font, withMenuFont(label), x, y, color, dropShadow);
    }

    public static void menuWhiteText(
        final GuiGraphicsExtractor graphics,
        final Font font,
        final Component label,
        final int x,
        final int y,
        final int ignoredColor,
        final boolean dropShadow
    ) {
        graphics.text(font, withMenuFont(label), x, y, 0xFFFFFFFF, dropShadow);
    }

    public static void menuCenteredText(
        final GuiGraphicsExtractor graphics,
        final Font font,
        final Component label,
        final int x,
        final int y,
        final int color
    ) {
        graphics.centeredText(font, withMenuFont(label), x, y, color);
    }

    public static Component emptyMenuText() {
        return Component.empty();
    }

    public static int menuSplashTextWidth(final Font font, final FormattedText label) {
        if (label instanceof Component component) {
            return font.width(withMenuFont(component).getVisualOrderText());
        }
        return font.width(label);
    }

    public static MutableComponent menuScreenTitleTranslation(final String translationKey) {
        MutableComponent title = Component.translatable(translationKey);
        if (!MENU_FONT_AVAILABLE) {
            return title;
        }
        return title.withStyle(style -> style.withFont(MENU_FONT));
    }

    public static void addMenuTitleHeader(
        final HeaderAndFooterLayout layout,
        final Component title,
        final Font font
    ) {
        layout.addTitleHeader(withMenuFont(title), font);
    }

    public static Component menuGroupHeaderLabel(final Component title) {
        Component plainTitle = title.copy().withStyle(style -> style.withUnderlined(false));
        return withMenuFont(plainTitle);
    }

    public static MutableComponent menuPlainGroupHeader(
        final MutableComponent title,
        final ChatFormatting[] ignoredFormatting
    ) {
        MutableComponent plainTitle = title.withStyle(style -> style.withUnderlined(false));
        if (!MENU_FONT_AVAILABLE) {
            return plainTitle;
        }
        return plainTitle.withStyle(style -> style.withFont(MENU_FONT));
    }

    public static FocusableTextWidget.Builder menuGroupHeader(final Component title, final Font font) {
        return FocusableTextWidget.builder(menuGroupHeaderLabel(title), font);
    }

    public static MutableComponent resourcePackTitle(final String fileName) {
        if (SCULK_PACK_FILE_NAME.equals(fileName)) {
            return Component.literal("Sculk").withColor(SCULK_BRIGHT);
        }
        return Component.literal(fileName);
    }

    public static Component withMenuFont(final Component label) {
        if (!MENU_FONT_AVAILABLE) {
            return label;
        }
        MutableComponent flattened = Component.empty();
        label.visitUnbounded((style, text) -> {
            if (!text.isEmpty()) {
                flattened.append(Component.literal(text).setStyle(style.withFont(MENU_FONT)));
            }
            return Optional.empty();
        }, Style.EMPTY);
        return flattened;
    }

    private static Object menuTooltipLine(final Object line) {
        if (line instanceof Component component) {
            return withMenuFont(component);
        }
        if (line instanceof FormattedCharSequence sequence) {
            return withMenuFont(sequence);
        }
        return line;
    }

    private static FormattedCharSequence withMenuFont(final FormattedCharSequence sequence) {
        if (!MENU_FONT_AVAILABLE) {
            return sequence;
        }
        return sink -> sequence.accept((index, style, codePoint) ->
            sink.accept(index, style.withFont(MENU_FONT), codePoint)
        );
    }
}
