import json
import plistlib
import unittest

import convert_strings as convert


class NamingTests(unittest.TestCase):
    def test_snake_case_from_english_text(self):
        self.assertEqual("interface_language", convert.android_name("Interface language"))
        self.assertEqual("delete", convert.android_name("Delete “%@”?"))
        self.assertEqual("d_unique_words", convert.android_name("%d unique words"))
        self.assertEqual("n_2_books", convert.android_name("2 books"))
        self.assertEqual("continue_", convert.android_name("Continue"))
        self.assertEqual("in_progress_", convert.android_name("In progress"))
        self.assertEqual("s", convert.android_name("Русский"))

    def test_long_names_are_cut_at_a_word(self):
        name = convert.android_name("Books, dictionary, progress and statistics created without an account can move once")
        self.assertLessEqual(len(name), convert.MAX_NAME_LENGTH)
        self.assertFalse(name.endswith("_"))

    def test_collisions_get_a_hash_suffix_in_any_order(self):
        keys = ["Delete", "Delete “%@”?", "English"]
        names = convert.assign_names(keys)
        self.assertEqual(names, convert.assign_names(list(reversed(keys))))
        self.assertTrue(names["Delete"].startswith("delete_"))
        self.assertTrue(names["Delete “%@”?"].startswith("delete_"))
        self.assertEqual(3, len(set(names.values())))
        self.assertEqual("english", names["English"])


class FormatTests(unittest.TestCase):
    def test_specifiers_become_positional(self):
        self.assertEqual("Phrase %1$d of %2$d", convert.convert_format("Phrase %d of %d"))
        self.assertEqual("Chapter %1$d · %2$s", convert.convert_format("Chapter %d · %@"))
        self.assertEqual("%1$+d", convert.convert_format("%+d"))
        self.assertEqual("%1$.1f %%", convert.convert_format("%.1f %%"))
        self.assertEqual("%2$s, %1$s", convert.convert_format("%2$@, %1$@"))
        self.assertEqual("%1$d%%", convert.convert_format("%d%%"))

    def test_text_without_specifiers_is_unchanged(self):
        self.assertEqual("100%", convert.convert_format("100%"))
        self.assertEqual("50 % off", convert.convert_format("50 % off"))


class EscapingTests(unittest.TestCase):
    def test_android_escapes(self):
        self.assertEqual("Don\\'t &amp; &lt;b&gt;", convert.escape_android("Don't & <b>"))
        self.assertEqual("\\@home", convert.escape_android("@home"))
        self.assertEqual('" two  spaces "', convert.escape_android(" two  spaces "))
        self.assertEqual("line\\nbreak", convert.escape_android("line\nbreak"))
        self.assertEqual('say \\"hi\\"', convert.escape_android('say "hi"'))


class ParsingTests(unittest.TestCase):
    def test_comments_and_escapes(self):
        text = '/* header */\n"A" = "Б";\n// note\n"Say \\"hi\\"" = "Line\\nTwo";\n"A" = "В";\n'
        self.assertEqual({"A": "В", 'Say "hi"': "Line\nTwo"}, convert.parse_strings(text))


if __name__ == "__main__":
    unittest.main()



class PluralTests(unittest.TestCase):
    STRINGSDICT = plistlib.dumps({
        "Repeat %d phrases": {
            "NSStringLocalizedFormatKey": "%#@count@",
            "count": {
                "NSStringFormatSpecTypeKey": "NSStringPluralRuleType",
                "NSStringFormatValueTypeKey": "d",
                "one": "Повторить %d фразу",
                "few": "Повторить %d фразы",
                "many": "Повторить %d фраз",
                "other": "Повторить %d фразы",
            },
        },
    })

    def test_stringsdict_categories_are_read(self):
        plurals = convert.parse_plurals(self.STRINGSDICT)
        self.assertEqual({"one", "few", "many", "other"}, set(plurals["Repeat %d phrases"]))
        self.assertEqual("Повторить %d фраз", plurals["Repeat %d phrases"]["many"])

    def test_a_plural_key_renders_as_plurals_not_string(self):
        plurals = convert.parse_plurals(self.STRINGSDICT)
        names = convert.assign_names(["Repeat %d phrases", "Repeat"])
        xml = convert.render("ru", names, {"Repeat %d phrases": "Повторить %d фраз", "Repeat": "Повторить"}, plurals)
        self.assertIn('<plurals name="repeat_d_phrases">', xml)
        self.assertIn('<item quantity="one">Повторить %1$d фразу</item>', xml)
        self.assertIn('<item quantity="other">Повторить %1$d фразы</item>', xml)
        self.assertNotIn('<string name="repeat_d_phrases">', xml)
        self.assertIn('<string name="repeat">Повторить</string>', xml)

    def test_the_other_form_is_required(self):
        broken = plistlib.dumps({
            "%d chapters": {
                "NSStringLocalizedFormatKey": "%#@count@",
                "count": {"NSStringFormatSpecTypeKey": "NSStringPluralRuleType", "NSStringFormatValueTypeKey": "d", "one": "%d chapter"},
            },
        })
        with self.assertRaises(ValueError):
            convert.parse_plurals(broken)


class RepositoryTests(unittest.TestCase):
    """The committed iOS files convert; the reader list and the plural files are consistent."""

    def test_reader_keys_point_at_ios_keys_and_every_locale_is_generated(self):
        outputs = convert.convert()
        reader = json.loads(convert.READER_KEYS_FILE.read_text(encoding="utf-8"))
        self.assertTrue(all(name.startswith("reader_") for name in reader))
        for locale in convert.IOS_STRINGS:
            path = convert.READER_RESOURCES / convert.folder(locale) / "strings.xml"
            self.assertIn(path, outputs)
            for name in reader:
                self.assertIn(f'name="{name}"', outputs[path])

    def test_plural_keys_exist_in_every_locale(self):
        tables = {locale: convert.parse_plurals(path.read_bytes()) for locale, path in convert.IOS_PLURALS.items()}
        keys = {frozenset(table) for table in tables.values()}
        self.assertEqual(1, len(keys), "every locale needs the same plural keys")
        self.assertIn("Repeat %d phrases", tables["ru"])
        self.assertIn("%d chapters", tables["ru"])
        self.assertEqual({"one", "few", "many", "other"}, set(tables["ru"]["%d chapters"]))
