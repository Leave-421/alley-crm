package com.alleycrm.store;

import com.alleycrm.reservation.ClosureRange;
import com.alleycrm.reservation.ClosureTarget;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * 휴업 API(C26 #490, 12-04 최종 계약 1-5 ~ 1-7 · 4장)의 계산 규칙. 상태 없는 함수만 둔다(단위 테스트로 고정).
 */
final class ClosureRules {

    /** 공지 최대 길이: 앞뒤 공백을 뺀 뒤 UTF-16 코드 단위(Java · JS {@code String.length}) 500 */
    static final int NOTICE_MAX = 500;

    private ClosureRules() {
    }

    /**
     * 저장된 일정에서 요청 일정으로 바꿀 때 <b>새로</b> 휴업에 들어오는 날짜 범위(계약 4장 「취소 대상 조회」). 최초 등록이면 요청 범위 전체,
     * 앞으로 넓히면 앞 조각, 뒤로 늘리면 뒤 조각, 둘 다면 두 조각. 줄이기 · 공지만 수정은 빈 목록이다(이미 취소된 예약은 되살리지 않는다).
     * 날짜는 KST, 양 끝 포함, 끝 null = 무기한.
     */
    static List<ClosureRange> newlyIncluded(LocalDate savedStart, LocalDate savedEnd, LocalDate start, LocalDate end) {
        if (savedStart == null) {
            return List.of(new ClosureRange(start, end));
        }
        List<ClosureRange> out = new ArrayList<>();
        if (start.isBefore(savedStart)) {
            LocalDate frontEnd = savedStart.minusDays(1);
            out.add(new ClosureRange(start, end != null && end.isBefore(frontEnd) ? end : frontEnd));
        }
        if (savedEnd != null) {
            LocalDate from = start.isAfter(savedEnd) ? start : savedEnd.plusDays(1);
            if (end == null || !end.isBefore(from)) {
                out.add(new ClosureRange(from, end));
            }
        }
        return out;
    }

    /**
     * 대상 버전(계약 4장): 요청 날짜 · 저장 일정 · 단계 · 실제 상태 · {@code closure_version} · ID순 대상(ID · 상태 · 시작 · 인원 · 환불액)의
     * SHA-256 앞 32자. 불투명 값이라 화면은 비교만 한다. 하나라도 바뀌면 이전 미리보기 · 조회의 버전으로 저장할 수 없다(409).
     */
    static String targetsVersion(LocalDate start, LocalDate end, StoreClosureRow row, LocalDate today, List<ClosureTarget> targets) {
        StringBuilder text = new StringBuilder()
                .append("req=").append(start).append('~').append(end)
                .append("|saved=").append(row.startDate()).append('~').append(row.expectedEndDate())
                .append("|phase=").append(row.state().phase(today))
                .append("|status=").append(row.status(today))
                .append("|v=").append(row.closureVersion());
        for (ClosureTarget t : targets) {
            text.append("|t=").append(t.reservationId()).append(",confirmed,").append(t.startAt())
                    .append(',').append(t.partySize()).append(',').append(t.refundAmount());
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256을 쓸 수 없다", e);
        }
    }

    /**
     * 공지 정규화(계약 1-7): 앞뒤 공백을 빼고, 비었으면 null. 줄바꿈 · HTML 문자는 그대로 둔다(표시할 때 글자 그대로).
     * 공백의 범위는 화면(B32)의 미리 확인 {@code notice.trim()}과 같게 JS {@code String.prototype.trim}을 따른다:
     * Java {@code strip()}은 NBSP(U+00A0) · U+FEFF · U+2007 · U+202F를 남기고 U+001C ~ U+001F를 지워 화면과 글자 수 · 빈 값 판단이 달라진다(계약 13장).
     */
    static String normalizeNotice(String notice) {
        if (notice == null) {
            return null;
        }
        int from = 0;
        int to = notice.length();
        while (from < to && isJsTrimSpace(notice.charAt(from))) {
            from++;
        }
        while (to > from && isJsTrimSpace(notice.charAt(to - 1))) {
            to--;
        }
        return from == to ? null : notice.substring(from, to);
    }

    /** ECMAScript WhiteSpace(TAB · VT · FF · SP · NBSP · ZWNBSP · 공백 문자 Zs) + LineTerminator(LF · CR · U+2028 · U+2029) */
    static boolean isJsTrimSpace(char c) {
        return c == '\t' || c == '\u000B' || c == '\f' || c == ' ' || c == ' ' || c == '﻿'
                || c == '\n' || c == '\r' || c == ' ' || c == ' '
                || Character.getType(c) == Character.SPACE_SEPARATOR;
    }
}
