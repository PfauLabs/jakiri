package demo.web;

import java.util.List;

public final class EndpointAvailability {
    private String status = "ok";
    private boolean ready = true;
    private List<FileInfo> files = List.of();

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public boolean isReady() {
        return ready;
    }

    public List<FileInfo> getFiles() {
        return files;
    }

    public void setFiles(List<FileInfo> files) {
        this.files = files;
    }

    public String debugHelper() {
        return status + ":" + ready;
    }
}
