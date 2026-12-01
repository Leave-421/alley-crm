#!/usr/bin/env bash
# NFR-08 패턴 집계 실행. 읽기만 한다(READ ONLY 트랜잭션, 끝에 ROLLBACK).
# 사용: bash run.sh [MySQL 컨테이너 이름]   (기본 alley-nfr08-mysql)
# 컨테이너 안의 MYSQL_USER · MYSQL_PASSWORD · MYSQL_DATABASE 환경 변수로 접속한다.
# 결과: results/<번호>.tsv(그래프용) · results/<번호>.txt(표) · results/00-context.txt(집계 조건)
#
# 새 결과는 임시 폴더(.run.*)에 먼저 만들고, 접속 확인 · 모든 쿼리가 성공했을 때만 results/로 옮긴다.
# 하나라도 실패하면 results/는 그대로 두고 실패한 단계 · 쿼리와 MySQL 오류를 보여 준 뒤 0이 아닌 코드로 끝난다.
# 임시 폴더는 성공 · 실패와 관계없이 지운다.
set -euo pipefail
cd "$(dirname "$0")"
CONTAINER="${1:-alley-nfr08-mysql}"

WORK="$(mktemp -d ./.run.XXXXXX)"   # results/와 같은 파일 시스템이라 마지막 반영은 이름 바꾸기다
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/sql" "$WORK/out"

fail() { # $1 = 실패한 단계, $2 = MySQL · docker 오류가 담긴 파일
  echo "[실패] $1" >&2
  grep -v 'Using a password on the command line' "$2" | sed 's/^/  /' >&2 || true
  echo "results/는 바꾸지 않았다." >&2
  exit 1
}

# $1 = 출력 형식(-B | -t). 표준 입력의 SQL을 공통 값(00_params.sql)과 읽기 전용 트랜잭션으로 감싸 실행한다
mysql_ro() {
  { echo "START TRANSACTION READ ONLY;"; cat sql/00_params.sql; cat; echo "ROLLBACK;"; } |
    docker exec -i "$CONTAINER" sh -c "mysql --default-character-set=utf8mb4 $1 -u\"\$MYSQL_USER\" -p\"\$MYSQL_PASSWORD\" \"\$MYSQL_DATABASE\""
}

# 1) 접속 확인
echo 'SELECT 1;' | mysql_ro -B > /dev/null 2> "$WORK/err" || fail "접속 단계: 컨테이너 '$CONTAINER'의 MySQL에 접속하지 못했다" "$WORK/err"

# 2) '-- 1-1.' 같은 표시마다 쿼리를 나눈다(어느 파일에서 나왔는지 함께 남김)
for f in sql/0[1-9]_*.sql; do
  awk -v base="$WORK/sql/" -v src="$f" '
    /^-- [0-9]+-[0-9]+\. / { if (out != "") close(out); name = $2; sub(/\.$/, "", name); out = base name ".sql";
                              print src > (base name ".src"); close(base name ".src") }
    out != "" { print > out }
  ' "$f"
done

# 3) 쿼리마다 TSV(그래프용)와 표를 만든다
for q in "$WORK"/sql/*.sql; do
  name="$(basename "$q" .sql)"
  src="$(cat "$WORK/sql/$name.src")"
  mysql_ro -B < "$q" > "$WORK/out/$name.tsv" 2> "$WORK/err" || fail "쿼리 $name ($src)" "$WORK/err"
  mysql_ro -t < "$q" > "$WORK/out/$name.txt" 2> "$WORK/err" || fail "쿼리 $name ($src, 표 출력)" "$WORK/err"
  [ -s "$WORK/out/$name.tsv" ] || fail "쿼리 $name ($src): 결과가 비어 있다" "$WORK/err"
  echo "$name  ($(($(wc -l < "$WORK/out/$name.tsv") - 1)) rows)"
done

# 4) 집계 조건
mysql_ro -t > "$WORK/out/00-context.txt" 2> "$WORK/err" <<'SQL' || fail "집계 조건 쿼리(00-context)" "$WORK/err"
SELECT @from AS period_from, @to AS period_to, @revisit_days AS revisit_days,
       (SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1) AS schema_version,
       (SELECT COUNT(*) FROM customer) AS customers,
       (SELECT COUNT(*) FROM reservation WHERE DATE(DATE_ADD(start_at, INTERVAL 9 HOUR)) BETWEEN @from AND @to) AS reservations_in_period,
       (SELECT COUNT(*) FROM reservation WHERE status = 'visited') AS visited,
       (SELECT COUNT(*) FROM referral_fee) AS referral_fees,
       (SELECT COUNT(*) FROM referral_fee f JOIN reservation r ON r.id = f.reservation_id
        WHERE DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN @from AND @to) AS referral_fees_in_period;
SQL

# 5) 모두 성공했을 때만 results/를 새 결과로 바꾼다(이번 실행에서 만들지 않은 옛 결과 파일은 지움)
mkdir -p results
for old in results/*.tsv results/*.txt; do
  [ -e "$old" ] || continue
  [ -e "$WORK/out/$(basename "$old")" ] || rm -f "$old"
done
mv -f "$WORK"/out/* results/
echo "results/ 갱신 완료"
cat results/00-context.txt
