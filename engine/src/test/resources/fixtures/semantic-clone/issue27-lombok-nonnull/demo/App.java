package demo;

public class App {
    public static void main(String[] args) {
        Settings s = new NoSettings();
        System.out.println(s.setTheme("u", "dark") || s.setLanguage("u", "en"));
        System.out.println(NoSettings.fmtA("u", "v") + NoSettings.fmtB("u", "v"));
    }
}
