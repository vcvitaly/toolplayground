# Avro compatibility module: changes and test rationale

Nov 24, 2026 · @Vitakos

## Summary

Two commits turn the empty `avro-compatibility` module into a test suite of 42 tests in three layers. Each layer answers one question about Avro schema evolution on Kafka.

| Commit | Date | What it does | Size |
| --- | --- | --- | --- |
| `63aa555` code review and quality fix | 24 Nov 2026, 16:30 | Fixes six review findings: partition ordering, a test that did not test its claim, loose error checks, a fixture type bug, leftover state, and the consumer's polling budget | 7 files, +146 / −41 |
| `76b152d` implement avro compatibility module | 24 Nov 2026, 06:10 | Adds 9 schema versions of one `Customer` record, the test support classes, and the three test layers | 24 files, +1176 / −3 |

| Layer | Package | Tests | Infrastructure | Question it answers |
| --- | --- | --- | --- | --- |
| 1. Avro schema resolution | `resolution/` | 28 (14 of them from one parameterized table) | None | Can this reader schema decode bytes written with that writer schema? |
| 2. Registry rules | `registry/` | 8 | Kafka + Schema Registry | Which schema changes does each compatibility level let through? |
| 3. Rollouts | `kafka/` | 6 | Kafka + Schema Registry | What happens to real producers and consumers when they upgrade in a given order? |

All 42 tests pass on `63aa555`. The integration layers run against Confluent Platform 8.1.7 images started by Testcontainers.

## Background

Avro data carries no field names or types: the bytes can only be decoded with the **writer schema**, the schema they were encoded with. A consumer also has a **reader schema**, the shape it wants. Avro's [schema resolution rules](https://avro.apache.org/docs/1.12.0/specification/#schema-resolution) convert writer-shaped data into reader-shaped data, matching fields by name. Every test in the module checks one of these rules.

