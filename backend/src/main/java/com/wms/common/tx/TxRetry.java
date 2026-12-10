package com.wms.common.tx;

import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs a unit of work in its own transaction and retries it (up to 3 attempts) when it loses a race:
 * a stale @Version on a row read before it was locked, or a deadlock / lock timeout reported by PostgreSQL.
 * After the last attempt the exception propagates and becomes 409 VERSION_CONFLICT.
 * Must be called from outside any transaction, otherwise a retry would reuse the failed one.
 */
@Component
public class TxRetry {

    private static final Logger log = LoggerFactory.getLogger(TxRetry.class);
    private static final int MAX_ATTEMPTS = 3;

    private final TransactionTemplate tx;

    public TxRetry(PlatformTransactionManager txManager) {
        this.tx = new TransactionTemplate(txManager);
    }

    public <T> T run(Supplier<T> work) {
        for (int attempt = 1; ; attempt++) {
            try {
                return tx.execute(status -> work.get());
            } catch (OptimisticLockingFailureException | PessimisticLockingFailureException e) {
                if (attempt >= MAX_ATTEMPTS) {
                    throw e;
                }
                log.debug("Concurrent update, retrying ({}/{}): {}", attempt, MAX_ATTEMPTS, e.getMessage());
            }
        }
    }
}
