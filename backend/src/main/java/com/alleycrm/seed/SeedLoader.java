package com.alleycrm.seed;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 시드 · 시연 데이터를 한 트랜잭션에서 지우고 다시 넣는다. 중간에 실패하면 지운 것까지 모두 롤백된다.
 * 같은 DB에 두 실행기가 동시에 돌지 않도록 MySQL 이름 잠금을 잡는다.
 *
 * <p>넣는 순서: ① 초기화 → ② 권역 · 가게(E1) → ③ 시연용 고정 계정(#141, {@link DemoAccountSeeder})
 * → ④ 공공데이터 기본값(E2, {@link PublicStatSeeder}) → ⑤ 가상 데이터 1: 손님 · 예약 · 취소 · 방문(E16, {@link DemoReservationSeeder}).
 * → ⑥ 가상 데이터 2: 방문자 · 노출 · 정식 코스 제안 · 코스 연결 · 소개 수수료 · 정산(E17, {@link DemoCourseSeeder})
 * → ⑦ 쿠폰 시연 사례(E17, {@link DemoCouponSeeder}) → ⑧ 다가올 예약 · 방문 신고(#315, {@link DemoUpcomingSeeder}).
 *
 * <p>가상 데이터의 기간은 서버 시계({@link Clock} 빈, 시연에서 앞당긴 시각 포함)로 정한다: 오늘 = 지금의 운영 시간대 날짜,
 * 지난 기록은 어제까지 91일({@link DemoPeriod}), 다가올 예약은 오늘부터.
 */
@Component
@Profile("seed")
class SeedLoader {

    static final String LOCK_NAME = "alley_crm_seed";

    private final JdbcTemplate jdbc;
    private final SeedTableCleaner cleaner;
    private final RegionStoreSeeder regionStores;
    private final DemoMenuSeeder demoMenus;
    private final DemoAccountSeeder demoAccounts;
    private final PublicStatSeeder publicStats;
    private final DemoReservationSeeder demoReservations;
    private final DemoShowcaseSeeder demoShowcase;
    private final DemoCourseSeeder demoCourses;
    private final DemoCouponSeeder demoCoupons;
    private final DemoUpcomingSeeder demoUpcoming;
    private final DemoClosureSeeder demoClosures;
    private final Clock clock;

    SeedLoader(JdbcTemplate jdbc, SeedTableCleaner cleaner, RegionStoreSeeder regionStores, DemoMenuSeeder demoMenus,
            DemoAccountSeeder demoAccounts,
            PublicStatSeeder publicStats, DemoReservationSeeder demoReservations, DemoCourseSeeder demoCourses,
            DemoCouponSeeder demoCoupons, DemoUpcomingSeeder demoUpcoming, DemoClosureSeeder demoClosures, DemoShowcaseSeeder demoShowcase, Clock clock) {
        this.jdbc = jdbc;
        this.cleaner = cleaner;
        this.regionStores = regionStores;
        this.demoMenus = demoMenus;
        this.demoAccounts = demoAccounts;
        this.publicStats = publicStats;
        this.demoReservations = demoReservations;
        this.demoCourses = demoCourses;
        this.demoCoupons = demoCoupons;
        this.demoUpcoming = demoUpcoming;
        this.demoClosures = demoClosures;
        this.demoShowcase = demoShowcase;
        this.clock = clock;
    }

    record Result(List<String> clearedTables, RegionStoreSeeder.Result regionStores, int menuStores, List<String> demoAccounts,
            int publicStats, DemoReservationSeeder.Result demoReservations, DemoCourseSeeder.Result demoCourses,
            DemoCouponSeeder.Result demoCoupons, DemoPeriod period, DemoUpcomingSeeder.Result demoUpcoming,
            DemoClosureSeeder.Result demoClosures, int todayCourseVisits,
            DemoShowcaseSeeder.Result demoShowcase) {
    }

    @Transactional
    public Result resetAndLoad(SeedRegionData regionStoreData) {
        SeedMenuData menuData = SeedMenuDataLoader.load(regionStoreData);
        acquireLock();
        try {
            Instant now = clock.instant();
            DemoPeriod period = DemoPeriod.at(now);
            List<String> cleared = cleaner.deleteAll();
            RegionStoreSeeder.Result stores = regionStores.insert(regionStoreData);
            demoMenus.populate(menuData, stores.storeIdsByCode());
            List<String> accounts = demoAccounts.insert(stores);
            int stats = publicStats.insert(PublicStatFile.load());
            DemoReservationSeeder.Result reservations = demoReservations.insert(regionStoreData, stores, period);
            DemoCourseSeeder.Result courses = demoCourses.insert(regionStoreData, stores, reservations);
            DemoCouponSeeder.Result coupons = demoCoupons.insert(regionStoreData, stores, reservations, courses);
            DemoUpcomingSeeder.Result upcoming = demoUpcoming.insert(regionStoreData, stores, reservations, now);
            // 다가올 예약과 쿠폰을 넣은 뒤 실제 서비스 경로로 휴업 사례를 만들고, 영업 중인 가게에만 방문 동선을 보완한다.
            DemoClosureSeeder.Result closures = demoClosures.insert(stores, now);
            int todayCourseVisits = demoReservations.addShowcaseVisits(regionStoreData, stores, reservations);
            // 마지막: 시연 계정 화면(지난 방문 · 쿠폰함 · 상인회 행사 · 알림함)이 비어 보이지 않게 채운다
            DemoShowcaseSeeder.Result showcase = demoShowcase.insert(stores, now);
            return new Result(cleared, stores, menuData.stores().size(), accounts, stats, reservations, courses,
                    coupons, period, upcoming, closures, todayCourseVisits, showcase);
        } finally {
            releaseLock();
        }
    }

    /** 트랜잭션과 같은 연결에서 잡는다. 이미 다른 연결이 잡고 있으면 기다리지 않고 실패한다. */
    private void acquireLock() {
        Integer acquired = jdbc.queryForObject("SELECT GET_LOCK(?, 0)", Integer.class, LOCK_NAME);
        if (acquired == null || acquired != 1) {
            throw new IllegalStateException("다른 시드 실행이 같은 DB에서 진행 중입니다. 끝난 뒤 다시 실행하세요.");
        }
    }

    private void releaseLock() {
        jdbc.queryForObject("SELECT RELEASE_LOCK(?)", Integer.class, LOCK_NAME);
    }
}
