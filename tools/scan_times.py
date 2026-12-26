"""Build a Stremio timing file from one local series or movie. Requires FFmpeg and FFprobe."""
import argparse
from collections import Counter, defaultdict
from itertools import combinations
import json
from pathlib import Path
import re
import struct
import subprocess
import sys


STEP = 1365 / 11025  # seconds between Chromaprint features
TITLES = {
    "intro": r"intro|op\d*|opening(?: theme| credits)?|title sequence|オープニング",
    "outro": r"ed\d*|ending(?: theme| credits)?|(?:end |closing )?credits|エンディング",
    "preview": r"preview|next (?:episode|time)(?: preview)?|次回予告",
    "recap": r"recap|previously on.*|前回のあらすじ",
    "commercial": r"(?:ads?|ad break|commercials?|sponsor(?:ed segment)?|self[- ]promo(?:tion)?)(?: \d+)?",
}


def run(*args):
    return subprocess.run(args, stdin=subprocess.DEVNULL, capture_output=True, timeout=300, check=True)


def probe(path):
    return json.loads(run("ffprobe", "-v", "error", "-protocol_whitelist", "file", "-show_entries",
                          "format=duration:stream=index,codec_type,channels:stream_tags=language:"
                          "chapter=start_time,end_time:chapter_tags=title", "-of", "json", str(path)).stdout)


def chapters(metadata, duration):
    for chapter in metadata.get("chapters", []):
        title = re.sub(r"^\[SponsorBlock\]\s*", "", chapter.get("tags", {}).get("title", "").strip(), flags=re.I)
        start, end = float(chapter["start_time"]), min(duration, float(chapter["end_time"]))
        for kind, pattern in TITLES.items():
            if re.fullmatch(pattern, title, re.I) and 0 <= start and 3 <= end - start <= (900 if kind == "outro" else 180):
                yield dict(type=kind, start=start, end=end)


def audio_window(path, track, start, length):
    proc = run("ffmpeg", "-hide_banner", "-nostats", "-protocol_whitelist", "file", "-ss", str(start),
               "-i", str(path), "-t", str(length), "-map", f"0:{track}", "-ac", "1", "-ar", "11025",
               "-af", "silencedetect=n=-50dB:d=0.33", "-f", "chromaprint", "-fp_format", "raw", "-")
    values = [v for v, in struct.iter_unpack("<I", proc.stdout)]
    quiet = [start + float(n) for n in re.findall(rb"silence_(?:start|end): ([\d.]+)", proc.stderr)]
    return dict(start=start, values=values, quiet=quiet)


def repeated(a, b, minimum, maximum):
    """Find a sustained diagonal match, excluding low-information runs and isolated hits."""
    positions = defaultdict(list)
    for i, point in enumerate(a):
        positions[point].append(i)
    offsets = Counter(i - j for j, point in enumerate(b) if 0 < len(positions.get(point, ())) <= 4
                      for i in positions[point])
    for offset, votes in offsets.most_common(5):
        if votes < 5:
            break
        first = last = count = 0
        # Require agreement over a full second. Scattered similar points in unrelated
        # dialogue otherwise extend a good match several seconds into the next scene.
        begin = max(0, offset)
        errors = [(a[i] ^ b[i - offset]).bit_count() for i in range(begin, min(len(a), len(b) + offset))]
        stop = len(errors) - 7
        for i in range(stop + 1):
            if i < stop and sum(errors[i:i + 8]) <= 32:
                if not count:
                    first = i
                last = i
                count += 1
            if count and (i == stop or (i - last) * STEP > 1.5):
                size = last - first + 1
                length = (size + 7) * STEP
                if minimum - 2 <= length <= maximum and count >= size * .75 and len(set(a[begin + first:begin + last + 1])) >= 16:
                    # Each fingerprint describes about 2.6 seconds of sound. Use its midpoint.
                    t = (begin + first) * STEP + 1.3
                    yield count, t, t - offset * STEP, length
                count = 0


def snap(t, boundaries):
    near = min(boundaries, key=lambda edge: abs(edge - t), default=t)
    return near if abs(near - t) <= 2 else t


def analyze(path, args):
    meta = probe(path)
    duration = float(meta["format"]["duration"])
    if not 0 < duration < 86400:
        raise ValueError("Expected a finite video under 24 hours.")
    rows = list(chapters(meta, duration))
    edges = [0, duration] + [float(c["start_time"]) for c in meta.get("chapters", [])]
    windows = {}
    tracks = [s for s in meta.get("streams", []) if s["codec_type"] == "audio"]
    if tracks and not args.movie and not args.no_audio:
        track = max(tracks, key=lambda s: (s.get("tags", {}).get("language") == args.language, s.get("channels", 0)))
        for kind, start, end in [
            ("intro", 0, min(duration / 2, duration * args.percent / 100 + args.max_intro, 600 + args.max_intro)),
            ("outro", max(duration / 2, duration - args.max_credits), duration),
        ]:
            windows[kind] = audio_window(path, track["index"], start, end - start)
    return dict(duration=duration, segments=rows, windows=windows, edges=edges)


