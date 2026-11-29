import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '@/api/client.js';
import { getAssociationSettlement, getMyWalletTransactions } from '@/api/settlement.js';
import styles from './FundLedgerPage.module.css';

const MONTH_KEY = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit' });
const SHORT_DATE = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'numeric', day: 'numeric' });
const LONG_DATE = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric' });
const MONTH_COUNT = 3;
const TX_PAGE_SIZE = 100;
const won = (amount) => `${amount.toLocaleString('ko-KR')}원`;
const signedWon = (amount) => `${amount >= 0 ? '+' : '−'}${won(Math.abs(amount))}`;
const monthLabel = (month) => `${Number(month.split('-')[1])}월`;

/** 이번 달부터 거슬러 MONTH_COUNT달(오래된 달 먼저, 목업 칩 순서) */
function recentMonths(nowMs = Date.now()) {
  const [y, m] = MONTH_KEY.format(nowMs).split('-').map(Number);
  return Array.from({ length: MONTH_COUNT }, (_, i) => {
    const d = new Date(Date.UTC(y, m - 1 - i, 1));
    return `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, '0')}`;
  }).reverse();
}

// 공동 기금에 소개 수수료가 들어오고 나간 거래(CONTRACTS.md 「3」 walletTx.type). 상인회 쿠폰 예산 잡기 · 해제는 적립이 아니라 뺀다
const FUND_TX_LABELS = Object.freeze({
  fund_deposited: '소개 수수료 적립',
  fee_difference_deposited: '방문 금액 정정 · 수수료 차액 적립',
  fee_difference_withdrawn: '방문 금액 정정 · 수수료 차액 출금',
});

function stateText(settlement) {
  if (settlement.status === 'confirmed') return `상인회 확정${settlement.confirmedAt ? ` · ${LONG_DATE.format(new Date(settlement.confirmedAt))}` : ''}`;
  return '잠정 · 확정 전(미정산)';
}

/**
 * 상인회 공동 기금 적립 내역(A-07, A28 · FR-STL-05 · 06). 확정 목업 AssocFund: 달 고르기, 그 달 공동 기금 적립 합계 · 소개 건수 · 확정 상태,
 * 적립 내역, 수수료 · 정산 확정 안내. A-04 공동 기금 · 정산의 '공동 기금 적립 내역 ›'에서 들어온다.
 * 월 합계 · 확정 상태 · 가게별 적립은 월 정산(D17), 날짜별 입금은 기금 거래 내역(D9)에서 온다. 손님 정보는 없다.
 * ponytail: 목업의 '가게 · 날짜 · 금액' 한 줄은 기금 거래에 가게가 없어(D9) 가게별 합계와 날짜별 입금으로 나눠 보여준다. 거래에 가게가 생기면 한 줄로 합친다.
 */
