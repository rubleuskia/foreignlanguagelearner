"""Inventory presentation debt without mistaking source evidence for interactive content.

This is a structural audit, not a claim that the text or answer key was reviewed.
Original PDFs and cropped illustrations are valid evidence; full-page task images
and response-label-only prompts still require curation.
"""
from __future__ import annotations

import argparse
import json
import re
from collections import Counter
from pathlib import Path

ACTIVE_SECTIONS = {"listening", "reading", "grammar"}
TASK_HEADING = re.compile(
    r"(?m)^\s*([IVX]+)\.\s*(?:Proszę|Przeczytaj|Uzupełnij|Wysłuchaj|Posłuchaj|"
    r"Połącz|Zaznacz|Wpisz|Wybierz|Podkreśl|Przekształć|Dopasuj)\b")


def audit_task(task):
    issues = []
    presentation = task.get("presentation", {})
    if (task.get("interaction_type") == "source_page_response_fields"
            or presentation.get("source_page_backed")):
        issues.append("source_page_response_fields")
    for block in task.get("blocks", []):
        if block.get("type") == "image" and not block.get("image_region"):
            issues.append("uncurated_image:" + block["id"])
        if "underlined_texts" in block:
            fragments = block["underlined_texts"]
            if (not isinstance(fragments, list) or any(
                    not isinstance(fragment, str) or not fragment
                    or block.get("text", "").count(fragment) != 1 for fragment in fragments)):
                issues.append("ambiguous_source_underline:" + block["id"])
    for item in task.get("items", []):
        if (item.get("prompt_origin") == "source_response_label"
                or (item.get("prompt_origin") == "derived_response_label"
                    and "zobacz oryginalne zadanie" in item.get("prompt", "").lower())):
            issues.append("response_label_only:" + item["id"])
    layout = presentation.get("layout")
    if layout in {"inline_text", "inline_bank", "inline_choices"}:
        fields = Counter(re.findall(r"\{\{([^{}]+)\}\}", "\n".join(
            block.get("text", "") for block in task.get("blocks", []))))
        for item in task.get("items", []):
            if fields[item["id"]] != 1:
                issues.append("inline_field_not_unique:" + item["id"])
            # The iOS inline bank/text renderer accepts typed text, not option IDs.
            if layout != "inline_choices" and item.get("response_type") in {"single_choice", "multi_choice"}:
                issues.append("inline_text_expects_choice_id:" + item["id"])
    if layout == "true_false_table":
        choices = {option["id"] for option in task.get("options", [])}
        for item in task.get("items", []):
            # Statement controls show the shared task bank for every row.
            if set(item.get("option_ids", [])) != choices:
                issues.append("statement_bank_mismatch:" + item["id"])
    # Raw page text sometimes includes the next task, including its answers/example.
    headings = TASK_HEADING.findall(task.get("source_text_raw", ""))
    if any(label != task.get("label") for label in headings):
        issues.append("raw_text_includes_other_tasks")
    return {"task_id": task["id"], "item_count": len(task.get("items", [])),
            "issues": issues, "requires_curation": bool(issues)}


def audit_exam(exam):
    sections = exam.get("interactive_section_ids", ACTIVE_SECTIONS)
    tasks = [audit_task(task) for section in exam["sections"]
             if section["id"] in sections for task in section["tasks"]]
    return {"exam_id": exam["id"], "revision": exam.get("revision"),
            "task_count": len(tasks), "item_count": sum(t["item_count"] for t in tasks),
            "tasks_requiring_curation": sum(t["requires_curation"] for t in tasks),
            "tasks": tasks}


def inventory(root):
    packages = []
    for path in sorted(Path(root).glob("*/exam.json")):
        report = audit_exam(json.loads(path.read_text(encoding="utf-8")))
        report["package"] = str(path.parent.resolve())
        packages.append(report)
    ids = sorted({p["exam_id"] for p in packages})
    return {"scope": "local immutable packages; does not inspect the live catalog",
            "semantic_review_performed": False, "exam_count": len(ids),
            "package_count": len(packages), "exams": [
                {"exam_id": exam_id,
                 "minimum_remaining_tasks": min(p["tasks_requiring_curation"] for p in packages
                                                if p["exam_id"] == exam_id),
                 "packages": [p for p in packages if p["exam_id"] == exam_id]}
                for exam_id in ids]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("packages_root", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    report = inventory(args.packages_root)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"exams": report["exam_count"], "packages": report["package_count"],
                      "exams_requiring_curation": sum(e["minimum_remaining_tasks"] > 0 for e in report["exams"]),
                      "minimum_remaining_tasks": sum(e["minimum_remaining_tasks"] for e in report["exams"]),
                      "report": str(args.output.resolve())}))


if __name__ == "__main__":
    main()
