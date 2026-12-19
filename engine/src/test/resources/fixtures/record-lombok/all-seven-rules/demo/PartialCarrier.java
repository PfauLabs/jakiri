package demo;

import java.util.Objects;

public class PartialCarrier {
    private final String id;
    private int internalCount;

    public PartialCarrier(String id, int seed) {
        this.id = Objects.requireNonNull(id);
        this.internalCount = seed + 1;
    }

    public String getId() {
        return id;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof PartialCarrier that)) {
            return false;
        }
        return internalCount == that.internalCount && Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, internalCount);
    }

    @Override
    public String toString() {
        return "PartialCarrier{id=" + id + ", internalCount=" + internalCount + "}";
    }
}
