---
name: module-overview
description: Write an extensive Markdown overview of one module of this repo (avro-compatibility, isolation-playground, locking-playground, db-common, …) as it is now, or of specific commits in it (given a commit hash or range) — what the module contains or what each commit changed, the background theory, why each test case was chosen, known gaps, and references to specs, docs and research papers. Use when the user asks to document, describe, explain, write up or review the rationale of a module, a package of tests, or a set of commits, e.g. "write a README for locking-playground" or "explain commits 90174cd and 1a17318".
---

# Module / commits → rationale report

Produces a Markdown report at the depth of `avro-compatibility/README.md`, which is the
**reference example**: read it before writing, and match its structure, density and tone.
The report explains *why* the tests exist, not just what they do, and backs every
domain claim with a link.

## Inputs and modes

- **Module** (required): a directory listed in `settings.gradle`. If the user names a
  package or test class instead, use its module and narrow the report to that package.
- **Commits** (optional): shas or ranges (`a..b`). They decide the mode:

| Mode | When | Describes | Output path |
| --- | --- | --- | --- |
| **Module** | No commits given | The module **as it is now**: build, data, support code, tests, rationale. No commit history, no per-commit or per-phase sections | `<module>/README.md` |
| **Commit** | One or more shas / a range | **What those commits changed**: one `## Commit <sha>` section each, plus the background and rationale for the tests they add or change | `<module>/docs/<first-short-sha>-<slug>.md` |

  In commit mode, merge commits get no section. If a range expands to more than ~5
  commits, ask the user whether they want module mode instead or which commits matter.
- If the target file exists, read it and update it (keep sections that are still true)
  rather than overwrite; ask first if the existing file is not a report of this kind.

## Workflow

1. **Collect facts.**
   ```bash
   python3 .claude/skills/module-overview/collect.py <module> [<rev> ...]
   ```
   It prints commits (date, author, subject, files, +/−), the files per commit, test
   classes with annotation counts, the last JUnit XML results, dependencies, and existing
   docs. Use these numbers verbatim in the tables; do not recount by hand. In module mode
   the commit list is background reading only (it tells you why code looks the way it
   does); it does not go into the report.

2. **Read the code, all of it that matters.** In commit mode, every changed file of every
   covered commit (`git show <sha>`). In both modes, every test class in scope, its base classes and fixtures (in this repo:
   `db-common/src/testFixtures`, `AbstractPostgresTest`, `TransactionalPhase`), `@Sql`
   scripts, migrations / `schema.sql`, resource files (schemas, SQL), `build.gradle`, and
   `buildSrc` conventions it relies on. Read existing `desc.md` / README files and reuse
   their intent, but trust the code where they disagree and say so in the report.
   Read `AGENTS.md` and note every place the module deliberately departs from it.

3. **Get a real test result.** If the JUnit results are missing or older than the last
   covered commit, run the module's tests in the background:
   ```bash
   ./gradlew :<module>:test
   ```
   Testcontainers needs Docker; if it is not available, state in the Summary that the
   suite was not run and quote no pass count. Parameterized tests: use the count from
   the XML results, and mention how many come from one table (as the avro report does).

4. **Group the tests into layers / themes.** A layer is a set of tests that answers one
   question (e.g. "which anomalies does READ COMMITTED allow?"). Usually one package =
   one layer; split or merge when the code says otherwise. Each layer gets: package,
   test count, infrastructure needed, and the question it answers.

5. **Reconstruct the rationale for each test.** For every test answer:
   - Which rule / guarantee / anomaly from the spec or literature does it pin down?
   - What is its *sibling or counterfactual* — the test that shows the opposite outcome
     (allowed vs prevented, accepted vs refused)? If it has none, say so: it is a gap.
   - Why this exact setup (data, interleaving, isolation level, schema change), and what
     would make it pass for the wrong reason?
   - For concurrency tests: the interleaving that matters (which phase/latch orders what),
     and whether ordering relies on `sleep` (fragile) or on explicit signals.
   Then derive the **selection principles** shared across the suite (numbered list,
   3–7 items) — the avro report's "One change per rule", "Both outcomes for every claim",
   "Each guard has a counterfactual", "Ordered by cost" are the model. Do not invent
   intent the code does not support; when the reason is inferred, word it as an inference.

   When you suspect a test would also pass without the behaviour it claims (an assertion
   that a different outcome also satisfies), **probe it**: make the smallest temporary
   edit that removes the behaviour (e.g. lower the isolation level, drop the guard), run
   that one test, record the result, revert, and rerun the suite on clean code. Report
   probes in a "Findings" table with their evidence; never leave a probe edit behind.

6. **Commit mode only: describe each commit.** For each covered commit, say what it
   changed and why, using only the subsections that apply (build, data, support classes,
   tests). Review-fix commits (subjects like "code review", "fix", "quality") get a
   findings table instead — `# | Finding | Fix | How it was verified` — derived from the
   diff; say which fixes were real test bugs (flaky, or passing without testing their claim).

7. **Find references — and verify them.** See *References* below. Budget the effort:
   fetch and check each link before it goes into the report.

