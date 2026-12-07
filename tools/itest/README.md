# 통합 테스트 (로컬 격리 DB)

실제 백엔드 · 실제 화면을 띄워 예약 · 방문 · 환불 · 정산 · 동시성 · 휴업(D30) · 쿠폰 · 비회원 흐름을 확인한다. 테스트 데이터는 **테스트 전용 컨테이너**(`compose.itest.yaml`)에만 만든다.

> **개발용 로컬 DB · 시연 DB · 배포 DB에서 돌리지 않는다.** `run-all.sh`는 시드 초기화(`reset-all-data`)로 DB를 전부 지운다. 그래서 지우기 전에 아래를 모두 확인하고, 하나라도 어긋나면 아무것도 지우지 않고 종료 코드 2로 멈춘다.
>
> 1. 셸: `SPRING_PROFILES_ACTIVE`에 `prod`가 없고, `BASE`가 `http://localhost` · `http://127.0.0.1`이다.
> 2. 컨테이너: `alley-crm-itest-mysql`이 켜져 있고, 테스트 전용 표시(label `alley-crm.itest=true`) · DB 이름 `alley_itest` · 포트 3317이 모두 맞다. 개발용 `alley-crm-mysql`은 쓰지 않는다.
> 3. 백엔드 연결 대상: 테스트 DB에만 임시 계정을 넣고 `BASE` 백엔드로 로그인해 본다. 백엔드가 다른 DB(개발용 · 시연 DB)에 붙어 있으면 로그인이 안 되어 멈춘다. 임시 계정은 바로 지운다.
> 4. 화면 흐름(`ui-*`)도 돌리면: 화면 주소(`UI`, 기본 `http://localhost:5180`)의 브라우저 안에서 같은 임시 계정으로 `/api` 로그인을 해 본다. 개발 서버의 `/api` 프록시가 다른 백엔드로 가거나, 목 모드(`dev:mock`)거나, 프론트가 꺼져 있으면 멈춘다.
> 5. 시드 초기화: 테스트 DB 접속 값(`127.0.0.1:3317/alley_itest`)을 **명령줄 인자**(`--spring.datasource.*`)로 준다. Spring에서 명령줄 인자는 환경 변수 · `SPRING_APPLICATION_JSON` · `.env`보다 먼저라 덮어써지지 않는다. 접속 설정을 바꿀 수 있는 환경 변수(`SPRING_DATASOURCE_*` · `SPRING_APPLICATION_JSON` · `SPRING_CONFIG_*` · `JAVA_TOOL_OPTIONS` 등)도 지우고 실행한다.
> 6. 시드 뒤 확인: 시드 로그의 대상 DB가 `127.0.0.1:3317/alley_itest`인지, 시드 전에 테스트 DB에 넣어 둔 표식 계정이 지워졌는지(= 시드가 실제로 테스트 DB를 초기화했는지) 본다.

## 준비

1. 테스트 DB: 저장소 루트에서 `docker compose -f tools/itest/compose.itest.yaml up -d --wait`
   - 컨테이너 `alley-crm-itest-mysql`, 포트 `127.0.0.1:3317`. 데이터는 메모리(tmpfs)에만 있어 `docker compose -f tools/itest/compose.itest.yaml down`으로 내리면 사라진다.
   - 개발용 `docker compose up`(alley-crm-mysql)과 따로 돌아가며 서로의 데이터를 건드리지 않는다.
2. 백엔드를 **테스트 DB에 붙여** 띄운다(8080, 시연 시계를 쓴다):
   ```bash
   cd backend
   DEMO_TOOLS_ENABLED=true MYSQL_HOST=127.0.0.1 MYSQL_PORT=3317 MYSQL_DATABASE=alley_itest MYSQL_USER=itest MYSQL_PASSWORD=itestpw ./gradlew bootRun
   ```
   환경 변수가 `.env` 값보다 먼저라서, 이렇게 띄우면 `.env`가 개발용 DB를 가리켜도 테스트 DB에 붙는다. 처음 띄울 때 Flyway가 스키마를 만든다.
3. 프론트(화면 흐름만): `cd frontend && npm run dev -- --port 5180` (다른 주소면 `UI=http://localhost:포트`)
4. 이 폴더에서 한 번만: `npm install && npx playwright install chromium`
5. Docker로 `httpd:2.4-alpine` 이미지를 받을 수 있어야 한다(비밀번호 해시 생성)

