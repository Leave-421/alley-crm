package com.alleycrm.common.db;

import org.hibernate.dialect.DatabaseVersion;
import org.hibernate.dialect.MySQLDialect;
import org.hibernate.dialect.lock.internal.MySQLLockingSupport;
import org.hibernate.dialect.lock.spi.LockingSupport;
import org.hibernate.engine.jdbc.dialect.spi.DialectResolutionInfo;

/**
 * 배포 DB(TiDB) 전용 방언. TiDB는 MySQL 8.0으로 자신을 알리지만 {@code SELECT ... FOR UPDATE OF 별칭}을 지원하지 않는다
 * (별칭을 테이블 이름으로 읽어 "Table 'r1_0' doesn't exist"). 그래서 JPA 행 잠금(예약 취소 · 방문 처리 · 변경 · 자동 취소의
 * findForUpdate 등)이 전부 실패한다. 잠금 문구만 {@code OF} 없는 MySQL 5.7 방식({@code FOR UPDATE})으로 쓰고 나머지는
 * MySQL 8 방언 그대로다. 단일 테이블 잠금이라 잠그는 행은 같다.
 * <p>
 * prod 프로필에서만 쓴다({@code application-prod.yml}). 로컬 · 테스트(MySQL 8.4)는 기본 방언.
 */
public class TiDBCompatibleDialect extends MySQLDialect {

    private static final LockingSupport LOCKING = new MySQLLockingSupport(DatabaseVersion.make(5, 7));

    public TiDBCompatibleDialect() {
        super();
    }

    public TiDBCompatibleDialect(DialectResolutionInfo info) {
        super(info);
    }

    @Override
    public LockingSupport getLockingSupport() {
        return LOCKING;
    }

    @Override
    protected boolean supportsAliasLocks() {
        return false;
    }
}
