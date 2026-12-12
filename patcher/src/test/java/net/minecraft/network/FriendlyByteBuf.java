package net.minecraft.network;

import io.netty.buffer.ByteBuf;

public final class FriendlyByteBuf {
    private final ByteBuf delegate;

    public FriendlyByteBuf(final ByteBuf delegate) {
        this.delegate = delegate;
    }

    public FriendlyByteBuf writeBytes(final byte[] source) {
        this.delegate.writeBytes(source);
        return this;
    }
    public int writerIndex() {
        return this.delegate.writerIndex();
    }

    public int capacity() {
        return this.delegate.capacity();
    }
}
