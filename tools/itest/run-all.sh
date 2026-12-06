#!/bin/bash
# 통합 테스트 전체 실행: 로컬 격리 DB 시드 초기화 → 계정 비밀번호 localpw → API 연동 t1 ~ t5 → 화면 흐름 3개
# 실행 전: docker compose up -d --wait · 백엔드(DEMO_TOOLS_ENABLED=true, 8080) · 프론트(5180) — README.md
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
export MSYS_NO_PATHCONV=1
mkdir -p "$HERE/out"

# 안전장치: 시드 초기화(reset-all-data)는 백엔드 설정의 DB를 전부 지운다. 로컬 DB가 아니면 멈춘다
case "${MYSQL_HOST:-localhost}" in localhost|127.0.0.1) ;; *) echo "MYSQL_HOST=${MYSQL_HOST} — 로컬 DB가 아니라서 멈춥니다(배포 DB 보호)"; exit 1 ;; esac
case "${SPRING_PROFILES_ACTIVE:-}" in *prod*) echo "SPRING_PROFILES_ACTIVE에 prod가 있어 멈춥니다"; exit 1 ;; esac
case "${BASE:-http://localhost:8080}" in http://localhost*|http://127.0.0.1*) ;; *) echo "BASE=${BASE} — 로컬 서버가 아니라서 멈춥니다"; exit 1 ;; esac

echo "기준: $(cd "$ROOT" && git rev-parse --short HEAD) ($(cd "$ROOT" && git log -1 --format=%s))"
(cd "$ROOT/backend" && ./gradlew bootRun --args="--spring.profiles.active=seed --seed.confirm=reset-all-data" > "$HERE/out/seed.log" 2>&1) || { echo "시드 실패 — out/seed.log"; exit 1; }

# 시드 계정 비밀번호를 localpw로, 사장님 계정이 없는 가게에는 itowner<가게ID> 계정을 만든다(로컬 DB만)
H=$(docker run --rm httpd:2.4-alpine htpasswd -nbBC 10 x localpw | cut -d: -f2 | sed 's/^\$2y/$2a/')
docker exec -e H="{bcrypt}$H" alley-crm-mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" $MYSQL_DATABASE -e "UPDATE account SET password_hash=\"$H\" WHERE login_id LIKE \"demo%\" OR role IN (\"owner\",\"association\"); INSERT INTO account (login_id,password_hash,role,store_id) SELECT CONCAT(\"itowner\",s.id), \"$H\", \"owner\", s.id FROM store s WHERE NOT EXISTS (SELECT 1 FROM account a WHERE a.store_id=s.id AND a.role=\"owner\")"' 2>/dev/null

cd "$HERE"
for t in t1-money t2-concurrency t3-visit-settle t4-closure-coupon t5-delay-guest; do echo "######## $t"; node $t.mjs 2>&1 | grep -E "FAIL|통과|Error" ; done
# 화면 흐름. ui-assoc는 2027-01 정산을 확정하므로 깨끗한 시드에서 한 번만 돈다
for u in ui-customer ui-owner ui-assoc; do echo "######## $u"; node $u.mjs 2>&1 | grep -E "FAIL|STEPFAIL|통과|Error" ; done
