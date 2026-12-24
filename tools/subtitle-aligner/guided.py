"""Use rough transcription matches to bound long-book forced alignment.

Memory does not grow with the length of the book: the audio is decoded once to a raw 16 kHz mono
PCM file next to the input and read back one transcription window or one alignment passage at a
time. Only the transcribed words (text and times) of the whole book stay in memory.
"""
import bisect
import collections
import difflib
import math
import os
import re
import subprocess
import tempfile

SAMPLE_RATE = 16000
# Longest stretch transcribed at once. A window boundary can split one spoken word, which only costs
# an anchor; the forced alignment itself never crosses a passage taken from the decoded file.
WINDOW_SECONDS = 1200
# Word sequences up to this length are matched exactly with difflib; its cost grows about quadratically, so a long book is
# first split at words that occur once in both sequences (patience matching) and difflib runs only between those anchors.
EXACT_MATCH_WORDS = 20000


class PcmAudio:
    """16 kHz mono signed 16-bit samples in a raw file, read by time range as float32 like Whisper's loader."""

    def __init__(self, source, directory):
        self.path = os.path.join(directory, "audio.s16le")
        subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-i", source, "-vn", "-ac", "1",
                        "-ar", str(SAMPLE_RATE), "-f", "s16le", "-acodec", "pcm_s16le", self.path],
                       check=True, stdout=subprocess.DEVNULL)
        self.samples = os.path.getsize(self.path) // 2
        if self.samples == 0:
            raise ValueError("The audio has no samples.")

    @property
    def duration(self):
        return self.samples / SAMPLE_RATE

    def read(self, start, end):
        # A plain read, not a memory map: only the requested range is ever resident.
        import numpy
        first = max(0, int(start * SAMPLE_RATE))
        last = min(self.samples, int(end * SAMPLE_RATE))
        count = max(0, last - first)
        return numpy.fromfile(self.path, dtype="<i2", count=count, offset=first * 2).astype("float32") / 32768.0


def windows(duration, size=WINDOW_SECONDS):
    """Equal consecutive (start, end) ranges of at most ``size`` seconds covering ``duration``."""
    count = max(1, math.ceil(duration / size))
    return [(duration * index / count, duration * (index + 1) / count) for index in range(count)]


def transcribe(model, audio, language, size=WINDOW_SECONDS):
    """Transcribe ``audio`` window by window, keeping only each word's text and book-clock times."""
    segments = []
    ranges = windows(audio.duration, size)
    for index, (start, end) in enumerate(ranges, 1):
        # Conditioned on its own previous text, the model can repeat one phrase for minutes, which leaves no anchors there.
        result = model.transcribe(audio.read(start, end), language=language, fp16=False,
                                  condition_on_previous_text=False).to_dict()
        for segment in result["segments"]:
            segments.append({
                "start": segment["start"] + start, "end": segment["end"] + start, "text": segment["text"],
                "words": [{"word": word["word"], "start": word["start"] + start, "end": word["end"] + start}
                          for word in segment.get("words") or []],
            })
        print(f"Transcribed window {index}/{len(ranges)}", flush=True)
    return {"segments": segments, "language": language}


def unique_anchors(book, heard):
    """Positions of words that occur exactly once in both sequences, longest chain in order on both sides."""
    once_book = _single_positions(book)
    once_heard = _single_positions(heard)
    pairs = sorted((index, once_heard[word]) for word, index in once_book.items() if word and word in once_heard)
    # Longest increasing subsequence on the heard positions keeps the anchors that agree on order.
    tails, tail_index, previous = [], [], [None] * len(pairs)
    for position, (_, heard_index) in enumerate(pairs):
        slot = bisect.bisect_left(tails, heard_index)
        if slot == len(tails):
            tails.append(heard_index)
            tail_index.append(position)
        else:
            tails[slot] = heard_index
            tail_index[slot] = position
        previous[position] = tail_index[slot - 1] if slot else None
    chain, position = [], tail_index[-1] if tail_index else None
    while position is not None:
        chain.append(pairs[position])
        position = previous[position]
    return chain[::-1]


def _single_positions(words):
    counts = collections.Counter(words)
    return {word: index for index, word in enumerate(words) if counts[word] == 1}


