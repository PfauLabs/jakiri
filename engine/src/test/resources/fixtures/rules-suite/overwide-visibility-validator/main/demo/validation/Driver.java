package demo.validation;

@CustomHook(handler = ReflectiveHandler.class)
public class Driver {
    public static void main(String[] args) {
        System.out.println(new RegularHelper().work() + new NotBlankIfNotNullValidator().isValid("a"));
    }
}
