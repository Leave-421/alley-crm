package com.alleycrm.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.TestcontainersConfiguration;
import com.alleycrm.account.AccountService;
import com.alleycrm.common.time.AppClock;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** F7/F6: 실제 HTTP 서버·로그인 세션·CSRF·MySQL을 거치는 회귀 검증. 배포 서버에는 연결하지 않는다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class OwnerApiRegressionTest {
    static final String PASSWORD = "password1";
    static final String SETTINGS = """
            {"slotMinutes":30,"capacityPerSlot":7,"maxPartySize":8,"bookingWindowDays":14,
             "cancelDeadlineHours":12,"lateCancelRefundRate":0.5,"depositPerPerson":1000}
            """;
    static final String COUPON = """
            {"benefitType":"percent_discount","discountPercent":10,"maxDiscountAmount":5000,
             "validDays":3,"totalQuantity":50}
            """;

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountService accounts;
    @Autowired AppClock clock;
    @Autowired ObjectMapper json;
    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping handlers;

    long region;
    long store;
    long customer;
    long reservation;
    long guestCustomer;
    String ownerLogin;
    String memberLogin;
    String associationLogin;

    @BeforeEach
    void seed() {
        clock.setTo(Instant.parse("2026-12-03T01:00:00Z"));
        jdbc.update("INSERT INTO region (name) VALUES ('F7 HTTP 검증 권역')");
        region = lastId();
        jdbc.update("""
                INSERT INTO store (region_id, name, category, alley, join_status, open_time, close_time)
                VALUES (?, 'F7 검증 가게', 'cafe', 'center', 'approved', '10:00', '22:00')
                """, region);
        store = lastId();
        String suffix = String.valueOf(System.nanoTime());
        ownerLogin = "f7owner" + suffix;
        memberLogin = "f7member" + suffix;
        associationLogin = "f7assoc" + suffix;
        accounts.createOwner(store, ownerLogin, PASSWORD);
        long member = accounts.signupCustomer(memberLogin, PASSWORD, "테스트회원", null, null).id();
        customer = jdbc.queryForObject("SELECT id FROM customer WHERE account_id = ?", Long.class, member);
        accounts.createAssociation(region, associationLogin, PASSWORD);
        reservation = reservation(customer);
    }

    @AfterEach
    void clean() {
        clock.reset();
        jdbc.update("DELETE FROM notification WHERE recipient_type = 'account' AND recipient_id IN "
                + "(SELECT id FROM account WHERE login_id IN (?, ?, ?))", ownerLogin, memberLogin, associationLogin);
        jdbc.update("DELETE FROM notification WHERE recipient_type = 'guest_reservation' AND recipient_id IN "
                + "(SELECT id FROM reservation WHERE store_id = ?)", store);
        jdbc.update("DELETE FROM wallet_tx WHERE wallet_id IN (SELECT id FROM wallet WHERE "
                + "(owner_type = 'store' AND owner_id = ?) OR (owner_type = 'customer' AND owner_id = ?) "
                + "OR (owner_type = 'fund' AND owner_id = ?)) OR reservation_id IN "
                + "(SELECT id FROM reservation WHERE store_id = ?)", store, customer, region, store);
        jdbc.update("DELETE FROM wallet WHERE (owner_type = 'store' AND owner_id = ?) "
                + "OR (owner_type = 'customer' AND owner_id = ?) OR (owner_type = 'fund' AND owner_id = ?)",
                store, customer, region);
        jdbc.update("DELETE FROM coupon_policy WHERE store_id = ?", store);
        jdbc.update("DELETE FROM reservation WHERE store_id = ?", store);
        jdbc.update("DELETE FROM visitor WHERE customer_id IN (?, ?)", customer, guestCustomer);
        jdbc.update("DELETE FROM customer WHERE id IN (?, ?)", customer, guestCustomer);
        jdbc.update("DELETE FROM account WHERE login_id IN (?, ?, ?)", ownerLogin, memberLogin, associationLogin);
        jdbc.update("DELETE FROM store WHERE id = ?", store);
        jdbc.update("DELETE FROM region WHERE id = ?", region);
    }

    @ParameterizedTest
    @ValueSource(strings = {"requested", "rejected", "withdrawn"})
    void F7_inactiveOwnersCannotReadOrMutateAnyOwnerEndpoint(String joinStatus) throws Exception {
        setStatus(joinStatus);
        try (HttpClient owner = login(ownerLogin)) {
            Map<String, Object> before = snapshot();
            List<String> violations = new ArrayList<>();
            List<String> checked = new ArrayList<>();
            for (var mapping : handlers.getHandlerMethods().keySet()) {
                for (String path : mapping.getPatternValues()) {
                    if (!path.startsWith("/api/v1/owner/") && !path.startsWith("/api/v1/coupon-events")
                            && !path.startsWith("/api/v1/wallets/me")) continue;
                    for (RequestMethod method : mapping.getMethodsCondition().getMethods()) {
                        String concrete = path.replaceAll("\\{[^}]+}", String.valueOf(reservation));
                        if (path.equals("/api/v1/owner/reservations")) concrete += "?date=2026-12-04";
                        if (path.equals("/api/v1/owner/referral-fees")) concrete += "?month=2026-12";
                        String body = path.endsWith("reservation-settings") ? SETTINGS
                                : path.equals("/api/v1/coupon-events") ? COUPON
                                : path.endsWith("/charge") ? "{\"amount\":1000}"
                                : path.endsWith("/cancel") ? "{\"reason\":\"권한 없는 취소\"}" : "{}";
                        var response = send(owner, method.name(), concrete, body);
                        String label = method + " " + path;
                        checked.add(label);
                        if (response.statusCode() != 403
                                || !"forbidden_role".equals(tree(response).path("error").path("code").asString())) {
                            violations.add(label + " -> " + response.statusCode());
                        }
                    }
                }
            }
            assertThat(checked).hasSizeGreaterThan(20);
            assertThat(violations).as("참여하지 않는 사장님에게 열린 경로").isEmpty();
            assertThat(snapshot()).as("설정·예약·쿠폰·잔액·거래·알림 변경 없음").isEqualTo(before);
            assertStatus(send(owner, "GET", "/api/v1/store-joins/mine", null), 200);
            assertStatus(send(owner, "GET", "/api/v1/auth/me", null), 200);
            assertStatus(send(owner, "GET", "/api/v1/notifications", null), 200);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"approved", "withdraw_requested"})
    void F7_participatingOwnersKeepExistingOperations(String joinStatus) throws Exception {
        setStatus(joinStatus);
        try (HttpClient owner = login(ownerLogin)) {
            for (String path : List.of("/api/v1/owner/reservations?date=2026-12-04",
                    "/api/v1/owner/reservations/" + reservation, "/api/v1/owner/reservation-settings",
                    "/api/v1/owner/referral-fees?month=2026-12", "/api/v1/owner/referral-stats",
                    "/api/v1/owner/customers", "/api/v1/owner/store/withdrawal/fees",
                    "/api/v1/coupon-events/benefit-types", "/api/v1/coupon-events/mine",
                    "/api/v1/wallets/me", "/api/v1/wallets/me/transactions")) {
                assertStatus(send(owner, "GET", path, null), 200);
            }
            assertStatus(send(owner, "PUT", "/api/v1/owner/reservation-settings", SETTINGS), 200);
            assertThat(jdbc.queryForObject("SELECT capacity_per_slot FROM store WHERE id = ?", Integer.class, store))
                    .isEqualTo(7);
            var created = send(owner, "POST", "/api/v1/coupon-events", COUPON);
            assertStatus(created, 201);
            assertStatus(send(owner, "POST", "/api/v1/coupon-events/" + tree(created).path("id").asString() + "/stop", "{}"), 200);
            var charged = send(owner, "POST", "/api/v1/wallets/me/charge", "{\"amount\":1000}");
            assertStatus(charged, 200);
            assertThat(tree(charged).path("balance").asLong()).isEqualTo(1000);
        }
    }

    @Test
    void F7_existingSessionReflectsApprovalAndFinalWithdrawalImmediately() throws Exception {
        try (HttpClient owner = login(ownerLogin)) {
            for (String state : List.of("approved", "withdraw_requested", "withdrawn", "requested", "approved")) {
                setStatus(state);
                int expected = Set.of("approved", "withdraw_requested").contains(state) ? 200 : 403;
                for (String path : List.of("/api/v1/owner/reservations?date=2026-12-04",
                        "/api/v1/coupon-events/mine", "/api/v1/wallets/me")) {
                    assertStatus(send(owner, "GET", path, null), expected);
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"approved", "withdraw_requested"})
    void F7_participatingOwnersCanVisitAndCancelExistingReservations(String joinStatus) throws Exception {
        setStatus(joinStatus);
        long another = reservation(customer);
        try (HttpClient owner = login(ownerLogin)) {
            var visited = send(owner, "POST", "/api/v1/owner/reservations/" + reservation + "/visit",
                    "{\"visitAmount\":30000}");
            assertStatus(visited, 200);
            assertThat(tree(visited).path("status").asString()).isEqualTo("visited");
            var canceled = send(owner, "POST", "/api/v1/owner/reservations/" + another + "/cancel",
                    "{\"reason\":\"재료 소진\"}");
            assertStatus(canceled, 200);
            assertThat(tree(canceled).path("cancelReason").asString()).isEqualTo("store_rejected");
            assertThat(jdbc.queryForObject("SELECT visit_amount FROM reservation WHERE id = ?", Integer.class, reservation))
                    .isEqualTo(30000);
            assertThat(jdbc.queryForObject("SELECT cancel_note FROM reservation WHERE id = ?", String.class, another))
                    .isEqualTo("재료 소진");
        }
    }

    @Test
    void F7_rejectedOwnerCanReapplyAndNonOwnersKeepTheirWallets() throws Exception {
        setStatus("rejected");
        try (HttpClient owner = login(ownerLogin)) {
            assertStatus(send(owner, "POST", "/api/v1/store-joins/mine/reapply", """
                    {"name":"재신청 가게","category":"cafe","alley":"center","address":"테스트 주소",
                     "openTime":"10:00","closeTime":"22:00","closedDays":[]}
                    """), 200);
            assertThat(jdbc.queryForObject("SELECT join_status FROM store WHERE id = ?", String.class, store))
                    .isEqualTo("requested");
        }
        try (HttpClient member = login(memberLogin); HttpClient association = login(associationLogin)) {
            assertStatus(send(member, "GET", "/api/v1/wallets/me", null), 200);
            assertStatus(send(member, "POST", "/api/v1/wallets/me/charge", "{\"amount\":1000}"), 200);
            assertStatus(send(association, "GET", "/api/v1/wallets/me", null), 200);
            assertStatus(send(association, "POST", "/api/v1/wallets/me/charge", "{\"amount\":1000}"), 403);
            for (HttpClient client : List.of(member, association)) {
                assertStatus(send(client, "GET", "/api/v1/owner/reservations?date=2026-12-04", null), 403);
                assertStatus(send(client, "POST", "/api/v1/coupon-events", COUPON), 403);
            }
        }
        try (HttpClient anonymous = client()) {
            assertStatus(send(anonymous, "GET", "/api/v1/owner/reservations?date=2026-12-04", null), 401);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void F6_ownerCancellationNotificationIncludesTypeAndReasonOverHttp(boolean guest) throws Exception {
        try (HttpClient owner = login(ownerLogin); HttpClient recipient = guest ? client() : login(memberLogin)) {
            long id = reservation;
            if (guest) {
                jdbc.update("INSERT INTO customer (type, name, phone) VALUES ('guest', '테스트비회원', '01077778888')");
                guestCustomer = lastId();
                id = reservation(guestCustomer);
                String no = jdbc.queryForObject("SELECT reservation_no FROM reservation WHERE id = ?", String.class, id);
                assertStatus(send(recipient, "POST", "/api/v1/guest/lookup",
                        json.writeValueAsString(Map.of("reservationNo", no, "phone", "01077778888"))), 200);
            }
            var canceled = send(owner, "POST", "/api/v1/owner/reservations/" + id + "/cancel",
                    "{\"reason\":\"재료 소진으로 영업을 마감합니다.\"}");
            assertStatus(canceled, 200);
            assertThat(tree(canceled).path("cancelReason").asString()).isEqualTo("store_rejected");
            assertThat(tree(canceled).path("cancelNote").asString()).isEqualTo("재료 소진으로 영업을 마감합니다.");
            var response = awaitCancellationNotification(recipient);
            assertStatus(response, 200);
            JsonNode items = tree(response).path("items");
            assertThat(items.size()).isEqualTo(1);
            assertThat(items.get(0).path("type").asString()).isEqualTo("reservation_canceled");
            assertThat(items.get(0).path("payload").path("reservationId").asString()).isEqualTo(String.valueOf(id));
            assertThat(items.get(0).path("payload").path("cancelNote").asString()).isEqualTo("재료 소진으로 영업을 마감합니다.");
            assertThat(items.get(0).path("payload").path("nextCourseReservationIds").isArray()).isTrue();
        }
    }

    private HttpResponse<String> awaitCancellationNotification(HttpClient recipient) throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        HttpResponse<String> response;
        do {
            response = send(recipient, "GET", "/api/v1/notifications", null);
            if (response.statusCode() != 200 || tree(response).path("items").size() > 0) return response;
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        return response;
    }

    private Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("store", jdbc.queryForMap("SELECT * FROM store WHERE id = ?", store));
        result.put("reservations", jdbc.queryForList("SELECT * FROM reservation WHERE store_id = ? ORDER BY id", store));
        result.put("coupons", jdbc.queryForList("SELECT * FROM coupon_policy WHERE store_id = ? ORDER BY id", store));
        result.put("wallets", jdbc.queryForList("SELECT * FROM wallet WHERE owner_type = 'store' AND owner_id = ? ORDER BY id", store));
        result.put("transactions", jdbc.queryForList("SELECT t.* FROM wallet_tx t JOIN wallet w ON w.id = t.wallet_id "
                + "WHERE w.owner_type = 'store' AND w.owner_id = ? ORDER BY t.id", store));
        result.put("notifications", jdbc.queryForList("SELECT * FROM notification WHERE recipient_type = 'account' "
                + "AND recipient_id IN (SELECT id FROM account WHERE login_id IN (?, ?)) ORDER BY id", ownerLogin, memberLogin));
        return result;
    }

    private HttpClient client() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(5)).build();
    }

    private HttpClient login(String login) throws Exception {
        HttpClient client = client();
        assertStatus(send(client, "POST", "/api/v1/auth/login",
                json.writeValueAsString(Map.of("loginId", login, "password", PASSWORD))), 200);
        return client;
    }

    private HttpResponse<String> send(HttpClient client, String method, String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(10));
        if (!method.equals("GET")) {
            JsonNode csrf = tree(send(client, "GET", "/api/v1/csrf", null));
            // SPA 모드 헤더는 응답 본문의 마스킹된 토큰이 아니라 브라우저 쿠키의 원문을 보낸다.
            CookieManager cookies = (CookieManager) client.cookieHandler().orElseThrow();
            String token = cookies.getCookieStore().getCookies().stream()
                    .filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                    .findFirst().orElseThrow().getValue();
            request.header(csrf.path("headerName").asString(), token);
        }
        return client.send(request.header("Content-Type", "application/json")
                .method(method, method.equals("GET") ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body == null ? "{}" : body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private void assertStatus(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as("%s %s", response.request().method(), response.uri().getPath()).isEqualTo(status);
    }

    private JsonNode tree(HttpResponse<String> response) { return json.readTree(response.body()); }
    private void setStatus(String status) { jdbc.update("UPDATE store SET join_status = ? WHERE id = ?", status, store); }
    private long lastId() { return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class); }
    private long reservation(long customerId) {
        jdbc.update("""
                INSERT INTO reservation (reservation_no, store_id, customer_id, start_at, party_size, status,
                                         requested_at, confirmed_at)
                VALUES (?, ?, ?, '2026-12-04 03:00:00', 2, 'confirmed', '2026-12-03 00:00:00', '2026-12-03 00:00:00')
                """, "F" + System.nanoTime() % 10_000_000L, store, customerId);
        return lastId();
    }
}
