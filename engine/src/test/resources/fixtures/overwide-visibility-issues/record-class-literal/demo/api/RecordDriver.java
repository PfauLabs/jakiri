package demo.api;

public final class RecordDriver {
    public String run() {
        Class<?> reflected = ReflectRecord.class;
        PlainRecord plain = new PlainRecord("ok");
        return reflected.getName() + ":" + plain.name();
    }
}