export default function FundLedgerPage() {
  const [months] = useState(() => recentMonths());
  const [month, setMonth] = useState(months[months.length - 1]);
  const [settlement, setSettlement] = useState(null); // { month, data } | { month, error }
  const [ledger, setLedger] = useState(null); // { items } | { error }

  useEffect(() => {
    let active = true;
    getAssociationSettlement(month)
      .then((data) => active && setSettlement({ month, data }))
      .catch((error) => active && setSettlement({ month, error }));
    return () => {
      active = false;
    };
  }, [month]);

  useEffect(() => {
    let active = true;
    getMyWalletTransactions({ page: 0, size: TX_PAGE_SIZE })
      .then((data) => active && setLedger({ items: data.items ?? [] }))
      .catch((error) => active && setLedger({ error }));
    return () => {
      active = false;
    };
  }, []);

  const current = settlement?.month === month ? settlement : null;
  const data = current?.data;
  const deposits = (ledger?.items ?? []).filter((tx) => FUND_TX_LABELS[tx.type] && MONTH_KEY.format(new Date(tx.createdAt)) === month);
  const stores = (data?.stores ?? []).filter((store) => store.totalFee !== 0).sort((a, b) => b.totalFee - a.totalFee);

  return (
    <main className={styles.page}>
      <div className={styles.months} role="tablist" aria-label="정산 달">
        {months.map((key) => (
          <button key={key} type="button" role="tab" aria-selected={key === month} className={key === month ? `${styles.month} ${styles.monthOn}` : styles.month} onClick={() => setMonth(key)}>
            {monthLabel(key)}
          </button>
        ))}
      </div>

      {!current && <p className={styles.cap}>적립 내역을 불러오는 중이에요…</p>}
      {current?.error && (
        <p className={styles.cap} role="alert">
          {current.error instanceof ApiError && current.error.status === 403 ? '상인회만 볼 수 있어요.' : '적립 내역을 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.'}
        </p>
      )}

      {data && (
        <>
          <section className={styles.summary} aria-label={`${monthLabel(month)} 공동 기금 적립`}>
            <div className={styles.summaryLabel}>{monthLabel(month)} 공동 기금 적립</div>
            <div className={`${styles.summaryValue} ${styles.num}`}>₩{data.totalFee.toLocaleString('ko-KR')}</div>
            <div className={`${styles.summarySub} ${styles.num}`}>
              소개 {data.count.toLocaleString('ko-KR')}건 · {stateText(data)}
            </div>
          </section>

          <h2 className={styles.sectionTitle}>가게별 적립</h2>
          <section className={`${styles.card} ${styles.list}`}>
            {stores.length === 0 && <p className={styles.cap}>이 달에는 적립된 소개 수수료가 없어요.</p>}
            {stores.map((store) => (
              <div key={store.storeId} className={styles.item}>
                <div className={styles.itemHead}>
                  <span>
                    <b>{store.storeName}</b> <span className={styles.cap}>소개 {store.count}건</span>
                  </span>
                  <b className={`${styles.num} ${styles.itemFee}`}>{signedWon(store.totalFee)}</b>
                </div>
                {Boolean(store.feeDifference) && <div className={`${styles.cap} ${styles.num}`}>방문 금액 정정 차액 {signedWon(store.feeDifference)} 포함</div>}
              </div>
            ))}
          </section>
        </>
      )}

      <h2 className={styles.sectionTitle}>최근 적립 내역</h2>
      <section className={`${styles.card} ${styles.list}`}>
        {!ledger && <p className={styles.cap}>불러오는 중이에요…</p>}
        {ledger?.error && <p className={styles.cap}>기금 입금 내역을 불러오지 못했어요.</p>}
        {ledger?.items && deposits.length === 0 && <p className={styles.cap}>이 달에는 기금 입금이 없어요.</p>}
        {deposits.map((tx) => (
          <div key={tx.id} className={styles.item}>
            <div className={styles.itemHead}>
              <span>
                <b>{FUND_TX_LABELS[tx.type]}</b>
                <br />
                <span className={`${styles.cap} ${styles.num}`}>{SHORT_DATE.format(new Date(tx.createdAt))} · 방문 처리 때 확정</span>
              </span>
              <b className={`${styles.num} ${styles.itemFee}`}>{signedWon(tx.amount)}</b>
            </div>
          </div>
        ))}
      </section>

      <div className={styles.notice}>
        수수료는 받은 가게의 가상 잔액에서 빠져 공동 기금에 적립돼요. 정산 확정은 확인 기록일 뿐이라 잔액과 수수료는 바뀌지 않아요. 손님 정보는 이 목록에 나오지 않아요.
      </div>

      <Link to="/association/settlement" className={`${styles.card} ${styles.back}`}>
        <span>
          <b>월 정산으로 돌아가기</b>
          <br />
          <span className={styles.cap}>가게별 수수료 · 평균 방문 금액 · 확정</span>
        </span>
        <span aria-hidden="true">›</span>
      </Link>
    </main>
  );
}
