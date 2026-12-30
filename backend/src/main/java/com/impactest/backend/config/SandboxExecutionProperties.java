package com.impactest.backend.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "impactest.sandbox")
@Getter
@Setter
public class SandboxExecutionProperties {

    /** Must be true together with impactest.analysis.execute-tests to execute tests in Docker. */
    private boolean enabled = false;

    private String dockerExecutable = "docker";
    private String image = "impactest-sandbox:3.9.16-jdk25";
    private String cpus = "1.0";
    private String memory = "1024m";
    private String memorySwap = "1024m";
    private int pidsLimit = 256;
    private String user = "1000:1000";
    private String tmpfsSize = "256m";
    private String ulimitNofile = "1024:1024";

    /**
     * Absolute path to a pre-warmed offline Maven repository cache mounted read-only into
     * the container. Intentionally blank by default so host ~/.m2 is never mounted automatically.
     */
    private String mavenCachePath = "";

    private int timeoutSeconds = 300;
    private long maxReportBytes = 2L * 1024 * 1024;
    private long maxTotalReportBytes = 16L * 1024 * 1024;
    private int maxOutputHeadBytes = 16 * 1024;
    private int maxOutputTailBytes = 48 * 1024;
}
