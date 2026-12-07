#!/bin/bash
# 통합 테스트 전체 실행: 테스트 전용 DB 확인 → 시드 초기화 → 계정 비밀번호 localpw → API 연동 t1 ~ t5 → 화면 흐름 3개
# 준비 · 안전한 실행 방법: README.md. 하나라도 실패하면 0이 아닌 코드로 끝난다(1 = 테스트 실패, 2 = 안전 확인 · 준비 단계에서 중단).
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
export MSYS_NO_PATHCONV=1
mkdir -p "$HERE/out"

# 테스트 전용 DB(compose.itest.yaml). 이 값과 다른 컨테이너 · DB는 초기화하지 않는다
C=alley-crm-itest-mysql
DB=alley_itest
PORT=3317
BASE="${BASE:-http://localhost:8080}"
die() { echo "중단: $*"; exit 2; }

# 1. 셸 환경: 배포용 값이 들어 있으면 멈춘다
case "${SPRING_PROFILES_ACTIVE:-}" in *prod*) die "SPRING_PROFILES_ACTIVE에 prod가 있습니다" ;; esac
case "$BASE" in http://localhost:*|http://127.0.0.1:*) ;; *) die "BASE=$BASE — 로컬 백엔드가 아닙니다" ;; esac

# 2. 컨테이너: 테스트 전용 표시(label) · DB 이름 · 포트가 모두 맞아야 한다
[ "$(docker inspect -f '{{.State.Running}}' "$C" 2>/dev/null)" = true ] || die "$C 컨테이너가 없거나 꺼져 있습니다(README 준비 1)"
[ "$(docker inspect -f '{{index .Config.Labels "alley-crm.itest"}}' "$C")" = true ] || die "$C에 테스트 전용 표시가 없습니다"
docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$C" | grep -qx "MYSQL_DATABASE=$DB" || die "$C의 DB 이름이 $DB가 아닙니다"
docker port "$C" 3306 | grep -q ":$PORT\$" || die "$C가 $PORT 포트로 열려 있지 않습니다"

q() { docker exec "$C" sh -c "MYSQL_PWD=\"\$MYSQL_ROOT_PASSWORD\" mysql -uroot -N -B $DB -e '$1'"; }
bcrypt() { docker run --rm httpd:2.4-alpine htpasswd -nbBC 10 x "$1" | cut -d: -f2 | tr -d '\r\n' | sed 's/^\$2y/$2a/'; }

# 3. 백엔드 연결 대상: 테스트 DB에만 만든 임시 계정으로 로그인이 되어야 한다(다른 DB에 붙은 백엔드면 실패)
q 'SELECT 1 FROM account LIMIT 0' >/dev/null || die "테스트 DB에 스키마가 없습니다 — 백엔드를 테스트 DB로 먼저 띄워 주세요(README 준비 2)"
NONCE="probe$(date +%s)$RANDOM"
PH=$(bcrypt "$NONCE") && [ -n "$PH" ] || die "비밀번호 해시를 만들지 못했습니다(httpd 이미지)"
q "INSERT INTO account (login_id,password_hash,role) VALUES (\"$NONCE\",\"{bcrypt}$PH\",\"association\")" || die "임시 계정을 넣지 못했습니다"
JAR="$(cd "$HERE/out" && (pwd -W 2>/dev/null || pwd))/probe.cookies"; rm -f "$JAR"  # Windows curl도 읽게 C:/ 형식
curl -s -o /dev/null -c "$JAR" "$BASE/api/v1/csrf"
XSRF=$(awk '$6=="XSRF-TOKEN"{print $7}' "$JAR" 2>/dev/null | tr -d '\r')
CODE=$(curl -s -o /dev/null -w '%{http_code}' -b "$JAR" -H "X-XSRF-TOKEN: $XSRF" -H 'Content-Type: application/json' -X POST "$BASE/api/v1/auth/login" -d "{\"loginId\":\"$NONCE\",\"password\":\"$NONCE\"}")
rm -f "$JAR"
q "DELETE FROM account WHERE login_id=\"$NONCE\"" || true
[ "$CODE" = 200 ] || die "$BASE 백엔드가 테스트 DB($DB)에 붙어 있지 않습니다(로그인 $CODE). README 준비 2의 환경 변수로 다시 띄워 주세요"
echo "확인: 컨테이너 $C · DB $DB · 백엔드 $BASE → 같은 테스트 DB"

# 4. 시드 초기화: 연결 대상을 테스트 DB로 못박아 실행한다(.env 값보다 환경 변수가 먼저)
echo "기준: $(cd "$ROOT" && git rev-parse --short HEAD) ($(cd "$ROOT" && git log -1 --format=%s))"
(cd "$ROOT/backend" && env -u SPRING_PROFILES_ACTIVE MYSQL_HOST=127.0.0.1 MYSQL_PORT=$PORT MYSQL_DATABASE=$DB MYSQL_USER=itest MYSQL_PASSWORD=itestpw \
  ./gradlew bootRun --args="--spring.profiles.active=seed --seed.confirm=reset-all-data" > "$HERE/out/seed.log" 2>&1) || die "시드 실패 — out/seed.log"

# 5. 시드 계정 비밀번호를 localpw로, 사장님 계정이 없는 가게에는 itowner<가게ID> 계정을 만든다
H=$(bcrypt localpw) && [ -n "$H" ] || die "비밀번호 해시를 만들지 못했습니다"
q "UPDATE account SET password_hash=\"{bcrypt}$H\" WHERE login_id LIKE \"demo%\" OR role IN (\"owner\",\"association\"); INSERT INTO account (login_id,password_hash,role,store_id) SELECT CONCAT(\"itowner\",s.id), \"{bcrypt}$H\", \"owner\", s.id FROM store s WHERE NOT EXISTS (SELECT 1 FROM account a WHERE a.store_id=s.id AND a.role=\"owner\")" \
  || die "계정 비밀번호 설정 실패"

# 6. 테스트. 실패한 스크립트를 모아 마지막에 종료 코드로 돌려준다. 전체 출력은 out/<이름>.log
cd "$HERE"
FAILED=()
run() {
  echo "######## $1"
  node "$1.mjs" > "out/$1.log" 2>&1; local rc=$?
  grep -E "FAIL|STEPFAIL|통과|Error" "out/$1.log"
  [ $rc -eq 0 ] || { echo "   → 종료 코드 $rc (out/$1.log)"; FAILED+=("$1"); }
}
for t in ${ITEST_ONLY:-t1-money t2-concurrency t3-visit-settle t4-closure-coupon t5-delay-guest ui-customer ui-owner ui-assoc}; do run "$t"; done
# 화면 흐름 ui-assoc는 2027-01 정산을 확정하므로 깨끗한 시드에서 한 번만 돈다

if [ ${#FAILED[@]} -eq 0 ]; then echo "== 전체 통과"; exit 0; fi
echo "== 실패: ${FAILED[*]}"; exit 1
