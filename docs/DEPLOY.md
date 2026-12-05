# 배포

무료 등급 조합: 프론트 Vercel · 백엔드 컨테이너(Render 또는 Koyeb) · DB TiDB Cloud Starter(MySQL 호환, 도쿄).
브라우저는 프론트 도메인 하나만 본다. Vercel이 `/api/*`를 백엔드로 넘기므로(rewrite) 세션 쿠키 · `XSRF-TOKEN` 쿠키 · CSRF 구조를 그대로 쓴다.

```
브라우저 ──https──> Vercel (정적 빌드, /api/* rewrite) ──https──> 백엔드 컨테이너 ──TLS──> TiDB Cloud
```

## 백엔드 이미지

- `backend/Dockerfile` (멀티 스테이지, JRE 21, 프로필 `prod`)
- 설정: `backend/src/main/resources/application-prod.yml`
- 확인: 512MB 제한에서 기동 약 9초, 메모리 약 250MB. Flyway가 시작할 때 마이그레이션을 적용한다.
- 헬스 체크 경로: `/actuator/health`

## 환경 변수

| 이름 | 필수 | 기본값 | 설명 |
| --- | --- | --- | --- |
| `MYSQL_HOST` | ○ | | DB 호스트 |
| `MYSQL_PORT` | | `3306` | TiDB는 `4000` |
| `MYSQL_DATABASE` | ○ | | DB 이름 |
| `MYSQL_USER` | ○ | | |
| `MYSQL_PASSWORD` | ○ | | 서비스 대시보드의 비밀 값으로만 넣는다 |
| `MYSQL_SSL_MODE` | | `REQUIRED` | 로컬 컨테이너 DB면 `DISABLED` |
| `MYSQL_ALLOW_PUBLIC_KEY_RETRIEVAL` | | `false` | SSL 없이 붙을 때만 `true` |
| `DB_POOL_SIZE` | | `5` | 무료 DB 동시 연결 한도에 맞춘다 |
| `SESSION_COOKIE_SECURE` | | `true` | |
| `DEMO_TOOLS_ENABLED` | | `false` | 시연 시계(D18). 공개 배포에서는 켜지 않는다 |
| `SCHEDULER_ENABLED` | | `true` | 자동 취소 · 쿠폰 만료 · 예산 해제 |
| `PORT` | | `8080` | 플랫폼이 넘겨주면 그 값 |

## 잠드는 무료 서버와 스케줄러

무료 컨테이너는 요청이 없으면 잠들고, 잠든 동안 1분 주기 스케줄러도 멈춘다. 외부 cron(cron-job.org 등)이 5분~10분마다 `/actuator/health`를 부르게 해 깨워 둔다.
깨어나면 밀린 자동 취소가 다음 주기에 한꺼번에 처리된다.

## 시드 데이터

시드 실행기는 운영 DB에 바로 돌릴 수 없다. `SeedSafetyGuard`가 `prod` 프로필과 로컬이 아닌 DB를 거부한다(일부러 둔 안전장치, 우회 옵션 없음). 그래서 로컬 일회용 MySQL에 시드를 넣고 데이터만 옮긴다.

1. 일회용 MySQL을 띄운다(쓰던 로컬 DB와 다른 포트).
   `docker run -d --name seedtmp -e MYSQL_ROOT_PASSWORD=seedtmp -e MYSQL_DATABASE=alley_crm -p 13306:3306 mysql:8.4`
2. 거기에 시드를 넣는다. 먼저 같은 명령에서 `--seed.confirm=...`를 빼고 dry-run으로 돌려 로그의 `[seed] 대상 DB 127.0.0.1:13306/alley_crm`이 일회용 DB인지 확인한다(환경 변수가 하나라도 빠지면 로컬 개발 DB를 가리킨다). 시연 계정 비밀번호는 루트 `.env`의 `DEMO_*_PASSWORD`를 시드가 읽는다(프론트 `VITE_DEMO_*`와 같은 값이어야 시연 도구 로그인이 된다).
   `SPRING_PROFILES_ACTIVE=seed MYSQL_HOST=127.0.0.1 MYSQL_PORT=13306 MYSQL_DATABASE=alley_crm MYSQL_USER=root MYSQL_PASSWORD=seedtmp ./gradlew bootRun --args='--seed.confirm=reset-all-data'`
3. 데이터만 덤프한다(스키마 · `flyway_schema_history` 제외). 맨 앞에서 `flyway_schema_history`를 뺀 **모든 테이블**을 비운다. 시드가 비워 두는 테이블에도 시연 · 테스트 중에 행이 쌓이므로, 덤프에 들어간 테이블만 비우면 그 행이 남는다.
   ```bash
   T=$(docker exec seedtmp mysql -uroot -pseedtmp -N -B -e "SELECT table_name FROM information_schema.tables WHERE table_schema='alley_crm' AND table_type='BASE TABLE' AND table_name<>'flyway_schema_history'")
   { echo "SET FOREIGN_KEY_CHECKS=0;"; for t in $T; do echo "DELETE FROM \`$t\`;"; done
     docker exec seedtmp mysqldump -uroot -pseedtmp --no-create-info --complete-insert --skip-triggers --set-gtid-purged=OFF --skip-add-locks --ignore-table=alley_crm.flyway_schema_history alley_crm
     echo "SET FOREIGN_KEY_CHECKS=1;"; } > seed-tidb.sql
   ```
