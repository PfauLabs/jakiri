package demo;

interface Config {
    Config NONE = new Config() {
        @Override
        public String a() {
            return "";
        }

        @Override
        public int b() {
            return 0;
        }
    };

    String a();

    int b();
}

class FileConfig implements Config {
    @Override
    public String a() {
        return "f";
    }

    @Override
    public int b() {
        return 1;
    }
}

public class App {
    public static void main(String[] args) {
        Config c = args.length == 0 ? Config.NONE : new FileConfig();
        System.out.println(c.a() + c.b());
    }
}
