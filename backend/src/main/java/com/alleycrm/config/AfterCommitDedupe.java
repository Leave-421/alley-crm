package com.alleycrm.config;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * 재시도하는 커밋 뒤 작업이 지금 이 스레드에서 돌고 있으면 그 중복 방지 키를 알려 준다(개발 저장소 #467).
 * {@link AfterCommitTasks#runWithRetry}가 작업 본문을 도는 동안만 정해 두고, 알림 저장이 이 키를 함께 남긴다.
 * 키는 작업을 넘길 때 한 번 만들어 모든 시도가 같이 쓴다. 그래서 재시도로는 알림이 두 번 저장되지 않고,
 * 같은 내용의 이벤트가 나중에 따로 또 생기면(다시 거절 등) 키가 달라 정상으로 저장된다.
 */
public final class AfterCommitDedupe {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private AfterCommitDedupe() {
    }

    /** 지금 도는 재시도 작업의 키. 재시도 작업 밖이면 비어 있다 */
    public static Optional<String> currentKey() {
        return Optional.ofNullable(CURRENT.get());
    }

    /** null이면 지운다 */
    static void set(String key) {
        if (key == null) CURRENT.remove();
        else CURRENT.set(key);
    }

    static void clear() {
        CURRENT.remove();
    }

    /** 작업 하나(모든 시도)의 키: 작업 이름 + 무작위 UUID의 SHA-256, 16진 64자 */
    static String newKey(String task) {
        return keyOf(task, UUID.randomUUID());
    }

    static String keyOf(String task, Object salt) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest((task + "|" + salt).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
