package demo;

import other.CrossPkg;

public class App {
    public static void main(String[] args) {
        System.out.println(InternalHelper.compute(3) + CrossPkg.expose().value());
    }
}
