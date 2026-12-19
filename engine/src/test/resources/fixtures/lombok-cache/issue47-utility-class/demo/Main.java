package demo;

public class Main {
    private static final int MAX = 10;

    public static void main(String[] args) {
        System.out.println(Texts.suffixes("abc", 1000));
        System.out.println(Texts.suffixes("abcd", MAX + 1));
        System.out.println(Texts.label());
    }
}
