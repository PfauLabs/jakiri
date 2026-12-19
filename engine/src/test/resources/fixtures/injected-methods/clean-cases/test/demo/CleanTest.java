package demo;

class CleanTest {
    void testOnly() {
        var box = new Clean.Box();
        System.out.println(new Clean.TestOnlyTarget(box::ready, box::send));
    }
}
