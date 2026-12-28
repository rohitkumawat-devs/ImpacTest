package com.impactest.engine.model;

public record ChangedFile(
    String filePath,
    ChangeType changeType,
    String oldFilePath
) {
    public ChangedFile(String filePath, ChangeType changeType) {
        this(filePath, changeType, null);
    }

    public enum ChangeType {
        ADDED,
        MODIFIED,
        DELETED,
        RENAMED
    }
}
