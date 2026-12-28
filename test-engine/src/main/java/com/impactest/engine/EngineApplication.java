package com.impactest.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.impactest.engine.model.AnalysisRequest;
import com.impactest.engine.model.AnalysisResponse;
import com.impactest.engine.service.ImpactAnalysisOrchestrator;

import java.io.File;

public class EngineApplication {

    public static void main(String[] args) {
        String inputPath = null;
        String outputPath = null;

        for (int i = 0; i < args.length; i++) {
            if ("--input".equals(args[i]) && i + 1 < args.length) {
                inputPath = args[++i];
            } else if ("--output".equals(args[i]) && i + 1 < args.length) {
                outputPath = args[++i];
            }
        }

        if (inputPath == null || outputPath == null) {
            System.err.println("Usage: java -jar test-engine.jar --input <request.json> --output <response.json>");
            System.exit(1);
        }

        try {
            ObjectMapper mapper = new ObjectMapper();
            mapper.enable(SerializationFeature.INDENT_OUTPUT);

            File inputFile = new File(inputPath);
            File outputFile = new File(outputPath);

            // 1. Read JSON request
            AnalysisRequest request = mapper.readValue(inputFile, AnalysisRequest.class);

            // 2. Run full impact analysis pipeline
            ImpactAnalysisOrchestrator orchestrator = new ImpactAnalysisOrchestrator();
            AnalysisResponse response = orchestrator.runAnalysis(request);

            // 3. Ensure parent directory exists and write JSON response
            if (outputFile.getParentFile() != null) {
                outputFile.getParentFile().mkdirs();
            }
            mapper.writeValue(outputFile, response);

            System.out.println("ImpacTest analysis complete. Status: " + response.status());
            System.out.println("Output written to: " + outputFile.getAbsolutePath());

        } catch (Exception e) {
            System.err.println("Fatal error running ImpacTest engine: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }
}
