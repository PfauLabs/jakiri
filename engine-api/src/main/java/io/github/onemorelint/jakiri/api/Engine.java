package io.github.onemorelint.jakiri.api;

/**
 * Isolated entry point loaded by the Gradle plugin worker from jakiri's distribution classpath.
 * Only types in {@code io.github.onemorelint.jakiri.api} and the JDK cross the classloader boundary.
 */
public interface Engine {
    Outcome run(Request request);
}
