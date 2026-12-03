package com.alleycrm.config;

/** 테스트 전용: 다른 패키지 테스트가 재시도 작업의 중복 방지 키를 정해 두고 돌 수 있게 한다 */
public final class DedupeTestSupport {

    private DedupeTestSupport() {
    }

    public static void withKey(String key, Runnable body) {
        AfterCommitDedupe.set(key);
        try {
            body.run();
        } finally {
            AfterCommitDedupe.clear();
        }
    }
}
