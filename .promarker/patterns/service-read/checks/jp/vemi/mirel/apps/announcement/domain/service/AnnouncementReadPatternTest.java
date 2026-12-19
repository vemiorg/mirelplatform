package jp.vemi.mirel.apps.announcement.domain.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import jp.vemi.mirel.apps.announcement.domain.entity.Announcement;
import jp.vemi.mirel.apps.announcement.domain.entity.AnnouncementRead;
import jp.vemi.mirel.apps.announcement.domain.entity.AnnouncementTarget;
import jp.vemi.mirel.apps.announcement.domain.model.AnnouncementStatus;
import jp.vemi.mirel.apps.announcement.domain.model.TargetType;
import jp.vemi.mirel.apps.announcement.domain.repository.AnnouncementReadRepository;
import jp.vemi.mirel.apps.announcement.domain.repository.AnnouncementRepository;
import jp.vemi.mirel.apps.announcement.domain.repository.AnnouncementTargetRepository;

class AnnouncementReadPatternTest {
    @ParameterizedTest
    @CsvSource({
            "TENANT, tenant-a, tenant-b",
            "USER,   user-a,   user-b",
            "ROLE,   reader,   editor"
    })
    void onlyReadingAnEligibleAnnouncementReducesCount(TargetType type, String included, String excluded) {
        var posts = mock(AnnouncementRepository.class);
        var targets = mock(AnnouncementTargetRepository.class);
        var reads = mock(AnnouncementReadRepository.class);
        var service = new AnnouncementService(posts, targets, reads);

        when(posts.findPublishedAnnouncements(eq(AnnouncementStatus.PUBLISHED), any(Instant.class)))
                .thenReturn(List.of(post("first"), post("second")));
        when(targets.findByAnnouncementIdIn(List.of("first", "second")))
                .thenReturn(List.of(target("first", type, included), target("second", type, excluded)));
        when(reads.findByUserId("user-a"))
                .thenReturn(List.of())
                .thenReturn(List.of(read("second")))
                .thenReturn(List.of(read("first")));

        assertEquals(1L, service.getUnreadCount("user-a", "tenant-a", List.of("reader")), "neither read");
        assertEquals(1L, service.getUnreadCount("user-a", "tenant-a", List.of("reader")), "excluded read");
        assertEquals(0L, service.getUnreadCount("user-a", "tenant-a", List.of("reader")), "included read");
    }

    private static Announcement post(String id) {
        return Announcement.builder().announcementId(id).build();
    }

    private static AnnouncementTarget target(String id, TargetType type, String key) {
        return AnnouncementTarget.builder().announcementId(id).targetType(type).targetId(key).build();
    }

    private static AnnouncementRead read(String id) {
        return AnnouncementRead.builder().announcementId(id).userId("user-a").build();
    }
}
