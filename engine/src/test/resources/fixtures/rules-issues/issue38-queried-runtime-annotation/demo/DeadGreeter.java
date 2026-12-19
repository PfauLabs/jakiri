package demo;

class DeadGreeter {
    @Action("ghost")
    public String ghost(String name) {
        return name;
    }
}
