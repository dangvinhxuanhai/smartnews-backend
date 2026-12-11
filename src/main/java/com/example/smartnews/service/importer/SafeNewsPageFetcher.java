package com.example.smartnews.service.importer;

import com.example.smartnews.entity.ExternalSource;
import com.example.smartnews.exception.BadRequestException;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;

@Service
public class SafeNewsPageFetcher {
    private static final int TIMEOUT_MS = 8000;
    private static final int MAX_HTML_BYTES = 512 * 1024;
    public record FetchedPage(
            ExternalSource source,
            Document document,
            String canonicalUrl
    ){}
    // Phương thức chính nhận đường dẫn bài báo đầu vào (Inputurl) và danh sách nguồn tin cấu hình (sources),
    // thực hiện kiểm tra an toàn, tải trang HTML và trả về đối tượng FetchedPage chứa dữ liệu đã xử lý.
    public FetchedPage fetch(String Inputurl, List<ExternalSource> sources){
        // Kiểm tra cú pháp, giao thức, host, userInfo và cổng của Inputurl trước khi làm bất kỳ thao tác nào khác,
        // trả về đối tượng URI chuẩn để dùng cho các bước kiểm tra và kết nối tiếp theo.
        URI uri = validateHttpsUrl(Inputurl);

        // Tìm nguồn tin hợp lệ đầu tiên trong danh sách cấu hình khớp với host của URL:
        // - Boolean.TRUE.equals((s.getIsActive())): chỉ lấy nguồn đang bật hoạt động, tránh lỗi NullPointerException nếu getIsActive() trả về null.
        // - isSourceHost(uri.getHost(), s): đối chiếu tên miền của URL với websiteUrl của nguồn (sau khi chuẩn hóa).
        // - findFirst(): lấy kết quả khớp đầu tiên.
        // - orElseThrow(...): nếu không có nguồn nào khớp hoặc nguồn đã tắt thì báo lỗi không hỗ trợ nguồn tin này.
        ExternalSource source = sources.stream()
                .filter(s -> Boolean.TRUE.equals((s.getIsActive())))
                .filter(s -> isSourceHost(uri.getHost(), s))
                .findFirst()
                .orElseThrow(() -> new BadRequestException("Unsupported news source"));

        // Phân giải toàn bộ địa chỉ IP của tên miền và kiểm tra xem có địa chỉ nào thuộc dải nội bộ/cấm hay không,
        // nhằm chặn tấn công SSRF trước khi thực sự mở kết nối mạng ra ngoài.
        checkPublicDns(uri.getHost());

        // Bắt đầu thực hiện kết nối HTTP, đọc phản hồi và phân tích nội dung trang;
        // mọi lỗi mạng hoặc lỗi đọc luồng (IOException) đều được gom về ngoại lệ BadRequestException ở cuối khối.
        try {
            // Khởi tạo và thực thi request HTTP tới URL bằng thư viện Jsoup với các cấu hình giới hạn và bảo mật:
            // - uri.toString(): chuyển URI đã kiểm tra thành chuỗi địa chỉ đích.
            // - .userAgent("SmartNews/1.0"): khai báo tên trình thu thập dữ liệu của ứng dụng khi gửi request.
            // - .timeout(TIMEOUT_MS): giới hạn thời gian chờ kết nối và nhận dữ liệu để tránh treo tiến trình.
            // - .maxBodySize(MAX_HTML_BYTES): giới hạn dung lượng body tối đa để tránh tải trang quá lớn gây tốn bộ nhớ.
            // - .followRedirects(false): tắt tự động chuyển hướng để tránh bị dẫn sang URL hoặc IP khác ngoài tầm kiểm soát.
            // - .ignoreHttpErrors(true): không ném HttpStatusException ngay khi gặp mã lỗi HTTP, để code tự kiểm tra statusCode ở dưới.
            // - .execute(): gửi request và nhận về Connection.Response chứa metadata/body thô (chưa parse thành DOM).
            Connection.Response response = Jsoup.connect(uri.toString())
                    .userAgent("SmartNews/1.0")
                    .timeout(TIMEOUT_MS)
                    .maxBodySize(MAX_HTML_BYTES)
                    .followRedirects(false)
                    .ignoreHttpErrors(true)
                    .execute();

            // Lấy mã trạng thái HTTP (ví dụ 200, 301, 302, 404, 500) mà máy chủ đích trả về.
            int status = response.statusCode();

            // Chặn các phản hồi chuyển hướng (mã 3xx) vì đã tắt followRedirects, yêu cầu người dùng dùng URL HTTPS cuối cùng.
            if(status>=300 && status<400){
                throw new BadRequestException("Article URL redirects. Please use the final HTTPS URL");
            }

            // Chỉ chấp nhận phản hồi thành công đúng mã 200 OK; các mã lỗi hoặc mã 2xx khác đều bị từ chối kèm mã HTTP thực tế.
            if(status != 200){
                throw new BadRequestException("News website returned HTTP "+ status);
            }

            // Đọc header Content-Type để biết máy chủ đang trả về loại dữ liệu gì.
            String contentType = response.contentType();

            // Chặn nếu thiếu Content-Type hoặc kiểu nội dung không phải HTML/XHTML (ví dụ JSON, file tải về, hình ảnh, văn bản thường),
            // dùng Locale.ROOT khi hạ chữ thường để tránh lỗi chuyển đổi ký tự theo vùng ngôn ngữ hệ thống.
            if(contentType == null ||
                    (!contentType.toLowerCase(Locale.ROOT).startsWith("text/html")) &&
                            !contentType.toLowerCase(Locale.ROOT).startsWith("application/xhtml+xml")){
                throw new BadRequestException("URL does not return an HTML page");
            }

            // Phân tích nội dung HTML của phản hồi thành cây Document của Jsoup để có thể truy vấn các thẻ bên trong.
            Document document = response.parse();

            // Tìm thẻ link rel="canonical" trong tài liệu HTML để lấy URL chuẩn (hoặc giữ uri.toString() nếu không có),
            // đồng thời kiểm tra canonical URL vẫn hợp lệ và thuộc đúng nguồn tin đã được duyệt.
            String canonicalUrl = extractCanonical(document,uri.toString(),source);

            // Kiểm tra độ dài canonicalUrl trước khi trả về/lưu DB để tránh vượt quá giới hạn cột (700 ký tự).
            if (canonicalUrl.length() > 700) {
                throw new BadRequestException("Canonical URL exceeds database limit");
            }

            // Đóng gói nguồn tin, cây HTML Document và canonicalUrl thành đối tượng FetchedPage trả về cho tầng gọi.
            return new FetchedPage(source, document, canonicalUrl);

            // Xử lý các lỗi phát sinh trong quá trình kết nối, timeout hoặc đọc luồng dữ liệu từ mạng.
        }catch (IOException e){
            throw new BadRequestException("Unable to fetch article");
        }
    }

