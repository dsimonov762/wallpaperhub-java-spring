#!/usr/bin/env python3
"""Coverage of every module, from the JaCoCo reports that `./mvnw verify` wrote (docs/COVERAGE.md).

Prints a table of line and branch coverage per module and, for each module, the classes with the lowest line coverage (classes of at least
30 lines, inner classes counted with their outer class), and appends both to the job summary of GitHub Actions when GITHUB_STEP_SUMMARY is set.
Reads */target/site/jacoco/jacoco.xml; a module without a report is listed as such. Never fails: the minimum is enforced by `verify` itself.
"""
import glob
import os
import sys
import xml.etree.ElementTree as ET


def counter(root, kind):
    for element in root.findall("counter"):
        if element.get("type") == kind:
            missed, covered = int(element.get("missed")), int(element.get("covered"))
            return covered, covered + missed
    return 0, 0


def share(pair):
    covered, total = pair
    return "n/a" if total == 0 else f"{100 * covered / total:.1f} %"


def weakest(root, count=6, minimum_lines=30):
    by_class = {}
    for package in root.findall("package"):
        for cls in package.findall("class"):
            name = cls.get("name").split("$")[0]
            covered, total = counter(cls, "LINE")
            old = by_class.get(name, (0, 0))
            by_class[name] = (old[0] + covered, old[1] + total)
    big = [(name.replace("/", "."), pair) for name, pair in by_class.items() if pair[1] >= minimum_lines]
    big.sort(key=lambda item: item[1][0] / item[1][1])
    return big[:count]


def main():
    base = sys.argv[1] if len(sys.argv) > 1 else "."
    rows = []
    gaps = []
    for report in sorted(glob.glob(os.path.join(base, "*", "target", "site", "jacoco", "jacoco.xml"))):
        module = os.path.relpath(report, base).split(os.sep)[0]
        root = ET.parse(report).getroot()
        lines, branches = counter(root, "LINE"), counter(root, "BRANCH")
        rows.append((module, share(lines), f"{lines[0]} / {lines[1]}", share(branches)))
        gaps += [(module, name, share(pair), f"{pair[0]} / {pair[1]}") for name, pair in weakest(root)]
    table = ["| module | lines | covered / all | branches |", "|---|---|---|---|"]
    table += [f"| {m} | {l} | {c} | {b} |" for m, l, c, b in rows] or ["| (no report found) | | | |"]
    text = "\n".join(table)
    if gaps:
        text += "\n\nLeast covered classes (30 lines or more):\n\n| module | class | lines | covered / all |\n|---|---|---|---|\n"
        text += "\n".join(f"| {m} | {n.rsplit('.', 1)[-1]} | {l} | {c} |" for m, n, l, c in gaps)
    print(text)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write("### Test coverage\n\n" + text + "\n")


if __name__ == "__main__":
    main()
