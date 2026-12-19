package demo;

class EagerCache implements Loadable {
    @Override
    public void load() {
        System.out.println("eager");
    }
}
