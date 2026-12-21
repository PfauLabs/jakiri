package demo.app;

import demo.model.CrossUnitDto;

public final class JacksonApp {
    private JacksonApp() {}

    public static void main(String[] args) {
        System.out.println(new CrossUnitDto("ok").name());
    }
}
