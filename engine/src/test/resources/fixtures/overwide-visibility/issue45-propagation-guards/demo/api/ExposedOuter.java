package demo.api;

public final class ExposedOuter {
    private ExposedOuter() {}

    public record ExposedInner(int x) {}

    public record SiblingInternal(int x) {}
}
