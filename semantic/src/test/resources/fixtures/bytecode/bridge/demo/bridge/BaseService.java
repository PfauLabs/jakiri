package demo.bridge;

public abstract class BaseService {
    public int count;

    public static class Nested {
        public void work(int[] nums, String[][] grid) {}
    }

    public abstract void start();
}
