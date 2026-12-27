package com.impactest.backend.controller;

import com.impactest.backend.dto.AnalysisRequest;
import com.impactest.backend.dto.AnalysisResponse;
import com.impactest.backend.service.AnalysisService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/analyses")
@RequiredArgsConstructor
public class AnalysisController {

    private final AnalysisService analysisService;

    // Create a new analysis
    @PostMapping
    public ResponseEntity<AnalysisResponse> createAnalysis(
            @Valid @RequestBody AnalysisRequest request,
            Authentication authentication) {

        AnalysisResponse response =
                analysisService.createAnalysis(request, authentication);

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    // Get all analyses of logged-in user
    @GetMapping
    public ResponseEntity<List<AnalysisResponse>> getAllAnalyses(
            Authentication authentication) {

        return ResponseEntity.ok(
                analysisService.getAllAnalyses(authentication));
    }

    // Get a particular analysis
    @GetMapping("/{id}")
    public ResponseEntity<AnalysisResponse> getAnalysisById(
            @PathVariable Long id,
            Authentication authentication) {

        return ResponseEntity.ok(
                analysisService.getAnalysisById(id, authentication));
    }
}