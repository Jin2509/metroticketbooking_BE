package com.metroticket_api.metro.announcement;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.metroticket_api.content.ObjectStorage;
import com.metroticket_api.metro.common.AnnouncementScope;
import com.metroticket_api.metro.common.AnnouncementSeverity;
import com.metroticket_api.metro.common.AnnouncementStatus;
import com.metroticket_api.notification.NotificationDispatcher;
import com.metroticket_api.notification.NotificationType;
import com.metroticket_api.user.User;
import com.metroticket_api.user.UserRepository;

/**
 * Nạp tin tức minh hoạ (kèm ảnh lên object storage) và thông báo cho một tài khoản, chỉ khi
 * SEED_CONTENT=true và không phải profile prod. Chạy lại không tạo trùng.
 */
@Component
@Profile("!prod")
@ConditionalOnProperty(name = "app.seed.content", havingValue = "true")
public class ContentSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ContentSeeder.class);
    private static final String DEMO_NOTE = "\n\n(Nội dung minh hoạ phục vụ chạy thử.)";

    private record News(String image, AnnouncementSeverity severity, String title, String content) {
    }

    private static final List<News> NEWS = List.of(
            new News("train", AnnouncementSeverity.INFO, "Đi Metro Tuyến 1: những điều nên biết",
                    """
                    Tuyến 1 nối Bến Thành với Suối Tiên. Bạn có thể xem giờ tàu sắp đến ngay trong app, ở trang chủ hoặc trang chi tiết ga.

                    Mẹo nhỏ: đến ga sớm vài phút, đứng sau vạch an toàn và nhường người xuống tàu trước."""),
            new News("ticket", AnnouncementSeverity.INFO, "Mua vé trong app, quét QR là qua cổng",
                    """
                    Chọn loại vé, thanh toán bằng QR ngân hàng rồi mở mục Vé của tôi để lấy mã.

                    Khi qua cổng, tăng độ sáng màn hình và đưa mã vào đầu đọc. Không chia sẻ ảnh mã vé cho người khác."""),
            new News("leaf", AnnouncementSeverity.INFO, "Hành trình xanh: đi Metro, tích CPoint",
                    """
                    Mỗi chuyến đi Metro được ghi vào Hành trình xanh, kèm lượng CO2 ước tính bạn đã giảm so với đi xe máy.

                    Tích đủ điểm để lên hạng và theo dõi tiến độ ngay ở trang chủ."""),
            new News("parking", AnnouncementSeverity.INFO, "Gửi xe tại ga: đặt chỗ trước cho chắc",
                    """
                    Vào mục Gửi xe, chọn bãi gần ga, nhập biển số và thanh toán trước.

                    Đến bãi, đưa mã QR cho nhân viên khi gửi và khi lấy xe."""),
            new News("bus", AnnouncementSeverity.WARNING, "Giờ cao điểm: chừa thêm thời gian khi đến ga",
                    """
                    Khoảng 7:00-9:00 và 17:00-19:00 ngày làm việc, ga và đường quanh ga thường đông.

                    Nên đi xe buýt hoặc đi bộ đến ga, đến sớm 10 phút và chờ chuyến sau nếu toa đã đầy."""));

    private record Note(NotificationType type, String key, String title, String body, String link) {
    }

    private final AnnouncementRepository announcements;
    private final ObjectProvider<ObjectStorage> storage;
    private final UserRepository users;
    private final NotificationDispatcher notifications;
    private final Clock clock;
    private final String email;

    public ContentSeeder(AnnouncementRepository announcements, ObjectProvider<ObjectStorage> storage,
            UserRepository users, NotificationDispatcher notifications, Clock clock,
            @Value("${app.seed.content-email}") String email) {
        this.announcements = announcements;
        this.storage = storage;
        this.users = users;
        this.notifications = notifications;
        this.clock = clock;
        this.email = email.trim().toLowerCase(Locale.ROOT);
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Map<String, Announcement> existing = announcements.findAll().stream()
                .collect(Collectors.toMap(Announcement::getTitle, Function.identity(), (a, b) -> a));
        Instant now = clock.instant();
        ObjectStorage s = storage.getIfAvailable();
        for (int i = 0; i < NEWS.size(); i++) {
            News n = NEWS.get(i);
            Announcement a = existing.get(n.title());
            if (a == null) {
                a = new Announcement(n.title(), n.content() + DEMO_NOTE, n.severity(),
                        now.minus(Duration.ofDays(i)), null, AnnouncementStatus.APPROVED, AnnouncementScope.ALL,
                        null, null);
                a.setApprovedAt(now);
                a = announcements.save(a);
            }
            if (s != null) {
                upload(s, a.getId(), n.image());
            }
        }
        if (s == null) {
            log.warn("S3 đang tắt (S3_ENABLED=false): tin tức được tạo nhưng chưa có ảnh");
        }
        seedNotifications();
    }

    private void upload(ObjectStorage s, Long id, String image) {
        try (InputStream in = new ClassPathResource("seed/news/" + image + ".png").getInputStream()) {
            s.put(AnnouncementImageController.key(id), in.readAllBytes(), "image/png");
        } catch (IOException | RuntimeException e) {
            log.warn("Không tải được ảnh {} lên storage: {}", image, e.getMessage());
        }
    }

    private void seedNotifications() {
        User user = email.isEmpty() ? null : users.findByEmail(email).orElse(null);
        if (user == null) {
            log.warn("Bỏ qua thông báo mẫu: đặt SEED_CONTENT_EMAIL là email tài khoản bạn dùng trong app");
            return;
        }
        List<Note> notes = List.of(
                new Note(NotificationType.SYSTEM, "welcome", "Chào bạn đến với HopOn",
                        "Mua vé, gửi xe và xem giờ tàu ngay trong app. Chạm Trang chủ để bắt đầu.", null),
                new Note(NotificationType.ANNOUNCEMENT, "peak", "Giờ cao điểm chiều nay",
                        "Từ 17:00 đến 19:00 ga thường đông. Nên đến sớm 10 phút và đi bộ hoặc xe buýt đến ga.", null),
                new Note(NotificationType.GREEN_JOURNEY, "green", "Hành trình xanh đang chờ bạn",
                        "Mỗi chuyến Metro giúp giảm khí thải và tích thêm CPoint. Xem tiến độ của bạn.",
                        "/green-journey"),
                new Note(NotificationType.STUDENT, "student", "Bạn là học sinh, sinh viên?",
                        "Xác nhận thẻ HSSV một lần để mua vé ưu đãi.", "/student"));
        for (Note n : notes) {
            var request = NotificationDispatcher.Request.of(user.getId(), n.type(), n.title(), n.body())
                    .dedupe("SEED:" + n.key() + ":" + user.getId());
            notifications.dispatch(n.link() == null ? request : request.link(n.link()));
        }
    }
}
