package sample;

public class Main {
    public static void main(String[] args) {
        var p = new Point(1, 2);
        System.out.println(p.getX() + p.getY());
    }

    public static class Point {
        private final int x;
        private final int y;

        public Point(int x, int y) {
            this.x = x;
            this.y = y;
        }

        public int getX() {
            return x;
        }

        public int getY() {
            return y;
        }
    }
}
