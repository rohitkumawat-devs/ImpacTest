package com.impactest.backend.dto;

import com.impactest.backend.entity.AnalysisStatus;
import lombok.Builder;
import lombok.Getter;

import java.time.LocalDateTime;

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
}