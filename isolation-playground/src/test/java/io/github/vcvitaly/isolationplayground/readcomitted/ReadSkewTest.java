package io.github.vcvitaly.isolationplayground.readcomitted;

import io.github.vcvitaly.isolationplayground.AbstractPostgresTest;
import io.github.vcvitaly.isolationplayground.Account;
import io.github.vcvitaly.isolationplayground.TransactionalPhase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlGroup;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

public class ReadSkewTest extends AbstractPostgresTest {

    @Test
    @SqlGroup({
            @Sql(scripts = "/sql/initial_accounts.sql", executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD),
            @Sql(scripts = "/sql/truncate_accounts.sql", executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD)
    })
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void test() {
        TransactionTemplate t1 = new TransactionTemplate(txManager);
        t1.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        TransactionTemplate t2 = new TransactionTemplate(txManager);
        t2.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);

        CompletableFuture<Void> cf1 = CompletableFuture.runAsync(() -> {
            t1.execute(_ -> {
                log.info("Started thread 1");
                accountsRepository.withdraw(BOB_1_ID, 100);
                phase.set(Phases._1_TX1_WITHDRAWN_FROM_BOB1);
                await(Phases._2_TX2_CHECKED_BOB1_AMOUNT);
                accountsRepository.deposit(BOB_2_ID, 100);
                return null;
            });
            // Signal only after execute() has returned, i.e. after COMMIT: TX2 must see the deposit.
            phase.set(Phases._3_TX1_DEPOSITED_TO_BOB2_AND_COMMITTED);
        });

        CompletableFuture<Void> cf2 = CompletableFuture.runAsync(() -> {
            log.info("Started thread 2");
            await(Phases._1_TX1_WITHDRAWN_FROM_BOB1);
            t2.execute(_ -> {
                Account bob2 = accountsRepository.findById(BOB_1_ID);
                assertThat(bob2.amount()).isEqualTo(100);
                phase.set(Phases._2_TX2_CHECKED_BOB1_AMOUNT);
                await(Phases._3_TX1_DEPOSITED_TO_BOB2_AND_COMMITTED);
                Account bob3 = accountsRepository.findById(BOB_2_ID);
                assertThat(bob3.amount()).isEqualTo(1000);
                assertThat(bob2.amount() + bob3.amount()).isEqualTo(1100);
                return null;
            });
        });

        CompletableFuture.allOf(cf1, cf2).join();
    }

    private enum Phases implements TransactionalPhase {
        _1_TX1_WITHDRAWN_FROM_BOB1,
        _2_TX2_CHECKED_BOB1_AMOUNT,
        _3_TX1_DEPOSITED_TO_BOB2_AND_COMMITTED
    }
}