    // Kiểm tra xem tên miền của bài viết (articleHost) có khớp
    // với tên miền trang chủ cấu hình trong nguồn tin (source) hay không.
    private boolean isSourceHost(
            String articleHost,
            ExternalSource source
    ) {
        // Bỏ qua ngay nếu nguồn tin chưa cấu hình websiteUrl để tránh lỗi NullPointerException khi tạo URI.
        if (source.getWebsiteUrl() == null) {
            return false;
        }

        try {
            // Chuyển chuỗi websiteUrl của nguồn tin thành URI để tách riêng phần host.
            URI website = new URI(source.getWebsiteUrl());

            // Nếu websiteUrl không có phần host hợp lệ (ví dụ chỉ là đường dẫn tương đối "/news") thì coi như không khớp.
            if (website.getHost() == null) {
                return false;
            }

            // So sánh hai host sau khi đã chuẩn hóa (viết thường và bỏ "www.") để coi "www.site.com" và "site.com" là một.
            return normalizeHost(articleHost)
                    .equals(normalizeHost(website.getHost()));

            // Nếu websiteUrl trong cấu hình sai cú pháp URI thì coi như không khớp nguồn tin.
        } catch (URISyntaxException e) {
            return false;
        }
    }

    // Chuẩn hóa chuỗi host để so sánh đồng nhất giữa URL bài viết và websiteUrl của nguồn tin.
    private String normalizeHost(String host) {
        // Chuyển host về chữ thường theo Locale.ROOT để tránh phụ thuộc cài đặt ngôn ngữ hệ thống.
        String result = host.toLowerCase(Locale.ROOT);

        // Loại bỏ tiền tố "www." (4 ký tự đầu) nếu có để đồng nhất tên miền có hoặc không có "www.".
        if (result.startsWith("www.")) {
            result = result.substring(4);
        }

        return result;
    }

