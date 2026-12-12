package io.netty.buffer;

public final class ByteBuf {
    private final byte[] bytes;
    private int writerIndex;

    ByteBuf(final byte[] bytes) {
        this.bytes = bytes;
        this.writerIndex = bytes.length;
    }

    public ByteBuf clear() {
        this.writerIndex = 0;
        return this;
    }

    public ByteBuf writeBytes(final byte[] source) {
        if (this.writerIndex + source.length > this.bytes.length) {
            throw new IndexOutOfBoundsException("Fixture buffer capacity exceeded");
        }
        System.arraycopy(source, 0, this.bytes, this.writerIndex, source.length);
        this.writerIndex += source.length;
        return this;
    }

    public int writerIndex() {
        return this.writerIndex;
    }
    public int capacity() {
        return this.bytes.length;
    }

    public byte[] array() {
        return this.bytes;
    }
}
