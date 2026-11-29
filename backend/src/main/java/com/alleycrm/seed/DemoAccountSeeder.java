package com.alleycrm.seed;

import com.alleycrm.account.AccountPrincipal;
import com.alleycrm.account.AccountService;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * ③ 시연용 고정 계정 3개(FR-AUTH-05, #141). 아이디는 고정, 비밀번호는 환경 변수(루트 .env)로만 받는다.
 * 계정은 C의 {@link AccountService}로 만든다(해시 · 아이디 중복 검사 그대로). 비밀번호가 비어 있으면 그 계정은 건너뛴다.
 *
 * <p>회원가입 경로는 실제 가입과 같아 손님 정보를 실제 운영 데이터({@code real})로 만든다. 시연 손님은 시연용 가상 데이터라
 * 방금 만든 그 계정의 손님 행만 {@code demo}로 고친다(NFR-10 #3). 회원가입 공통 로직(C)과 다른 회원의 출처는 건드리지 않는다.
 */
@Component
@Profile("seed")
class DemoAccountSeeder {

    private static final Logger log = LoggerFactory.getLogger(DemoAccountSeeder.class);

    static final String CUSTOMER_LOGIN_ID = "democustomer";
    static final String OWNER_LOGIN_ID = "demoowner";
    static final String ASSOCIATION_LOGIN_ID = "demoassoc";
    /** 사장님 계정의 가게. shortcut: B 확인 전 잠정값(카페 S01), 확정되면 이 값만 바꾼다. */
    static final String OWNER_STORE_CODE = "S01";

    private final AccountService accounts;
    private final JdbcTemplate jdbc;
    private final String customerPassword;
    private final String ownerPassword;
    private final String associationPassword;

    DemoAccountSeeder(AccountService accounts, JdbcTemplate jdbc,
            @Value("${DEMO_CUSTOMER_PASSWORD:}") String customerPassword,
            @Value("${DEMO_OWNER_PASSWORD:}") String ownerPassword,
            @Value("${DEMO_ASSOCIATION_PASSWORD:}") String associationPassword) {
        this.accounts = accounts;
        this.jdbc = jdbc;
        this.customerPassword = customerPassword;
        this.ownerPassword = ownerPassword;
        this.associationPassword = associationPassword;
    }

    /** 만든 계정의 아이디 목록. */
    List<String> insert(RegionStoreSeeder.Result regionStores) {
        List<String> created = new ArrayList<>();
        if (ready(CUSTOMER_LOGIN_ID, customerPassword, "DEMO_CUSTOMER_PASSWORD")) {
            AccountPrincipal customer = accounts.signupCustomer(CUSTOMER_LOGIN_ID, customerPassword, "시연 손님", "female",
                    "age_30s");
            markDemoCustomer(customer.id());
            created.add(CUSTOMER_LOGIN_ID);
        }
        if (ready(OWNER_LOGIN_ID, ownerPassword, "DEMO_OWNER_PASSWORD")) {
            Long storeId = regionStores.storeIdsByCode().get(OWNER_STORE_CODE);
            if (storeId == null) {
                throw new IllegalStateException("시연 사장님 계정의 가게 " + OWNER_STORE_CODE + "가 시드에 없습니다.");
            }
            accounts.createOwner(storeId, OWNER_LOGIN_ID, ownerPassword); // 시드 가게는 가입 승인 상태로 들어간다
            created.add(OWNER_LOGIN_ID);
        }
        if (ready(ASSOCIATION_LOGIN_ID, associationPassword, "DEMO_ASSOCIATION_PASSWORD")) {
            accounts.createAssociation(regionStores.regionId(), ASSOCIATION_LOGIN_ID, associationPassword);
            created.add(ASSOCIATION_LOGIN_ID);
        }
        return created;
    }

    /** 이 계정의 회원 손님 행 하나만 시연용 가상 데이터로 표시한다. 하나가 아니면 시드를 멈춘다(다른 행을 잘못 고치지 않게). */
    private void markDemoCustomer(long accountId) {
        int updated = jdbc.update("UPDATE customer SET data_source = ? WHERE account_id = ? AND type = 'member'",
                DemoReservationSeeder.DEMO, accountId);
        if (updated != 1) {
            throw new IllegalStateException("시연 손님 계정의 손님 정보가 1건이 아닙니다: " + updated);
        }
    }

    private static boolean ready(String loginId, String password, String envName) {
        if (password == null || password.isBlank()) {
            log.warn("[seed] {} 계정을 건너뜁니다: 환경 변수 {}가 비어 있습니다.", loginId, envName);
            return false;
        }
        return true;
    }
}
