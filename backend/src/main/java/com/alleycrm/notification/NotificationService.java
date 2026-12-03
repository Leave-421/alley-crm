package com.alleycrm.notification;

import com.alleycrm.account.AccountRole;
import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import com.alleycrm.config.AfterCommitDedupe;
import com.alleycrm.customer.CustomerService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 알림을 만들고 읽는 단 한 곳(C14). 다른 기능은 이벤트를 내보내고, 커밋 뒤 리스너가 여기를 부른다.
 * payload에는 화면 이동용 ID와 값만 넣는다(손님 개인정보 · 보낸 가게 금지, FR-CUS-05).
 */
@Service
public class NotificationService {

    private static final TypeReference<Map<String, Object>> PAYLOAD_TYPE = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ObjectMapper json;
    private final CustomerService customers;
    private final ApplicationEventPublisher events;

    NotificationService(JdbcTemplate jdbc, Clock clock, ObjectMapper json, CustomerService customers,
                        ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.json = json;
        this.customers = customers;
        this.events = events;
    }

    /** 회원 · 사장님 계정에게 */
    @Transactional
    public void notifyAccount(long accountId, String type, Map<String, Object> payload) {
        insert(NotificationType.RECIPIENT_ACCOUNT, accountId, type, payload);
    }

    /**
     * 상인회 쿠폰 행사 알림을 AfterCommitTasks가 연 트랜잭션에서 회원 계정 전체에 저장한다.
     * 재시도 작업 안이면 중복 방지 키를 함께 남기고, 같은 키로 이미 저장된 회원은 건너뛴다(#467).
     * 커밋이 됐는지 불분명한 실패 뒤 다시 돌아도 회원마다 한 건만 남고, 그 사이 가입한 회원만 새로 채운다.
     * 키가 없으면(재시도 밖) {@code n.dedupe_key = NULL}이 참이 되지 않아 전원에게 저장한다.
     */
    int notifyAssociationCouponOpened(long eventId) {
        LocalDateTime createdAt = now();
        String payload = json.writeValueAsString(Map.of("associationCouponEventId", String.valueOf(eventId)));
        String dedupeKey = AfterCommitDedupe.currentKey().orElse(null);
        return jdbc.update("""
                INSERT INTO notification (recipient_type, recipient_id, type, payload, created_at, dedupe_key)
                SELECT ?, a.id, ?, ?, ?, ?
                FROM account a
                WHERE a.role = ?
                  AND NOT EXISTS (SELECT 1 FROM notification n
                                  WHERE n.recipient_type = ? AND n.recipient_id = a.id AND n.type = ? AND n.dedupe_key = ?)
                """, NotificationType.RECIPIENT_ACCOUNT, NotificationType.ASSOCIATION_COUPON_OPENED,
                payload, createdAt, dedupeKey, AccountRole.CUSTOMER,
                NotificationType.RECIPIENT_ACCOUNT, NotificationType.ASSOCIATION_COUPON_OPENED, dedupeKey);
    }

    /** 비회원 예약에게(비회원 예약 조회 제한 세션에서 본다, C13) */
    @Transactional
    public void notifyGuestReservation(long reservationId, String type, Map<String, Object> payload) {
        insert(NotificationType.RECIPIENT_GUEST_RESERVATION, reservationId, type, payload);
    }

    /** 예약한 손님에게: 회원이면 그 계정, 비회원이면 그 예약(FR-NTF-02) */
    @Transactional
    public void notifyReservationCustomer(long reservationId, long customerId, String type, Map<String, Object> payload) {
        customers.memberAccountId(customerId).ifPresentOrElse(
                accountId -> notifyAccount(accountId, type, payload),
                () -> notifyGuestReservation(reservationId, type, payload));
    }

