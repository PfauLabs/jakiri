package demo;

import java.util.List;

record Todo(String title) {}

public class TodoService {
    List<Todo> getTodos() {
        return List.of();
    }

    public static void main(String[] args) {
        System.out.println(new TodoService().getTodos());
    }
}
