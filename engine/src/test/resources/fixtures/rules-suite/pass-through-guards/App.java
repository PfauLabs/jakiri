package demo;

import java.util.function.Function;

interface Base {
    String run(String s);
}

public class App implements Base {
    private final String text = "";

    @Override
    public String run(String s) {
        return helper(s);
    }

    public String exposed(String s) {
        return helper(s);
    }

    private String helper(String s) {
        return s.trim();
    }

    boolean isBlankAlias() {
        return text.isEmpty();
    }

    static String viaRef(String s) {
        return target(s);
    }

    static String target(String s) {
        return s + "!";
    }

    public static void main(String[] args) {
        var a = new App();
        a.run("x");
        a.exposed("y");
        a.isBlankAlias();
        Function<String, String> fn = App::viaRef;
        fn.apply("z");
    }
}
