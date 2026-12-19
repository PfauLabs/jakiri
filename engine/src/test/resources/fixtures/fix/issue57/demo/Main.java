package demo;

public class Main {
    public static void main(String[] args) {
        System.out.println(new Planner(new Repo(), new UnusedRepo()).run());
    }
}
