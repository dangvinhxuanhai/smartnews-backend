package com.example.smartnews.service.impl;

import com.example.smartnews.dto.request.ExternalArticleSearchRequest;
import com.example.smartnews.dto.request.ImportExternalArticleRequest;
import com.example.smartnews.dto.request.ReviewExternalArticleRequest;
import com.example.smartnews.dto.response.ExternalArticleDetailResponse;
import com.example.smartnews.dto.response.ExternalArticleResponse;
import com.example.smartnews.entity.*;
import com.example.smartnews.enums.ExternalArticleReviewStatus;
import com.example.smartnews.enums.StoryStatus;
import com.example.smartnews.exception.ResourceNotFoundException;
import com.example.smartnews.repository.*;
import com.example.smartnews.service.ExternalArticleService;
import com.example.smartnews.service.importer.SafeNewsPageFetcher;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.example.smartnews.entity.ExternalSource;
import com.example.smartnews.exception.BadRequestException;
import com.example.smartnews.repository.ExternalSourceRepository;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

import static com.example.smartnews.specification.ExternalArticleSpecification.*;

@Service
@RequiredArgsConstructor
public class ExternalArticleServiceImpl
        implements ExternalArticleService {

    private final ExternalSourceRepository sourceRepo;

    private final ExternalArticleRepository articleRepo;

    private final CategoryRepository categoryRepo;

    private final SystemAccountRepository accountRepo;

    private final StoryRepository storyRepo;

    private final SafeNewsPageFetcher safeNewsPageFetcher;

    @Override
    @Transactional(readOnly = true)
    public Page<ExternalArticleResponse> search(
            ExternalArticleSearchRequest request
    ) {

        Specification<ExternalArticle> spec =
                Specification
                        .where(hasKeyword(request.getKeyword()))
                        .and(hasSource(request.getSourceId()))
                        .and(hasCategory(request.getCategoryId()))
                        .and(hasOriginalCategory(request.getOriginalCategory()))
                        .and(publishedAfter(request.getFromDate()))
                        .and(publishedBefore(request.getToDate()))
                        .and(hasReviewStatus(request.getReviewStatus()));

        Pageable pageable = PageRequest.of(
                request.getPage(),
                request.getSize(),
                buildSort(request.getSortBy())
        );
        return articleRepo
                .findAll(spec, pageable)
                .map(this::mapToResponse);
    }


    @Override
    @Transactional(readOnly = true)
    public ExternalArticleDetailResponse getById(
            Integer id
    ) {
        ExternalArticle article = articleRepo.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("External article not found"));

        return mapToDetailResponse(article);
    }


    private Sort buildSort(String sortBy) {

        if (sortBy == null || sortBy.isBlank()) {
            return Sort.by("publishedAt").descending();
        }

        return switch (sortBy) {
            case "oldest" -> Sort.by("publishedAt").ascending();
            case "title" -> Sort.by("title").ascending();
            case "recentlyImported" -> Sort.by("importedAt").descending();
            default -> Sort.by("publishedAt").descending();
        };
    }

    @Override
    @Transactional
    public ExternalArticleDetailResponse review(
            Integer id,
            ReviewExternalArticleRequest request
    ) {

        ExternalArticle article = articleRepo.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("External article not found"));

        if (request.getReviewStatus() != ExternalArticleReviewStatus.Reviewed) {

            boolean usedByPublishedStory =
                    storyRepo.existsByExternalArticles_ExternalArticleIdAndStatus(
                            id,
                            StoryStatus.Published
                    );

            if (usedByPublishedStory) {
                throw new BadRequestException("Cannot unreview an article used by a published story");
            }
        }

        String currentEmail = SecurityContextHolder
                                    .getContext()
                                    .getAuthentication()
                                    .getName();

        SystemAccount reviewer = accountRepo.findByEmail(currentEmail)
                .orElseThrow(() -> new ResourceNotFoundException("Current user not found"));


        if (request.getCategoryId() != null) {
            Category category = categoryRepo.findById(request.getCategoryId())
                    .orElseThrow(() -> new ResourceNotFoundException("Category not found"));
            article.setCategory(category);
        }


        article.setReviewStatus(request.getReviewStatus());
        article.setEditorNote(request.getEditorNote());
        article.setReviewedBy(reviewer);
        article.setReviewedAt(LocalDateTime.now());

        return mapToDetailResponse(article);
    }


    private ExternalArticleResponse mapToResponse(
            ExternalArticle article
    ) {
        Integer categoryId = null;
        String categoryName = null;
        if (article.getCategory() != null) {
            categoryId = article.getCategory().getCategoryId();
            categoryName = article.getCategory().getCategoryName();
        }

        return ExternalArticleResponse.builder()
                .externalArticleId(article.getExternalArticleId())
                .title(article.getTitle())
                .url(article.getUrl())
                .imageUrl(article.getImageUrl())
                .author(article.getAuthor())
                .publishedAt(article.getPublishedAt())
                .originalCategory(article.getOriginalCategory())
                .categoryId(categoryId)
                .categoryName(categoryName)
                .sourceId(article.getSource().getSourceId())
                .sourceCode(article.getSource().getCode())
                .sourceName(article.getSource().getName())
                .reviewStatus(article.getReviewStatus())
                .build();
    }


    private ExternalArticleDetailResponse mapToDetailResponse(
            ExternalArticle article
    ) {

        Integer categoryId = null;
        String categoryName = null;
        Integer reviewedById = null;
        String reviewedByName = null;

        if (article.getCategory() != null) {
            categoryId = article.getCategory().getCategoryId();
            categoryName = article.getCategory().getCategoryName();
        }
        if (article.getReviewedBy() != null) {
            reviewedById = article.getReviewedBy().getAccountId();
            reviewedByName = article.getReviewedBy().getName();
        }

        return ExternalArticleDetailResponse.builder()
                .externalArticleId(article.getExternalArticleId())
                .sourceArticleKey(article.getSourceArticleKey())
                .title(article.getTitle())
                .summary(article.getSummary())
                .content(article.getContent())
                .url(article.getUrl())
                .imageUrl(article.getImageUrl())
                .author(article.getAuthor())
                .publishedAt(article.getPublishedAt())
                .importedAt(article.getImportedAt())
                .originalCategory(article.getOriginalCategory())
                .categoryId(categoryId)
                .categoryName(categoryName)
                .sourceId(article.getSource().getSourceId())
                .sourceCode(article.getSource().getCode())
                .sourceName(article.getSource().getName())
                .reviewStatus(article.getReviewStatus())
                .reviewedById(reviewedById)
                .reviewedByName(reviewedByName)
                .reviewedAt(article.getReviewedAt())
                .editorNote(article.getEditorNote())
                .build();
    }

    @Override
    @Transactional
    public ExternalArticleDetailResponse importFromUrl(
            ImportExternalArticleRequest request
    ) {
        SafeNewsPageFetcher.FetchedPage fetchedPage =
                safeNewsPageFetcher.fetch(request.getUrl(),sourceRepo.findByIsActiveTrue());

        if (articleRepo.existsByUrl(fetchedPage.canonicalUrl())) {
            throw new BadRequestException("Article already imported");
        }

        ExternalArticle article = new ExternalArticle();

        article.setSource(fetchedPage.source());
        article.setTitle(extractTitle(fetchedPage.document()));
        article.setSummary(
                extractMeta(fetchedPage.document(), "meta[property=og:description]", "content"));
        article.setImageUrl(extractImageUrl(fetchedPage.document()));
        article.setAuthor(extractAuthor(fetchedPage.document()));
        article.setOriginalCategory(extractCategory(fetchedPage.document()));
        article.setPublishedAt(extractPublishedAt(fetchedPage.document()));
        article.setUrl(fetchedPage.canonicalUrl());
        article.setContent(null);
        article.setImportedAt(LocalDateTime.now());
        article.setReviewStatus(ExternalArticleReviewStatus.Pending);

        ExternalArticle saved = articleRepo.save(article);

        return mapToDetailResponse(saved);
    }

    private String extractImageUrl(Document document) {
        String image = extractMeta(
                document,
                "meta[property=og:image]",
                "content"
        );

        if (image == null) {
            return null;
        }

        try {
            URI uri = new URI(image);

            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || image.length() > 700) {
                return null;
            }

            return image;

        } catch (URISyntaxException e) {
            return null;
        }
    }



    private String extractTitle(Document document) {

        String title =
                extractMeta(document, "meta[property=og:title]", "content");

        if (title == null || title.isBlank()) {
            title = document.title();
        }

        if (title == null || title.isBlank()) {
            throw new BadRequestException("Article title could not be detected");
        }

        if (title.length() > 500) {
            title = title.substring(0, 500);
        }
        return title.trim();
    }
    private String extractMeta(Document document, String selector, String attribute) {
        Element element = document.selectFirst(selector);

        if (element == null) {
            return null;
        }
        String value = element.attr(attribute);

        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
    private String extractAuthor(Document document) {
        String author = extractMeta(document, "meta[name=author]", "content");

        if (author == null) {
            author = extractMeta(document, "meta[property=article:author]", "content");
        }

        if (author != null && author.length() > 255) {
            author = author.substring(0, 255);
        }
        return author;
    }
    private String extractCategory(Document document) {
        String category = extractMeta(document, "meta[property=article:section]", "content");

        if (category == null) {
            category = extractMeta(document, "meta[name=section]", "content");
        }

        if (category != null && category.length() > 100) {
            category = category.substring(0, 100);
        }
        return category;
    }
    private LocalDateTime extractPublishedAt(Document document) {
        String value =
                extractMeta(document, "meta[property=article:published_time]", "content");
        if (value == null) {
            value = extractMeta(document, "meta[name=pubdate]", "content");
        }
        if (value == null) {
            return null;
        }
        try {
            return OffsetDateTime
                    .parse(value)
                    .toLocalDateTime();
        } catch (DateTimeParseException ignored) {}
        try {
            return LocalDateTime.parse(value);
        } catch (DateTimeParseException ignored) {}
        return null;
    }
}