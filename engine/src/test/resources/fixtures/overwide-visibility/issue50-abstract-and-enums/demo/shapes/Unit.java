package demo.shapes;

public enum Unit {
    METER {
        @Override
        public int factor() {
            return 100;
        }
    },
    CENTIMETER {
        @Override
        public int factor() {
            return 1;
        }
    };

    public abstract int factor();
}
