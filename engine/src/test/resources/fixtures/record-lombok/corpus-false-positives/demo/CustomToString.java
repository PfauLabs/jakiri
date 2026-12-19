package demo;

public class CustomToString {
    private final String pluginLocation;

    public CustomToString(String pluginLocation) {
        if (pluginLocation == null) {
            throw new IllegalArgumentException();
        }
        this.pluginLocation = pluginLocation;
    }

    @Override
    public String toString() {
        return "CustomToString[location=" + pluginLocation + "] ";
    }
}
