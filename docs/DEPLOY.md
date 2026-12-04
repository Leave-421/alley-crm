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

시드는 운영 서버에서 돌리지 않는다. 로컬에서 운영 DB 접속 값을 넣고 `seed` 프로필로 한 번 실행한다(기본은 dry-run, 실제로 넣으려면 확인 인자 필요 — `application-seed.yml` 참고).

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
