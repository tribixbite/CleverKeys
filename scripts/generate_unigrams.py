#!/usr/bin/env python3
"""
Generate unigram frequency lists for language detection.

Creates simple word lists ordered by frequency (most common first).
Used by UnigramLanguageDetector for word-based language detection.

Usage:
    python3 generate_unigrams.py --lang en --output ../src/main/assets/unigrams/en_unigrams.txt
    python3 generate_unigrams.py --lang es --output ../src/main/assets/unigrams/es_unigrams.txt

Input: Uses wordfreq library for frequency data
Output: One word per line, ordered by frequency (most common first)

Requirements:
    pip install wordfreq

License: Apache-2.0
"""

import argparse
import sys
from pathlib import Path

# Try to import wordfreq
try:
    import wordfreq
    WORDFREQ_AVAILABLE = True
except ImportError:
    WORDFREQ_AVAILABLE = False
    print("Warning: wordfreq not installed. Install with: pip install wordfreq", file=sys.stderr)


def read_word_column(words_path: Path) -> set:
    """The words of a build_wordlist.py `<lang>_words.txt` (first column; `#` lines skipped)."""
    return {line.partition('\t')[0] for line in words_path.read_text(encoding='utf-8').splitlines()
            if line.strip() and not line.startswith('#')}


def generate_unigrams(lang: str, output_path: Path, top_n: int = 5000, min_length: int = 2,
                      only_in: "set | None" = None):
    """
    Generate unigram frequency list for a language.

    Args:
        lang: Language code (e.g., 'en', 'es', 'fr')
        output_path: Output file path
        top_n: Number of top words to include
        min_length: Minimum word length
        only_in: when given, keep only these words (the built dictionary). wordfreq `ar` ranks
            `the`, `of`, `http` among its top words; `isalpha()` keeps them, and the language
            detector would then count English text as Arabic (ar, 2026-12-06).
    """
    if not WORDFREQ_AVAILABLE:
        print("Error: wordfreq is required. Install with: pip install wordfreq", file=sys.stderr)
        sys.exit(1)

    print(f"Generating unigrams for {lang}...")

    # Get top words from wordfreq
    try:
        words = wordfreq.top_n_list(lang, top_n * 2)  # Get extra to filter
    except LookupError:
        print(f"Error: Language '{lang}' not available in wordfreq", file=sys.stderr)
        print("Available languages:", wordfreq.available_languages())
        sys.exit(1)

    # Filter and clean
    filtered = []
    for word in words:
        word = word.lower().strip()

        # Skip if too short
        if len(word) < min_length:
            continue

        # Skip if contains non-letter characters
        if not word.isalpha():
            continue
        if only_in is not None and word not in only_in:
            continue

        filtered.append(word)

        if len(filtered) >= top_n:
            break

    # Ensure output directory exists
    output_path.parent.mkdir(parents=True, exist_ok=True)

    # Write output
    with open(output_path, 'w', encoding='utf-8') as f:
        for word in filtered:
            f.write(word + '\n')

    print(f"Wrote {len(filtered)} unigrams to {output_path}")

    # Show sample
    print(f"\nTop 20 words for {lang}:")
    for i, word in enumerate(filtered[:20], 1):
        print(f"  {i}. {word}")


def generate_unigrams_from_words(words_path: Path, output_path: Path, top_n: int = 5000,
                                 min_length: int = 2):
    """Unigrams from a built `word<TAB>frequency` list (build_wordlist.py corpus-blend output).

    For languages whose wordfreq list is not the dictionary's source (fa): wordfreq `fa` carries
    Arabic-letter duplicates and edge half-spaces, and `isalpha()` rejects every half-space
    compound, so the detector would learn words the dictionary does not contain. Ranking the
    dictionary's own frequencies keeps the two consistent. Ties break on the word.
    """
    rows = []
    for line in words_path.read_text(encoding='utf-8').splitlines():
        if not line.strip() or line.startswith('#'):
            continue
        word, _, freq = line.partition('\t')
        if len(word) >= min_length:
            rows.append((-float(freq or 0), word))
    rows.sort()
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(''.join(w + '\n' for _, w in rows[:top_n]), encoding='utf-8')
    print(f"Wrote {min(top_n, len(rows))} unigrams to {output_path} (from {words_path})")


def main():
    parser = argparse.ArgumentParser(
        description='Generate unigram frequency lists for language detection',
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog=__doc__
    )
    parser.add_argument('--lang', required=True, help='Language code (e.g., en, es, fr)')
    parser.add_argument('--output', required=True, type=Path, help='Output file path')
    parser.add_argument('--top-n', type=int, default=5000, help='Number of top words (default: 5000)')
    parser.add_argument('--min-length', type=int, default=2, help='Minimum word length (default: 2)')
    parser.add_argument('--from-words', type=Path,
                        help='Rank a built word<TAB>frequency list instead of wordfreq (fa)')
    parser.add_argument('--only-in-words', type=Path,
                        help='Keep only wordfreq words that are in this built word list (ar)')

    args = parser.parse_args()

    if args.from_words:
        generate_unigrams_from_words(args.from_words, args.output, args.top_n, args.min_length)
    else:
        only_in = read_word_column(args.only_in_words) if args.only_in_words else None
        generate_unigrams(args.lang, args.output, args.top_n, args.min_length, only_in)


if __name__ == '__main__':
    main()
