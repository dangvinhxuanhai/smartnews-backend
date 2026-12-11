package com.example.smartnews.dto.ai;

import com.example.smartnews.enums.AiArticleDataLevel;

import java.time.LocalDateTime;

public record AiArticlePayload(
        Integer externalArticleId,
        Integer sourceId,
        String sourceName,
        String title,
        String summary,
        String content,
        LocalDateTime publishedAt,
        String originalUrl,
        AiArticleDataLevel dataLevel,
        boolean contentTruncated
) {
}
