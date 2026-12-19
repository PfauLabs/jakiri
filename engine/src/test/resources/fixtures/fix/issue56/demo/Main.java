package demo;

import demo.strategy.Resolver;
import demo.strategy.Strategy;

public class Main {
    public static void main(String[] args) {
        System.out.println(new Strategy(new Resolver()).name());
    }
}
