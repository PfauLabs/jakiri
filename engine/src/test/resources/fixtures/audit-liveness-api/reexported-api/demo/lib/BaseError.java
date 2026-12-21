package demo.lib;

class BaseError {
    BaseError() {}

    public BaseError(String unused) {}

    public String message() {
        return "err";
    }

    public static String lineCol(int line, int col) {
        return line + ":" + col;
    }

    protected String format() {
        return "fmt";
    }

    void packageHelper() {}
}
