package demo;

public class App {
    public static void main(String[] args) {}

    // jakiri-ignore[unwired-code]: called by plugin reflection
    void keptByComment() {}

    // called via JMX
    @SuppressWarnings("jakiri:unwired-code")
    void keptByAnnotation() {}

    // jakiri-ignore[unwired-code]
    void missingReasonNotSuppressed() {}

    // jakiri-ignore[unwired-code]: stale ignore on live method
    public static void unusedIgnoreTarget() {}

    static {
        unusedIgnoreTarget();
    }
}
