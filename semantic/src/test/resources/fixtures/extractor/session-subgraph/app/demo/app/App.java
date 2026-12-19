package demo.app;

import demo.core.Core;
import demo.svc.Svc;

public class App {
    public static void main(String[] args) {
        new Svc().call(new Core());
    }
}
