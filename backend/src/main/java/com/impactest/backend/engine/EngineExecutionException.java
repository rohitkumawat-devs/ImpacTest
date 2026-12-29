package com.impactest.backend.engine;

/**
 * Thrown when invoking {@code test-engine.jar} fails or returns a non-success response.
 */
public class EngineExecutionException extends RuntimeException {

    private final Integer exitCode;
    private final String engineStatus;
    private final String processOutput;

    public EngineExecutionException(String message) {
        this(message, null, null, null, null);
    }

    public EngineExecutionException(String message, Throwable cause) {
        this(message, null, null, null, cause);
    }

    public EngineExecutionException(
            String message,
            Integer exitCode,
            String engineStatus,
            String processOutput) {
        this(message, exitCode, engineStatus, processOutput, null);
    }

    public EngineExecutionException(
            String message,
            Integer exitCode,
            String engineStatus,
            String processOutput,
            Throwable cause) {
        super(message, cause);
        this.exitCode = exitCode;
        this.engineStatus = engineStatus;
        this.processOutput = processOutput;
    }

    public Integer getExitCode() {
        return exitCode;
    }

    public String getEngineStatus() {
        return engineStatus;
    }

    public String getProcessOutput() {
        return processOutput;
    }
}
