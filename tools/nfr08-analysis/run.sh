#!/usr/bin/env bash
# NFR-08 패턴 집계 실행. 읽기만 한다(READ ONLY 트랜잭션, 끝에 ROLLBACK).
# 사용: ./run.sh [MySQL 컨테이너 이름]   (기본 alley-nfr08-mysql)
# 컨테이너 안의 MYSQL_USER · MYSQL_PASSWORD · MYSQL_DATABASE 환경 변수로 접속한다.
# 결과: results/<번호>.tsv(그래프용) · results/<번호>.txt(표)
set -euo pipefail
cd "$(dirname "$0")"
CONTAINER="${1:-alley-nfr08-mysql}"
mkdir -p results
rm -f results/*.tsv results/*.txt

run_block() { # $1 = 결과 이름, $2 = SQL 본문, $3 = 출력 형식(-B | -t)
  { echo "START TRANSACTION READ ONLY;"; cat sql/00_params.sql; printf '%s\n' "$2"; echo "ROLLBACK;"; } |
    docker exec -i "$CONTAINER" sh -c "mysql --default-character-set=utf8mb4 $3 -u\"\$MYSQL_USER\" -p\"\$MYSQL_PASSWORD\" \"\$MYSQL_DATABASE\" 2>/dev/null"
}

for f in sql/0[1-9]_*.sql; do
  # '-- 1-1.' 같은 표시마다 쿼리를 나눈다
  awk -v base="results/" '
    /^-- [0-9]+-[0-9]+\. / { if (name != "") close(out); name = $2; sub(/\.$/, "", name); out = base name ".sql"; }
    name != "" { print > out }
  ' "$f"
done

for q in results/*.sql; do
  name="$(basename "$q" .sql)"
  body="$(cat "$q")"
  run_block "$name" "$body" -B > "results/$name.tsv"
  run_block "$name" "$body" -t > "results/$name.txt"
  rm -f "$q"
  echo "results/$name.tsv  ($(($(wc -l < "results/$name.tsv") - 1)) rows)"
done

# 기준 정보
{ echo "START TRANSACTION READ ONLY;"; cat sql/00_params.sql; cat <<'SQL'
SELECT @from AS period_from, @to AS period_to, @revisit_days AS revisit_days,
       (SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1) AS schema_version,
       (SELECT COUNT(*) FROM customer) AS customers,
       (SELECT COUNT(*) FROM reservation WHERE DATE(DATE_ADD(start_at, INTERVAL 9 HOUR)) BETWEEN @from AND @to) AS reservations_in_period,
       (SELECT COUNT(*) FROM reservation WHERE status = 'visited') AS visited,
       (SELECT COUNT(*) FROM referral_fee) AS referral_fees,
       (SELECT COUNT(*) FROM referral_fee f JOIN reservation r ON r.id = f.reservation_id
        WHERE DATE(DATE_ADD(r.start_at, INTERVAL 9 HOUR)) BETWEEN @from AND @to) AS referral_fees_in_period;
ROLLBACK;
SQL
} | docker exec -i "$CONTAINER" sh -c 'mysql --default-character-set=utf8mb4 -t -u"$MYSQL_USER" -p"$MYSQL_PASSWORD" "$MYSQL_DATABASE" 2>/dev/null' > results/00-context.txt
cat results/00-context.txt