| Rule from the Avro spec | Effect when it applies |
| --- | --- |
| A writer field the reader does not have | Ignored |
| A reader field the writer does not have, with a default | Filled from the reader's default |
| A reader field the writer does not have, no default | Error |
| `int` in the writer, `long`, `float` or `double` in the reader | Promoted |
| A reader field with an [alias](https://avro.apache.org/docs/1.12.0/specification/#aliases) that matches a writer field name | Matched as the same field |
| An enum symbol the reader does not know | The reader's [enum `default`](https://avro.apache.org/docs/1.12.0/specification/#enums) if it has one, otherwise an error (enum defaults arrived in Avro 1.9.0, [AVRO-1340](https://issues.apache.org/jira/browse/AVRO-1340)) |

Compatibility names the direction in which these rules must succeed. Confluent's [Schema Evolution and Compatibility](https://docs.confluent.io/platform/current/schema-registry/fundamentals/schema-evolution.html#compatibility-types) guide defines the levels that Schema Registry enforces, and the [order of upgrading clients](https://docs.confluent.io/platform/current/schema-registry/fundamentals/schema-evolution.html#order-of-upgrading-clients) that each one allows.

| Level | Guarantee | Upgrade first | Compared with |
| --- | --- | --- | --- |
| `BACKWARD` (registry default) | New schema reads data written with the old one | Consumers | Latest version only |
| `BACKWARD_TRANSITIVE` | New schema reads data written with every earlier version | Consumers | All versions |
| `FORWARD` | Old schema reads data written with the new one | Producers | Latest version only |
| `FORWARD_TRANSITIVE` | Every earlier schema reads data written with the new one | Producers | All versions |
| `FULL` / `FULL_TRANSITIVE` | Both directions | Either, independently | Latest / all |
| `NONE` | No check | Coordinated by hand | Nothing |

The registry checks a schema when it is registered under a subject. An incompatible schema is refused with [HTTP 409 Conflict](<https://docs.confluent.io/platform/current/schema-registry/develop/api.html#post--subjects-(string-subject)-versions>). The serializer's default [TopicNameStrategy](https://docs.confluent.io/platform/current/schema-registry/fundamentals/serdes-develop/index.html#subject-name-strategy-overview) names the value subject `<topic>-value`.

The same idea predates Kafka. Martin Kleppmann's [comparison of Avro, Protocol Buffers and Thrift](https://martin.kleppmann.com/2012/12/05/schema-evolution-in-avro-protocol-buffers-thrift.html) explains why Avro's name-based resolution makes defaults essential. The [Tolerant Reader](https://martinfowler.com/bliki/TolerantReader.html) pattern is the general principle behind "ignore fields you do not know".

## Commit 76b152d: the module

`76b152d` adds everything the suite needs: a build, nine versions of one record, a small support package, and three test layers that go from pure Avro to real producers and consumers.

### Build

| Dependency | Version | Why |
| --- | --- | --- |
| `org.apache.avro:avro` | 1.12.2 | Schema parsing, binary encoding, `SchemaCompatibility` |
| `io.confluent:kafka-avro-serializer`, `kafka-schema-registry-client` | 8.1.7 | Serializer that registers schemas; registry client |
| `org.apache.kafka:kafka-clients` | managed by Spring Boot 4.0.5 (4.1.2) | Producers, consumers, admin client |
| `org.testcontainers:testcontainers-kafka` | 2.0.4 | `ConfluentKafkaContainer` |
| `spring-boot-starter-test` | managed | `@SpringBootTest`, JUnit 5, AssertJ |

Confluent 8.1.x was chosen because it ships Apache Kafka 4.1.x ([interoperability table](https://docs.confluent.io/platform/current/installation/versions-interoperability.html#cp-and-apache-ak-compatibility)), matching the `kafka-clients` version Spring Boot manages. The module also gained the Confluent Maven repository and lost the unused `spring-boot-starter-web`.

### Schemas

Nine `.avsc` files under `src/main/resources/avro/customer/` all define `io.github.vcvitaly.avro.Customer`. The enum `CustomerSchema` loads each one with its own `Schema.Parser`, because one parser refuses to define the same record name twice.

| File | Change from v1 (`id: int`, `name: string`, `tier: enum {BASIC, GOLD}`) | Backward | Forward |
| --- | --- | --- | --- |
| `v1` | Baseline | — | — |
| `v1-tier-enum-default` | `tier` gets `"default": "BASIC"` | — | — |
| `v2-add-email-with-default` | Adds `email` with default `"unknown"` | Yes | Yes |
| `v2-add-email-no-default` | Adds `email`, no default | No | Yes |
| `v2-remove-name-no-default` | Removes `name` | Yes | No |
| `v2-rename-name-alias` | `name` becomes `fullName`, alias `name` | Yes | No |
| `v2-widen-id-int-to-long` | `id` becomes `long` | Yes | No |
| `v2-add-tier-symbol` | Adds `PLATINUM` | Yes | No (Yes against `v1-tier-enum-default`) |
| `v3-email-drop-default` | Follows `v2-add-email-with-default`; drops the default | Yes against v2, No against v1 | — |

All versions share one record name on purpose. Generated `SpecificRecord` classes for two versions would collide on the classpath, and renaming the namespace per version would stop Avro from treating them as the same record. So the tests use `GenericRecord` and pick the schema explicitly.

### Support classes

| Class | Role |
| --- | --- |
| `AvroBytes` | Encodes a record with its own schema; decodes bytes with an explicit writer + reader pair |
| `Customers` | Builds sample records for any version; reads strings back from `Utf8` |
| `KafkaAvroContainers` | One Kafka and one Schema Registry container on a shared Docker network, started once per JVM |
| `AbstractKafkaAvroIntegrationTest` | Shared `@SpringBootTest` context; a `@TestConfiguration` provides the registry client and Kafka clients |
| `KafkaAvroClients` | Producer per call (writer = the record's schema), consumer per call (reader = a given schema) |
| `ReaderSchemaAvroDeserializer` | Wraps Confluent's `KafkaAvroDeserializer` and decodes into a fixed reader schema |

`ReaderSchemaAvroDeserializer` matters most. A plain `KafkaAvroDeserializer` returning `GenericRecord` hands back data in the writer's schema, so no resolution would ever happen on the consumer side. Pinning the reader schema is what makes a consumer "deployed with v1" or "deployed with v2".

The containers follow the [singleton containers](https://java.testcontainers.org/test_framework_integration/manual_lifecycle_control/#singleton-containers) pattern rather than `@Container static`. A `@Container` field in an abstract base is stopped after each test class, while Spring keeps the cached context that points at it. Kafka uses [`ConfluentKafkaContainer`](https://java.testcontainers.org/modules/kafka/#using-orgtestcontainerskafkaconfluentkafkacontainer) with an extra [listener](https://java.testcontainers.org/modules/kafka/#register-listeners) `kafka:19092` so the registry container can reach the broker by alias.

### Tests

| Class | Tests | What it covers |
| --- | --- | --- |
| `resolution/BackwardResolutionTest` | 6 | v1 bytes read with each v2 reader |
| `resolution/ForwardResolutionTest` | 8 | Each v2 writer read with v1 (and with `v1-tier-enum-default`) |
| `resolution/CompatibilityMatrixTest` | 14 | 7 changes × 2 directions via `SchemaCompatibility.checkReaderWriterCompatibility` |
| `registry/CompatibilityModeIntegrationTest` | 6 | BACKWARD, FORWARD, FULL and NONE accept or refuse specific changes |
| `registry/TransitiveCompatibilityIntegrationTest` | 2 | v1 → v2 → v3 under BACKWARD vs BACKWARD\_TRANSITIVE |
| `kafka/BackwardRolloutIntegrationTest` | 3 | Consumers upgraded first |
| `kafka/ForwardRolloutIntegrationTest` | 3 | Producers upgraded first |

The resolution tests end in `Test` rather than `IntegrationTest`, because they start no containers. That is a deliberate exception to the naming rule in `AGENTS.md`.

## Commit 63aa555: review fixes

`63aa555` fixes six review findings, five rated P2 and one nit. Two of them were real test bugs: one test could fail at random, and one passed without testing what its name claimed.

| # | Finding | Fix | How it was verified |
| --- | --- | --- | --- |
| 1 | Rollout tests asserted arrival order, but records with different keys can land in different partitions. Kafka orders events [only within a partition](https://kafka.apache.org/41/getting-started/introduction/#main-concepts-and-terminology). The reviewer saw the backward test fail with 3 partitions. | `newTopic()` creates every Kafka test topic through the admin client with exactly 1 partition. The order checks stay, because order (backlog first, then new messages) is the point of a rollout. The forward test now checks that no record has `email`, not just the last one. | Full suite green |
| 2 | The `NONE` test only produced v1 and handed v2 to the reader, so removing `NONE` left it green. | Renamed to `withoutTheGuard_aProducerShipsV2AndTheUpgradedConsumerChokesOnTheV1Backlog`. Under `NONE` it now produces and acknowledges a v2 record, then the v2 consumer fails on the v1 record before it. | Probe: with the `NONE` line removed, the second produce was refused with 409 (`READER_FIELD_MISSING_DEFAULT_VALUE`) and the test failed, as it should |
| 3 | Producer rejection checks accepted any `RestClientException`, so a 401 or 500 would count as "incompatible". | New helper `assertProducerRejectedAsIncompatible` requires a `SerializationException` whose cause is a `RestClientException` with status 409. | Full suite green |
| 4 | `Customers` set `id` with a ternary mixing `long` and `int`. Java promotes both branches to `long`, so `int` fields got a `Long`. | Two explicit branches: `Integer` for `int` fields, `Long` for `long` fields. | Full suite green |
| 5 | Topics, subjects and subject compatibility overrides outlived each test, against the `AGENTS.md` rule that tests leave no side effects. Consumers also committed offsets: [`enable.auto.commit`](https://kafka.apache.org/41/configuration/consumer-configs/#consumerconfigs_enable.auto.commit) defaults to `true`. | An `@AfterEach` deletes the test's topics, then for each subject: [`DELETE /config/{subject}`](<https://docs.confluent.io/platform/current/schema-registry/develop/api.html#delete--config-(string-subject)>), a soft delete and a [permanent delete](https://docs.confluent.io/platform/current/schema-registry/schema-deletion-guidelines.html#hard-delete-a-schema) (the registry requires soft before hard), ignoring 404s. Consumers set `enable.auto.commit=false`. | Probe after every test: broker held only `_schemas`, registry held no subjects, no compatibility override remained |
| 6 (nit) | Consumer timeouts were magic numbers and the loop used wall-clock time. | Constants `CONSUME_TIMEOUT` (30 s) and `MAX_POLL_INTERVAL` (500 ms); a `System.nanoTime()` deadline; each `poll()` capped at the time left. | Full suite green |

One detail of fix 3: the project pins AssertJ 3.11.1, which has no `.cause()` navigation, so the helper uses `catchThrowable` and checks `getCause()` directly.

The two probes were temporary edits, reverted before the final run. They are not part of the commit.

## Why these test cases

The cases were picked so that every resolution rule in the Avro spec is hit once, every compatibility direction gets at least one change that passes and one that fails, and every registry guard in the rollout layer is paired with the failure it prevents.

&#91;embedded content: test layers · 42 tests in 3 packages\]

The rollout layer is highlighted because it is the only one that shows a schema passing the registry and still breaking a consumer.

### Selection principles

1. **One change per rule.** Each v2 schema changes exactly one thing, and each maps to one row of the [Avro resolution rules](https://avro.apache.org/docs/1.12.0/specification/#schema-resolution). When a test fails, the cause is the one change, not an interaction between several.
2. **Asymmetric changes on purpose.** Five of the seven changes are compatible in only one direction. Only asymmetric cases tell backward and forward apart; a suite of "add a field with a default" cases would pass under every level and teach nothing.
3. **Both outcomes for every claim.** Each layer shows a change being accepted and a change being refused, so a test that passes for the wrong reason (for example a broken check that always says "compatible") would be caught by its sibling.
4. **Static check and real bytes agree.** `CompatibilityMatrixTest` asks Avro's [`SchemaCompatibility`](<https://avro.apache.org/docs/1.12.0/api/java/org/apache/avro/SchemaCompatibility.html#checkReaderWriterCompatibility(org.apache.avro.Schema,org.apache.avro.Schema)>) for a verdict; the backward and forward resolution tests encode and decode real bytes for the same pairs. Schema Registry relies on the static verdict, so the suite shows it predicts what decoding actually does.
5. **Each guard has a counterfactual.** Every rollout test where the registry refuses a schema has a sibling that shows the consumer crash when the guard is missing or set to the wrong level. Review finding 2 was exactly a test that lost its counterfactual.
6. **Ordered by cost.** Layer 1 runs in about a second with no Docker; layers 2 and 3 need containers. Most rules are pinned in the cheap layer, and the expensive layers add only what needs a registry or a broker.

### Layer 1: why each schema change

| Change | Rule it exercises | Why it was chosen |
| --- | --- | --- |
| Add field with default | Reader default fills a missing field | The safe change. It is the control case: compatible in both directions, so it must pass under every level |
| Add field without default | Missing reader field with no default is an error | The most common mistake. Its forward result surprises people: an old reader simply skips the new field |
| Remove field that has no default | Writer field absent from reader is ignored; reader field absent from writer needs a default | Mirror image of the previous change: backward only |
| Rename with alias | [Aliases](https://avro.apache.org/docs/1.12.0/specification/#aliases) are a reader-side feature | Shows that a rename is only backward compatible, because the alias lives in the new schema that the old reader never sees |
| Widen `int` to `long` | Type promotion | The only type change Avro allows, and only one way: no narrowing |
| Add enum symbol | Unknown symbol uses the reader's enum default, otherwise errors | Shows a failure that depends on the value, not the schema: `GOLD` decodes fine, `PLATINUM` breaks |
| Add enum symbol, reader has enum default | Enum `default`, added in Avro 1.9.0 ([AVRO-1340](https://issues.apache.org/jira/browse/AVRO-1340)) | The fix for the previous row, so the suite shows the remedy as well as the problem |

### Layer 2: why these registry levels

The four level tests use the same changes as layer 1, so a reader can see the registry return the verdict the matrix predicted. `FORWARD` accepting "add field without default" sits next to `BACKWARD` refusing it, which shows the two levels are not interchangeable. `FULL` is checked with the registry's [compatibility test endpoint](<https://docs.confluent.io/platform/current/schema-registry/develop/api.html#post--compatibility-subjects-(string-subject)-versions-(versionId-version)>) rather than by registering, to show the dry-run API. `NONE` is there to show that the registry protects nothing at that level.

The transitive pair was chosen because it is the one case where the default level (`BACKWARD`) is not enough. Confluent's [transitive property](https://docs.confluent.io/platform/current/schema-registry/fundamentals/schema-evolution.html#transitive-property) section explains that non-transitive levels compare only with the latest version. v1 → v2 → v3 is the smallest chain where every step passes but v3 cannot read v1 data, which can still sit on a topic with long retention.

### Layer 3: why these rollouts

The registry guide maps each level to an [upgrade order](https://docs.confluent.io/platform/current/schema-registry/fundamentals/schema-evolution.html#order-of-upgrading-clients): consumers first for BACKWARD, producers first for FORWARD. Each rollout class plays one order end to end:

| Test | Shows |
| --- | --- |
| `upgradedConsumer_readsTheV1BacklogAndNewV2Messages` | The happy path for consumers-first: an upgraded reader handles the old backlog and the new messages |
| `backwardMode_stopsAProducerFromRegisteringAFieldWithoutDefault` | The guard: the serializer's automatic registration is refused with 409, so the bad schema never reaches the topic |
| `withoutTheGuard_aProducerShipsV2AndTheUpgradedConsumerChokesOnTheV1Backlog` | The counterfactual: with `NONE`, the same schema ships and the consumer fails |
| `oldConsumer_readsMessagesFromAnUpgradedProducer` | The happy path for producers-first: an old reader handles new messages |
| `forwardMode_stopsAProducerFromRemovingAFieldOldConsumersNeed` | The guard for producers-first |
| `wrongModeForTheRolloutOrder_breaksOldConsumers` | The trap: BACKWARD accepts the change, but the team upgraded producers first, so old consumers break. The level must match the rollout order |

The last test is the most useful lesson in the suite: a schema can pass the registry and still break production, because compatibility is a contract about deployment order, not about the schema alone. The same idea underlies [consumer-driven contracts](https://martinfowler.com/articles/consumerDrivenContracts.html), where the provider's freedom to change is defined by what its consumers actually depend on.

## Known limits and possible next steps

The suite covers record fields, one enum and one type promotion. These gaps are left out on purpose or for later:

- **Unions and optional fields.** `["null", "string"]` with `default: null` is the most common way to make a field optional, and union branch resolution has its own rules in the spec. Not covered yet.
- **`FORWARD_TRANSITIVE` and `FULL_TRANSITIVE`.** Only the backward transitive pair is tested; the other two follow the same logic.
- **Nested records, arrays and maps.** Resolution recurses into them; no test checks that.
- **Other subject strategies.** Only the default `TopicNameStrategy` is used. `RecordNameStrategy` changes which schemas are compared with each other.
- **`use.latest.version` and pre-registered schemas.** Production setups often turn off `auto.register.schemas`; the tests always register from the producer.
- **Protobuf and JSON Schema.** Schema Registry supports both, with different compatibility rules. The module is Avro only.
- **AssertJ 3.11.1.** The pinned version lacks newer exception navigation. Upgrading it in the shared build conventions would simplify the 409 helper.

## References

### Specifications and API docs (opened while writing)

- Apache Avro. [Specification 1.12.0](https://avro.apache.org/docs/1.12.0/specification/): [Schema Resolution](https://avro.apache.org/docs/1.12.0/specification/#schema-resolution), [Aliases](https://avro.apache.org/docs/1.12.0/specification/#aliases), [Enums](https://avro.apache.org/docs/1.12.0/specification/#enums).
- Apache Avro. [`SchemaCompatibility` Java API 1.12.0](https://avro.apache.org/docs/1.12.0/api/java/org/apache/avro/SchemaCompatibility.html).
- Apache Avro JIRA. [AVRO-1340: enum default for old readers](https://issues.apache.org/jira/browse/AVRO-1340), fixed in 1.9.0.
- Confluent. [Schema Evolution and Compatibility](https://docs.confluent.io/platform/current/schema-registry/fundamentals/schema-evolution.html): compatibility types, transitive property, order of upgrading clients.
- Confluent. [Schema Registry API Reference](https://docs.confluent.io/platform/current/schema-registry/develop/api.html): 409 on incompatible registration, `PUT`/`DELETE /config/{subject}`, compatibility test endpoint.
- Confluent. [Delete Schemas](https://docs.confluent.io/platform/current/schema-registry/schema-deletion-guidelines.html): soft delete before hard delete.
- Confluent. [Formats, Serializers, and Deserializers](https://docs.confluent.io/platform/current/schema-registry/fundamentals/serdes-develop/index.html): `TopicNameStrategy`, `auto.register.schemas`, `use.latest.version`.
- Confluent. [Supported Versions and Interoperability](https://docs.confluent.io/platform/current/installation/versions-interoperability.html): Confluent Platform 8.1.x ships Kafka 4.1.x.
- Apache Kafka 4.1. [Introduction](https://kafka.apache.org/41/getting-started/introduction/): ordering within a partition.
- Apache Kafka 4.1. [Consumer Configs](https://kafka.apache.org/41/configuration/consumer-configs/#consumerconfigs_enable.auto.commit): `enable.auto.commit` defaults to `true`.
- Testcontainers for Java. [Kafka module](https://java.testcontainers.org/modules/kafka/) and [Singleton containers](https://java.testcontainers.org/test_framework_integration/manual_lifecycle_control/#singleton-containers).

### Articles and books

- Martin Kleppmann (2012). [Schema evolution in Avro, Protocol Buffers and Thrift](https://martin.kleppmann.com/2012/12/05/schema-evolution-in-avro-protocol-buffers-thrift.html).
- Martin Kleppmann (2017). [Designing Data-Intensive Applications](https://dataintensive.net/), O'Reilly. Chapter 4, "Encoding and Evolution", covers backward and forward compatibility across Avro, Thrift and Protocol Buffers.
- Martin Fowler (2011). [Tolerant Reader](https://martinfowler.com/bliki/TolerantReader.html).
- Ian Robinson (2006). [Consumer-Driven Contracts: A Service Evolution Pattern](https://martinfowler.com/articles/consumerDrivenContracts.html).

### Research on schema and interface evolution

These papers study how schemas and APIs change in real projects. Their publisher pages could not be opened from here, so they are cited from memory; check the details before quoting them.

- C. Curino, H. J. Moon, L. Tanca, C. Zaniolo (2008). "Schema Evolution in Wikipedia: Toward a Web Information System Benchmark." ICEIS 2008. A long-running study of how a production database schema changed over years of releases.
- S. Scherzinger, M. Klettke, U. Störl (2013). "Managing Schema Evolution in NoSQL Data Stores." DBPL 2013. Covers schema evolution where data of several schema versions coexist, as on a Kafka topic with retention.
- D. Dig, R. Johnson (2006). "How do APIs evolve? A story of refactoring." Journal of Software Maintenance and Evolution, [doi:10.1002/smr.328](https://doi.org/10.1002/smr.328). Finds that most breaking API changes come from refactorings such as renames, the same kind of change as the `fullName` rename test.
- A. Brito, L. Xavier, A. Hora, M. T. Valente (2018). "Why and how Java developers break APIs." SANER 2018, [doi:10.1109/SANER.2018.8330214](https://doi.org/10.1109/SANER.2018.8330214). Asks developers why they introduce breaking changes.
