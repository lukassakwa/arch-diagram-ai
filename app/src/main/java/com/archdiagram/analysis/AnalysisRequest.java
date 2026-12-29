package com.archdiagram.analysis;

import java.nio.file.Path;

public record AnalysisRequest(String repoUrl, String commitSha, Path outDir, boolean useCache) {
}
