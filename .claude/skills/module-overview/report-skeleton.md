<!--
Sections marked [module] appear only in module mode, [commit] only in commit mode.
Unmarked sections appear in both. Delete these markers and this comment when writing.
-->

# <Module> module: design and test rationale   <!-- [commit]: # <Module>: <topic of the commits> -->

<Mon DD, YYYY> · @<author>

## Summary

<One or two sentences: what the module tests (or what the covered commits add), and how many tests in how many layers. Each layer answers one question about <domain>.>

<!-- [commit] -->
| Commit | Date | What it does | Size |
| --- | --- | --- | --- |
| `<sha>` <subject> | <DD Mon YYYY, HH:MM> | <one line> | <N files, +A / −D> |

| Layer | Package | Tests | Infrastructure | Question it answers |
| --- | --- | --- | --- | --- |
| 1. <name> | `<pkg>/` | <n> | <None / Postgres / Kafka …> | <question> |

<"All N tests pass on `<sha>`." or "The suite was not run for this report: <reason>." Name the container images and versions.>

## Background

<The theory a reader needs to follow every assertion. Define each term once, with an inline link to the primary spec section. Use a rule table: rule from the spec → effect / anomaly → allowed or prevented at each level.>

| <Rule / level / anomaly> | <Effect> | <…> |
| --- | --- | --- |

<One paragraph tying the concept to older or broader literature (book chapter, paper, pattern).>

<!-- [module] -->
## How the module is built

### Build

| Dependency | Version | Why |
| --- | --- | --- |

### Data

<Table of each fixture (migration, seed script, inline @Sql, schema file) and what it varies. Explain any deliberate trick (shared record names, two rows per client, isolation level per transaction).>

### Support classes

| Class | Role |
| --- | --- |

<One short paragraph per non-obvious design decision. A past change that explains it gets one clause, not a story.>

### Tests

| Class | Tests | Setup | What it checks |
| --- | --- | --- | --- |

<!-- [commit] one section per covered commit; keep only the subsections it touches -->
## Commit <sha>: <short title>

<One paragraph: what the commit adds or changes and how the pieces fit.>

### Build / Data / Support classes / Tests

<Same tables as module mode, limited to what this commit added or changed, with the reason for each change.>

<!-- [commit] for review-fix commits, instead of the subsections above -->
## Commit <sha>: review fixes

| # | Finding | Fix | How it was verified |
| --- | --- | --- | --- |

## Findings   <!-- only if probes or code reading found weak tests -->

| # | Finding | Evidence | Fix (status) |
| --- | --- | --- | --- |

### Deviations from `AGENTS.md`

| Rule | In this module | Comment |
| --- | --- | --- |

## Why these test cases

<One paragraph: the coverage goal that drove the selection.>

```mermaid
<optional: layer diagram or the key interleaving>
```

### Selection principles

1. **<Principle>.** <Explanation tied to concrete tests.>

### Layer 1: why each case

| Case / test | Rule it exercises | Why it was chosen |
| --- | --- | --- |

### Layer 2: …

<The single most important lesson of the suite, in one or two sentences, with a link to the idea it reflects.>

## Known limits and possible next steps

- **<Gap>.** <One or two sentences.>

## References

### Specifications and API docs (opened while writing)

- <Org>. [<Title, version>](<url>): <sections used>.

### Articles and books

- <Author> (<year>). [<Title>](<url>). <Why it is relevant.>

### Research

<If any entry could not be opened: "These were cited from memory; check the details before quoting them.">

- <Authors> (<year>). "<Title>." <Venue>, [doi:<doi>](https://doi.org/<doi>). <Which test it relates to and how.>
