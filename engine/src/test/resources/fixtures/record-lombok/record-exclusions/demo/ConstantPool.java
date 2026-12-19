package demo;

public final class ConstantPool {
    private final byte[] tags;
    private final int[] offsets;

    public ConstantPool(byte[] tags, int[] offsets) {
        this.tags = tags;
        this.offsets = offsets;
    }

    public int size() {
        return tags.length + offsets.length;
    }
}
