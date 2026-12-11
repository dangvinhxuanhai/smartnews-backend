package com.example.smartnews.service.ai;

import com.example.smartnews.dto.ai.*;
import com.example.smartnews.entity.ExternalArticle;
import com.example.smartnews.entity.Story;
import com.example.smartnews.enums.*;
import com.example.smartnews.exception.BadRequestException;
import com.example.smartnews.exception.ResourceNotFoundException;
import com.example.smartnews.repository.ExternalArticleRepository;
import com.example.smartnews.repository.StoryRepository;

import lombok.RequiredArgsConstructor;
import org.jsoup.Jsoup;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static com.example.smartnews.specification.ExternalArticleSpecification.hasReviewStatus;

// Đăng ký lớp này làm Spring bean để các lớp khác có thể inject và sử dụng.
@Service
// Lombok tạo constructor nhận storyRepo và articleRepo vì cả hai là field final.
@RequiredArgsConstructor
// Các phương thức đọc dữ liệu chạy trong transaction khi được gọi qua Spring.
// readOnly là gợi ý cho cơ chế quản lý transaction để tối ưu thao tác đọc.
@Transactional(readOnly = true)
public class AiArticlePreparationService {

    // Giới hạn nội dung của mỗi bài trước khi đưa vào payload gửi cho AI.
    private static final int MAX_CONTENT_CHARS = 15000;

    // Độ dài tối thiểu để nội dung của một bài được tính vào dữ liệu so sánh.
    private static final int MIN_COMPARISON_CHARS = 600;

    // Repository để tìm Story theo ID.
    private final StoryRepository storyRepo;

    // Repository để truy vấn và phân trang các bài báo từ nguồn bên ngoài.
    private final ExternalArticleRepository articleRepo;

    /**
     * Chuẩn bị một trang bài đã được duyệt để Python gom nhóm
     * những bài viết có thể đang nói về cùng một sự kiện.
     * Payload ở bước này có tiêu đề, tóm tắt nếu có và thông tin nguồn.
     */
    public Page<AiArticlePayload> prepareClusteringPage(int page, int size) {

        // Spring Data đánh số trang từ 0. Mỗi trang được lấy từ 1 đến 100 bài.
        if (page < 0 || size < 1 || size > 100) {
            throw new BadRequestException("Invalid AI pagination parameters");
        }

        Pageable pageable = PageRequest.of(
                page,
                size,
                Sort.by(
                        // Ưu tiên bài có thời điểm xuất bản mới hơn.
                        Sort.Order.desc("publishedAt"),

                        // Nếu hai bài có cùng thời điểm xuất bản, ưu tiên ID lớn hơn
                        // để thứ tự giữa chúng được xác định rõ khi phân trang.
                        Sort.Order.desc("externalArticleId")
                )
        );

        // Lọc trạng thái Reviewed ngay trong truy vấn, sau đó áp dụng phân trang.
        return articleRepo.findAll(
                        hasReviewStatus(ExternalArticleReviewStatus.Reviewed),
                        pageable
                )
                // false khiến content trong payload là null.
                // Page.map() đổi từng bài sang payload và giữ thông tin phân trang.
                .map(article -> toPayload(article, false));
    }

    /**
     * Chuẩn bị các bài đã duyệt thuộc một Story để AI phân tích nội dung.
     */
    public List<AiArticlePayload> prepareStoryArticles(Integer storyId) {

        // findById() trả về Optional. Nếu ID không tồn tại thì dừng với lỗi.
        Story story = storyRepo.findById(storyId)
                .orElseThrow(() -> new ResourceNotFoundException("Story not found"));

        return story.getExternalArticles()
                .stream()
                // Story có thể liên kết với nhiều bài. Chỉ lấy bài đã review.
                .filter(article -> article.getReviewStatus() == ExternalArticleReviewStatus.Reviewed)

                // true cho phép đưa nội dung vào payload nếu bài có nội dung sau khi làm sạch.
                .map(article -> toPayload(article, true))

                // Gom các payload thành danh sách kết quả.
                .toList();
    }

