package demo;
class A {
    // jakiri-ignore[unwired-code, pass-through]: reflective plugin hook
    @Deprecated(
        since = "1.0"
    )
    @SuppressWarnings("rawtypes")
    void hook() {}
}
