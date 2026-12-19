package demo;

import ext.LibComposed;

class Payload {
    private String token;

    Payload(String token) {
        this.token = token;
    }
}

public class App {
    public static void main(String[] args) {
        call(new Payload("abc"));
    }

    static void call(@LibComposed Payload p) {
        System.out.println(p.getClass().getName());
    }
}
