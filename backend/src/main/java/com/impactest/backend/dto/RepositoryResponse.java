package com.impactest.backend.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class RepositoryResponse {

    private Long id;
    private String name;
    private String url;
    private String defaultBranch;
}