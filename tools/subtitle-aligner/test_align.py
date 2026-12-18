import unittest

from guided import plan_chunks


def word(text, start, end):
    return {"word": text, "start": start, "end": end}


class SubtitleTests(unittest.TestCase):
    def test_guided_anchors_and_insufficient_matches(self):
        book = "one two three four five six seven eight nine ten"
        words = [word(" " + w, i * 20, i * 20 + 1) for i, w in enumerate(book.split())]
        with self.assertRaises(ValueError):
            plan_chunks("unrelated content", {"segments": [{"words": words}]}, 300)
        self.assertEqual(plan_chunks(book, {"segments": [{"words": words}]}, 200, target_seconds=60),
                         [(0, 0.0), (3, 60.0), (6, 120.0), (10, 200)])

    def test_guided_default_bounds_dense_matches_to_short_audio_windows(self):
        book = " ".join(f"word{i}" for i in range(100))
        words = [word(" " + w, i * .5, i * .5 + .4) for i, w in enumerate(book.split())]
        cuts = plan_chunks(book, {"segments": [{"words": words}]}, 50)
        passages = list(zip(cuts, cuts[1:]))
        self.assertTrue(all(0 < end - start <= 30 for (_, start), (_, end) in passages))
        restored = [w for ((a, _), (b, _)) in passages for w in book.split()[a:b]]
        self.assertEqual(restored, book.split())

    def test_guided_dialogue_dash_stays_with_following_speech(self):
        book = "Raz dwa trzy - cztery pięć sześć siedem osiem dziewięć."
        starts = [0, 1, 2, 3, 25, 26, 27, 28, 29, 30]
        words = [word(" " + token, start, start + .5)
                 for token, start in zip(book.split(), starts)]
        cuts = plan_chunks(book, {"segments": [{"words": words}]}, 40)
        self.assertEqual(cuts, [(0, 0.), (3, 25.), (10, 40)])
        passages = [book.split()[a:b] for (a, _), (b, _) in zip(cuts, cuts[1:])]
        self.assertEqual(passages[1][:2], ["-", "cztery"])
        self.assertEqual([token for passage in passages for token in passage], book.split())

    def test_guided_punctuation_run_does_not_create_empty_source_passage(self):
        book = "— („ jeden dwa trzy cztery pięć sześć siedem osiem dziewięć dziesięć"
        words = [word(" " + token, i * 21, i * 21 + .5)
                 for i, token in enumerate(book.split())]
        cuts = plan_chunks(book, {"segments": [{"words": words}]}, 260)
        self.assertTrue(all(a < b for (a, _), (b, _) in zip(cuts, cuts[1:])))
        self.assertFalse(any(book.split()[index - 1] in {"—", "(„"}
                             for index, _ in cuts[1:-1]))
        restored = [token for (a, _), (b, _) in zip(cuts, cuts[1:]) for token in book.split()[a:b]]
        self.assertEqual(restored, book.split())

if __name__ == "__main__":
    unittest.main()
