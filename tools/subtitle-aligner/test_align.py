import importlib.util
import shutil
import subprocess
import tempfile
import unittest
import os

import difflib
import random

from guided import PcmAudio, align_passages, matching_blocks, plan_chunks, transcribe, unique_anchors, windows


def word(text, start, end):
    return {"word": text, "start": start, "end": end}


class SubtitleTests(unittest.TestCase):
    def test_guided_anchors_and_insufficient_matches(self):
        book = "one two three four five six seven eight nine ten"
        words = [word(" " + w, i * 20, i * 20 + 1) for i, w in enumerate(book.split())]
        with self.assertRaises(ValueError):
            plan_chunks("unrelated content", {"segments": [{"words": words}]}, 300)
        self.assertEqual(plan_chunks(book, {"segments": [{"words": words}]}, 200, target_seconds=60),
                         [(0, 0.0), (3, 60.0), (6, 120.0), (10, 182.0)])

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
        self.assertEqual(cuts, [(0, 0.), (3, 25.), (10, 31.5)])
        passages = [book.split()[a:b] for (a, _), (b, _) in zip(cuts, cuts[1:])]
        self.assertEqual(passages[1][:2], ["-", "cztery"])
        self.assertEqual([token for passage in passages for token in passage], book.split())

    def test_guided_last_passage_leaves_out_the_credits_only_when_the_end_was_heard(self):
        book = [f"word{i}" for i in range(20)]
        spoken = [word(" " + w, i, i + .5) for i, w in enumerate(book)]
        credits = [word(f" credit{i}", 21 + i, 21.5 + i) for i in range(20)]
        self.assertEqual(plan_chunks(" ".join(book) + " —", {"segments": [{"words": spoken + credits}]}, 42)[-1], (21, 20.5))
        misheard = spoken[:-1] + [word(" other", 19, 19.5)] + credits
        self.assertEqual(plan_chunks(" ".join(book), {"segments": [{"words": misheard}]}, 42)[-1], (20, 42))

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


def noisy_narration(count, seed=7):
    """A Zipf-like book and a transcription of it with dropped, misheard and inserted words."""
    rng = random.Random(seed)
    vocabulary = [f"w{index}" for index in range(3000)]
    book = rng.choices(vocabulary, [1 / (index + 1) for index in range(3000)], k=count)
    heard = []
    for word in book:
        roll = rng.random()
        if roll < .05:
            continue
        heard.append(rng.choice(vocabulary) if roll < .1 else word)
        if rng.random() < .02:
            heard.append(rng.choice(vocabulary))
    return book, heard


class AnchoredMatchingTests(unittest.TestCase):
    def test_unique_anchors_keep_only_words_once_in_both_and_in_order(self):
        self.assertEqual(unique_anchors(["a", "x", "b", "c", "a", "d"], ["d", "x", "b", "c", "e"]), [(1, 1), (2, 2), (3, 3)])
        self.assertEqual(unique_anchors(["a", "a"], ["a"]), [])

    def test_short_sequences_match_at_least_as_many_words_as_difflib(self):
        book, heard = noisy_narration(400)
        blocks = matching_blocks(book, heard)
        for a, b, size in blocks:
            self.assertEqual(book[a:a + size], heard[b:b + size])
        exact = difflib.SequenceMatcher(None, book, heard, autojunk=False).get_matching_blocks()
        self.assertGreaterEqual(sum(size for _, _, size in blocks), sum(size for _, _, size in exact))

    def test_halved_tables_find_a_subsequence_of_the_same_length(self):
        import guided
        book, heard = noisy_narration(600)
        whole = sum(size for _, _, size in matching_blocks(book, heard))
        cells, guided.TABLE_CELLS = guided.TABLE_CELLS, 500
        try:
            self.assertEqual(sum(size for _, _, size in matching_blocks(book, heard)), whole)
        finally:
            guided.TABLE_CELLS = cells

    def test_a_refrain_is_matched_with_its_own_verse(self):
        # The first refrain is misheard in the middle and the words before the second one too, so the longest common run is the first
        # refrain of the text with the second one heard. difflib takes it and leaves the whole second verse without a place.
        refrain = "dziadek za rzepkę oj przydałby się ktoś na przyczepkę ciągną i ciągną wyciągnąć nie mogą".split()
        verses = [[f"zwrotka{verse}x{index}" for index in range(6)] for verse in range(3)]
        book = [token for verse in verses for token in verse + refrain]
        heard = list(book)
        for index in (13, len(refrain) + 11, 2 * len(refrain) + 12):
            heard[index] = "niesłyszane"
        blocks = matching_blocks(book, heard)
        self.assertTrue(all(a == b for a, b, size in blocks if size), blocks)

    def test_tokens_without_letters_match_nothing(self):
        self.assertEqual(matching_blocks(["", "a", ""], ["", "a"]), [(1, 1, 1), (3, 2, 0)])

    def test_long_sequences_split_at_anchors_and_find_nearly_every_difflib_match(self):
        book, heard = noisy_narration(3000)
        blocks = matching_blocks(book, heard, exact=200)
        self.assertEqual(blocks[-1], (len(book), len(heard), 0))
        for (a, b, size), (next_a, next_b, _) in zip(blocks, blocks[1:]):
            self.assertEqual(book[a:a + size], heard[b:b + size])
            self.assertLessEqual(a + size, next_a)
            self.assertLessEqual(b + size, next_b)
        exact = sum(size for _, _, size in difflib.SequenceMatcher(None, book, heard, autojunk=False).get_matching_blocks())
        self.assertGreaterEqual(sum(size for _, _, size in blocks), exact * .98)

    def test_anchored_plan_still_covers_every_book_word_in_bounded_passages(self):
        book, heard = noisy_narration(3000)
        words = [word(" " + token, index * .4, index * .4 + .3) for index, token in enumerate(heard)]
        import guided
        exact, guided.EXACT_MATCH_WORDS = guided.EXACT_MATCH_WORDS, 200
        try:
            cuts = plan_chunks(" ".join(book), {"segments": [{"words": words}]}, len(heard) * .4 + 1)
        finally:
            guided.EXACT_MATCH_WORDS = exact
        self.assertEqual([token for (a, _), (b, _) in zip(cuts, cuts[1:]) for token in book[a:b]], book)
        self.assertTrue(all(0 < end - start <= 180 for (_, start), (_, end) in zip(cuts, cuts[1:])))


