package com.impactest.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class AnalysisRequest {

    @NotNull(message = "Repository ID is required")
    private Long repoId;

    @NotBlank(message = "Base branch is required")
    private String base;

    @NotBlank(message = "Target branch is required")
    private String target;
}