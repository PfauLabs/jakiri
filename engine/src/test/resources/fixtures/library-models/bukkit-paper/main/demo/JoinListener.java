package demo;

import org.bukkit.event.EventHandler;

final class JoinListener {
    @EventHandler
    public void onJoin() {
        greet();
    }

    private static void greet() {
        System.out.println("hi");
    }
}
