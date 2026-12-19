package demo;

import javax.annotation.Nullable;
import lombok.experimental.UtilityClass;

@UtilityClass
public class Texts {
    @Nullable
    public String label() {
        return "x";
    }

    public int unusedHelper() {
        return 1;
    }
}
