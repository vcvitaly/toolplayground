package io.github.vcvitaly.isolationplayground.repeatableread;

import io.github.vcvitaly.isolationplayground.AbstractPostgresTest;
import io.github.vcvitaly.isolationplayground.Account;
import io.github.vcvitaly.isolationplayground.TransactionalPhase;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlGroup;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

public class SerializationFailureIntererstAccrualTest extends AbstractPostgresTest {

    /** Sessions of this database that are waiting for a lock held by another transaction. */
    private static final String COUNT_LOCK_WAITERS = """
            SELECT count(*) FROM pg_stat_activity
            WHERE datname = current_database() AND wait_event_type = 'Lock'
            """;

    @Test
    @SqlGroup({
            @Sql(
                    statements = "INSERT INTO accounts VALUES " +
                            "(1, 'alice', 1000.00), (2, 'bob', 200.00), (3, 'bob', 800.00)",
                    executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD
            ),
            @Sql(scripts = "/sql/truncate_accounts.sql", executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD)
    })
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void test() {
        // Only TX2's level matters: the serialization check runs in the transaction that writes second.
        TransactionTemplate t1 = new TransactionTemplate(txManager);
        t1.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        TransactionTemplate t2 = new TransactionTemplate(txManager);
        t2.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);

        AtomicReference<Exception> tx2Failure = new AtomicReference<>();

        CompletableFuture<Void> cf1 = CompletableFuture.runAsync(() -> t1.execute(_ -> {
            log.info("Started transaction 1");
            accountsRepository.withdraw(BOB_2_ID, 100);
            setPhase(Phases._1_TX1_WITHDRAWN_FROM_BOB);
            await(Phases._2_TX2_BLOCKED_ON_BOBS_ROW);
            return null;
        }), getExecutor("tx1-thread"));

        await(Phases._1_TX1_WITHDRAWN_FROM_BOB);
        CompletableFuture<Void> cf2 = CompletableFuture.runAsync(() -> t2.execute(status -> {
            log.info("Started transaction 2");
            try {
                // First statement: the snapshot is taken here and still shows bob with 200 + 800 = 1000.
                accountsRepository.runArbitraryUpdate("""
                        UPDATE accounts SET amount = amount * 1.01
                        WHERE client IN (
                            SELECT client
                            FROM accounts
                            GROUP BY client
                            HAVING sum(amount) >= 1000
                        );
                        """);
            } catch (Exception e) {
                log.warn("Failed to update accounts", e);
                tx2Failure.set(e);
                status.setRollbackOnly();
            }
            return null;
        }), getExecutor("tx2-thread"));

        // Let TX1 commit only once TX2's UPDATE is actually waiting for TX1's lock on row 3.
        // The main thread runs outside any transaction, so every poll sees fresh activity.
        Awaitility.await().until(() -> accountsRepository.runArbitratrySelect(COUNT_LOCK_WAITERS, Long.class) > 0);
        setPhase(Phases._2_TX2_BLOCKED_ON_BOBS_ROW);

        CompletableFuture.allOf(cf1, cf2).join();
        assertSerializationFailure(tx2Failure.get());
        assertThat(accountsRepository.findAll().stream()
                .filter(a -> a.client().equals("bob"))
                .map(Account::amount).toList())
                .containsExactlyInAnyOrderElementsOf(
                        List.of(200.0, 700.0)
                );
        // TX2 rolled back as a whole, so alice did not get her interest either.
        assertThat(accountsRepository.findById(ALICE_ID).amount()).isEqualTo(1000);
    }

    private enum Phases implements TransactionalPhase {
        _1_TX1_WITHDRAWN_FROM_BOB,
        _2_TX2_BLOCKED_ON_BOBS_ROW
    }
}
