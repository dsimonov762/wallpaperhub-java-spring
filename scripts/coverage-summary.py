#!/usr/bin/env python3
"""Coverage of every module, from the JaCoCo reports that `./mvnw verify` wrote (docs/COVERAGE.md).

Prints a table of line and branch coverage per module, and appends it to the job summary of GitHub Actions when GITHUB_STEP_SUMMARY is set.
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


def main():
    base = sys.argv[1] if len(sys.argv) > 1 else "."
    rows = []
    for report in sorted(glob.glob(os.path.join(base, "*", "target", "site", "jacoco", "jacoco.xml"))):
        module = os.path.relpath(report, base).split(os.sep)[0]
        root = ET.parse(report).getroot()
        lines, branches = counter(root, "LINE"), counter(root, "BRANCH")
        rows.append((module, share(lines), f"{lines[0]} / {lines[1]}", share(branches)))
    table = ["| module | lines | covered / all | branches |", "|---|---|---|---|"]
    table += [f"| {m} | {l} | {c} | {b} |" for m, l, c, b in rows] or ["| (no report found) | | | |"]
    text = "\n".join(table)
    print(text)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write("### Test coverage\n\n" + text + "\n")


if __name__ == "__main__":
    main()
