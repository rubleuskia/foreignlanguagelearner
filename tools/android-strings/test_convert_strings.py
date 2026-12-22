import unittest

import convert_strings as convert


class NamingTests(unittest.TestCase):
    def test_snake_case_from_english_text(self):
        self.assertEqual("interface_language", convert.android_name("Interface language"))
        self.assertEqual("delete", convert.android_name("Delete “%@”?"))
        self.assertEqual("d_unique_words", convert.android_name("%d unique words"))
        self.assertEqual("n_2_books", convert.android_name("2 books"))
        self.assertEqual("continue_", convert.android_name("Continue"))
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
