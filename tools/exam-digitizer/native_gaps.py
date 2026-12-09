"""Conservative conversion of explicitly numbered PDF gaps to native inline fields.

This converter never derives answers. It accepts only a complete one-to-one map
between printed gap labels and existing reviewed response IDs, retains all other
task text, and leaves ambiguous layouts for separate curation.
"""
from __future__ import annotations

import copy
import argparse
import json
import re
from pathlib import Path
from presentation_audit import ACTIVE_SECTIONS, TASK_HEADING, audit_task


class NeedsCuration(ValueError):
    pass


def task_text(task):
    raw = task.get("source_text_raw", "")
    headings = list(TASK_HEADING.finditer(raw))
    starts = [m for m in headings if m[1] == task["label"]]
    if len(starts) != 1:
        raise NeedsCuration("Task boundary is not unique")
    start = starts[0]
    end = next((m.start() for m in headings if m.start() > start.start()), len(raw))
    text = raw[start.start():end]
    # Remove only a complete, recognizable page header/footer, never bare numbers.
    text = re.sub(
        r"(?m)^\s*POZIOM\s+[ABC][12]\s*\n"
        r"(?:\s*EGZAMIN W GRUPIE[^\n]*\n)?"
        r"[^\n]*20[ \t]*\d[ \t]*\d\s*\n\s*\d+\s*(?:\n|$)", "\n", text)
    score = re.search(r"(?m)^\s*[_−–-]{3,}\s*/[^\n]*(?:\n|$)", text)
    if not score:
        raise NeedsCuration("Missing original score line")
    return text, text[score.end():].strip()


def convert_numbered_gaps(task):
    if "uzupełni" not in task["instruction"].lower():
        raise NeedsCuration("Not an explicit fill-in instruction")
    if any(word in task["instruction"].lower() for word in ("tabel", "podkreśl", "połącz")):
        raise NeedsCuration("Spatial/selection layout needs separate curation")
    if any(item["response_type"] not in ("text", "long_text") for item in task["items"]):
        raise NeedsCuration("Not a text-response task")
    source, text = task_text(task)
    labels = {item["label"]: item["id"] for item in task["items"]}
    if len(labels) != len(task["items"]) or any(not label.isdigit() for label in labels):
        raise NeedsCuration("Labels must be unique printed integers")
    pattern = re.compile(
        r"(?P<dots>(?=(?:\s*[.…_]){4})[.…_](?:[.…_]|\s){3,})"
        r'(?P<closing_quote>[”»"]?)(?P<label>\d+)(?!\d)')
    matches = list(pattern.finditer(text))
    found = [match["label"] for match in matches]
    if len(found) != len(labels) or set(found) != set(labels):
        raise NeedsCuration("Printed gaps do not match all reviewed response labels exactly once")
    # Each replacement removes only the dotted answer space and its printed label.
    # Cue words, example answers, option banks, attributions and punctuation survive.
    native = pattern.sub(lambda m: "{{" + labels[m["label"]] + "}}" + m["closing_quote"], text)
    restored = native
    for match in matches:
        restored = restored.replace(
            "{{" + labels[match["label"]] + "}}" + match["closing_quote"], match[0], 1)
    if restored != text:
        raise NeedsCuration("Text conservation check failed")
    # Remaining dotted spaces might belong to unrepresented response slots.
    if re.search(r"[.…_]{5,}", native):
        raise NeedsCuration("Unnumbered dotted response space remains")
    result = copy.deepcopy(task)
    result["source_text_raw"] = source
    result["interaction_type"] = "gap_fill"
    result["presentation"] = {"layout": "inline_text", "source_refs": task["source_refs"]}
    result["blocks"] = [{"id": task["id"] + "-native-text", "type": "paragraph",
                         "text": native, "source_refs": task["source_refs"]}]
    for item in result["items"]:
        item.pop("prompt_origin", None)
        item["prompt"] = "Luka " + item["label"]
        # Source material remains in the block; prevent full-page duplication and
        # neighboring task content from reaching the student or AI context.
        item["context"] = native
    return result


def convert_profile(profile):
    result = copy.deepcopy(profile)
    converted, pending = [], []
    for section in result["sections"]:
        if section["id"] not in ACTIVE_SECTIONS:
            continue
        for index, task in enumerate(section["tasks"]):
            if not audit_task(task)["requires_curation"]:
                continue
            try:
                section["tasks"][index] = convert_numbered_gaps(task)
                converted.append(task["id"])
            except NeedsCuration as error:
                pending.append({"task_id": task["id"], "reason": str(error)})
    result.setdefault("review", {}).update(state="native_gap_conversion_pending_visual_review", ready_for_import=False)
    return result, {"exam_id": profile["id"], "converted": converted, "pending": pending,
                    "semantic_review_performed": False, "ready_for_publication": False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("profile", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if args.output.exists():
        parser.error("Output exists; use a new path to preserve the original profile")
    result, report = convert_profile(json.loads(args.profile.read_text(encoding="utf-8")))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("x", encoding="utf-8") as stream:
        stream.write(json.dumps(result, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
