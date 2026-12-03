#!/usr/bin/env python3
"""Rank src/main source files by uncovered code from a JaCoCo XML report.

Input: build/coverage/report/jacoco.xml (written by `coverageReport`, see gradle/coverage.gradle).
Output: a TSV, one row per source file, ordered by risk: files changed by a commit since
--since come first, and within each group the file with the most missed lines comes first.

Rows are per SOURCE FILE, not per JVM class: one Kotlin file compiles to its class plus a class
per lambda, companion and nested type, and a gap is fixed by reading a file, so the file is the
unit that is useful to rank. The first column names it as `<package>.<File>`.

Usage:
  scripts/coverage-gaps.py [--xml FILE] [--since COMMIT] [--out gaps.tsv] [--markdown FILE] [--top N]
"""
from __future__ import annotations

import argparse
import collections
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SOURCE_ROOTS = ("src/main/kotlin", "src/main/java")


@dataclass
class FileCoverage:
    package: str          # dotted
    name: str             # File.kt
    path: str             # repo-relative path, "" when the source is generated (not in git)
    missed_lines: int
    covered_lines: int
    missed_branches: int
    covered_branches: int
    commits_since: int = 0

    @property
    def lines(self) -> int:
        return self.missed_lines + self.covered_lines

    @property
    def branches(self) -> int:
        return self.missed_branches + self.covered_branches

    @property
    def line_pct(self) -> float:
        return 100.0 * self.covered_lines / self.lines if self.lines else 100.0

    @property
    def branch_pct(self) -> float:
        return 100.0 * self.covered_branches / self.branches if self.branches else 100.0

    @property
    def label(self) -> str:
        return f"{self.package}.{os.path.splitext(self.name)[0]}"


def git(*args: str) -> str:
    return subprocess.run(("git", "-C", REPO) + args, check=True, capture_output=True, text=True).stdout


def tracked_sources() -> dict[str, list[str]]:
    """basename -> tracked paths under the main source roots."""
    by_name: dict[str, list[str]] = collections.defaultdict(list)
    for line in git("ls-files", "--", *SOURCE_ROOTS).splitlines():
        by_name[os.path.basename(line)].append(line)
    return by_name


def declared_package(path: str) -> str:
    """The `package` statement of a source file ("" when it has none)."""
    try:
        with open(os.path.join(REPO, path), encoding="utf-8") as handle:
            for line in handle:
                match = re.match(r"\s*package\s+([\w.]+)", line)
                if match:
                    return match.group(1)
    except OSError:
        pass
    return ""


def resolve_path(package: str, name: str, by_name: dict[str, list[str]]) -> str:
    """Repo path of a report entry.

    The directory is not derivable from the package: `activities/`, `clipboard/` and `emoji/`
    hold files that declare the root package (CLAUDE.md, ARC-048 R4). So match by file name and,
    when two files share a name, by the package each one declares.
    """
    candidates = by_name.get(name, [])
    if len(candidates) == 1:
        return candidates[0]
    for candidate in candidates:
        if declared_package(candidate) == package:
            return candidate
    return ""


def commits_per_file(since: str) -> dict[str, int]:
    """Number of commits in since..HEAD that touched each main source file."""
    counts: dict[str, int] = collections.Counter()
    for line in git("log", "--format=", "--name-only", f"{since}..HEAD", "--", *SOURCE_ROOTS).splitlines():
        if line:
            counts[line] += 1
    return counts


def read_report(xml_path: str) -> tuple[list[FileCoverage], list[FileCoverage]]:
    """(files tracked under the main source roots, everything else in the report).

    The second list is not production source: the debug source set's test activities, and
    library code the compiler inlined under its own file name (Compose's `LazyDsl.kt`).
    """
    by_name = tracked_sources()
    rows: list[FileCoverage] = []
    for package in ET.parse(xml_path).getroot().iter("package"):
        dotted = package.get("name", "").replace("/", ".")
        for source in package.findall("sourcefile"):
            counters = {c.get("type"): (int(c.get("missed")), int(c.get("covered"))) for c in source.findall("counter")}
            missed_lines, covered_lines = counters.get("LINE", (0, 0))
            missed_branches, covered_branches = counters.get("BRANCH", (0, 0))
            name = source.get("name", "")
            rows.append(FileCoverage(dotted, name, resolve_path(dotted, name, by_name),
                                     missed_lines, covered_lines, missed_branches, covered_branches))
    return [r for r in rows if r.path], [r for r in rows if not r.path]


def pct(covered: int, total: int) -> str:
    return f"{100.0 * covered / total:.1f}" if total else "n/a"


