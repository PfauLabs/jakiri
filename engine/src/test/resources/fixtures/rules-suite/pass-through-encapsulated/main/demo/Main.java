package demo;

public final class Main {
    public static void main(String[] args) {
        var tally = new Tally();
        for (var arg : args) {
            tally.add(arg);
        }
        System.out.println(tally.isEmpty());
    }
}
