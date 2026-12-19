package demo;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import lombok.experimental.UtilityClass;

@UtilityClass
public class Texts {
    public List<String> suffixes(String text, @Nullable Integer limit) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < text.length(); i++) {
            if (limit != null && out.size() == limit) {
                break;
            }
            out.add(text.substring(i));
        }
        return out;
    }

    @Nullable
    public String label() {
        return "x";
    }

    public int unusedHelper() {
        return 1;
    }

    @SuppressWarnings("unused")
    public int explicitlySuppressedHelper() {
        return 2;
    }
}
