package demo;

public final class ArrayFieldCarrier {
    private final byte[] bytes;

    public ArrayFieldCarrier(byte[] bytes) {
        this.bytes = bytes;
    }

    public byte[] bytes() {
        return bytes;
    }
}
