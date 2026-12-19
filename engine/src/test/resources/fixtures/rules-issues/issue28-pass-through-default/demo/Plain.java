package demo;

public interface Plain {
    default void run() {
        exec();
    }

    void exec();
}