    private String extractCanonical(
            Document document,
            String originalUrl,
            ExternalSource source
    ) {
        // Tìm URL chính thức của bài viết do trang khai báo.
        Element link = document.selectFirst("link[rel=canonical]");
        if (link == null) {
            return originalUrl;
        }

        // Jsoup chuyển href tương đối thành URL tuyệt đối dựa trên URL của trang.
        String canonical = link.attr("abs:href");

        // Dùng URL ban đầu nếu thẻ canonical không cung cấp được URL.
        if (canonical.isBlank()) {
            return originalUrl;
        }

        // Kiểm tra URL canonical có hợp lệ và sử dụng HTTPS.
        URI canonicalUri = validateHttpsUrl(canonical);

        // Chỉ chấp nhận tên miền thuộc nguồn tin đã được phê duyệt.
        if (!isSourceHost(canonicalUri.getHost(), source)) {
            throw new BadRequestException(
                    "Canonical URL points outside the approved source"
            );
        }

        return canonicalUri.toString();
    }

    // Kiểm tra toàn bộ địa chỉ IP mà tên miền (host) phân giải ra qua DNS,
    // đảm bảo không có IP nội bộ, IP đặc biệt hay IP ngoài vùng công cộng cho phép (chống SSRF).
    private void checkPublicDns(String host) {
        try {
            // Hỏi DNS để lấy tất cả địa chỉ IP (IPv4 và/hoặc IPv6) gắn với tên miền host thay vì chỉ lấy IP đầu tiên,
            // Địa chỉ IP là địa chỉ mạng mà backend dùng để kết nối.
            // Có hai dạng bạn sẽ thấy trong code. IPv4 có 4 byte và IPv6 có 16 byte. Java biểu diễn cả hai bằng InetAddress
            InetAddress[] addresses = InetAddress.getAllByName(host);

            // Đề phòng trường hợp hệ thống trả về mảng rỗng mà không ném ngoại lệ thì báo lỗi phân giải DNS thất bại.
            if (addresses.length == 0) {
                throw new BadRequestException("DNS resolution failed");
            }

            // Duyệt qua từng địa chỉ IP phân giải được để kiểm tra mức độ an toàn.
            for (InetAddress address : addresses) {

                // Kiểm tra các loại địa chỉ đặc biệt mà Java nhận diện sẵn và hàm kiểm tra IP công cộng tự định nghĩa:
                // - isAnyLocalAddress(): địa chỉ lắng nghe mọi card mạng như 0.0.0.0 hoặc ::.
                // - isLoopbackAddress(): địa chỉ trỏ về chính máy hiện tại như 127.0.0.1 hoặc ::1.
                // - isLinkLocalAddress(): địa chỉ nội bộ trong cùng một phân đoạn mạng như 169.254.x.x hoặc fe80::.
                // - isSiteLocalAddress(): địa chỉ mạng riêng (private) như 10.x.x.x, 172.16.x.x - 172.31.x.x, 192.168.x.x.
                // - isMulticastAddress(): địa chỉ phát đa hướng (multicast).
                // - !isAllowedPublicAddress(address): lọc bổ sung các dải IPv4/IPv6 không nằm trong danh sách IP công cộng được phép.
                // Chỉ cần một IP vi phạm là chặn ngay để tránh bị đánh lừa khi tên miền có nhiều bản ghi IP.
                if (address.isAnyLocalAddress()
                        || address.isLoopbackAddress()
                        || address.isLinkLocalAddress()
                        || address.isSiteLocalAddress()
                        || address.isMulticastAddress()
                        || !isAllowedPublicAddress(address)) {

                    throw new BadRequestException(
                            "News domain resolves to a restricted IP"
                    );
                }
            }

            // Bắt lỗi khi tên miền không tồn tại hoặc máy chủ DNS không tìm thấy địa chỉ cho host này.
        } catch (UnknownHostException e) {
            throw new BadRequestException(
                    "Unable to resolve news domain"
            );
        }
    }

