package io.github.vcvitaly.isolationplayground;

import org.awaitility.Awaitility;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.SQLException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
public abstract class AbstractPostgresTest {

    /** PostgreSQL error code serialization_failure. */
    protected static final String SERIALIZATION_FAILURE = "40001";

    /** Account ids of the rows inserted by the test fixtures (initial_accounts.sql and inline inserts). */
    protected static final int ALICE_ID = 1;
    protected static final int BOB_1_ID = 2;
    protected static final int BOB_2_ID = 3;

    protected final Logger log = LoggerFactory.getLogger(getClass());

    protected final AtomicReference<TransactionalPhase> phase = new AtomicReference<>();

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:18-alpine");

    @Autowired
    protected AccountsRepository accountsRepository;

    @Autowired
    protected PlatformTransactionManager txManager;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    protected void setPhase(TransactionalPhase phase) {
        this.phase.set(phase);
        log.info("set phase to : {}", phase);
    }

    protected void await(TransactionalPhase awaitedPhase) {
        Awaitility.await().until(() -> phase.get() == awaitedPhase);
    }

    protected Executor getExecutor(String name) {
        return Executors.newSingleThreadExecutor(
                r -> new Thread(r, name)
        );
    }

    /**
     * Asserts that {@code failure} is PostgreSQL's serialization_failure (SQLSTATE 40001).
     * Tests that expect a transaction to be rejected call this, so that a final balance which a
     * lost update would also produce is not mistaken for the rejection.
     */
    protected static void assertSerializationFailure(Throwable failure) {
        assertThat(failure)
                .as("the second writer should have been rejected with a serialization failure")
                .isNotNull();
        assertThat(sqlStateOf(failure))
                .as("SQLSTATE of %s", failure)
                .isEqualTo(SERIALIZATION_FAILURE);
    }

    private static String sqlStateOf(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sqlException && sqlException.getSQLState() != null) {
                return sqlException.getSQLState();
            }
        }
        return null;
    }
}
