package demo;

import org.springframework.beans.factory.annotation.Value;

public class App {
    @Value("${app.dead}")
    private String deadKnob;

    @Value("${app.live}")
    private String liveKnob;

    public static void main(String[] args) {
        System.out.println(new App().liveKnob);
    }
}
