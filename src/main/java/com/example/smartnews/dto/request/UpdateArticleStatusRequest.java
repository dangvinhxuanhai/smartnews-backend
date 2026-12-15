package com.example.smartnews.dto.request;

import com.example.smartnews.enums.ArticleStatus;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class UpdateArticleStatusRequest {

    @NotNull(message = "Article status is required")
    private ArticleStatus status;
}