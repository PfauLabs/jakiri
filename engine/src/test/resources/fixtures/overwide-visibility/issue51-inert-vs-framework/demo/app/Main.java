package demo.app;

import demo.store.ExposedFacade;
import demo.store.StoreDriver;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        System.out.println(new StoreDriver().drive() + new ExposedFacade().compute());
    }
}
