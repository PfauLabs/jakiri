package demo;

public class Guard {
    private int dead;

    void run(boolean cond) {
        if (cond)
            this.dead = 1;
        System.out.println("work");
    }

    public static void main(String[] args) {
        new Guard().run(args.length > 0);
    }
}
