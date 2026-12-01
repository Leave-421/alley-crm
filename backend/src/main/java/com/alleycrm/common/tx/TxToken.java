package com.alleycrm.common.tx;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 지금 트랜잭션을 가리키는 토큰. 잠금 결과(쿠폰 · 행사)에 담아, 그 잠금이 지금 트랜잭션에서 얻은 것인지 확인한다(D27 · E25).
 * 같은 트랜잭션 안에서는 같은 객체, 트랜잭션이 끝나면 버린다. 동일성(==)으로 비교한다.
 */
public final class TxToken {

    private static final Object KEY = TxToken.class;

    private TxToken() {
    }

    /** 트랜잭션 밖이면 {@link IllegalStateException} */
    public static TxToken current() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("트랜잭션 안에서만 쓸 수 있다");
        }
        TxToken token = (TxToken) TransactionSynchronizationManager.getResource(KEY);
        if (token == null) {
            TxToken created = new TxToken();
            TransactionSynchronizationManager.bindResource(KEY, created);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void suspend() {
                    TransactionSynchronizationManager.unbindResourceIfPossible(KEY);
                }

                @Override
                public void resume() {
                    TransactionSynchronizationManager.bindResource(KEY, created);
                }

                @Override
                public void afterCompletion(int status) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(KEY);
                }
            });
            token = created;
        }
        return token;
    }

    /** 지금 트랜잭션의 토큰인지 */
    public boolean isCurrent() {
        return TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.getResource(KEY) == this;
    }
}