8. **Write the report** following `report-skeleton.md` in this directory. Then re-read it
   against the checklist at the end of this file.

9. **Tell the user** the file path, the test result you quoted (or that tests were not
   run), and any references you could not verify.

## Writing rules (match the avro README)

- Title: module mode `# <Module name> module: design and test rationale`; commit mode
  `# <Module>: <topic of the commits>`. Second line: `<Mon DD, YYYY> · @<author>` — take
  the handle from existing reports in the repo if present, otherwise the commit author name.
- **Tables carry the facts**; prose carries the reasoning. Dependencies, fixtures, test
  classes, layers, rules, findings, per-case rationale (and in commit mode, commits) are
  all tables.
- Exact numbers everywhere: test counts, versions, and in commit mode `+N / −M`, file
  counts and timestamps in `DD Mon YYYY, HH:MM`. Every number must come from
  `collect.py`, the build files or a test run.
- **Keep it readable in one sitting.** Module mode never narrates history: no commit
  table, no per-commit or per-phase sections, no "commit X then fixed Y" paragraphs. If a
  past change explains a current design choice, say so in one clause inside that
  choice's paragraph (e.g. "added after classes started sharing a stopped container").
- Short, plain sentences. No marketing words, no "robust/comprehensive/seamless". Name
  classes, methods, files and config keys in backticks.
- Explain each non-obvious design decision in the support code (why singleton containers,
  why a custom deserializer, why `TransactionTemplate` here, why a phase enum) — one
  short paragraph each.
- Call out deliberate deviations from `AGENTS.md` (naming, `@Container static`, cleanup).
- End the rationale section with the single most important lesson of the suite, in one
  or two sentences (the avro report: "compatibility is a contract about deployment order").
- No embedded widgets or placeholders such as `[embedded content: …]`. If a diagram helps,
  use a fenced `mermaid` block (GitHub renders it) — e.g. a sequence diagram of the key
  interleaving, or a layer diagram. For a step-through view of one concurrency test,
  point to the `test-sequence-diagram` skill instead of drawing it here.
- Long enough to be complete, no longer: one row per test or per case; don't repeat the
  same fact in prose and table (e.g. a test described in the tests table and again in the
  rationale table — keep the "what" in one and the "why" in the other).

## References

Cite at three levels, each in its own subsection under `## References`:

1. **Specifications and API docs** — the primary source for every rule the tests rely on
   (e.g. PostgreSQL docs chapter *Transaction Isolation* and *Explicit Locking*, the SQL
   standard's isolation levels, Avro spec, Kafka/Confluent docs, Spring/Testcontainers
   docs). Link to the **version the module uses** (e.g. `postgresql.org/docs/17/…`, not
   `current`, when the version is known from the build or the container image), and deep-
   link to the section anchor. Inline-link the same sources where the claim is made in the
   text, not only in the list.
2. **Articles and books** — canonical explanations (Kleppmann's *Designing Data-Intensive
   Applications* with chapter, Fowler's bliki, vendor engineering blogs, Jepsen analyses).
3. **Research** — peer-reviewed papers that define or study the concept. For this repo's
   themes the usual starting points are, e.g.: Berenson et al. 1995 "A Critique of ANSI
   SQL Isolation Levels"; Adya's 1999 thesis / Adya, Liskov, O'Neil 2000 on generalized
   isolation definitions; Fekete et al. 2005 "Making Snapshot Isolation Serializable";
   Cahill, Röhm, Fekete 2008 "Serializable Isolation for Snapshot Databases"; Ports &
   Grittner 2012 "Serializable Snapshot Isolation in PostgreSQL"; Gray & Reuter
   *Transaction Processing*; Kleppmann's Hermitage test suite; Jepsen reports. Pick only
   what the module's tests actually touch, and say in one clause per entry *why* it is
   relevant to a specific test.

Verification rules:
- Fetch every URL before citing it (the `web-fetch` agent, or WebSearch to locate it);
  confirm the anchor exists and the page says what you claim. Prefer DOIs for papers.
- A source you could not open goes in a clearly labelled block ("cited from memory;
  check the details before quoting them"), as the avro README does. Never present an
  unverified page number, quote, version or DOI as checked.
- Never fabricate a citation. If no source supports a claim, drop the claim or mark it
  as the author's reasoning.
- Don't quote long passages; paraphrase and link.

## Final checklist

- [ ] Summary has the layer table and the test result (or "not run"); in commit mode
      also the commit table.
- [ ] Background explains every concept a test asserts on, with inline spec links.
- [ ] Module mode: one "How the module is built" section (build with *why*, data,
      support classes, tests table) and no history sections.
- [ ] Commit mode: one section per covered commit with only the subsections it touches;
      review commits as a findings table.
- [ ] "Why these test cases": numbered selection principles + per-layer *case → rule →
      why chosen* tables + the one-sentence lesson.
- [ ] Every test of the covered scope appears in some table.
- [ ] Known limits and next steps: concrete gaps (untested levels, anomalies, edge cases,
      fragile timing), each one line.
- [ ] References split into specs/docs, articles/books, research; all links checked or
      explicitly marked unverified.
- [ ] Numbers match `collect.py` output and the test run.
