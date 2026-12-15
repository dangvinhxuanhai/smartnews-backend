package com.example.smartnews.service.impl;

import com.example.smartnews.dto.request.ArticleSearchRequest;
import com.example.smartnews.dto.request.CreateArticleRequest;
import com.example.smartnews.dto.request.UpdateArticleRequest;
import com.example.smartnews.dto.response.ArticleResponse;
import com.example.smartnews.entity.Category;
import com.example.smartnews.entity.NewsArticle;
import com.example.smartnews.entity.SystemAccount;
import com.example.smartnews.entity.Tag;
import com.example.smartnews.enums.ArticleStatus;
import com.example.smartnews.enums.StoryStatus;
import com.example.smartnews.enums.UserRole;
import com.example.smartnews.exception.BadRequestException;
import com.example.smartnews.exception.ForbiddenException;
import com.example.smartnews.exception.ResourceNotFoundException;
import com.example.smartnews.repository.*;
import com.example.smartnews.service.ArticleService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import  static  com.example.smartnews.specification.NewsArticleSpecification.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Service
public class ArticleServiceImpl implements ArticleService {
    @Autowired
    private NewsArticleRepository articleRepo;

    @Autowired
    private CategoryRepository categoryRepo;

    @Autowired
    private TagRepository tagRepo;

    @Autowired
    private StoryRepository storyRepo;

    @Autowired
    private SystemAccountRepository userRepo;
    @Override
    @Transactional
    public ArticleResponse create(CreateArticleRequest request) {
        Authentication authentication = SecurityContextHolder
                .getContext()
                .getAuthentication();

        String email = authentication.getName();
        SystemAccount author = userRepo.findByEmail(email).orElseThrow();

        Category category = categoryRepo.findById(request.getCategoryId())
                .orElseThrow(() -> new ResourceNotFoundException("Category not found"));
        List<Tag> tags = new ArrayList<>();
        if(request.getTagIds() != null && !request.getTagIds().isEmpty()) {
            tags = tagRepo.findAllById(request.getTagIds());
            if(tags.size() != request.getTagIds().size()){
                throw new ResourceNotFoundException("One or more tags do not exist");
            }
        }

        NewsArticle article = new NewsArticle();

        article.setTitle(request.getTitle());
        article.setContent(request.getContent());
        article.setStatus(ArticleStatus.Draft);
        article.setImageUrl(request.getImageUrl());
        article.setCategory(category);
        article.setAuthor(author);
        article.setTags(tags);
        article.setCreatedDate(LocalDateTime.now());
        article.setViewCount(0);

        NewsArticle savedArticle = articleRepo.save(article);

        return mapToResponse(savedArticle);
    }