    /** 그 예약에 대해 이 종류의 알림을 이미 만들었는지(payload.reservationId 기준) */
    @Transactional(readOnly = true)
    boolean existsForReservation(String type, long reservationId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM notification
                               WHERE type = ? AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.reservationId')) = ?)
                """, Boolean.class, type, String.valueOf(reservationId)));
    }

    /** 계정의 알림, 최근 것부터 */
    @Transactional(readOnly = true)
    public List<Notification> pageForAccount(long accountId, int page, int size) {
        return page(NotificationType.RECIPIENT_ACCOUNT, List.of(accountId), page, size);
    }

    @Transactional(readOnly = true)
    public Counts countsForAccount(long accountId) {
        return counts(NotificationType.RECIPIENT_ACCOUNT, List.of(accountId));
    }

    /** 받은 사람만 읽음 처리할 수 있다. 남의 알림은 존재를 숨기고 404. 이미 읽었으면 처음 시각을 유지한다. */
    @Transactional
    public void markAccountNotificationRead(long accountId, long notificationId) {
        markRead(NotificationType.RECIPIENT_ACCOUNT, List.of(accountId), notificationId);
    }

    /** 비회원 예약 조회 제한 세션(C13): 그 세션이 다루는 예약들의 알림, 최근 것부터 */
    @Transactional(readOnly = true)
    public List<Notification> pageForGuestReservations(List<Long> reservationIds, int page, int size) {
        return page(NotificationType.RECIPIENT_GUEST_RESERVATION, reservationIds, page, size);
    }

    @Transactional(readOnly = true)
    public Counts countsForGuestReservations(List<Long> reservationIds) {
        return counts(NotificationType.RECIPIENT_GUEST_RESERVATION, reservationIds);
    }

    /** 그 세션 예약의 알림이 아니면 404. */
    @Transactional
    public void markGuestNotificationRead(List<Long> reservationIds, long notificationId) {
        markRead(NotificationType.RECIPIENT_GUEST_RESERVATION, reservationIds, notificationId);
    }

    private List<Notification> page(String recipientType, List<Long> recipientIds, int page, int size) {
        if (recipientIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
                SELECT id, type, payload, read_at, created_at FROM notification
                WHERE recipient_type = ? AND recipient_id IN (%s)
                ORDER BY created_at DESC, id DESC
                LIMIT ? OFFSET ?
                """.formatted(placeholders(recipientIds)), rowMapper(),
                args(recipientType, recipientIds, size, (long) page * size));
    }

    private Counts counts(String recipientType, List<Long> recipientIds) {
        if (recipientIds.isEmpty()) {
            return new Counts(0, 0);
        }
        return jdbc.queryForObject("""
                SELECT COUNT(*) AS total, COALESCE(SUM(read_at IS NULL), 0) AS unread FROM notification
                WHERE recipient_type = ? AND recipient_id IN (%s)
                """.formatted(placeholders(recipientIds)),
                (rs, i) -> new Counts(rs.getLong("total"), rs.getLong("unread")), args(recipientType, recipientIds));
    }

    private void markRead(String recipientType, List<Long> recipientIds, long notificationId) {
        Integer mine = recipientIds.isEmpty() ? Integer.valueOf(0) : jdbc.queryForObject("""
                SELECT COUNT(*) FROM notification WHERE id = ? AND recipient_type = ? AND recipient_id IN (%s)
                """.formatted(placeholders(recipientIds)), Integer.class,
                args(notificationId, recipientType, recipientIds));
        if (mine == null || mine == 0) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        jdbc.update("UPDATE notification SET read_at = ? WHERE id = ? AND read_at IS NULL", now(), notificationId);
    }

    /** IN 절의 자리표시자. 값은 항상 매개변수로 바인딩한다. */
    private static String placeholders(List<Long> ids) {
        return String.join(", ", Collections.nCopies(ids.size(), "?"));
    }

    /** 앞 값 · ID 목록 · 뒤 값을 바인딩 순서대로 편다. */
    private static Object[] args(Object... parts) {
        List<Object> out = new ArrayList<>();
        for (Object part : parts) {
            if (part instanceof List<?> list) {
                out.addAll(list);
            } else {
                out.add(part);
            }
        }
        return out.toArray();
    }

    /**
     * 저장하고, 커밋 뒤 실시간 전달(C15 OwnerNotificationStream)이 받도록 이벤트를 내보낸다.
     * 재시도하는 커밋 뒤 작업 안이면 중복 방지 키를 함께 남기고, 같은 키로 이미 저장된 알림이면 건너뛴다(#467).
     */
    private void insert(String recipientType, long recipientId, String type, Map<String, Object> payload) {
        Map<String, Object> body = payload == null ? Map.of() : payload;
        LocalDateTime createdAt = now();
        String dedupeKey = AfterCommitDedupe.currentKey().orElse(null);
        try {
            jdbc.update("""
                    INSERT INTO notification (recipient_type, recipient_id, type, payload, created_at, dedupe_key)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, recipientType, recipientId, type, json.writeValueAsString(body), createdAt, dedupeKey);
        } catch (DuplicateKeyException e) {
            // 같은 작업 · 같은 이벤트로 이미 저장했다(재시도). 이 문장만 실패하고 트랜잭션은 계속 쓸 수 있다.
            // 바뀐 행 수로 판단하지 않는다: MySQL 드라이버 기본값은 ON DUPLICATE KEY UPDATE에서도 찾은 행 수(1)를 돌려준다
            if (dedupeKey == null) throw e;
            return;
        }
        long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class); // 같은 트랜잭션 · 같은 연결
        events.publishEvent(new NotificationStoredEvent(recipientType, recipientId,
                new Notification(id, type, body, null, createdAt.toInstant(ZoneOffset.UTC))));
    }

    /** 알림 한 건이 저장됨(커밋 전). 받는 쪽은 커밋 뒤에 쓴다 */
    record NotificationStoredEvent(String recipientType, long recipientId, Notification notification) {
    }

    private RowMapper<Notification> rowMapper() {
        return (rs, i) -> {
            String payload = rs.getString("payload");
            LocalDateTime readAt = rs.getObject("read_at", LocalDateTime.class);
            return new Notification(
                    rs.getLong("id"),
                    rs.getString("type"),
                    payload == null ? Map.of() : json.readValue(payload, PAYLOAD_TYPE),
                    readAt == null ? null : readAt.toInstant(ZoneOffset.UTC),
                    rs.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC));
        };
    }

    /** DB 시각은 UTC 벽시계. 시연 시계(D18)를 따른다 */
    private LocalDateTime now() {
        return LocalDateTime.ofInstant(Instant.now(clock), ZoneOffset.UTC);
    }

    public record Notification(long id, String type, Map<String, Object> payload, Instant readAt, Instant createdAt) {
    }

    public record Counts(long total, long unread) {
    }
}