## 실행

```bash
bash tools/itest/run-all.sh
```

순서: 안전 확인(위 1 ~ 3) → 시드 초기화(백엔드 seed 프로필, 테스트 DB) → 시드 계정 비밀번호를 `localpw`로 · 사장님 계정이 없는 가게에 `itowner<가게ID>` 계정 추가 → API 연동 t1 ~ t5 → 화면 흐름 3개.

결과와 종료 코드:

- 화면에는 스크립트별 `통과` 줄과 실패한 검사(`FAIL`)만 보인다. 전체 출력은 `out/<스크립트>.log`.
- 검사 실패, SQL 실행 오류, 스크립트 예외가 하나라도 있으면 그 스크립트를 실패로 모으고, 끝에 `== 실패: …`를 찍고 **종료 코드 1**로 끝난다. 모두 통과하면 `== 전체 통과`, 종료 코드 0.
- 안전 확인 · 시드 · 계정 설정에서 멈추면 **종료 코드 2**(테스트는 돌지 않는다).
- 일부만 돌릴 때: `ITEST_ONLY="t1-money t3-visit-settle" bash tools/itest/run-all.sh` (안전 확인 · 시드는 똑같이 한다).

하나만 다시 돌릴 때는 이 폴더에서 `node t3-visit-settle.mjs`처럼 실행한다(테스트 DB 컨테이너에만 SQL을 보낸다). 다만 앞 실행이 남긴 데이터(확정한 달, 처리한 신고 등)에 따라 달라지니, 결과를 기록할 때는 `run-all.sh`로 깨끗한 시드부터 돈다. `ui-assoc`는 2027-01 정산을 확정하므로 시드 한 번에 한 번만 돈다.

Windows Git Bash에서는 `/` 경로가 바뀌지 않게 `MSYS_NO_PATHCONV=1`을 붙인다(`run-all.sh`는 이미 붙인다).

## 무엇을 보나

| 파일 | 범위 | 검사 수 |
| --- | --- | --- |
| `t1-money.mjs` | 예약금 결제, 인원 변경 차액, 손님 취소 환불(24시간 전 · 마감 전 · 마감 뒤), 사장님 취소, 휴업 미리보기 · 버전 · 확정 · 재전송, 휴업 기간 예약 · 변경 차단, 상태 API `paused` 409 | 30 |
| `t2-concurrency.mjs` | 정원 초과 방지(8명 동시), 같은 회원 중복 신청, 잔액 경합, 남은 1자리 변경 경합, 휴업 확정과 손님 취소 동시 | 14 |
| `t3-visit-settle.mjs` | 소개 수수료(받은 가게 → 공동 기금), 금액 신고 → 확인 요청 → 인정 → 금액 정정, 일반 미방문 자동 취소, 미처리 신고로 정산 확정 차단, 확정된 달 신고 거절 | 35 |
| `t4-closure-coupon.mjs` | 쿠폰 복원(손님 · 사장님 · 휴업 취소) vs 일반 자동 취소, 연장 범위, 무기한 휴업 · 재개, 재개 지연(overdue), 휴업 중 자동 취소 전액 환불, 운영 중단, 예약 가능 기간 1 ~ 7일 | 34 |
| `t5-delay-guest.mjs` | 지연 입력(범위 · 재입력 · 사장님 목록 · 알림 · 2시간 기한), 내 예약 취소 안내, 비회원 신청 · 조회 · 변경 · 취소 · 권한 · 지연 입력 | 30 |
| `ui-customer.mjs` | 화면: 예약(화면 금액 = 실제 차감) → 내 예약 → 변경(차액) → 취소(환불) → 마이 잔액 | 18 |
| `ui-owner.mjs` | 화면: 방문 처리 + 금액 → 손님 화면 표시 / 휴업 설정 → 미리보기 → 확정 → 손님 화면 사유 | 13 |
| `ui-assoc.mjs` | 화면: 신고 확인 요청 → 사장님 답변 → 인정 · 금액 정정 → 정산 확정 차단 → 확정 | 13 |
| `ui-desktop.mjs` | 1280 · 1024px에서 사장님 · 상인회 · 손님 화면의 가로 넘침 · 잘림 · 오류 문구(따로 실행, `out/desktop`에 스크린샷) | — |

