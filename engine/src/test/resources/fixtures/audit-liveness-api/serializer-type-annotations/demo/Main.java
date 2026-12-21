package demo;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        AnnotatedDto dto = null;
        SubAnnotatedDto sub = null;
        System.out.println(String.valueOf(dto) + sub);
    }
}
