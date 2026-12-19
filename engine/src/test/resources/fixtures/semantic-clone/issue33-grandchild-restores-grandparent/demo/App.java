package demo;

public class App {
    public static void main(String[] args) {
        Quota q1 = new Quota();
        Quota q2 = new StrictQuota();
        Quota q3 = new RelaxedQuota();
        System.out.println(q1.adjust(10, 5) + q2.adjust(10, 5) + q3.adjust(10, 5));
    }
}
