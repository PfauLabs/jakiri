package demo.salt;

import java.util.List;

public class App {
    public static void main(String[] args) {
        var lb = new LoadBalancerInstallation(List.of(
                new LoadBalancerInstallation.Listener("l1", new LoadBalancerInstallation.Pool("p1", "http"))));
        System.out.println(lb.getListeners().get(0).getName());
    }
}
