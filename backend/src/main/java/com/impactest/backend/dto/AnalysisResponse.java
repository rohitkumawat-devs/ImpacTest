package com.impactest.backend.dto;

import com.impactest.backend.engine.EngineAnalysisResponse;
import com.impactest.backend.entity.AnalysisStatus;
import lombok.Builder;
import lombok.Getter;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Getter
@Builder
public class AnalysisResponse {

    private Long id;

    private Long repoId;

    private String repoName;

    private String base;

    private String target;

    private AnalysisStatus status;

    private LocalDateTime createdAt;

    private LocalDateTime startedAt;

    private LocalDateTime completedAt;

    private String errorMessage;

    private EngineAnalysisResponse.Summary summary;

    private List<String> warnings;

    private List<EngineAnalysisResponse.ChangedFile> changedFiles;

    private Map<String, Integer> impactedClasses;

    private List<EngineAnalysisResponse.SelectedTest> selectedTests;

    private List<EngineAnalysisResponse.TestExecutionResult> executionResults;

    private List<EngineAnalysisResponse.DependencyEdge> dependencyEdges;
}