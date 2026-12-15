package com.example.smartnews.repository;

import com.example.smartnews.entity.Story;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import com.example.smartnews.enums.StoryStatus;

public interface StoryRepository
        extends JpaRepository<Story, Integer>,
        JpaSpecificationExecutor<Story> {
    @Modifying
    @Query("""
        UPDATE Story s
        SET s.viewCount = COALESCE(s.viewCount, 0) + 1
        WHERE s.storyId = :id
    """)
    int increaseView(
            @Param("id") Integer id
    );
    boolean existsByExternalArticles_ExternalArticleIdAndStatus(
            Integer externalArticleId,
            StoryStatus status
    );

    // Có Published Story nào đang sử dụng NewsArticle này không?
    // Cái này dùng để ngăn gỡ xuất bản một bài đang xuất hện trong public story
    boolean existsByNewsArticles_ArticleIdAndStatus(
            Integer articleId,
            StoryStatus status
    );

    // NewsArticle này có thuộc bất kỳ Story nào không?
    // Cái này dùng để ngăn xóa nhầm 1 bài đã được liên kết Story
    boolean existsByNewsArticles_ArticleId(
            Integer articleId
    );
}