    @Override
    public Page<ArticleResponse> getPublishedArticles(int page, int size)
    {

        Pageable pageable = PageRequest.of(page,size,Sort.by("createdDate").descending());

        Page<NewsArticle> articles = articleRepo.findByStatus(ArticleStatus.Published,pageable);

        return articles.map(this::mapToResponse);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<ArticleResponse> getPublishedArticles(ArticleSearchRequest request)
    {

        Specification<NewsArticle> spe = Specification
                .where(hasKeyword(request.getKeyword()))
                .and(hasCategory(request.getCategoryId()))
                .and(hasAuthor(request.getAuthorId()))
                .and(hasStatus(ArticleStatus.Published))
                .and(hasTag(request.getTagId()))
                .and(createdAfter(request.getFromDate()))
                .and(createdBefore(request.getToDate()));

        Sort sort = buildSort(request.getSortBy());
        Pageable pageable = PageRequest.of(request.getPage(),request.getSize(),sort);
        Page<NewsArticle> result = articleRepo.findAll(spe,pageable);

        return result.map(this::mapToResponse);
    }
    @Override
    @Transactional
    public ArticleResponse getPublishedArticlesById(Integer articleId) {
        NewsArticle article = articleRepo.findByArticleIdAndStatus(articleId,ArticleStatus.Published)
                .orElseThrow(() -> new ResourceNotFoundException("Article not found"));

        int updated = articleRepo.increaseView(articleId);

        return mapToResponse(article);
    }

    private ArticleResponse mapToResponse(
            NewsArticle article
    ) {

        List<String> tagNames = article.getTags()
                        .stream()
                        .map(Tag::getTagName)
                        .toList();

        return new ArticleResponse(
                article.getArticleId(),
                article.getTitle(),
                article.getContent(),
                article.getStatus(),
                article.getImageUrl(),
                article.getViewCount(),
                article.getAuthor().getName(),
                article.getCategory().getCategoryName(),
                article.getCreatedDate(),
                tagNames,
                article.getCategory().getCategoryId(),
                article.getTags().stream()
                        .map(Tag::getTagId)
                        .toList()
        );
    }
    @Override
    @Transactional
    public ArticleResponse update(
            Integer articleId,
            UpdateArticleRequest request
    ) {

        Authentication auth = SecurityContextHolder
                        .getContext()
                        .getAuthentication();

        String email = auth.getName();

        SystemAccount currentUser = userRepo.findByEmail(email).orElseThrow();

        NewsArticle article = articleRepo.findById(articleId)
                        .orElseThrow(() -> new ResourceNotFoundException("Article not found"));

        boolean isAdmin = currentUser.getRole() == UserRole.Admin;

        boolean isOwner = article.getAuthor()
                        .getAccountId()
                        .equals(currentUser.getAccountId());

        if (!isAdmin && !isOwner) {
            throw new ForbiddenException("You cannot edit this article");
        }

        if (article.getStatus() == ArticleStatus.Pending
                || article.getStatus() == ArticleStatus.Published) {

            throw new BadRequestException(
                    "Withdraw or unpublish the article before editing"
            );
        }

        Category category = categoryRepo.findById(request.getCategoryId())
                .orElseThrow(() -> new ResourceNotFoundException("Category not found"));

        List<Tag> tags = tagRepo.findAllById( request.getTagIds() );

        article.setTitle(request.getTitle());
        article.setContent(request.getContent());
        article.setImageUrl(request.getImageUrl());
        article.setCategory(category);
        article.setTags(tags);
        // Bài bị từ chối được sửa lại thành Draft,
        // sau đó Staff có thể gửi duyệt lần nữa.
        if (article.getStatus() == ArticleStatus.Rejected) {
            article.setStatus(ArticleStatus.Draft);
        }
        article.setUpdatedDate(LocalDateTime.now());

        return mapToResponse(article);
    }
    @Override
    @Transactional
    public void delete(Integer articleId) {

        Authentication auth = SecurityContextHolder
                        .getContext()
                        .getAuthentication();

        String email = auth.getName();

        SystemAccount currentUser = userRepo.findByEmail(email).orElseThrow();

        NewsArticle article = articleRepo.findById(articleId)
                .orElseThrow(() -> new ResourceNotFoundException("Article not found"));

        boolean isAdmin = currentUser.getRole() == UserRole.Admin;

        boolean isOwner = article.getAuthor()
                        .getAccountId()
                        .equals(currentUser.getAccountId());

        if (!isAdmin && !isOwner) {
            throw new ForbiddenException("You cannot delete this article");
        }

        if (article.getStatus() == ArticleStatus.Pending
                || article.getStatus() == ArticleStatus.Published) {

            throw new BadRequestException(
                    "Cannot delete a pending or published article"
            );
        }

        boolean linkedToStory =
                storyRepo.existsByNewsArticles_ArticleId(articleId);

        if (linkedToStory) {
            throw new BadRequestException(
                    "Remove the article from its stories before deleting it"
            );
        }

        articleRepo.delete(article);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<ArticleResponse> search(ArticleSearchRequest request) {
        Specification<NewsArticle> spe = Specification
                .where(hasKeyword(request.getKeyword()))
                .and(hasCategory(request.getCategoryId()))
                .and(hasAuthor(request.getAuthorId()))
                .and(hasStatus(request.getStatus()))
                .and(hasTag(request.getTagId()))
                .and(createdAfter(request.getFromDate()))
                .and(createdBefore(request.getToDate()));

        Sort sort = buildSort(request.getSortBy());
        Pageable pageable = PageRequest.of(request.getPage(),request.getSize(),sort);
        Page<NewsArticle> result = articleRepo.findAll(spe,pageable);

        return result.map(this::mapToResponse);
    }

    @Override
    public ArticleResponse changeStatus(Integer articleId, ArticleStatus newStatus) {
        // 1. Xác định người thực hiện.
        String email = SecurityContextHolder
                .getContext()
                .getAuthentication()
                .getName();

        SystemAccount currentUser = userRepo.findByEmail(email)
                .orElseThrow(() -> new BadRequestException("User not found"));

        // 2. Lấy bài viết.
        NewsArticle article = articleRepo.findById(articleId)
                .orElseThrow(()-> new BadRequestException("Article not found"));

        //ban phai la admin hoac la nguoi tao bai viet thi moi cho run tiep
        boolean isAdmin = currentUser.getRole() == UserRole.Admin;

        boolean isOwner = article.getAuthor()
                .getAccountId()
                .equals(currentUser.getAccountId());

        if (!isAdmin && !isOwner) {
            throw new ForbiddenException(
                    "You cannot change this article status"
            );
        }

        // Kiểm tra null thì tiện tay xem thử có đổi status không
        // Không đổi thì trả luôn chứ xử lý làm gì
        ArticleStatus currentStatus = article.getStatus();

        if (newStatus == currentStatus) {
            return mapToResponse(article);
        }

        if (currentStatus == null || newStatus == null) {
            throw new BadRequestException(
                    "Article status cannot be null"
            );
        }

        // 3. Các hành động phê duyệt hoặc gỡ xuất bản
        // chỉ dành cho Admin.
        boolean adminOnlyAction =
                newStatus == ArticleStatus.Published
                        || newStatus == ArticleStatus.Rejected
                        || currentStatus == ArticleStatus.Published;

        if (adminOnlyAction && !isAdmin) {
            throw new ForbiddenException(
                    "Only Admin can approve, reject or unpublish articles"
            );
        }

        // 4. Kiểm tra hướng chuyển trạng thái.
        //Ở đây switch đóng vai trò như một state machine: không phải mọi trạng thái
        //đều được chuyển trực tiếp sang mọi trạng thái khác.
        //
        //Ví dụ, Staff không thể gửi Draft → Published để bỏ qua bước duyệt.
        //Admin cũng phải duyệt một bài đang Pending, chứ không xuất bản trực tiếp từ Draft.

        boolean validTransition = switch (currentStatus) {

            case Draft ->
                    newStatus == ArticleStatus.Pending;

            case Pending ->
                    newStatus == ArticleStatus.Draft
                            || (isAdmin && (
                            newStatus == ArticleStatus.Published
                                    || newStatus == ArticleStatus.Rejected
                    ));

            case Rejected ->
                    newStatus == ArticleStatus.Draft;

            case Published ->
                    isAdmin && newStatus == ArticleStatus.Draft;
        };

        if (!validTransition) {
            throw new BadRequestException(
                    "Invalid status transition: "
                            + currentStatus + " -> " + newStatus
            );
        }

        // 5. Không được gỡ xuất bản một bài mà
        // Published Story vẫn đang sử dụng.
        if (currentStatus == ArticleStatus.Published
                && newStatus == ArticleStatus.Draft) {

            boolean usedByPublishedStory =
                    storyRepo.existsByNewsArticles_ArticleIdAndStatus(
                            articleId,
                            StoryStatus.Published
                    );

            if (usedByPublishedStory) {
                throw new BadRequestException(
                        "Unpublish related stories before unpublishing this article"
                );
            }
        }

        // 6. Cập nhật entity đang được JPA quản lý.
        article.setStatus(newStatus);
        article.setUpdatedDate(LocalDateTime.now());

        // Hibernate thực hiện UPDATE khi transaction commit.
        return mapToResponse(article);
    }

    private Sort buildSort(String sortBy) {
        if(sortBy == null || sortBy.isBlank()){
            return Sort.by("createdDate").descending();
        }
        return switch (sortBy){
            case "oldest" -> Sort.by("createdDate").ascending();
            case "mostViewed" -> Sort.by("viewCount").descending();
            case "recentlyUpdate" -> Sort.by("updatedDate").descending();
            default -> Sort.by("createdDate").descending();
        };
    }

    @Override
    @Transactional(readOnly = true)
    public ArticleResponse getById(Integer articleId) {
        NewsArticle article = articleRepo.findById(articleId)
                .orElseThrow(() -> new ResourceNotFoundException("Article not found"));

        return mapToResponse(article);
    }


}
