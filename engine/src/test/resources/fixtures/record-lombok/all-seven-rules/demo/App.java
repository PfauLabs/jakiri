package demo;

public class App {
    public static void main(String[] args) {
        System.out.println(HandUtil.hi() + LombokUtil.add(1));
        new OrderService("p").run();
        CleanLombokBean.builder().a("x").b(2).build().trace();
        System.out.println(new CleanFluentGetter(3).count());
        var dto = new MutableDto().setName("a").setAge(1);
        System.out.println(dto.getName() + dto.getAge());
        var pc = new PartialCarrier("1", 2);
        System.out.println(pc.getId() + pc.toString());
        System.out.println(HttpRequest.builder().url("u").timeout(5).build().describe());
        var c = new Coord(1, 2);
        System.out.println(c.x() + c.y());
    }
}
