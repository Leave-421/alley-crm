package com.alleycrm.seed;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 시드 · 시연 데이터를 한 번에 초기화하고 다시 넣는다(00-backlog 「같이 쓰는 것 규칙」, 담당 E).
 *
 * <pre>
 * # 검사만 (dry-run, 아무것도 지우지 않음)
 * .\gradlew.bat bootRun --args="--spring.profiles.active=seed"
 * # 로컬 DB를 지우고 다시 넣기
 * .\gradlew.bat bootRun --args="--spring.profiles.active=seed --seed.confirm=reset-all-data"
 * </pre>
 *
 * 넣는 순서: ① 초기화(참조 역순) → ② 권역 · 가게 15곳(E1) → ③ 시연용 고정 계정: 손님 · 사장님 · 상인회(#141) → ④ 공공데이터(E2)
 * → ⑤ 가상 데이터 1: 손님 · 예약 · 취소 · 방문(E16) → ⑥ 가상 데이터 2: 노출 · 코스 제안 · 소개 · 쿠폰 사례(E17).
 *
 * <p>초기화 · 적재:
 * <ul>
 *   <li><b>한 트랜잭션</b>({@link SeedLoader}): 중간에 실패하면 지운 것까지 모두 롤백한다. 그래서 MySQL {@code TRUNCATE}
 *       (암묵적 커밋)와 {@code ALTER TABLE ... AUTO_INCREMENT}를 쓰지 않고 {@code DELETE}로 지운다.
 *       ID는 실행마다 달라지므로 가상 데이터는 DB ID가 아니라 시드 코드(S01 등)로 가게를 가리킨다.</li>
 *   <li><b>참조 무결성</b>({@link SeedTableCleaner}): {@code FOREIGN_KEY_CHECKS}를 끄지 않고, 실제 DB의 외래 키에서
 *       지울 순서를 매번 계산한다. {@code flyway_schema_history}는 지우지 않는다.</li>
 *   <li><b>중복 실행</b>: MySQL 이름 잠금({@code GET_LOCK})으로 같은 DB에 실행기가 동시에 둘 돌면 뒤의 것은 바로 실패한다.
 *       차례로 다시 돌리면 매번 전부 지우고 같은 파일로 넣으므로 결과가 같다(ID 제외).</li>
 *   <li><b>주의</b>: 로컬 DB의 모든 데이터(직접 만든 계정 포함)를 지운다. 웹 서버가 같은 DB를 쓰는 중에는 돌리지 않는다.</li>
 * </ul>
 */
@Component
@Profile("seed")
@EnableConfigurationProperties(SeedProperties.class)
class SeedRunner {

    private static final Logger log = LoggerFactory.getLogger(SeedRunner.class);

    private final Environment environment;
    private final DataSource dataSource;
    private final SeedProperties properties;
    private final SeedLoader loader;
    private final ConfigurableApplicationContext context;

    SeedRunner(Environment environment, DataSource dataSource, SeedProperties properties, SeedLoader loader,
            ConfigurableApplicationContext context) {
        this.environment = environment;
        this.dataSource = dataSource;
        this.properties = properties;
        this.loader = loader;
        this.context = context;
    }

    @EventListener(ApplicationStartedEvent.class)
    void run() {
        seed();
        if (properties.closeAfterRun()) {
            // Flyway 적용 뒤, 일반 Runner를 호출하기 전에 닫아 시드 전용 실행에서 예약 전환 등이 돌지 않게 한다.
            SpringApplication.exit(context);
        }
    }

    private void seed() {
        String jdbcUrl = jdbcUrl();
        List<String> profiles = Arrays.asList(environment.getActiveProfiles());
        // 판단 전에 대상부터 남긴다: 거부되는 경우에도 어느 DB를 보고 있었는지 로그로 확인할 수 있게(비밀번호 · 쿼리 문자열은 남기지 않는다)
        log.info("[seed] 대상 DB {} · 프로필 {}", SeedSafetyGuard.describeTarget(jdbcUrl), profiles);
        SeedSafetyGuard.Mode mode = SeedSafetyGuard.decide(profiles, properties.confirm(), jdbcUrl);
        log.info("[seed] 모드 {}", mode == SeedSafetyGuard.Mode.DRY_RUN
                ? "dry-run(검사만, DB를 바꾸지 않음)" : "초기화 후 다시 넣기(flyway_schema_history 말고 모든 표를 비움)");

        SeedRegionData regionStores = SeedDataLoader.loadRegionStores();
        SeedDataValidator.validate(regionStores);
        int publicStatRows = PublicStatFile.load().size(); // 검사도 여기서 한다(dry-run 포함)
        logPlan(regionStores);
        log.info("[seed] 공공데이터 기본값 {}행 ({})", publicStatRows, PublicStatFile.LOCATION);

        if (mode == SeedSafetyGuard.Mode.DRY_RUN) {
            SeedMenuData menus = SeedMenuDataLoader.load(regionStores);
            log.info("[seed] 대표 메뉴 입력 검증: 가게 {}곳", menus.stores().size());
            log.info("[seed] dry-run: 검사만 했고 DB는 바꾸지 않았습니다. 다시 넣으려면 --seed.confirm={} 를 주세요.",
                    SeedSafetyGuard.CONFIRM_TOKEN);
            return;
        }
        SeedLoader.Result result = loader.resetAndLoad(regionStores);
        log.info("[seed] 지운 표 {}개 {}", result.clearedTables().size(), result.clearedTables());
        log.info("[seed] 권역 1개, 가게 {}곳을 넣었습니다.", result.regionStores().storeIdsByCode().size());
        log.info("[seed] 대표 메뉴: 가게 {}곳", result.menuStores());
        log.info("[seed] 시연 계정 {}", result.demoAccounts());
        log.info("[seed] 공공데이터 기본값 {}행", result.publicStats());
        DemoPeriod period = result.period();
        log.info("[seed] 가상 데이터 기간: 지난 기록 {} ~ {}, 오늘 {}(서버 시계 기준)", period.start(), period.end(), period.today());
        DemoReservationSeeder.Result demo = result.demoReservations();
        log.info("[seed] 가상 손님 {}명, 예약 {}건(방문 {} · 취소 {})", demo.customers(), demo.reservations(), demo.visited(),
                demo.canceled());
        DemoCourseSeeder.Result course = result.demoCourses();
        log.info("[seed] 방문자 {}명, 추천 노출 {}건, 정식 코스 제안 {}건, 코스 예약 {}건, 소개 수수료 {}건 {}원, 정산 확정 {}달",
                course.visitors(), course.exposures(), course.proposals(), course.courseReservations(),
                course.referralFees(), course.totalFee(), course.confirmedSettlements());
        DemoCouponSeeder.Result coupon = result.demoCoupons();
        log.info("[seed] 쿠폰 행사 {}개, 쿠폰 {}장 {}(출처 없음), 반복 발급 제한 노출 {}건", coupon.events(), coupon.coupons(), coupon.byCase(),
                coupon.blockedRevisits());
        DemoUpcomingSeeder.Result upcoming = result.demoUpcoming();
        log.info("[seed] 다가올 예약 {}건(신청 {} · 확정 {}, 변경 신청 {} · 지연 입력 {}), 방문 신고 {}건(사장님 알림 {}건)",
                upcoming.reservations(), upcoming.requested(), upcoming.confirmed(), upcoming.changeRequests(),
                upcoming.delays(), upcoming.reports(), upcoming.ownerNotifications());
        DemoClosureSeeder.Result closures = result.demoClosures();
        log.info("[seed] 휴업 · 운영 중단 사례 {}, 휴업 취소 {}건 · 환불 {}원, 운영 중단으로 적용 취소된 쿠폰 {}장", closures.cases(), closures.canceled(),
                closures.refunded(), closures.closedCouponsCanceled());
        log.info("[seed] 평일 오늘의 코스 보완 방문 {}건", result.todayCourseVisits());
        DemoShowcaseSeeder.Result showcase = result.demoShowcase();
        log.info("[seed] 시연 화면 보강: 시연 손님 지난 방문 {}건 · 가게 쿠폰 {}장 · 상인회 행사 {} · 알림 {}건", showcase.pastVisits(),
                showcase.storeCoupons(), showcase.associationEvent() ? "1건" : "없음", showcase.notifications());
        log.info("[seed] 공동 기금 여유: 소개 방문 {}건을 이어 수수료 {}원 추가", showcase.referralsAdded(), showcase.fundAdded());
    }

    private void logPlan(SeedRegionData data) {
        Map<SeedAlley, List<SeedRegionData.Store>> byAlley = data.stores().stream()
                .collect(Collectors.groupingBy(SeedRegionData.Store::alley));
        log.info("[seed] 권역 '{}', 참여 가게 {}곳", data.regionName(), data.stores().size());
        for (SeedAlley alley : SeedAlley.values()) {
            String stores = byAlley.getOrDefault(alley, List.of()).stream()
                    .sorted(Comparator.comparingInt(SeedRegionData.Store::mapX))
                    .map(s -> s.code() + " " + s.name() + "(" + s.category().label() + ")")
                    .collect(Collectors.joining(", "));
            log.info("[seed]  {}: {}", alley.label(), stores);
        }
    }

    private String jdbcUrl() {
        try (Connection connection = dataSource.getConnection()) {
            return connection.getMetaData().getURL();
        } catch (SQLException e) {
            throw new IllegalStateException("시드 대상 DB에 연결하지 못했습니다.", e);
        }
    }
}
