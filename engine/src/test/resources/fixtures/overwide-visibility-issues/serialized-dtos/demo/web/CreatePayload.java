package demo.web;

public final class CreatePayload {
    private String name = "";
    private PayloadDetail detail = new PayloadDetail();

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public PayloadDetail getDetail() {
        return detail;
    }

    public void setDetail(PayloadDetail detail) {
        this.detail = detail;
    }
}
