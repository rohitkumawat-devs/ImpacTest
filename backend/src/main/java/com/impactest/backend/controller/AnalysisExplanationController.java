package com.impactest.backend.controller;

import com.impactest.backend.dto.AnalysisExplanationResponse;
import com.impactest.backend.service.AnalysisExplanationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/analyses")
@RequiredArgsConstructor
public class AnalysisExplanationController {

    private final AnalysisExplanationService explanationService;

    @PostMapping("/{id}/explanation")
    public ResponseEntity<AnalysisExplanationResponse> explainAnalysis(
            @PathVariable Long id,
            Authentication authentication) {

        AnalysisExplanationResponse response =
                explanationService.explainAnalysis(id, authentication);

        return ResponseEntity.ok(response);
    }
}
