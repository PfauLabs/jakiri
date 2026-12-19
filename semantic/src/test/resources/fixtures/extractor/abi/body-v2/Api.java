package demo;

public class Api {
    public static final int VERSION = 1;

    public String compute(int n) {
        int localA = n * 3 + 7;
        String brandNewLiteral = "completely_different_constant_pool_entry";
        String anotherLiteral = "second_string_shifting_cp_indices";
        return localA > 10 ? brandNewLiteral : anotherLiteral;
    }
}
