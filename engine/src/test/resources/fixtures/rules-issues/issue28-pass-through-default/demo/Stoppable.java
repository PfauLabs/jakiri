package demo;

public interface Stoppable {
    default void stop() {
        unload();
    }

    void unload();
}