4. TiDB에 넣는다. 접속 값은 셸 환경 변수로만 둔다(파일 · 기록에 남기지 않는다). 아래는 Bash 기준이고, PowerShell에서는 `$MYSQL_HOST` 대신 `$env:MYSQL_HOST`처럼 네 값 모두 `$env:`를 붙인다(안 붙이면 빈 값이 되어 `Unknown MySQL server host '-P'`가 난다).
   `docker run --rm -v <덤프 폴더>:/d -e MYSQL_PWD="$MYSQL_PASSWORD" mysql:8.4 sh -c "mysql -h $MYSQL_HOST -P 4000 -u $MYSQL_USER --ssl-mode=REQUIRED --default-character-set=utf8mb4 $MYSQL_DATABASE < /d/seed-tidb.sql"`

같은 파일을 다시 넣으면 시드 상태로 되돌아간다(시연 직전 초기화). 시드 날짜는 만든 날 기준이라, 며칠 지나면 2부터 다시 만든다.

## TiDB와 MySQL의 차이 (실행 중 쿼리)

TiDB는 자신을 MySQL 8.0으로 알리지만 다른 DB다. 로컬 · CI(MySQL 8.4)에서 통과해도 배포에서만 500이 날 수 있다.

- `SELECT ... FOR UPDATE OF 별칭`: 지원하지 않는다(별칭을 테이블로 읽음). Hibernate가 MySQL 8에서 자동으로 만들므로 prod는 `TiDBCompatibleDialect`를 쓴다(`application-prod.yml`).
- `SELECT ... FOR SHARE` · `LOCK IN SHARE MODE`: 지원하지 않는다(ERROR 1235). `FOR UPDATE`를 쓴다.
- 갭 잠금이 없다. "없으면 넣기"를 갭 잠금에 기대지 말고 부모 행 잠금이나 유일 키로 막는다.
- 체크 제약은 `tidb_enable_check_constraint = ON`일 때만 검사한다.

배포에서 500이 나면 먼저 위를 의심하고, 로컬 TiDB 컨테이너로 재현한다.

1. `docker run -d --name tidbcheck -p 14000:4000 pingcap/tidb:v8.5.1`
2. 「TiDB에 스키마 넣기」와 같은 방법으로 스키마 · Flyway 이력 · 시드 데이터를 넣는다(포트 14000, 사용자 root, 비밀번호 없음).
3. 백엔드를 prod 프로필로 붙인다: `SPRING_PROFILES_ACTIVE=prod MYSQL_HOST=127.0.0.1 MYSQL_PORT=14000 MYSQL_DATABASE=alley_crm MYSQL_USER=root MYSQL_PASSWORD= MYSQL_SSL_MODE=DISABLED MYSQL_ALLOW_PUBLIC_KEY_RETRIEVAL=true SESSION_COOKIE_SECURE=false ./gradlew bootRun`

## 프론트 (Vercel)

- 루트 디렉터리 `frontend`, 빌드 `npm run build`, 출력 `dist`
- `frontend/vercel.json`에 `/api/:path*` → 백엔드 rewrite와 SPA fallback(`/(.*)` → `/index.html`)이 있다. 백엔드 주소는 `alley-crm-api.onrender.com`이다(바뀌면 여기를 고친다).

## TiDB에 스키마 넣기

TiDB는 기존 마이그레이션 일부를 그대로 돌리지 못한다(같은 ALTER 안에서 새 컬럼을 `AFTER`로 가리킴, ALTER로 STORED 생성 컬럼 추가). 이미 적용된 마이그레이션은 체크섬 때문에 고치지 않는다. 대신:

1. 빈 MySQL 8.4 컨테이너에 백엔드를 띄워 마이그레이션을 끝까지 적용한다.
2. `mysqldump --no-data`로 스키마를, `flyway_schema_history`는 데이터째 덤프한다(`AUTO_INCREMENT=` 값은 지운다).
3. TiDB에서 DB를 새로 만들고 `SET GLOBAL tidb_enable_check_constraint = ON` 뒤 두 덤프를 넣는다.
4. 백엔드를 띄우면 Flyway가 "up to date"로 통과한다.

새 마이그레이션이 생기면 배포 전에 TiDB에 한 번 돌려 본다. 실패하면 같은 방식으로 그 마이그레이션만 TiDB용으로 따로 넣고 이력 행을 맞춘다.
