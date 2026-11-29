# Isolation playground module: design and test rationale

Nov 24, 2026 · @Vitakos

## Summary

The module holds 8 concurrency tests against a real PostgreSQL. Each test runs two transactions on separate threads, makes them interleave in a fixed order, and checks what each transaction sees. Together they map which anomalies PostgreSQL's `READ COMMITTED` and `REPEATABLE READ` levels allow and which they turn into errors.

| Layer | Package | Tests | Infrastructure | Question it answers |
| --- | --- | --- | --- | --- |
| 1. Read committed | `readcomitted/` | 3 | Postgres 18 | Which anomalies does `READ COMMITTED` prevent, and which does it let through? |
| 2. Repeatable read | `repeatableread/` | 5 | Postgres 18 | What does a snapshot protect against, what does PostgreSQL do instead of losing an update, and what does it still miss? |

All 8 tests pass (run on 24 Nov 2026 against `postgres:18-alpine` via Testcontainers 2.0.4, with the fixes from [Findings](#findings-while-writing-this-report) applied). The three serialization-failure tests hit `ERROR: could not serialize access due to concurrent update`, which Spring JDBC 7.0.6 translates to `CannotAcquireLockException`. Since the fixes, they assert SQLSTATE `40001` directly, and each fails if the second transaction is switched to `READ COMMITTED`.

## Background

A transaction's **isolation level** decides which effects of other, concurrent transactions it can see. The SQL standard defines four levels by the phenomena each one forbids. PostgreSQL implements them with multiversion concurrency control (MVCC): readers see a snapshot of committed row versions and never block writers. Its [isolation table](https://www.postgresql.org/docs/18/transaction-iso.html#MVCC-ISOLEVEL-TABLE) is stricter than the standard in two cells: no dirty reads even at `READ UNCOMMITTED`, and no phantoms at `REPEATABLE READ`.

| Level in PostgreSQL 18 | Snapshot taken | Dirty read | Non-repeatable read | Phantom | Lost update (read-modify-write) | Read skew | Write skew |
| --- | --- | --- | --- | --- | --- | --- | --- |
| [`READ COMMITTED`](https://www.postgresql.org/docs/18/transaction-iso.html#XACT-READ-COMMITTED) (default) | At the start of every statement | No | Yes | Yes | Yes | Yes | Yes |
| [`REPEATABLE READ`](https://www.postgresql.org/docs/18/transaction-iso.html#XACT-REPEATABLE-READ) | At the first statement of the transaction | No | No | No | No: error 40001 | No | Yes |
| [`SERIALIZABLE`](https://www.postgresql.org/docs/18/transaction-iso.html#XACT-SERIALIZABLE) | As `REPEATABLE READ`, plus dependency tracking | No | No | No | No: error 40001 | No | No: error 40001 |

The anomaly names come from Berenson et al., [*A Critique of ANSI SQL Isolation Levels*](https://arxiv.org/abs/cs/0701157). That paper showed that the standard's three phenomena do not describe snapshot-based systems, and added the ones this suite tests:

| Anomaly | History in Berenson et al. | Plain meaning | Test |
| --- | --- | --- | --- |
| P1 dirty read | `w1[x] … r2[x] … (a1 or c1)` | T2 reads T1's uncommitted write | `NoDirtyReadsNonRepeatableTest` |
| P2 non-repeatable read | `r1[x] … w2[x] … c2 … r1[x]` | T1 reads the same row twice and gets two values | `NoDirtyReadsNonRepeatableTest` |
| P3 phantom | `r1[P] … w2[y in P] … c2 … r1[P]` | T1 runs the same predicate twice and gets new rows | `NoNonRepeatableReadsTest` |
| P4 lost update | `r1[x] … w2[x] … w1[x] … c1` | Two read-modify-write cycles overlap; one write is lost | `LostUpdateTest`, both `SerializationFailure…` lost-update tests |
| A5A read skew | `r1[x] … w2[x] … w2[y] … c2 … r1[y]` | T1 sees x before and y after T2's change | `ReadSkewTest`, `SerializationFailureIntererstAccrualTest` |
| A5B write skew | `r1[x] … r2[y] … w1[y] … w2[x] … (c1 and c2)` | Both check the same invariant on old data, then write different rows | `WriteSkewTest` |

Two PostgreSQL rules explain most of the outcomes:

1. **Writers wait for writers.** An `UPDATE` takes a [row lock](https://www.postgresql.org/docs/18/explicit-locking.html#LOCKING-ROWS) (`FOR NO KEY UPDATE` for an update of non-key columns). A second `UPDATE` of the same row blocks until the first transaction ends. Under `READ COMMITTED` it then re-evaluates its `WHERE` clause on the new row version and proceeds. Under `REPEATABLE READ`, if the first transaction committed, it fails with `could not serialize access due to concurrent update`, [SQLSTATE `40001`](https://www.postgresql.org/docs/18/errcodes-appendix.html) (`serialization_failure`).
2. **The snapshot is taken lazily.** Under `REPEATABLE READ` the snapshot is taken at the first statement that is not a transaction-control command, not at `BEGIN`. A test that sends "TX2 started" before TX2 has run a query has not fixed TX2's view yet.

PostgreSQL's answer to a 40001 is to [retry the whole transaction](https://www.postgresql.org/docs/18/mvcc-serialization-failure-handling.html), including the logic that chose the values. It has no automatic retry.

Kleppmann's [Hermitage](https://github.com/ept/hermitage) runs the same kind of hand-written interleavings against many databases. Its PostgreSQL results agree with the table above: `repeatable read` prevents lost update (P4) and read skew (G-single) but not write skew (G2-item). This module is a Java/Testcontainers version of that idea, focused on one database.

## How the module is built

### Build

| Dependency | Version | Why |
| --- | --- | --- |
| `spring-boot-starter-data-jdbc` | managed by Spring Boot 4.0.5 | `JdbcTemplate`, `DataSourceTransactionManager`, `TransactionTemplate` |
| `spring-boot-starter-flyway`, `flyway-database-postgresql` | managed, 12.3.0 | Creates `accounts` on context start |
| `org.postgresql:postgresql` | managed | JDBC driver |
| `spring-boot-starter-web` | managed | Unused by the tests; makes `RANDOM_PORT` start a web server |
| `testcontainers-postgresql`, `testcontainers-junit-jupiter` | 2.0.4 | `PostgreSQLContainer` (`postgres:18-alpine`), `@Testcontainers` / `@Container` |
| `spring-boot-starter-data-jdbc-test` | managed | Spring test support, `@Sql` |
| `awaitility` | 4.3.0 | `await(phase)` and the lock-wait poll |
| `assertj-core` | 3.11.1 (from `buildSrc`) | Assertions |

The conventions plugin in `buildSrc` sets a Java 25 toolchain and applies Lombok.

### Data

| File | Content | Used by |
| --- | --- | --- |
| `db/migration/V1775061234__accounts.sql` | `accounts(id integer PK identity, client text, amount numeric)` | Flyway, once per context |
| `sql/initial_accounts.sql` | alice 1000.00 (id 1); bob 100.00 (id 2) and 900.00 (id 3) | Dirty-read, read-skew and phantom tests |
| `sql/truncate_accounts.sql` | `TRUNCATE TABLE accounts` | Every test, `AFTER_TEST_METHOD` |
| Inline `@Sql(statements = …)` | Per-test rows (alice 800 or 900; bob 200 + 700 or 200 + 800) | Lost-update, serialization-failure and write-skew tests |

Bob has two accounts on purpose. A per-client total (`sum(amount) WHERE client = 'bob'`) is the smallest example of an invariant that spans two rows, which read skew, write skew and the interest-accrual query all need. Alice has one account and is the target for single-row anomalies.

`AccountsRepository` sends plain SQL through `NamedParameterJdbcTemplate`. Two kinds of write matter for the rationale:

| Method | SQL | Why it matters |
| --- | --- | --- |
| `withdraw` / `deposit` | `UPDATE accounts SET amount = amount ∓ :amount WHERE id = :id` | Atomic in the database. Never loses an update, even at `READ COMMITTED` |
| `setAmount` | `UPDATE accounts SET amount = :amount WHERE id = :id` | Writes a value computed in Java from an earlier `SELECT`. This is the read-modify-write that loses updates |

The lost-update tests use `setAmount` and the skew tests use `withdraw`/`deposit`. That split is what makes each anomaly appear.

### Support classes

| Class | Role |
| --- | --- |
| `AbstractPostgresTest` | `@SpringBootTest` + `@Testcontainers`; one `postgres:18-alpine` container in a `@Container static` field; injects `AccountsRepository` and `PlatformTransactionManager`; holds the phase (`AtomicReference<TransactionalPhase>`), `await`, `setPhase`, `getExecutor` and `assertSerializationFailure` |
| `TransactionalPhase` | Marker interface. Each test declares a private `Phases` enum that implements it |
| `TestUtil` | `sleep(ms)` that rethrows `InterruptedException`; still used by `LostUpdateTest` |

**Why `@DirtiesContext`.** A `@Container static` field in an abstract base belongs to each concrete subclass's lifecycle: Testcontainers [starts it before the first test method and stops it after the last](https://java.testcontainers.org/test_framework_integration/junit_5/). Spring caches the application context across classes, so without `@DirtiesContext` the second class got a cached `DataSource` pointing at the first class's stopped container. Discarding the context after each class gives every class a new container and context. That costs about a second per class but keeps classes isolated. The avro module solves the same problem with singleton containers instead.

**Why `TransactionTemplate`.** Each test needs two transactions with different isolation levels on two threads, committed or rolled back at a chosen moment. [`TransactionTemplate`](https://docs.spring.io/spring-framework/reference/data-access/transaction/programmatic.html#tx-prog-template) makes both explicit: `setIsolationLevel(...)` per template, commit when the callback returns, roll back on an exception or `status.setRollbackOnly()`. `AGENTS.md` requires it for the same reason.

**Why cleanup is `@Sql`.** Each test seeds its rows `BEFORE_TEST_METHOD` and truncates `AFTER_TEST_METHOD` ([script execution phases](https://docs.spring.io/spring-framework/reference/testing/testcontext-framework/executing-sql.html#testcontext-executing-sql-declaratively-script-execution-phases)). Rolling back the test's transaction would not work, because the interesting writes commit on other threads.

**Why a phase enum and `await`.** Sleeps are slow and wrong whenever a thread is late; the first tests used them and were rewritten. Now one thread sets a shared `AtomicReference` and the other polls it with Awaitility. Numbered enum names (`_1_TX1_…`, `_2_TX2_…`) give the order of the steps, so the interleaving can be read from the enum alone; the `test-sequence-diagram` skill uses them as signal arrows. A signal that means "committed" is set after `execute(...)` returns, never inside the callback. Where a step cannot signal at all (a statement blocked on a lock), the test asks PostgreSQL instead, by polling `pg_stat_activity` from the main thread.

**Why named single-thread executors.** `getExecutor("tx1-thread")` gives each transaction its own named thread, so log lines say which transaction did what. Tests without it run on `ForkJoinPool.commonPool()`.

**Why `assertSerializationFailure`.** In the lost-update races, a rejected second writer and a silently lost update leave the same balance. The helper walks the caught exception's causes for an `SQLException` with SQLSTATE `40001`, so the test proves the rejection instead of inferring it.

### Tests

| Class | Level(s) | Setup | What it checks |
| --- | --- | --- | --- |
| `readcomitted/NoDirtyReadsNonRepeatableTest` | RC + RC | alice 1000 | TX2 reads 1000 while TX1's withdrawal is open, then 800 after TX1 commits |
| `readcomitted/ReadSkewTest` | RC + RC | bob 100 + 900 | TX2 reads bob's accounts on either side of TX1's transfer and sums 1100 |
| `readcomitted/LostUpdateTest` | RC + RC | alice 800 | Two read-modify-write deposits of 100 end at 900, not 1000 |
| `repeatableread/NoNonRepeatableReadsTest` | RR + RR | alice, bob, bob | TX2 still sees 3 rows after TX1 inserts and commits `charlie`; the main thread sees 4 |
| `repeatableread/SerializationFailureAfterLookupAndUpdateTest` | RR + RR | alice 900 | TX2's write after TX1's commit fails with 40001; final 1000 |
| `repeatableread/SerializationFailureInsteadOfLostUpdateTest` | RC + RR | alice 800 | Same race with TX1 at RC; TX2 still fails with 40001; final 900 |
| `repeatableread/SerializationFailureIntererstAccrualTest` | RC + RR | alice 1000; bob 200 + 800 | TX2's interest `UPDATE` waits on TX1's lock, then fails with 40001; bob 200 + 700, alice 1000 |
| `repeatableread/WriteSkewTest` | RR + RR | bob 200 + 700 | Both see total 900, each withdraws 600 from a different account, both commit; total −300 |

## Findings while writing this report

Four tests passed for weaker reasons than their names claimed. All four are now fixed; findings 5–7 are open.

| # | Finding | Evidence | Fix (status) |
| --- | --- | --- | --- |
| 1 | `SerializationFailureInsteadOfLostUpdateTest` could not tell a serialization failure from a lost update. Both end at 900. | Probe before the fix: with TX2 switched to `READ_COMMITTED`, the test still passed and no serialization error was logged. | **Fixed.** TX2 records the exception it catches; the test calls `assertSerializationFailure`, a new helper in `AbstractPostgresTest` that walks the cause chain for an `SQLException` with SQLSTATE `40001`. Same probe after the fix: fails with "the second writer should have been rejected". |
| 2 | `SerializationFailureAfterLookupAndUpdateTest` had the same gap: a lost update and a 40001 both end at 1000. | Same arithmetic as #1: 900 + 100 from either writer. | **Fixed** as #1. Probe with TX2 at `READ_COMMITTED` now fails. |
| 3 | `SerializationFailureIntererstAccrualTest` passed even if the race was missed. TX2 announced its phase *before* sending the `UPDATE`, and TX1 committed after a fixed `sleep(100)`. A late `UPDATE` would see bob at 900, skip him, and leave the same 200 + 700. | Code reading. | **Fixed.** The main thread (outside any transaction) polls `pg_stat_activity` until a session of this database has `wait_event_type = 'Lock'`, then lets TX1 commit, so TX2 is provably blocked on bob's row. The test now asserts the 40001 and that alice is still 1000 (TX2 rolled back as a whole). TX1's level is set to RC explicitly instead of a commented-out line. Probe with TX2 at `READ_COMMITTED` now fails. |
| 4 | `ReadSkewTest` signalled `_3_…` *inside* TX1's callback, so before `COMMIT`, while TX2 expected to read the committed 1000 from account 3. It worked only because Awaitility polls [every 100 ms by default](https://github.com/awaitility/awaitility/wiki/Usage). | Code reading; `NoDirtyReadsNonRepeatableTest` set its commit phase after `execute` returns. | **Fixed.** The phase, renamed `_3_TX1_DEPOSITED_TO_BOB2_AND_COMMITTED`, is set after `t1.execute(...)` returns. `desc.md` updated. Not probed: the race window is too small to trigger on demand. |
| 5 | `NoNonRepeatableReadsTest` checks a **phantom** (a new row appearing), not a non-repeatable read (a changed row). Its own `desc.md` ends with "No phantom read!". | Code reading. | Rename it to `NoPhantomReadsTest`, or add a second test that updates a row TX2 has already read. |
| 6 | `LostUpdateTest` orders both reads before both writes using `sleep(100)` on the common pool. A thread delayed by more than 100 ms reads 900 and the test fails. | Code reading. | Use the phase hand-off (both reads, then the writes), as the serialization-failure tests do. |
| 7 | `AccountsService` is `@Deprecated` and unused. Its `readAndDeposit` would deposit `balance + amount` on top of the balance. | `grep`: no references outside the class. | Delete it. |

Typos that are part of class and package names: `readcomitted`, `SerializationFailureIntererstAccrualTest`, `runArbitratrySelect`.

### Deviations from `AGENTS.md`

| Rule | In this module | Comment |
| --- | --- | --- |
| Java 21 | Java 25 toolchain (`buildSrc`) | Code uses Java 22+ unnamed variables (`_ ->`) and a Java 25 instance `main` |
| Schema via `schema.sql` | Flyway migration `V1775061234__accounts.sql` | Predates the rule |
| No Lombok | `@Getter`, `@RequiredArgsConstructor` in `AccountsRepository`; `@UtilityClass` in `TestUtil`; `@Slf4j` in `AccountsService` and `SerializationFailureInsteadOfLostUpdateTest` | Lombok comes from the shared conventions plugin |
| Names end with `IntegrationTest` | All names end with `Test` | Not changed; the shorter names match the anomaly each test shows |
| One shared context per package | A new context and container per class (`@DirtiesContext`) | Deliberate, see [Support classes](#support-classes) |

## Why these test cases

The suite walks up the isolation ladder one anomaly at a time. Each test pins one cell of the table in [Background](#background) to a real PostgreSQL result, and both levels have tests for "prevented" and "still allowed".

```mermaid
flowchart LR
  subgraph RC["READ COMMITTED"]
    A["NoDirtyReadsNonRepeatable<br/>P1 prevented · P2 allowed"]
    B["ReadSkew<br/>A5A allowed"]
    C["LostUpdate<br/>P4 allowed"]
  end
  subgraph RR["REPEATABLE READ"]
    D["NoNonRepeatableReads<br/>P3 prevented"]
    E["SerializationFailure… ×3<br/>P4 / A5A → 40001"]
    F["WriteSkew<br/>A5B allowed"]
  end
  C -- "same race, higher level" --> E
  B -- "same race, higher level" --> E
  A -- "next phenomenon up" --> D
  E -- "what snapshots still miss" --> F
```

### Selection principles

1. **One anomaly per test, named after it.** Each class demonstrates one history from Berenson et al. (two for the dirty-read test, which shows P1 prevented and P2 allowed in one transaction). A failure points at one rule.
2. **The anomaly is asserted, not just tolerated.** `ReadSkewTest` asserts 1100, `LostUpdateTest` 900, `WriteSkewTest` −300. These tests fail if PostgreSQL becomes *stricter*. That is the point: they record what the level allows today.
3. **Same race, one level higher.** The lost-update race (two read-modify-writes on one row) appears at RC + RC, RR + RR and RC + RR. The read-skew shape (a multi-row read racing a transfer) appears at RC and, as interest accrual, at RR. Holding the race fixed and changing only the level makes the level the only cause of the different outcome.
4. **Explicit interleaving, not timing.** The order of steps is coded as numbered phases, the commit point is signalled, and a lock wait is detected through `pg_stat_activity`. `LostUpdateTest` still relies on `sleep` (finding 6); it is the oldest pattern in the suite, not a deliberate choice.
5. **Single-statement writes where atomicity is not the point.** Skew tests use `amount = amount ± x`, which never loses an update. Lost-update tests use `setAmount`, which does. Using the wrong one would hide or fake the anomaly.
6. **Start from familiar data.** The alice/bob accounts and the interest-accrual query look like the examples in Egor Rogov's *PostgreSQL 14 Internals*, Part I (see references; not checked against the book). Results can then be compared with a published explanation.

### Layer 1: why each read-committed case

| Test | Rule it exercises | Why it was chosen |
| --- | --- | --- |
| `NoDirtyReadsNonRepeatableTest` | Each statement sees data committed before it began | The baseline. One transaction shows both the guarantee (no P1) and its limit (P2), so the reader sees the statement-level snapshot directly. TX1 also reads its own uncommitted write (800), which shows that "uncommitted" only hides data from *other* transactions |
| `ReadSkewTest` | Two statements, two snapshots | Each read is correct on its own, but together they give 1100. This is the smallest case where statement-level consistency is not enough, and it motivates `REPEATABLE READ` |
| `LostUpdateTest` | Writers wait, then re-check `WHERE` and apply their own `SET` | TX2's `UPDATE` waits for TX1's lock and then writes 900 computed from a stale read. The lock does not help because the stale value was computed in Java. It shows why atomic `UPDATE … SET x = x + 1` or `SELECT … FOR UPDATE` matter at this level |

### Layer 2: why each repeatable-read case

| Test | Rule it exercises | Why it was chosen |
| --- | --- | --- |
| `NoNonRepeatableReadsTest` | Transaction-level snapshot; PostgreSQL prevents phantoms at RR | The committed `charlie` row stays invisible to TX2 and appears to the main thread. The snapshot is taken at TX2's first `SELECT`, after TX1's insert but before its commit. The "TX2 started" phase does not fix the snapshot (rule 2 in Background) |
| `SerializationFailureAfterLookupAndUpdateTest` | Second updater of a row changed by a committed transaction gets 40001 | The `LostUpdateTest` race at RR + RR. Instead of silently losing a write, PostgreSQL raises an error and the application must retry |
| `SerializationFailureInsteadOfLostUpdateTest` | The check runs in the transaction that writes second | Same race with TX1 at RC. TX2 still fails, so protecting a read-modify-write only needs the reading transaction to be RR |
| `SerializationFailureIntererstAccrualTest` | Same rule, reached through a lock wait and a predicate (`HAVING sum(amount) >= 1000`) | TX2's snapshot says bob has 1000 and qualifies. By the time its lock wait ends, TX1 has moved 100 out and committed. At RC the waiting `UPDATE` would re-check its `WHERE` on the new row version and proceed, so it could pay interest to a client who no longer qualifies (inferred from the docs' re-check rule; no test runs it at RC). At RR it fails instead. TX1 is RC: only TX2's level matters |
| `WriteSkewTest` | RR only conflicts on *the same row*; disjoint writes both commit | Each transaction checks bob's total (900), withdraws 600 from a *different* account, and both commit. The −300 total shows the anomaly RR cannot see, and why `SERIALIZABLE` exists |

The lesson of the suite: in PostgreSQL, a higher isolation level does not make concurrent code correct by itself. It turns some silent anomalies into errors, so the application must catch 40001 and [retry the whole transaction](https://www.postgresql.org/docs/18/mvcc-serialization-failure-handling.html). Write skew still needs `SERIALIZABLE` or an explicit lock.

## Known limits and possible next steps

- **No `SERIALIZABLE` test.** `WriteSkewTest` has no counterpart showing SSI aborting one of the two transactions with `could not serialize access due to read/write dependencies among transactions`.
- **No read-skew counterpart at RR.** `ReadSkewTest` at `REPEATABLE READ` would read 900 from account 3 and sum to 1000. The interest-accrual test covers this only indirectly.
- **No non-repeatable-read test at RR** (see finding 5).
- **Retries are not shown.** Every 40001 is caught and rolled back; no test retries and reaches the correct total (1000, or 900 + 100 for the mixed case).
- **No explicit locking.** `SELECT … FOR UPDATE` as the fix for `LostUpdateTest` at RC, and `FOR SHARE` or a materialised conflict for write skew, are untested. The `locking-playground` module starts on this.
- **No `READ UNCOMMITTED` test** showing that PostgreSQL treats it as `READ COMMITTED`.
- **Money as `double`.** `Account.amount` maps `numeric` to `double`. The test values are exact in binary, so it does not matter here.
- **Shared fixtures.** `db-common` now has `AbstractPostgresTest` and `TransactionalPhase` as test fixtures, but this module still uses its own copies.

## References

### Specifications and API docs (opened while writing)

- PostgreSQL 18. [Transaction Isolation](https://www.postgresql.org/docs/18/transaction-iso.html): [isolation table](https://www.postgresql.org/docs/18/transaction-iso.html#MVCC-ISOLEVEL-TABLE), [Read Committed](https://www.postgresql.org/docs/18/transaction-iso.html#XACT-READ-COMMITTED), [Repeatable Read](https://www.postgresql.org/docs/18/transaction-iso.html#XACT-REPEATABLE-READ), [Serializable](https://www.postgresql.org/docs/18/transaction-iso.html#XACT-SERIALIZABLE).
- PostgreSQL 18. [Explicit Locking: Row-Level Locks](https://www.postgresql.org/docs/18/explicit-locking.html#LOCKING-ROWS). A plain `UPDATE` takes `FOR NO KEY UPDATE`.
- PostgreSQL 18. [Serialization Failure Handling](https://www.postgresql.org/docs/18/mvcc-serialization-failure-handling.html): retry the complete transaction.
- PostgreSQL 18. [Error Codes](https://www.postgresql.org/docs/18/errcodes-appendix.html): `40001 serialization_failure`.
- Spring Framework. [Programmatic Transaction Management: `TransactionTemplate`](https://docs.spring.io/spring-framework/reference/data-access/transaction/programmatic.html#tx-prog-template).
- Spring Framework. [Executing SQL Scripts: script execution phases](https://docs.spring.io/spring-framework/reference/testing/testcontext-framework/executing-sql.html#testcontext-executing-sql-declaratively-script-execution-phases).
- Testcontainers for Java. [JUnit 5 integration](https://java.testcontainers.org/test_framework_integration/junit_5/): lifecycle of `static` `@Container` fields.
- Awaitility. [Usage](https://github.com/awaitility/awaitility/wiki/Usage): default poll interval and poll delay 100 ms, timeout 10 s.

### Articles and books

- Martin Kleppmann. [Hermitage: testing transaction isolation levels](https://github.com/ept/hermitage). The PostgreSQL results match this suite: `repeatable read` prevents P4 and G-single, not G2-item.
- Egor Rogov. [PostgreSQL 14 Internals](https://postgrespro.com/community/books/internals), Postgres Professional, free PDF. Part I, "Isolation and MVCC", explains snapshots, row versions and the anomalies at each level in PostgreSQL's own terms.
- Martin Kleppmann (2017). [Designing Data-Intensive Applications](https://dataintensive.net/), O'Reilly. The "Transactions" chapter covers read skew, lost updates and write skew. (Chapter number and contents cited from memory; the site shows no table of contents.)

### Research

- H. Berenson, P. Bernstein, J. Gray, J. Melton, E. O'Neil, P. O'Neil (1995). "A Critique of ANSI SQL Isolation Levels." Proc. ACM SIGMOD 1995, pp. 1–10; [arXiv:cs/0701157](https://arxiv.org/abs/cs/0701157). Defines P4 (lost update), A5A (read skew) and A5B (write skew), and shows that Snapshot Isolation prevents P4 and A5A but not A5B. That is exactly the boundary between `SerializationFailure…` tests and `WriteSkewTest`. (Checked against the arXiv copy.)
- D. R. K. Ports, K. Grittner (2012). "Serializable Snapshot Isolation in PostgreSQL." PVLDB 5(12), pp. 1850–1861; [arXiv:1208.4179](https://arxiv.org/abs/1208.4179). Describes how PostgreSQL 9.1+ implements `SERIALIZABLE`, the missing counterpart to `WriteSkewTest`. The PostgreSQL docs cite it as `[ports12]`.

The following could not be opened from here (ACM returned 403, MIT's server refused the connection). They are cited from memory; check the details before quoting them.

- A. Adya (1999). "Weak Consistency: A Generalized Theory and Optimistic Implementations for Distributed Transactions." PhD thesis, MIT. Defines anomalies as cycles in a dependency graph (G0, G1, G-single, G2), the vocabulary Hermitage uses.
- A. Fekete, D. Liarokapis, E. O'Neil, P. O'Neil, D. Shasha (2005). "Making Snapshot Isolation Serializable." ACM TODS 30(2), doi:10.1145/1071610.1071615. Characterises the dependency patterns under which SI is not serializable. Write skew is the basic case.
- M. J. Cahill, U. Röhm, A. Fekete (2008). "Serializable Isolation for Snapshot Databases." SIGMOD 2008, doi:10.1145/1376616.1376690. The SSI algorithm that PostgreSQL's `SERIALIZABLE` builds on.
- The DOI of Berenson et al. is given as `10.1145/223784.223785` in some sources and `10.1145/568271.223785` in Hermitage's README; it was not resolved here.
- The resemblance between this module's data and Rogov's examples (alice 1000; bob 100 + 900; `amount * 1.01 … HAVING sum(amount) >= 1000`) could not be checked, because the PDF's text is not extractable here.