    /**
     * Kiểm tra Story có đủ nguồn và văn bản để AI xử lý hay chưa.
     * Kết quả trả về gồm số liệu, trạng thái và cảnh báo.
     */
    public AiStoryReadinessResponse inspectStory(Integer storyId) {

        // Dùng lại dữ liệu đã chuẩn bị để kiểm tra đúng phần văn bản AI sẽ nhận.
        // Các payload được dùng nội bộ trong method này.
        List<AiArticlePayload> articles = prepareStoryArticles(storyId);

        // Đếm các nguồn khác nhau trong danh sách bài đã duyệt.
        // Ví dụ, 3 bài đều có cùng sourceId thì chỉ được tính là 1 nguồn.
        long distinctSources = articles.stream()
                .map(AiArticlePayload::sourceId)
                .distinct()
                .count();

        long sourcesWithContent = articles.stream()
                // Bài chỉ đủ điều kiện khi có content, dài ít nhất 600 theo String.length()
                // và chưa bị rút ngắn bởi giới hạn 15.000 ở toPayload().
                // Điều kiện null được đặt trước để chỉ gọi length() khi có content.
                .filter(article -> article.content() != null
                        && article.content().length() >= MIN_COMPARISON_CHARS
                        && !article.contentTruncated())

                // Một nguồn được tính nếu có ít nhất một bài đạt các điều kiện trên.
                // Nhiều bài đủ điều kiện từ cùng một nguồn vẫn chỉ tính một lần.
                .map(AiArticlePayload::sourceId)
                .distinct()
                .count();

        // Story đạt điều kiện gom nhóm khi có bài đã duyệt từ ít nhất hai nguồn.
        boolean clusteringReady = distinctSources >= 2;

        // Dữ liệu so sánh đạt yêu cầu khi ít nhất hai nguồn có bài đủ văn bản.
        // Một Story có thể đủ nguồn để gom nhóm nhưng vẫn thiếu văn bản để so sánh.
        boolean comparisonDataAvailable = sourcesWithContent >= 2;

        List<String> warnings = new ArrayList<>();

        if (!clusteringReady) {
            warnings.add("At least two reviewed sources are required");
        }

        if (!comparisonDataAvailable) {
            warnings.add(
                    "Insufficient substantial, untruncated text "
                            + "from two different sources"
            );
        }

        // Luôn nhắc rằng đủ dữ liệu để xử lý chỉ là một tiêu chí kỹ thuật.
        // Tính đầy đủ, độ chính xác và quyền sử dụng cần được đánh giá riêng.
        warnings.add(
                "Content availability does not confirm "
                        + "completeness, accuracy or usage rights"
        );

        // Trả về số lượng bài, số lượng nguồn, hai cờ readiness và các cảnh báo.
        return new AiStoryReadinessResponse(
                storyId,
                articles.size(),
                distinctSources,
                sourcesWithContent,
                clusteringReady,
                comparisonDataAvailable,
                warnings
        );
    }

    /**
     * Chuyển một entity ExternalArticle thành payload dùng trong luồng AI.
     */
    private AiArticlePayload toPayload(ExternalArticle article, boolean includeContent) {

        // Chuyển tiêu đề và tóm tắt sang văn bản thuần, đồng thời chuẩn hóa khoảng trắng.
        String title = normalize(article.getTitle());
        String summary = normalize(article.getSummary());

        // Toán tử ba ngôi chỉ chạy một nhánh. getContent() chỉ được gọi khi
        // includeContent là true. Với bước clustering, content được đặt thành null.
        String content = includeContent ? normalize(article.getContent()) : null;

        // Mặc định payload chưa bị cắt nội dung.
        boolean truncated = false;

        // Áp giới hạn sau khi làm sạch. Nội dung đúng 15.000 theo String.length()
        // vẫn được giữ nguyên. Nếu vượt giới hạn thì payload chỉ giữ phần đầu.
        if (content != null && content.length() > MAX_CONTENT_CHARS) {
            content = content.substring(0, MAX_CONTENT_CHARS);
            truncated = true;
        }

        // Phân loại mức dữ liệu thực tế trong payload theo thứ tự content, summary, title.
        // CONTENT_AVAILABLE cho biết payload có content. Cờ truncated cho biết
        // phần content đó có bị rút ngắn hay không.
        AiArticleDataLevel level;
        if (content != null) {
            level = AiArticleDataLevel.CONTENT_AVAILABLE;
        } else if (summary != null) {
            level = AiArticleDataLevel.SUMMARY_AVAILABLE;
        } else {
            level = AiArticleDataLevel.TITLE_ONLY;
        }

        // Ghép thông tin nhận diện bài và nguồn với phần văn bản đã được chuẩn bị.
        return new AiArticlePayload(
                article.getExternalArticleId(),
                article.getSource().getSourceId(),
                article.getSource().getName(),
                title,
                summary,
                content,
                article.getPublishedAt(),
                article.getUrl(),
                level,
                truncated
        );
    }

    /**
     * Làm sạch văn bản dùng cho AI. Trả về null nếu không còn nội dung để dùng.
     */
    private String normalize(String value) {

        // Dừng sớm nếu đầu vào là null, chuỗi rỗng hoặc chỉ có khoảng trắng.
        if (value == null || value.isBlank()) {
            return null;
        }

        String cleaned = Jsoup.parseBodyFragment(value)
                // Lấy văn bản từ HTML, bỏ thẻ và giải mã entity như &amp; thành &.
                .text()

                // Đổi khoảng trắng không ngắt dòng, thường đến từ &nbsp;, thành dấu cách.
                .replace('\u00A0', ' ')

                // Gộp mỗi chuỗi whitespace liên tiếp thành một dấu cách.
                .replaceAll("\\s+", " ")

                // Xóa khoảng trắng ở đầu và cuối kết quả.
                .trim();

        // HTML như <p>&nbsp;</p> có đầu vào nhưng sau khi làm sạch sẽ thành rỗng.
        return cleaned.isEmpty() ? null : cleaned;
    }
}