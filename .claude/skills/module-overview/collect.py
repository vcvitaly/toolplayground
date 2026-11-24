#!/usr/bin/env python3
"""Collect the hard facts a module overview needs, as Markdown on stdout.

Usage:
  collect.py <module>                      # every commit that touched the module
  collect.py <module> <rev> [<rev> ...]    # only these commits (sha, or a range a..b)

Prints: commits (date, subject, files, +/-), changed files per commit, test classes
with annotation counts, the last JUnit XML results (if any), build.gradle dependencies,
and existing docs in the module. Everything here is fact for the report's tables;
the reasoning is left to the agent.
"""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


def git(*args):
    return subprocess.run(["git", *args], capture_output=True, text=True, check=True).stdout


def commits_for(module, revs):
    if not revs:
        out = git("log", "--format=%H", "--", module)
        return [l for l in out.split() if l]
    shas = []
    for rev in revs:
        if ".." in rev:
            out = git("log", "--format=%H", rev, "--", module)
            shas += [l for l in out.split() if l]
        else:
            shas.append(git("rev-parse", rev).strip())
    if not shas:
        return []
    # --no-walk prints exactly these commits, newest first, without duplicates
    out = git("log", "--no-walk=sorted", "--format=%H", *dict.fromkeys(shas))
    return [l for l in out.split() if l]


def commit_info(sha, module):
    meta = git("show", "-s", "--format=%h%x00%ad%x00%an%x00%s%x00%P", "--date=format:%d %b %Y, %H:%M", sha)
    short, date, author, subject, parents = meta.strip().split("\x00")
    is_merge = len(parents.split()) > 1
    numstat = git("show", "--numstat", "--format=", sha).strip().splitlines()
    files, plus, minus, in_module = [], 0, 0, 0
    for line in numstat:
        parts = line.split("\t")
        if len(parts) != 3:
            continue
        a, d, path = parts
        a = 0 if a == "-" else int(a)
        d = 0 if d == "-" else int(d)
        files.append((path, a, d))
        plus += a
        minus += d
        if path.startswith(module + "/"):
            in_module += 1
    return dict(short=short, date=date, author=author, subject=subject, merge=is_merge,
                files=files, plus=plus, minus=minus, in_module=in_module)


TEST_ANN = re.compile(r"@(Test|ParameterizedTest|RepeatedTest|TestFactory)\b")
CLASS_RE = re.compile(r"\bclass\s+(\w+)")


def test_classes(module):
    root = Path(module) / "src" / "test" / "java"
    rows = []
    if not root.exists():
        return rows
    for f in sorted(root.rglob("*.java")):
        text = f.read_text(encoding="utf-8", errors="replace")
        anns = TEST_ANN.findall(text)
        if not anns:
            continue
        m = CLASS_RE.search(text)
        rel_pkg = f.parent.relative_to(root).as_posix()
        rows.append(dict(path=f.as_posix(), cls=m.group(1) if m else f.stem, pkg=rel_pkg,
                         test=anns.count("Test"), param=anns.count("ParameterizedTest"),
                         other=len(anns) - anns.count("Test") - anns.count("ParameterizedTest"),
                         springboot="@SpringBootTest" in text or "extends Abstract" in text,
                         containers="Container" in text))
    return rows


def junit_results(module):
    d = Path(module) / "build" / "test-results" / "test"
    rows = []
    for f in sorted(d.glob("TEST-*.xml")) if d.exists() else []:
        try:
            s = ET.parse(f).getroot()
        except ET.ParseError:
            continue
        rows.append(dict(name=s.get("name"), tests=int(s.get("tests", 0)),
                         failures=int(s.get("failures", 0)) + int(s.get("errors", 0)),
                         skipped=int(s.get("skipped", 0)), time=s.get("time"),
                         timestamp=s.get("timestamp")))
    return rows


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    module = sys.argv[1].rstrip("/")
    if not Path(module).is_dir():
        sys.exit(f"no such module directory: {module}")
    revs = sys.argv[2:]

    print(f"# Facts for `{module}`\n")
    head = git("rev-parse", "--short", "HEAD").strip()
    dirty = git("status", "--porcelain", "--", module).strip()
    print(f"HEAD: `{head}`{' (module has uncommitted changes)' if dirty else ''}\n")

    print("## Commits (newest first)\n")
    print("| Commit | Date | Author | Subject | Files (in module) | +/− |")
    print("| --- | --- | --- | --- | --- | --- |")
    infos = []
    for sha in commits_for(module, revs):
        c = commit_info(sha, module)
        infos.append(c)
        merge = " (merge)" if c["merge"] else ""
        print(f"| `{c['short']}`{merge} | {c['date']} | {c['author']} | {c['subject']} | "
              f"{len(c['files'])} ({c['in_module']}) | +{c['plus']} / −{c['minus']} |")
    print()
    for c in infos:
        if c["merge"]:
            continue
        print(f"### `{c['short']}` {c['subject']}\n")
        for path, a, d in c["files"]:
            print(f"- `{path}` +{a} / −{d}")
        print()

    print("## Test classes (current working tree)\n")
    rows = test_classes(module)
    print("| Package | Class | @Test | @ParameterizedTest | Other | Spring/containers hint |")
    print("| --- | --- | --- | --- | --- | --- |")
    for r in rows:
        hint = ", ".join(h for h, on in (("spring", r["springboot"]), ("containers", r["containers"])) if on) or "plain"
        print(f"| `{r['pkg']}` | `{r['cls']}` | {r['test']} | {r['param']} | {r['other']} | {hint} |")
    print("\nParameterized tests expand at runtime; take real counts from the JUnit results below.\n")

    print("## Last JUnit results (build/test-results/test)\n")
    res = junit_results(module)
    if not res:
        print("None found. Run the module's tests before quoting counts.\n")
    else:
        print("| Suite | Tests | Failed | Skipped | Time (s) | Ran at |")
        print("| --- | --- | --- | --- | --- | --- |")
        for r in res:
            print(f"| `{r['name']}` | {r['tests']} | {r['failures']} | {r['skipped']} | {r['time']} | {r['timestamp']} |")
        tot = sum(r["tests"] for r in res)
        fail = sum(r["failures"] for r in res)
        print(f"\nTotal: {tot} tests, {fail} failed. These may be stale: compare 'Ran at' with the last commit date.\n")

    gradle = Path(module) / "build.gradle"
    if gradle.exists():
        print("## Dependencies (build.gradle)\n")
        for line in gradle.read_text().splitlines():
            s = line.strip()
            if re.match(r"(implementation|testImplementation|api|runtimeOnly|testRuntimeOnly|testFixtures\w*|compileOnly|annotationProcessor)\b", s) \
                    or s.startswith("def ") or "Version" in s and "=" in s:
                print(f"- `{s}`")
        print()

    print("## Existing docs in the module\n")
    docs = [p for p in Path(module).rglob("*") if p.is_file() and "build" not in p.parts
            and (p.suffix in (".md", ".adoc") or p.name in ("desc.md",))]
    for p in sorted(docs):
        print(f"- `{p.as_posix()}`")
    if not docs:
        print("None.")


if __name__ == "__main__":
    main()
