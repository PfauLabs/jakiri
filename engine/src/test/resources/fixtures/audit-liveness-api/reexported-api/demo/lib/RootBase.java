package demo.lib;

class RootBase {
    public String transitiveApi() {
        return "ok";
    }
}

class MidBase extends RootBase {}
