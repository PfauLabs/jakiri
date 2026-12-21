package demo.lib;

interface InternalContract {
    int MAGIC = 42;

    String execute();

    static String staticUtil() {
        return "nope";
    }
}
