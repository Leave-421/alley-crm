import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '@/api/client.js';
import { getReferralFees } from '@/api/settlement.js';
import styles from './ReferralFeesPage.module.css';

const MONTH_KEY = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit' });
const SHORT_DATE = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'numeric', day: 'numeric' });
const won = (amount) => `${amount.toLocaleString('ko-KR')}원`;
const percent = (rate) => `${Math.round(rate * 1000) / 10}%`;

/** 이번 달 · 지난달(운영 시간대 기준 'YYYY-MM') */
function recentMonths(nowMs = Date.now()) {
  const thisMonth = MONTH_KEY.format(nowMs);
  const [y, m] = thisMonth.split('-').map(Number);
  const last = m === 1 ? `${y - 1}-12` : `${y}-${String(m - 1).padStart(2, '0')}`;
  return [thisMonth, last];
}

const monthLabel = (month) => `${Number(month.split('-')[1])}월`;
/** 월 정산(D17) 상태 → 화면 글자. 아직 집계 전(null)이면 잠정 */
const statusLabel = (status) => (status === 'confirmed' ? '확정' : status === 'aggregated' ? '집계됨 · 확정 전' : '잠정');

/** 건별 계산식 한 줄(목업): 쿠폰 할인 · 서비스 쿠폰 · 할인 없음, 금액 정정 차액 */
function feeLine(item) {
  const parts = [`방문 ${won(item.visitAmount)}`];
  if (item.couponDiscount > 0) parts.push(`할인 −${won(item.couponDiscount)}`, `쿠폰 할인 후 ${won(item.feeBase)} × ${percent(item.feeRate)}`);
  else if (item.couponCost > 0) parts.push(`서비스 쿠폰 · 원래 금액 ${won(item.feeBase)} × ${percent(item.feeRate)}`);
  else parts.push(`할인 없음 · ${won(item.feeBase)} × ${percent(item.feeRate)}`);
  return parts.join(' · ');
}

/**
 * 사장님 건별 수수료 내역(O-15, A29 · FR-STL-02 ~ 05). 확정 목업 OwnerFees: 달 고르기(이번 달 잠정 · 지난달), 월 소개 수수료 합계 · 건수 · 정산 상태,
 * 쿠폰 비용(내가 부담, 수수료와 따로) · 보낸 손님 수수료 없음, 건별 내역(가린 이름 · 날짜 · 계산식 · 수수료 · '추천 경유').
 * 보낸 가게 이름은 응답에 없고 보여주지 않는다(FR-CUS-05). O-08 소개 · 정산의 '건별 수수료 내역'에서 들어온다.
 */
export default function ReferralFeesPage() {
  const [months] = useState(() => recentMonths());
  const [month, setMonth] = useState(months[0]);
  const [loaded, setLoaded] = useState(null); // { month, data } | { month, error }

  useEffect(() => {
    let active = true;
    getReferralFees(month)
      .then((data) => active && setLoaded({ month, data }))
      .catch((error) => active && setLoaded({ month, error }));
    return () => {
      active = false;
    };
  }, [month]);

  const current = loaded?.month === month ? loaded : null;
  const data = current?.data;
  const rate = data?.referralFeeRate ?? 0.04;

  return (
    <main className={styles.page}>
      <div className={styles.months} role="tablist" aria-label="정산 귀속 월">
        {months.map((key, index) => (
          <button key={key} type="button" role="tab" aria-selected={key === month} className={key === month ? `${styles.month} ${styles.monthOn}` : styles.month} onClick={() => setMonth(key)}>
            {monthLabel(key)}
            {index === 0 ? ' · 이번 달' : ''}
          </button>
        ))}
      </div>

      {!current && <p className={styles.cap}>수수료 내역을 불러오는 중이에요…</p>}
      {current?.error && (
        <p className={styles.cap} role="alert">
          {current.error instanceof ApiError && current.error.status === 403 ? '가입이 승인된 사장님만 볼 수 있어요.' : '수수료 내역을 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.'}
        </p>
      )}

      {data && (
        <>
          <section className={styles.summary} aria-label={`${monthLabel(month)} 소개 수수료`}>
            <div className={styles.summaryLabel}>{monthLabel(month)} 소개 수수료</div>
            <div className={`${styles.summaryValue} ${styles.num}`}>{data.totalFee.toLocaleString('ko-KR')}원</div>
            <div className={`${styles.summarySub} ${styles.num}`}>
              소개 {data.count}건 · {statusLabel(data.settlementStatus)}
            </div>
            <div className={styles.summarySub}>정산 귀속 월 기준</div>
          </section>

          <section className={`${styles.card} ${styles.rows}`}>
            <div className={styles.row}>
              <span className={styles.muted}>쿠폰 비용 (내가 부담)</span>
              <b className={styles.num}>{data.totalCouponCost.toLocaleString('ko-KR')}원</b>
            </div>
            <div className={styles.row}>
              <span className={styles.muted}>보낸 손님 수수료</span>
              <b>없음 · 금전 지급 없음</b>
            </div>
          </section>
          <p className={styles.cap}>쿠폰 비용은 소개 수수료와 따로 기록돼요.</p>

          <h2 className={styles.sectionTitle}>건별 내역</h2>
          <section className={`${styles.card} ${styles.list}`}>
            {data.items.length === 0 && <p className={styles.cap}>이 달에는 소개 수수료가 없어요.</p>}
            {data.items.map((item) => {
              const difference = item.feeDifference ?? 0;
              return (
                <div key={item.reservationId} className={styles.item}>
                  <div className={styles.itemHead}>
                    <span>
                      <b>{item.maskedName ?? '이름 없음'}</b> <span className={styles.cap}>{SHORT_DATE.format(new Date(item.visitedAt))}</span>
                    </span>
                    <b className={`${styles.num} ${styles.itemFee}`}>{won(item.feeAmount + difference)}</b>
                  </div>
                  <div className={`${styles.cap} ${styles.num}`}>{feeLine(item)}</div>
                  {difference !== 0 && (
                    <div className={`${styles.cap} ${styles.num}`}>
                      방문 금액 정정 · 수수료 {difference > 0 ? '+' : '−'}
                      {won(Math.abs(difference))} (원래 {won(item.feeAmount)})
                    </div>
                  )}
                  {item.couponCost > 0 && <div className={`${styles.cap} ${styles.num}`}>쿠폰 비용 {won(item.couponCost)} · 내가 부담</div>}
                  <span className={styles.badge}>추천 경유</span>
                </div>
              );
            })}
          </section>
        </>
      )}

      <div className={styles.notice}>
        수수료 = 쿠폰 할인 후 방문 금액 × {percent(rate)}. 서비스 쿠폰은 원래 방문 금액에 매겨요. 방문 완료 처리 때 한 번 확정되고, 가상 잔액에서 빠져 공동 기금에
        적립돼요. 보낸 가게 이름은 보이지 않아요.
      </div>

      <Link to="/owner/settlement" className={`${styles.card} ${styles.back}`}>
        <span>
          <b>월 정산으로 돌아가기</b>
          <br />
          <span className={styles.cap}>이번 달 빠져나간 수수료 · 공동 기금 적립</span>
        </span>
        <span aria-hidden="true">›</span>
      </Link>
    </main>
  );
}