모든 API 테스트 끝에 불변식 2개를 본다: 지갑 잔액 = 거래 합, 테스트 예약의 예약금 순지출 = 상태별 기대값(확정 · 방문 = 예약금, 손님 취소 = 예약금 − 환불, 일반 미방문 = 예약금, 가게 측 · 휴업 취소 = 0).

## 기준 결과 (12-06 사전 점검)

| 범위 | 기준 커밋 | 결과 |
| --- | --- | --- |
| 전체(`run-all.sh`, 이 폴더에서) | `main` `81d36c7` (12-06 14:35 KST, #574 · #576 포함) | t1 30/30 · t2 14/14 · t3 35/35 · t4 34/34 · t5 30/30 · 화면 18/18 · 13/13 · 13/13 |
| 처음 점검 | t1 ~ t4: `main` `07d9e58` (#537 포함) · t5 · 화면: `97fe39d` + #574 | 같음 |

- `t5`의 비회원 지연 입력 검사는 #574(`POST /api/v1/guest/reservations/{id}/delay`)가 있어야 통과한다(`81d36c7`에 포함).

## #537 마이그레이션 실행 · 검토 근거 (12-06)

- **실제 실행:** 12-03 스키마(마지막 `V202612031200`)였던 기존 로컬 DB에 `07d9e58` 백엔드를 띄워 Flyway 업그레이드로 실행했다. `flyway_schema_history` 기준 12-06 12:48 KST에 4개 모두 `success = 1`:
  `V202612041800__create_coupon_application`(83ms) · `V202612051400__store_closure_schedule_period`(197ms) · `V202612051600__store_booking_window_seven_days`(202ms) · `V202612051700__reservation_cancel_detail`(371ms). 기존 데이터가 있는 상태에서 백필까지 돌았다.
- **코드 검토(D 영역):**
  - `coupon_application` 백필: 원본 `requested_at`이 NOT NULL이라 빈 값 없이 옮겨진다.
  - 휴업 기간 백필: 최종 탈퇴한 가게는 넣지 않고, `changed_at`이 NULL이면 마이그레이션 시각을 쓴다.
  - `StoreClosureHistory`는 기간 테이블을 먼저 보고, 기간이 없는 가게만 기존 컬럼으로 대신한다.
- **실행 뒤 동작:** 같은 DB로 t1 ~ t4(휴업 미리보기 · 확정 · 연장 · 재개 · 재개 지연 · 휴업 취소 환불 · 쿠폰 복원)를 돌려 모두 통과했다.

## 안전장치 · 실패 처리 검증 (12-07)

| 상황 | 결과 |
| --- | --- |
| 테스트 컨테이너 없음 · `BASE`가 외부 주소 · `SPRING_PROFILES_ACTIVE=prod` | 각각 종료 코드 2로 멈춤 |
| 백엔드가 개발용 DB에 붙음(테스트 DB 스키마 없음 / 있음) | 종료 코드 2로 멈춤. 개발용 DB 예약 수 2989건 그대로, 임시 계정 남지 않음 |
| 백엔드가 테스트 DB에 붙음 → `ITEST_ONLY=t1-money` | 시드 · t1 30/30, 종료 코드 0 |
| 검사 실패 1건 · 잘못된 SQL 1건 · 정상 1건을 같이 실행 | 실패 2건을 모아 `== 실패: …`, 종료 코드 1 |
| 시드 셸에 `SPRING_DATASOURCE_URL` · `SPRING_APPLICATION_JSON`을 개발용 DB(3307)로 넣고 실행 | 시드 로그 대상 DB `127.0.0.1:3317/alley_itest`, 개발용 DB 예약 수 2989건 그대로 |
| 화면 주소가 꺼진 포트(5199) · 목 모드 프론트(5181) | 각각 종료 코드 2로 멈춤(시드 전, 테스트 DB도 그대로) |
| 정상(백엔드 · 프론트 모두 테스트 DB) → `ITEST_ONLY=ui-customer` | 화면 확인 통과, 18/18, 종료 코드 0 |

- `ui-customer`가 혼자 돌 때 앞 스크립트가 바꿔 둔 데이터(가게 예약금 1인 10,000원 · 지갑 잔액)에 기대고 있어 실패하던 것을 고쳤다. 시작할 때 직접 맞춘다.
