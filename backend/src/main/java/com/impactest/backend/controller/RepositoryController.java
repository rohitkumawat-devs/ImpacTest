
package com.impactest.backend.controller;

import com.impactest.backend.dto.RepositoryRequest;
import com.impactest.backend.dto.RepositoryResponse;
import com.impactest.backend.service.RepositoryService;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/repositories")
public class RepositoryController {

    private final RepositoryService repositoryService;

    public RepositoryController(RepositoryService repositoryService) {
        this.repositoryService = repositoryService;
    }

    @PostMapping
    public ResponseEntity<RepositoryResponse> addRepository(
            @Valid @RequestBody RepositoryRequest request,
            Authentication authentication) {

        RepositoryResponse response =
                repositoryService.addRepository(
                        request, authentication.getName());

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(response);
    }

    @GetMapping
    public ResponseEntity<List<RepositoryResponse>> getRepositories(
            Authentication authentication) {

        return ResponseEntity.ok(
                repositoryService.getRepositories(
                        authentication.getName()));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, String>> deleteRepository(
            @PathVariable Long id,
            Authentication authentication) {

        repositoryService.deleteRepository(
                id, authentication.getName());

        return ResponseEntity.ok(
                Map.of("message", "Repository deleted successfully"));
    }
}
