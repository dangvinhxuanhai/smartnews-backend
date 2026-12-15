
package com.example.smartnews.service;

import com.example.smartnews.entity.*;
import com.example.smartnews.enums.*;
import com.example.smartnews.exception.*;
import com.example.smartnews.repository.*;
import com.example.smartnews.service.impl.ArticleServiceImpl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ArticleStatusWorkflowTest {

    @Mock
    private NewsArticleRepository articleRepo;

    @Mock
    private SystemAccountRepository userRepo;

    @Mock
    private StoryRepository storyRepo;

    @InjectMocks
    private ArticleServiceImpl articleService;

    private NewsArticle article;
    private SystemAccount staff;
    private SystemAccount admin;

    @BeforeEach
    void setUp() {

        staff = new SystemAccount();
        staff.setAccountId(2);
        staff.setEmail("staff@smartnews.com");
        staff.setRole(UserRole.Staff);

        admin = new SystemAccount();
        admin.setAccountId(1);
        admin.setEmail("admin@smartnews.com");
        admin.setRole(UserRole.Admin);

        Category category = new Category();
        category.setCategoryId(1);
        category.setCategoryName("Thời sự");

        article = new NewsArticle();
        article.setArticleId(10);
        article.setTitle("Test article");
        article.setContent("Article content");
        article.setAuthor(staff);
        article.setCategory(category);
        article.setTags(List.of());
        article.setViewCount(0);
        article.setCreatedDate(LocalDateTime.now());
    }

    private void loginAs(SystemAccount user) {

        var authentication =
                new UsernamePasswordAuthenticationToken(
                        user.getEmail(),
                        null,
                        List.of()
                );

        SecurityContextHolder.getContext()
                .setAuthentication(authentication);

        when(userRepo.findByEmail(user.getEmail()))
                .thenReturn(Optional.of(user));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void staffCanSubmitDraftForReview() {

        article.setStatus(ArticleStatus.Draft);

        loginAs(staff);

        when(articleRepo.findById(10))
                .thenReturn(Optional.of(article));

        var result = articleService.changeStatus(
                10,
                ArticleStatus.Pending
        );

        assertEquals(
                ArticleStatus.Pending,
                result.getStatus()
        );
    }

    @Test
    void staffCannotPublishArticle() {

        article.setStatus(ArticleStatus.Pending);

        loginAs(staff);

        when(articleRepo.findById(10))
                .thenReturn(Optional.of(article));

        assertThrows(
                ForbiddenException.class,
                () -> articleService.changeStatus(
                        10,
                        ArticleStatus.Published
                )
        );

        assertEquals(
                ArticleStatus.Pending,
                article.getStatus()
        );
    }

    @Test
    void adminCanApprovePendingArticle() {

        article.setStatus(ArticleStatus.Pending);

        loginAs(admin);

        when(articleRepo.findById(10))
                .thenReturn(Optional.of(article));

        var result = articleService.changeStatus(
                10,
                ArticleStatus.Published
        );

        assertEquals(
                ArticleStatus.Published,
                result.getStatus()
        );
    }

    @Test
    void cannotUnpublishArticleUsedByPublishedStory() {

        article.setStatus(ArticleStatus.Published);

        loginAs(admin);

        when(articleRepo.findById(10))
                .thenReturn(Optional.of(article));

        when(
                storyRepo.existsByNewsArticles_ArticleIdAndStatus(
                        10,
                        StoryStatus.Published
                )
        ).thenReturn(true);

        assertThrows(
                BadRequestException.class,
                () -> articleService.changeStatus(
                        10,
                        ArticleStatus.Draft
                )
        );

        assertEquals(
                ArticleStatus.Published,
                article.getStatus()
        );
    }
}
