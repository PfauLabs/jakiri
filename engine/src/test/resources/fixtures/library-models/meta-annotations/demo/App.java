package demo;

import feign.QueryMap;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
@QueryMap
@interface CompanyQuery {}

class FilterDto {
    private String status;

    FilterDto(String status) {
        this.status = status;
    }
}

public class App {
    public static void main(String[] args) {
        fetch(new FilterDto("OPEN"));
    }

    static void fetch(@CompanyQuery FilterDto dto) {
        System.out.println(dto.getClass().getName());
    }
}