def matching_blocks(book, heard, exact=None):
    """difflib-style (book index, heard index, size) runs of equal words, ending with the (len, len, 0) sentinel."""
    exact = EXACT_MATCH_WORDS if exact is None else exact
    blocks = []

    def match(a_start, a_end, b_start, b_end):
        if a_start >= a_end or b_start >= b_end:
            return
        if a_end - a_start <= exact and b_end - b_start <= exact:
            matcher = difflib.SequenceMatcher(None, book[a_start:a_end], heard[b_start:b_end], autojunk=False)
            blocks.extend((a + a_start, b + b_start, size) for a, b, size in matcher.get_matching_blocks() if size)
            return
        anchors = unique_anchors(book[a_start:a_end], heard[b_start:b_end])
        if not anchors:
            matcher = difflib.SequenceMatcher(None, book[a_start:a_end], heard[b_start:b_end], autojunk=False)
            blocks.extend((a + a_start, b + b_start, size) for a, b, size in matcher.get_matching_blocks() if size)
            return
        a_next, b_next = a_start, b_start
        for a, b in anchors:
            match(a_next, a_start + a, b_next, b_start + b)
            blocks.append((a_start + a, b_start + b, 1))
            a_next, b_next = a_start + a + 1, b_start + b + 1
        match(a_next, a_end, b_next, b_end)

    match(0, len(book), 0, len(heard))
    merged = []
    for a, b, size in blocks:
        if merged and merged[-1][0] + merged[-1][2] == a and merged[-1][1] + merged[-1][2] == b:
            merged[-1] = (merged[-1][0], merged[-1][1], merged[-1][2] + size)
        else:
            merged.append((a, b, size))
    return merged + [(len(book), len(heard), 0)]


def plan_chunks(text, transcription, duration, target_seconds=20):
    book = text.split()
    words = [w for s in transcription["segments"] for w in s["words"]]
    normalize = lambda value: re.sub(r"[^\w]", "", value.lower())
    blocks = matching_blocks([normalize(w) for w in book], [normalize(w["word"]) for w in words])
    cuts = [(0, 0.0)]
    for a, b, size in blocks:
        for offset in range(max(0, size - 3)):
            start = float(words[b + offset]["start"])
            source_index = a + offset
            # Keep standalone dialogue punctuation with the following words.
            # A trailing dash can make Stable-ts repeat the preceding word;
            # moving the source cut preserves every token without repairing
            # or discarding generated words after alignment.
            while source_index > cuts[-1][0] and not normalize(book[source_index - 1]):
                source_index -= 1
            if (source_index > cuts[-1][0] and start - cuts[-1][1] >= target_seconds
                    and start < duration):
                cuts.append((source_index, start))
    cuts.append((len(book), duration))
    if any(end - start > 180 for (_, start), (_, end) in zip(cuts, cuts[1:])):
        raise ValueError("Insufficient matching transcript anchors. Use shorter matching excerpts.")
    return cuts


def align_passages(model, audio, text, cuts, language, token_step):
    book = text.split()
    segments = []
    for index, ((a, start), (b, end)) in enumerate(zip(cuts, cuts[1:]), 1):
        result = model.align(audio.read(start, end), " ".join(book[a:b]), language=language, regroup=False,
                             remove_instant_words=False, token_step=token_step)
        if result is None:
            raise ValueError(f"Guided alignment failed in chunk {index}.")
        # A passage hears only its own audio range, so nothing in it can lie outside that range. The engine can
        # still place an instant word a fraction of a millisecond past the range end, which would overlap the first
        # word of the next passage; clamping keeps word times in order across passage boundaries.
        clamp = lambda value: min(max(value + start, start), end)
        for segment in result.to_dict()["segments"]:
            segment["start"] = clamp(segment["start"])
            segment["end"] = clamp(segment["end"])
            for word in segment["words"]:
                word["start"] = clamp(word["start"])
                word["end"] = clamp(word["end"])
            segments.append(segment)
        print(f"Aligned passage {index}/{len(cuts) - 1}", flush=True)
    return segments


def align_guided(model, audio_path, text, language, token_step):
    with tempfile.TemporaryDirectory(prefix="pcm-", dir=os.path.dirname(os.path.abspath(audio_path))) as directory:
        audio = PcmAudio(audio_path, directory)
        print("Transcribing to locate matching passages before alignment.", flush=True)
        transcription = transcribe(model, audio, language)
        cuts = plan_chunks(text, transcription, audio.duration)
        segments = align_passages(model, audio, text, cuts, language, token_step)
    return {"segments": segments, "language": language,
            "guidance": {"cuts": cuts, "transcription": transcription}}
