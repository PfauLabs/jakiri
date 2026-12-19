package demo;

class LazyCache implements Loadable {
    @Override
    public void start() {
        System.out.println("lazy");
    }

    @Override
    public void load() {
        System.out.println("load");
    }
}
