package demo;

import lombok.experimental.UtilityClass;

@UtilityClass
public class LombokUtil {
    public static final int ONE = 1;

    public static int add(int a) {
        return a + ONE;
    }
}