    // Kiểm tra xem một địa chỉ IP (IPv4 hoặc IPv6) có nằm trong dải IP công cộng (public) được phép truy cập hay không,
    // nhằm chặn các dải mạng nội bộ, loopback, link-local, multicast hoặc dải đặc biệt/dự phòng (chống SSRF).
    private boolean isAllowedPublicAddress(InetAddress address) {
        // Lấy mảng byte thô đại diện cho địa chỉ IP (4 byte cho IPv4, 16 byte cho IPv6).
        byte[] ip = address.getAddress();

        // Nhánh xử lý cho địa chỉ IPv4 (gồm 4 byte: a.b.c.d).
        if (ip.length == 4) {
            // Chuyển từng byte có dấu trong Java (-128..127) sang giá trị nguyên không dấu (0..255) bằng phép AND với 0xff.
            int a = ip[0] & 0xff;
            int b = ip[1] & 0xff;
            int c = ip[2] & 0xff;

            // Chặn dải 0.0.0.0/8 (mạng hiện tại/mặc định), 10.0.0.0/8 (mạng riêng RFC 1918),
            // 127.0.0.0/8 (loopback/localhost), và từ 224.0.0.0 trở lên (multicast 224-239 và reserved 240-255).
            if (a == 0 || a == 10 || a == 127 || a >= 224)
                return false;

            // Chặn dải CGNAT (Carrier-Grade NAT) 100.64.0.0/10 thường dùng trong mạng nhà mạng hoặc hạ tầng chia sẻ nội bộ.
            if (a == 100 && b >= 64 && b <= 127)
                return false;

            // Chặn dải Link-Local 169.254.0.0/16 (APIPA và địa chỉ metadata dịch vụ đám mây như 169.254.169.254).
            if (a == 169 && b == 254)
                return false;

            // Chặn dải mạng riêng (private) 172.16.0.0/12 (từ 172.16.0.0 đến 172.31.255.255).
            if (a == 172 && b >= 16 && b <= 31)
                return false;

            // Chặn dải mạng riêng (private) 192.168.0.0/16 thường dùng cho mạng LAN/router gia đình hoặc nội bộ.
            if (a == 192 && b == 168)
                return false;

            // Chặn dải IETF protocol assignments 192.0.0.0/24 (dùng cho mục đích giao thức mạng đặc biệt).
            if (a == 192 && b == 0 && c == 0)
                return false;

            // Chặn dải tài liệu/ví dụ TEST-NET-1 (192.0.2.0/24).
            if (a == 192 && b == 0 && c == 2)
                return false;

            // Chặn dải kiểm thử hiệu năng mạng benchmark 198.18.0.0/15 (198.18.x.x và 198.19.x.x).
            if (a == 198 && (b == 18 || b == 19))
                return false;

            // Chặn dải tài liệu/ví dụ TEST-NET-2 (198.51.100.0/24).
            if (a == 198 && b == 51 && c == 100)
                return false;

            // Chặn dải tài liệu/ví dụ TEST-NET-3 (203.0.113.0/24).
            if (a == 203 && b == 0 && c == 113)
                return false;

            // Nếu không rơi vào các dải bị cấm ở trên thì coi đây là địa chỉ IPv4 công cộng hợp lệ.
            return true;
        }

        // Nhánh xử lý cho địa chỉ IPv6 (gồm 16 byte).
        if (ip.length == 16) {
            // Lấy byte đầu tiên ở dạng số nguyên không dấu (0..255) để kiểm tra prefix của IPv6.
            int first = ip[0] & 0xff;

            // Chỉ cho phép dải IPv6 global-unicast 2000::/3 ((first & 0xe0) == 0x20, tức byte đầu từ 0x20 đến 0x3f)
            // và loại trừ dải tài liệu/ví dụ 2001:db8::/32 (0x20, 0x01, 0x0d, 0xb8 ở 4 byte đầu).
            // Các dải như ::1 (loopback), fc00::/7 (unique local/nội bộ), fe80::/10 (link-local), ff00::/8 (multicast) sẽ bị loại.
            return (first & 0xe0) == 0x20
                    && !(first == 0x20
                    && (ip[1] & 0xff) == 0x01
                    && (ip[2] & 0xff) == 0x0d
                    && (ip[3] & 0xff) == 0xb8);
        }

        // Từ chối mọi địa chỉ có độ dài byte không phải IPv4 (4) cũng không phải IPv6 (16).
        return false;
    }

