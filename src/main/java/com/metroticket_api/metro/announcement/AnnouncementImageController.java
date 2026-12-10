package com.metroticket_api.metro.announcement;

import java.io.IOException;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.metroticket_api.content.ObjectStorage;
import com.metroticket_api.metro.common.AnnouncementStatus;

import software.amazon.awssdk.core.exception.SdkException;

/**
 * Ảnh của tin tức, lưu trên object storage theo khoá {@code announcements/{id}} (không cần cột DB).
 * Đọc công khai vì app tải ảnh không kèm token, và chỉ trả ảnh của tin đã duyệt.
 */
@RestController
@RequestMapping("/api/v1/announcements/{id}/image")
public class AnnouncementImageController {

    private static final Logger log = LoggerFactory.getLogger(AnnouncementImageController.class);
    static final int MAX_BYTES = 5 * 1024 * 1024;

    private final AnnouncementRepository announcements;
    private final ObjectProvider<ObjectStorage> storage;

    public AnnouncementImageController(AnnouncementRepository announcements, ObjectProvider<ObjectStorage> storage) {
        this.announcements = announcements;
        this.storage = storage;
    }

    static String key(Long id) {
        return "announcements/" + id;
    }

    @GetMapping
    public ResponseEntity<byte[]> image(@PathVariable Long id) {
        ObjectStorage s = storage.getIfAvailable();
        boolean approved = announcements.findById(id)
                .filter(a -> a.getStatus() == AnnouncementStatus.APPROVED)
                .isPresent();
        if (s == null || !approved) {
            throw notFound();
        }
        try {
            return s.get(key(id))
                    .map(o -> ResponseEntity.ok()
                            .contentType(MediaType.parseMediaType(o.contentType()))
                            .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
                            .body(o.content()))
                    .orElseThrow(AnnouncementImageController::notFound);
        } catch (SdkException e) {
            // Kho ảnh chưa chạy: tin vẫn đọc được, chỉ thiếu ảnh.
            log.warn("Không đọc được ảnh tin {} từ storage: {}", id, e.getMessage());
            throw notFound();
        }
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('ANNOUNCEMENT_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void upload(@PathVariable Long id, @RequestParam MultipartFile image) throws IOException {
        ObjectStorage s = storage.getIfAvailable();
        if (s == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chưa cấu hình lưu trữ ảnh");
        }
        if (!announcements.existsById(id)) {
            throw notFound();
        }
        byte[] bytes = image.getBytes();
        s.put(key(id), bytes, contentType(bytes));
    }

    /** Xét theo nội dung file, không tin Content-Type do client gửi. */
    private static String contentType(byte[] b) {
        if (b.length > 8 && b.length <= MAX_BYTES) {
            if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
                return "image/jpeg";
            }
            if ((b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
                return "image/png";
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Chỉ nhận ảnh JPEG hoặc PNG tối đa 5 MB");
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy ảnh");
    }
}
