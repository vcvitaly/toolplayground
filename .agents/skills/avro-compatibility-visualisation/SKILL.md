---
name: avro-compatibility-visualisation
description: Draw Mermaid sequence diagrams for Avro schema compatibility tests and Kafka producer and consumer rollouts. Use when asked to visualize what each version sends, which fields the reader accepts, defaults, or skips, and where incompatible schemas or records are rejected.
---

# Avro compatibility visualisation

1. Find the requested test method or use the supplied scenario. Read the writer and reader schemas, fixture builders, and test assertions to establish the actual field values, schema versions, and message order. Check registry compatibility settings and exception assertions when they affect the outcome.
2. Return a short heading and a fenced `mermaid` block with a `sequenceDiagram`. Use Producer and Consumer participants and include a Kafka topic when the scenario uses one. Add a Schema Registry participant when the registration outcome needs its own arrow. Use arrows for sends, reads, and relevant registration attempts. Label them with the schema version and concrete field values. Use notes to mark upgrades and describe the reader's field outcomes.
3. Show which fields pass through, get reader defaults, or are skipped. When an operation fails, name the component and the field or schema change that caused it. Distinguish registry rejection during schema registration from deserialization failure when the consumer reads a record. Show rejection only when supported by the requested scenario. If every record is accepted, state that directly.
4. Keep the scope to the requested scenario. A short sentence after the diagram can explain the governing compatibility rule or give a source link to the test. If an adjacent rejection case would clarify the rule, identify it as a separate test.

## Example

Use this format for a consumers-first rollout. Adapt participants, fields, and events to the source.

```mermaid
sequenceDiagram
    participant P as Producer
    participant K as Kafka topic
    participant C as Consumer

    P->>K: V1 record · id=1, name=Ada, tier=GOLD
    Note over C: Upgrade consumer to V2
    K->>C: Read V1 backlog
    Note right of C: Accepts id, name, tier<br/>Missing email → defaults to unknown

    Note over P: Upgrade producer to V2
    P->>K: V2 record · id=2, name=Grace, tier=GOLD<br/>email=grace@example.com
    K->>C: Read both records in order · Ada → Grace
    Note right of C: Ada → email=unknown<br/>Grace → email=grace@example.com
```

Both records are accepted. The registry accepts the V2 schema in `BACKWARD` mode because the new `email` field has a reader default.
