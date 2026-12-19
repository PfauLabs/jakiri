package demo.shapes;

public enum CrossUnit {
    ONE {
        @Override
        public int v() {
            return 1;
        }
    };

    public abstract int v();
}
