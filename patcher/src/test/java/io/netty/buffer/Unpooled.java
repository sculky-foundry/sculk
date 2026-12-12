package io.netty.buffer;

public final class Unpooled {
    private Unpooled() {
    }

    public static ByteBuf wrappedBuffer(final byte[] bytes) {
        return new ByteBuf(bytes);
    }
}