class FakeAudio:
    def __init__(self, duration):
        self.duration = duration
        self.reads = []

    def read(self, start, end):
        self.reads.append((start, end))
        return (start, end)


class FakeResult:
    def __init__(self, value):
        self.value = value

    def to_dict(self):
        return self.value


class FakeModel:
    """Returns one word at the start of every audio range it is given, on that range's local clock."""

    def __init__(self):
        self.calls = []

    def transcribe(self, audio, language, fp16, condition_on_previous_text):
        assert condition_on_previous_text is False, "the model repeats itself when it sees its own previous text"
        self.calls.append(("transcribe", audio))
        start, end = audio
        return FakeResult({"segments": [{"start": 0, "end": end - start, "text": " w", "tokens": [1], "words": [
            {"word": f" w{int(start)}", "start": 1.0, "end": 2.0, "probability": .5, "tokens": [1]}]}]})

    def align(self, audio, text, **options):
        self.calls.append(("align", audio, text))
        return FakeResult({"segments": [{"start": 0.5, "end": 1.5, "words": [{"word": text, "start": 0.5, "end": 1.5}]}]})


class WindowedGuidanceTests(unittest.TestCase):
    def test_windows_split_the_book_into_equal_ranges_no_longer_than_the_window(self):
        self.assertEqual(windows(10, 20), [(0.0, 10.0)])
        self.assertEqual(windows(2500, 1200), [(0.0, 2500 / 3), (2500 / 3, 5000 / 3), (5000 / 3, 2500.0)])
        ranges = windows(50.7 * 3600)
        self.assertTrue(all(0 < end - start <= 1200 for start, end in ranges))
        self.assertEqual([end for _, end in ranges[:-1]], [start for start, _ in ranges[1:]])

    def test_transcription_reads_one_window_at_a_time_and_keeps_book_clock_word_times(self):
        audio, model = FakeAudio(2500), FakeModel()
        transcription = transcribe(model, audio, "pl", size=1200)
        self.assertEqual(audio.reads, windows(2500, 1200))
        words = [word for segment in transcription["segments"] for word in segment["words"]]
        self.assertEqual([word["start"] for word in words], [start + 1 for start, _ in windows(2500, 1200)])
        self.assertEqual(set(words[0]), {"word", "start", "end"})

    def test_passages_are_read_from_their_own_range_and_shifted_to_the_book_clock(self):
        audio, model = FakeAudio(60), FakeModel()
        segments = align_passages(model, audio, "a b c d", [(0, 0.0), (2, 25.0), (4, 60.0)], "pl", 100)
        self.assertEqual(audio.reads, [(0.0, 25.0), (25.0, 60.0)])
        self.assertEqual([(segment["words"][0]["word"], segment["words"][0]["start"]) for segment in segments],
                         [("a b", 0.5), ("c d", 25.5)])

    def test_passage_word_times_stay_inside_their_own_range(self):
        class LateInstantWord(FakeModel):
            def align(self, audio, text, **options):
                start, end = audio
                return FakeResult({"segments": [{"start": -0.1, "end": end - start + .00044, "words": [
                    {"word": text, "start": -0.1, "end": 0.5},
                    {"word": " last", "start": end - start + .00044, "end": end - start + .00044}]}]})

        segments = align_passages(LateInstantWord(), FakeAudio(60), "a b c d", [(0, 0.0), (2, 25.0), (4, 60.0)], "pl", 100)
        words = [word for segment in segments for word in segment["words"]]
        self.assertEqual([(w["start"], w["end"]) for w in words], [(0.0, 0.5), (25.0, 25.0), (25.0, 25.5), (60.0, 60.0)])
        self.assertTrue(all(segment["end"] <= cut for segment, cut in zip(segments, [25.0, 60.0])))

    @unittest.skipUnless(shutil.which("ffmpeg") and importlib.util.find_spec("numpy"), "needs FFmpeg and NumPy")
    def test_pcm_audio_decodes_once_and_reads_exact_sample_ranges(self):
        with tempfile.TemporaryDirectory() as directory:
            source = os.path.join(directory, "tone.m4a")
            subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100",
                            "-t", "3", "-ac", "2", source], check=True)
            audio = PcmAudio(source, directory)
            self.assertAlmostEqual(audio.duration, 3, delta=.1)
            self.assertEqual(len(audio.read(1, 1.5)), 8000)
            self.assertEqual(str(audio.read(0, 1).dtype), "float32")
            self.assertLessEqual(float(abs(audio.read(0, 3)).max()), 1)
            self.assertEqual(len(audio.read(2.9, 10)), audio.samples - int(2.9 * 16000))


if __name__ == "__main__":
    unittest.main()