def top_level_package(package: str) -> str:
    """`tribixbite.cleverkeys.swipe.ctc` -> `swipe`; the root package -> `(root)`."""
    rest = package.removeprefix("tribixbite.cleverkeys").lstrip(".")
    return rest.split(".")[0] if rest else "(root)"


def markdown(rows: list[FileCoverage], ranked: list[FileCoverage], since: str, top: int) -> str:
    out: list[str] = []
    total_missed = sum(r.missed_lines for r in rows)
    total_lines = sum(r.lines for r in rows)
    total_branch_missed = sum(r.missed_branches for r in rows)
    total_branches = sum(r.branches for r in rows)
    out.append(f"Total: {total_lines - total_missed} of {total_lines} lines covered "
               f"({pct(total_lines - total_missed, total_lines)}%), "
               f"{total_branches - total_branch_missed} of {total_branches} branches "
               f"({pct(total_branches - total_branch_missed, total_branches)}%), {len(rows)} source files, "
               f"{sum(1 for r in rows if r.covered_lines == 0)} with no covered line.\n")

    out.append("| Package | Files | Lines | Missed lines | Line % | Branches | Missed branches | Branch % |")
    out.append("|---|---:|---:|---:|---:|---:|---:|---:|")
    groups: dict[str, list[FileCoverage]] = collections.defaultdict(list)
    for row in rows:
        groups[top_level_package(row.package)].append(row)
    for name, members in sorted(groups.items(), key=lambda kv: -sum(r.missed_lines for r in kv[1])):
        lines = sum(r.lines for r in members)
        missed = sum(r.missed_lines for r in members)
        branches = sum(r.branches for r in members)
        branch_missed = sum(r.missed_branches for r in members)
        out.append(f"| `{name}` | {len(members)} | {lines} | {missed} | {pct(lines - missed, lines)} | "
                   f"{branches} | {branch_missed} | {pct(branches - branch_missed, branches)} |")

    def table(title: str, selection: list[FileCoverage]) -> None:
        out.append(f"\n{title}\n")
        out.append(f"| # | File | Missed lines | Lines | Line % | Missed branches | Branch % | Commits since `{since}` |")
        out.append("|---:|---|---:|---:|---:|---:|---:|---:|")
        for index, row in enumerate(selection, 1):
            out.append(f"| {index} | `{row.label}` | {row.missed_lines} | {row.lines} | {row.line_pct:.1f} | "
                       f"{row.missed_branches} | {pct(row.covered_branches, row.branches)} | {row.commits_since} |")

    by_missed = sorted(rows, key=lambda r: (-r.missed_lines, r.label))
    table(f"Top {top} by missed lines (all files):", by_missed[:top])
    table(f"Top {top} by missed lines among files changed since `{since}`:",
          [r for r in ranked if r.commits_since][:top])
    return "\n".join(out) + "\n"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--xml", default=os.path.join(REPO, "build/coverage/report/jacoco.xml"))
    parser.add_argument("--since", default="baa75be8", help="files touched since this commit rank first")
    parser.add_argument("--out", default=os.path.join(REPO, "build/coverage/report/gaps.tsv"))
    parser.add_argument("--markdown", help="also write the package table and the top lists as Markdown")
    parser.add_argument("--top", type=int, default=25)
    args = parser.parse_args()

    if not os.path.exists(args.xml):
        print(f"coverage-gaps: {args.xml} not found; run scripts/coverage-report.sh first", file=sys.stderr)
        return 2
    rows, outside = read_report(args.xml)
    if outside:
        print(f"coverage-gaps: left out {len(outside)} report entries with no source under src/main "
              f"({sum(r.lines for r in outside)} lines): " + ", ".join(sorted(r.name for r in outside)))
    touched = commits_per_file(args.since)
    for row in rows:
        row.commits_since = touched.get(row.path, 0)

    # Risk order: recently changed code first (a regression can only come from a change), then
    # the amount of code no test executes.
    ranked = sorted(rows, key=lambda r: (0 if r.commits_since else 1, -r.missed_lines, -r.missed_branches, r.label))

    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as handle:
        handle.write("class\tmissed_lines\tmissed_branches\tcovered_pct\tbranch_covered_pct\tlines\tbranches\t"
                     f"commits_since_{args.since}\tsource\n")
        for row in ranked:
            handle.write(f"{row.label}\t{row.missed_lines}\t{row.missed_branches}\t{row.line_pct:.1f}\t"
                         f"{pct(row.covered_branches, row.branches)}\t{row.lines}\t{row.branches}\t"
                         f"{row.commits_since}\t{row.path}\n")

    text = markdown(rows, ranked, args.since, args.top)
    if args.markdown:
        with open(args.markdown, "w", encoding="utf-8") as handle:
            handle.write(text)
    print(text.split("\n", 1)[0])
    print(f"coverage-gaps: {len(ranked)} files -> {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
