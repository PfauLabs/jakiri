package demo;

class Greeter {
    private final Formatter formatter = new Formatter();

    @Action("hello")
    public String hello(String name) {
        return formatter.format("Hello " + name);
    }

    @Action("bye")
    public String bye(String name) {
        return formatter.format("Bye " + name);
    }

    String deadHelper() {
        return "unused";
    }
}
