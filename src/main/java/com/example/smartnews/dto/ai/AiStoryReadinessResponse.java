package com.example.smartnews.dto.ai;

import java.util.List;

public record AiStoryReadinessResponse(
        Integer storyId,
        int reviewedArticleCount,
        long distinctSourceCount,
        long sourcesWithSubstantialContent,
        boolean clusteringReady,
        boolean comparisonDataAvailable,
        List<String> warnings
) {
}