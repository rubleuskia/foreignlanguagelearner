import unittest

from presentation_audit import audit_exam, audit_task


class PresentationAuditTests(unittest.TestCase):
    def task(self):
        return {"id": "reading-I", "label": "I", "interaction_type": "single_choice",
                "blocks": [], "items": []}

    def test_cropped_illustration_is_not_a_page_placeholder(self):
        task = self.task()
        task["blocks"] = [{"id": "photo", "type": "image", "image_region": [.1, .2, .3, .4]}]
        self.assertFalse(audit_task(task)["requires_curation"])
        del task["blocks"][0]["image_region"]
        self.assertEqual(audit_task(task)["issues"], ["uncurated_image:photo"])

    def test_multiple_source_underlines_identify_unique_fragments(self):
        task = self.task()
        block = {"id":"source", "type":"paragraph", "text":"Same word, same word; distinct ending.",
                 "underlined_texts":["Same word", "distinct ending"]}
        task["blocks"] = [block]
        self.assertFalse(audit_task(task)["requires_curation"])
        for fragments in (["word"], ["missing"], [""], "word"):
            block["underlined_texts"] = fragments
            self.assertIn("ambiguous_source_underline:source", audit_task(task)["issues"])

    def test_hidden_page_flag_and_label_prompts_are_detected(self):
        task = self.task()
        task["presentation"] = {"source_page_backed": True}
        task["items"] = [{"id": "answer", "prompt_origin": "source_response_label"}]
        self.assertEqual(audit_task(task)["issues"], ["source_page_response_fields", "response_label_only:answer"])

    def test_neighbor_task_is_not_valid_task_text(self):
        task = self.task()
        task["source_text_raw"] = "I. Proszę przeczytać.\nII. Proszę dopasować."
        self.assertIn("raw_text_includes_other_tasks", audit_task(task)["issues"])

    def test_derived_placeholder_still_requires_content(self):
        task = self.task()
        task["items"] = [{"id": "answer", "prompt_origin": "derived_response_label",
                          "prompt": "1 — zobacz oryginalne zadanie powyżej."}]
        self.assertIn("response_label_only:answer", audit_task(task)["issues"])

    def test_typed_bank_cannot_require_an_invisible_choice_id(self):
        task = self.task()
        task["presentation"] = {"layout": "inline_bank"}
        task["blocks"] = [{"text": "Text {{answer}}"}]
        task["items"] = [{"id": "answer", "response_type": "single_choice"}]
        self.assertIn("inline_text_expects_choice_id:answer", audit_task(task)["issues"])
        task["items"][0]["response_type"] = "text"
        self.assertFalse(audit_task(task)["requires_curation"])
        task["blocks"][0]["text"] = "Text without its answer field"
        self.assertIn("inline_field_not_unique:answer", audit_task(task)["issues"])

    def test_statement_controls_must_match_each_rows_allowed_answers(self):
        task = self.task()
        task["presentation"] = {"layout": "true_false_table"}
        task["options"] = [{"id": "yes"}, {"id": "no"}]
        task["items"] = [{"id": "answer", "option_ids": ["private-yes", "private-no"]}]
        self.assertIn("statement_bank_mismatch:answer", audit_task(task)["issues"])

    def test_inactive_writing_does_not_block_objective_sections(self):
        task = self.task()
        writing = self.task() | {"id": "writing-I", "interaction_type": "source_page_response_fields"}
        exam = {"id": "synthetic", "sections": [{"id": "reading", "tasks": [task]},
                                                {"id": "writing", "tasks": [writing]}]}
        self.assertEqual(audit_exam(exam)["tasks_requiring_curation"], 0)


if __name__ == "__main__":
    unittest.main()
