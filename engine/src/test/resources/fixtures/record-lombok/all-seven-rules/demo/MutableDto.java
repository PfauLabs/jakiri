package demo;

public class MutableDto {
    private String name;
    private int age;

    public String getName() {
        return name;
    }

    public MutableDto setName(String name) {
        this.name = name;
        return this;
    }

    public int getAge() {
        return age;
    }

    public MutableDto setAge(int age) {
        this.age = age;
        return this;
    }
}