def match_season(items, args):
    for kind, limit in [("intro", args.max_intro), ("outro", args.max_credits)]:
        candidates = defaultdict(list)
        for a, b in combinations(items, 2):
            if a["id"] == b["id"] or kind not in a["windows"] or kind not in b["windows"]:
                continue
            left, right = a["windows"][kind], b["windows"][kind]
            matches = repeated(left["values"], right["values"], args.minimum, limit)
            for score, x, y, length in sorted(matches, reverse=True):
                if kind == "intro" and any(pos > min(it["duration"] * args.percent / 100, 600)
                                           for it, pos in [(a, x), (b, y)]):
                    continue
                for item, window, pos in [(a, left, x), (b, right, y)]:
                    t = pos + window["start"]
                    edges = item["edges"] + window["quiet"]
                    start = max(0, snap(t, edges))
                    end = min(item["duration"], snap(t + length, edges))
                    if args.minimum <= end - start <= limit:
                        candidates[id(item)].append((score, start, end))
                break
        for item in items:
            if any(s["type"] == kind for s in item["segments"]):
                continue
            choices = candidates[id(item)]
            if choices:
                # Prefer matches independently confirmed by several episodes.
                def rank(candidate):
                    score, start, end = candidate
                    return sum(abs(s - start) < 2 and abs(e - end) < 2 for _, s, e in choices), score
                _, start, end = max(choices, key=rank)
                item["segments"].append(dict(type=kind, start=round(start, 3), end=round(end, 3)))


def scan(args):
    seasons = defaultdict(list)
    files = [args.path] if args.path.is_file() else sorted(args.path.rglob("*"))
    cache = {}
    if args.cache and args.cache.exists():
        cache = json.loads(args.cache.read_text(encoding="utf-8"))
        if not isinstance(cache, dict) or cache.get("format") != "skipintro-scan-1":
            raise ValueError("The selected file is not a scan cache.")
        if args.rescan:
            cache = {}
    updated = {"format": "skipintro-scan-1"}
    for path in files:
        if not path.is_file() or path.suffix.lower() not in {".mkv", ".mp4", ".m4v", ".webm", ".avi", ".mov"}:
            continue
        video = args.id
        season = 0
        if not args.movie:
            match = re.search(r"s(\d{1,3})[ ._-]*e(\d{1,4})(?!\d)", path.stem, re.I)
            if not match:
                continue
            season, number = map(int, match.groups())
            if season == 0 and not args.specials:
                continue
            video += f":{season}:{number}"
        stat = path.stat()
        key = json.dumps([str(path.resolve()), stat.st_size, stat.st_mtime_ns, args.language,
                          args.movie, args.no_audio, args.percent, args.max_intro, args.max_credits])
        data = cache.get(key)
        if data is None:
            print("Analyzing", video, file=sys.stderr)
            data = analyze(path, args)
        updated[key] = data
        seasons[season].append(dict(data, id=video, segments=list(data["segments"])))
    if args.cache and seasons:
        write_json(args.cache, updated)
    for items in seasons.values():
        match_season(items, args)
        for item in items:
            if item["segments"]:
                yield {k: item[k] for k in ("id", "duration", "segments")}


def write_json(path, data):
    if path.suffix.lower() != ".json":
        raise ValueError("Use a .json output file.")
    temp = path.with_name(path.name + ".tmp")
    with temp.open("x", encoding="utf-8") as f:
        json.dump(data, f, separators=(",", ":"), allow_nan=False)
    temp.replace(path)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("id", help="Series or movie ID, such as tt1234567 or tmdb:123")
    parser.add_argument("path", type=Path, help="Series folder with S01E01 filenames, or one movie")
    parser.add_argument("--movie", action="store_true")
    parser.add_argument("--specials", action="store_true", help="Include season zero")
    parser.add_argument("--no-audio", action="store_true", help="Skip Chromaprint")
    parser.add_argument("--language", default="eng", help="Preferred audio track language")
    parser.add_argument("--percent", type=int, default=25)
    parser.add_argument("--minimum", type=int, default=15)
    parser.add_argument("--max-intro", type=int, default=120)
    parser.add_argument("--max-credits", type=int, default=450)
    parser.add_argument("--cache", type=Path, help="Private .json analysis cache to reuse on future scans")
    parser.add_argument("--rescan", action="store_true", help="Ignore cached analysis")
    parser.add_argument("-o", "--output", type=Path, default=Path("skip-times.json"))
    args = parser.parse_args()
    if not re.fullmatch(r"tt\d+|tmdb:\d+", args.id) or not args.path.exists() or (args.movie and not args.path.is_file()):
        parser.error("Specify a provider ID and an existing series folder or movie file.")
    if not 1 <= args.percent <= 50 or not 3 <= args.minimum <= args.max_intro <= 300 or not args.minimum <= args.max_credits <= 1800:
        parser.error("Check the scan percentage and duration limits.")
    if args.output.exists() or (args.cache and args.cache.resolve() == args.output.resolve()):
        parser.error("Choose a new output file separate from the cache.")
    try:
        results = list(scan(args))
        if not results:
            parser.error("No matching segments. Check filenames, chapters and episode count.")
        write_json(args.output, results)
        print(f"Saved {len(results)} videos in {args.output}. Review the times before automatic skipping.")
    except subprocess.CalledProcessError as e:
        parser.error(e.stderr.decode(errors="replace")[-400:])
    except (OSError, ValueError, KeyError, subprocess.TimeoutExpired) as e:
        parser.error(str(e))


if __name__ == "__main__":
    main()
