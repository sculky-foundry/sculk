package io.sculk.overlay.chat;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** Preserves vanilla chat decoration except for the public player-message separator. */
public final class SculkChatFormatting {
    private static final String PLAYER_CHAT_TRANSLATION_KEY = "chat.type.text";

    private SculkChatFormatting() {
    }

    public static MutableComponent decorate(final String translationKey, final Object[] arguments) {
        if (PLAYER_CHAT_TRANSLATION_KEY.equals(translationKey)
            && arguments.length >= 2
            && arguments[0] instanceof Component sender
            && arguments[1] instanceof Component message) {
            return Component.empty().append(sender).append(": ").append(message);
        }
        return Component.translatable(translationKey, arguments);
    }
}
