package demo;

import java.util.List;

public final class Main {
    static final class Page {
        private final String title;

        Page(String title) {
            this.title = title;
        }

        String render() {
            return render("");
        }

        String render(String prefix) {
            return prefix + describe();
        }

        String describe() {
            return "Page " + render(); // bad
        }

        int depth(List<Page> children) {
            return children.isEmpty() ? 0 : 1 + depth(children.subList(1, children.size()));
        }

        void serve() {
            while (true) {
                System.out.println(title);
            }
        }
    }

    public static void main(String[] args) {
        var page = new Page("a");
        System.out.println(page.render() + page.depth(List.of()));
        page.serve();
    }
}
