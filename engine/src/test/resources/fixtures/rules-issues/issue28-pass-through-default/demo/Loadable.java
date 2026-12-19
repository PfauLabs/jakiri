package demo;

public interface Loadable {
    default void start() {
        load();
    }

    void load();
}