    // Phương thức private nhận vào chuỗi URL thô (String url) và trả về đối tượng URI đã được kiểm tra định dạng/quy tắc cơ bản.
    // Nếu URL không hợp lệ, phương thức sẽ ném ra BadRequestException chứ không trả về giá trị sai lệch.
    private URI validateHttpsUrl(String url) {
        // Bọc toàn bộ quá trình xử lý chuỗi và phân tích cú pháp URI trong khối try
        // để bắt các ngoại lệ liên quan đến định dạng URL không hợp lệ.
        try {
            // 1. url.trim(): loại bỏ khoảng trắng thừa ở đầu và cuối chuỗi URL do người dùng vô tình nhập.
            // 2. .split("#", 2): tách chuỗi tại ký tự '#' (phần fragment/anchor neo trên trang web, ví dụ #section-1),
            //    giới hạn tối đa 2 phần để không làm hỏng các ký tự '#' phía sau nếu có.
            // 3. [0]: chỉ lấy phần đứng trước dấu '#' (tức là địa chỉ URL thực sự gửi lên server, vì fragment thường không gửi lên server).
            String cleaned = url.trim().split("#", 2)[0];

            // Chuyển chuỗi URL đã làm sạch thành đối tượng java.net.URI để dễ tách các thành phần
            // như scheme (http/https), host (tên miền), rawUserInfo, port (cổng).
            URI uri = new URI(cleaned);
            if(
                // Kiểm tra scheme (giao thức) có KHÁC "http" (không phân biệt hoa thường) hay không.
                // Lưu ý: ở đoạn code này đang viết là !"http", nên nếu truyền "https" vào cũng sẽ làm điều kiện này thành true.
                    !"http".equalsIgnoreCase(uri.getScheme())

                            // Kiểm tra xem URL có thiếu phần host (tên miền hoặc địa chỉ IP) hay không.
                            // Ví dụ chuỗi "http://" hoặc "http:///path" sẽ có uri.getHost() == null.
                            || uri.getHost() == null

                            // Kiểm tra phần thông tin xác thực gắn trên URL (dạng http://user:pass@example.com).
                            || uri.getRawUserInfo() != null

                            // Kiểm tra cổng (port) của URL:
                            // - uri.getPort() == -1 nghĩa là người dùng không ghi rõ port trên URL (ví dụ https://example.com/news).
                            // - uri.getPort() != 443 nghĩa là có ghi port nhưng port đó khác 443 (cổng mặc định của HTTPS).
                            // Cả hai vế kết hợp bằng &&: nếu port khác -1 VÀ khác 443 (ví dụ :80, :8080, :8443) thì điều kiện này sẽ true.
                            || (uri.getPort() != -1 && uri.getPort() != 443)
            ){
                throw new BadRequestException("Only valid HTTPS news URLs are supported");
            }

            return uri;

            // Bắt ngoại lệ URISyntaxException nếu chuỗi 'cleaned' vi phạm cú pháp chuẩn của URI
            // (ví dụ chứa ký tự khoảng trắng ở giữa, ký tự không hợp lệ trong URI, mã hóa % sai chuẩn...).
        }catch (URISyntaxException e){
            throw new BadRequestException("Invalid article URL");
        }
    }
}
