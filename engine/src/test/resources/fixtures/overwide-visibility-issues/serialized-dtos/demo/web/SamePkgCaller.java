package demo.web;

import java.util.List;

public final class SamePkgCaller {
    private SamePkgCaller() {}

    public static String exercise() {
        var avail = new EndpointAvailability();
        avail.setStatus("ready");
        avail.setFiles(List.of(new FileInfo("a.txt", 10L)));
        var payload = new CreatePayload();
        payload.setName("n");
        var detail = new PayloadDetail();
        detail.setCode("c");
        payload.setDetail(detail);
        var tagged = new TaggedChild();
        tagged.setBaseId("b");
        tagged.setTag("t");
        var plain = new PlainInternalModel();
        plain.setLabel("l");
        return avail.getStatus()
                + avail.isReady()
                + avail.getFiles().size()
                + avail.debugHelper()
                + payload.getName()
                + payload.getDetail().getCode()
                + tagged.getTag()
                + tagged.extraHelper()
                + plain.getLabel();
    }
}
