package demo;

public class App {
    public static void main(String[] args) {
        Settings s = new DefaultSettings();
        System.out.println(s.normalizeTheme("A", "B") + s.normalizeLanguage("A", "B"));
    }
}
