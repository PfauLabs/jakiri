package demo.shapes;

public final class Shapes {
    private Shapes() {}

    public static int total() {
        Shape square = new Square(2);
        return square.area() + new Line().area()
                + Unit.valueOf("METER").factor() + Color.valueOf("RED").ordinal();
    }
}
