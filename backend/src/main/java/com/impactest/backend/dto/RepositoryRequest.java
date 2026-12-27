package com.impactest.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class RepositoryRequest {

    @NotBlank(message = "Repository name is required")
    private String name;

    @NotBlank(message = "Repository URL is required")
    @Pattern(
            regexp = "^https://github\\.com/[^/]+/[^/]+/?$",
            message = "Enter a valid GitHub repository URL"
    )
    private String url;

    private String defaultBranch = "main";
}