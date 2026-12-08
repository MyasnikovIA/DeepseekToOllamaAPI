package ru.miacomsoft.api.model;

import java.io.File;

public class Attachment {
    private final File file;
    private final boolean isImage;
    private String serverId; // Заполняется после успешной загрузки на сервер
    private boolean uploading;
    private String error;

    public Attachment(File file, boolean isImage) {
        this.file = file;
        this.isImage = isImage;
        this.uploading = false;
    }

    public File getFile() { return file; }
    public boolean isImage() { return isImage; }
    public String getServerId() { return serverId; }
    public void setServerId(String serverId) { this.serverId = serverId; }
    public boolean isUploading() { return uploading; }
    public void setUploading(boolean uploading) { this.uploading = uploading; }
    public String getError() { return error; }
    public void setError(String error) { this.error = error; }
}