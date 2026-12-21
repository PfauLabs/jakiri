package demo.plain;

import demo.model.PlainDto;

public final class PlainApp {
    private PlainApp() {}

    public static void main(String[] args) {
        System.out.println(new PlainDto("ok").value());
    }
}
