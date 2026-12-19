package demo.infra;

import demo.domain.Shipper;

public final class InfraApp {
    static final class HttpLink {
        boolean isUp() {
            return true;
        }

        void post(String body) {
            System.out.println(body);
        }
    }

    public static void main(String[] args) {
        var link = new HttpLink();
        new Shipper(link::isUp, link::post).ship("ping");
    }
}
