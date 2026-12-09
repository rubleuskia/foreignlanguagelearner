import copy
import unittest

from native_gaps import NeedsCuration, convert_numbered_gaps


def task():
    return {"id": "grammar-II", "label": "II", "instruction": "Proszę uzupełnić tekst.",
            "source_refs": [{"source_id": "paper", "page": 2}],
            "source_text_raw": "I. Proszę przeczytać.\nInny tekst.\nII. Proszę uzupełnić tekst.\n____ / 1 p.\n"
                               "Mam kota PRZYKŁAD. Widzę ........1 (kot)1 i ……………2 (pies)2.\nIII. Proszę wybrać.\n",
            "blocks": [{"id": "page", "type": "image"}], "options": [],
            "items": [{"id": "gap-" + str(n), "label": str(n), "response_type": "text",
                       "prompt_origin": "source_response_label", "prompt": str(n),
                       "max_score_units": 50, "grading": {"accepted_answers": [answer], "mode": "exact"}}
                      for n, answer in [(1, "kota"), (2, "psa")]]}


class NativeGapTests(unittest.TestCase):
    def test_bounds_text_and_preserves_cues_examples_keys_and_identity(self):
        original = task()
        before = copy.deepcopy(original)
        result = convert_numbered_gaps(original)
        self.assertEqual(original, before)
        text = result["blocks"][0]["text"]
        self.assertEqual(text, "Mam kota PRZYKŁAD. Widzę {{gap-1}} (kot)1 i {{gap-2}} (pies)2.")
        self.assertNotIn("Inny", result["source_text_raw"])
        self.assertNotIn("III.", result["source_text_raw"])
        for old, new in zip(original["items"], result["items"]):
            self.assertEqual(old["grading"], new["grading"])
            self.assertEqual(old["id"], new["id"])
            self.assertEqual(old["max_score_units"], new["max_score_units"])

    def test_missing_duplicate_and_unrepresented_slots_fail_closed(self):
        for replace in ["........1", "........3", "........2 ........"]:
            with self.subTest(replace=replace):
                value = task()
                value["source_text_raw"] = value["source_text_raw"].replace("……………2", replace)
                with self.assertRaises(NeedsCuration):
                    convert_numbered_gaps(value)

    def test_tables_and_choice_tasks_require_curation(self):
        for instruction in ["Proszę uzupełnić tabelę.", "Proszę podkreślić formy."]:
            value = task() | {"instruction": instruction}
            with self.assertRaises(NeedsCuration):
                convert_numbered_gaps(value)

    def test_youth_imperative_heading_and_multi_digit_labels(self):
        value = task()
        value["source_text_raw"] = value["source_text_raw"].replace("II. Proszę", "II. Przeczytaj i")
        value["source_text_raw"] = value["source_text_raw"].replace("……………2 (pies)2", "……………10 (pies)10")
        value["items"][1]["label"] = "10"
        self.assertIn("{{gap-2}} (pies)10", convert_numbered_gaps(value)["blocks"][0]["text"])

    def test_complete_youth_footer_is_removed_without_eating_body_numbers(self):
        value = task()
        value["source_text_raw"] = value["source_text_raw"].replace(
            "\nIII. Proszę wybrać.\n",
            "\nW roku 2022 było 15 osób.\nPOZIOM B2\n"
            "EGZAMIN W GRUPIE DOSTOSOWANEJ DO POTRZEB DZIECI I MŁODZIEŻY\n"
            "czerwiec 202   2\n15\nIII. Proszę wybrać.\n")
        text = convert_numbered_gaps(value)["blocks"][0]["text"]
        self.assertIn("W roku 2022 było 15 osób.", text)
        self.assertNotIn("POZIOM", text)
        self.assertNotIn("EGZAMIN W GRUPIE", text)

    def test_sentence_period_before_a_date_is_not_a_gap(self):
        value = task()
        value["source_text_raw"] = value["source_text_raw"].replace(
            "\nIII. Proszę wybrać.\n", "\nTo koniec zdania.\n    23 lutego 2023 roku.\nIII. Proszę wybrać.\n")
        text = convert_numbered_gaps(value)["blocks"][0]["text"]
        self.assertIn("To koniec zdania.\n    23 lutego 2023 roku.", text)

    def test_closing_quote_before_printed_gap_label_is_preserved(self):
        value = task()
        value["source_text_raw"] = value["source_text_raw"].replace("……………2", "„……………”2")
        text = convert_numbered_gaps(value)["blocks"][0]["text"]
        self.assertIn("„{{gap-2}}”", text)

    def test_score_line_can_use_printed_minus_characters(self):
        value = task()
        value["source_text_raw"] = value["source_text_raw"].replace("_", "−")
        text = convert_numbered_gaps(value)["blocks"][0]["text"]
        self.assertIn("{{gap-1}}", text)
        self.assertIn("{{gap-2}}", text)


if __name__ == "__main__":
    unittest.main()
