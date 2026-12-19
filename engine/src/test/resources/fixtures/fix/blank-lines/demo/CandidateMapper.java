package demo;

public class CandidateMapper {

    public static String live() {
        return "ok";
    }

    static class Nested {
        static void deadOne() {}
        static void deadTwo() {}
        static String keep() { return "k"; }
    }
}
