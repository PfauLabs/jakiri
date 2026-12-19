package demo.server;

public class Fights {
    public static String key(String region, int id) {
        var norm = region.trim().toLowerCase();
        var padded = id < 10 ? "0" + id : String.valueOf(id);
        var prefix = norm.isEmpty() ? "na" : norm;
        return prefix + ":" + padded;
    }

    public static void main(String[] args) {
        System.out.println(key("us", 3));
    }
}
