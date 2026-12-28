package com.impactest.engine.model;

public record SelectedTest(
    String testClass,
    Priority priority,
    int dependencyDistance,
    String reason
) {
    public enum Priority {
        HIGH,
        MEDIUM,
        LOW
    }
}
