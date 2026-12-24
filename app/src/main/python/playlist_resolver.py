"""Fetchly's on-device playlist & channel resolver (Chaquopy).

Extracts flat playlist/channel entry metadata using yt-dlp's
``extract_flat='in_playlist'`` mode so large playlists resolve quickly without
fetching individual video formats up front.

Every public function returns a JSON string (or bool for ``is_playlist_url``).
Kotlin never sees a Python exception from ``resolve_playlist``.

Contract:
    is_playlist_url(url) -> bool
    resolve_playlist(url, max_items=100)
        -> {"ok": true, "title": "...", "uploader": "...", "url": "...",
            "entryCount": 12, "truncated": false,
            "entries": [{"id", "title", "url", "durationSeconds",
                         "uploader", "thumbnailUrl"}, ...]}
         | {"ok": false, "error": "<message>"}
"""

import json
import re
from urllib.parse import parse_qs, urlsplit

try:
    import yt_dlp
except ImportError:  # pragma: no cover - only if the wheel is missing
    yt_dlp = None

# Mirror fetchly_yt.py: phone has no JS runtime (deno/node).
JS_RUNTIMES_DISABLED = {}

DEFAULT_MAX_ITEMS = 100
HARD_MAX_ITEMS = 500

_YOUTUBE_CHANNEL_RE = re.compile(
    r"^/(@[^/]+|channel/[^/]+|c/[^/]+|user/[^/]+)(/(videos|shorts|streams|playlists|releases))?/?$",
    re.IGNORECASE,
)


def is_playlist_url(url):
    """Return True if *url* looks like a playlist, album, or channel URL."""
    if not isinstance(url, str) or not url.strip():
        return False
    try:
        parsed = urlsplit(url.strip())
    except ValueError:
        return False
    if parsed.scheme.lower() not in ("http", "https"):
        return False
    host = (parsed.hostname or "").lower()
    path = parsed.path or ""
    query = parse_qs(parsed.query)

    if _is_youtube_host(host):
        if path.rstrip("/").lower() == "/playlist":
            return True
        if any(v.strip() for v in query.get("list", [])):
            return True
        if _YOUTUBE_CHANNEL_RE.match(path):
            return True
        return False

    if host == "soundcloud.com" or host.endswith(".soundcloud.com"):
        return "/sets/" in path.lower()

    if host == "bandcamp.com" or host.endswith(".bandcamp.com"):
        return "/album/" in path.lower()

    if host == "vimeo.com" or host.endswith(".vimeo.com"):
        lower_path = path.lower()
        return "/album/" in lower_path or "/showcase/" in lower_path

    if host == "twitch.tv" or host.endswith(".twitch.tv"):
        return "/collections/" in path.lower()

    return False


def resolve_playlist(url, max_items=DEFAULT_MAX_ITEMS):
    """Extract flat entry metadata for a playlist or channel URL.

    Returns a JSON string matching the Kotlin ``PlaylistParser`` contract.
    """
    if yt_dlp is None:
        return json.dumps({"ok": False, "error": "yt-dlp is not installed in this build."})
    if not isinstance(url, str) or not url.strip():
        return json.dumps({"ok": False, "error": "Playlist URL is empty."})

    clean_url = url.strip()
    limit = _clamp_max_items(max_items)
    # Request one extra item so we can accurately report whether the list was truncated.
    params = {
        "quiet": True,
        "no_warnings": True,
        "noprogress": True,
        "skip_download": True,
        "noplaylist": False,
        "extract_flat": "in_playlist",
        "playlistend": limit + 1,
        "socket_timeout": 15,
        "retries": 1,
        "extractor_retries": 1,
        "js_runtimes": dict(JS_RUNTIMES_DISABLED),
    }

    try:
        with yt_dlp.YoutubeDL(params) as ydl:
            info = ydl.extract_info(clean_url, download=False)
        if not isinstance(info, dict):
            return json.dumps({"ok": False, "error": "No playlist metadata found at this link."})

        raw_entries = info.get("entries")
        if raw_entries is None:
            return json.dumps({"ok": False, "error": "This link does not contain a playlist."})

        # yt-dlp may return a generator/iterator for lazy playlists.
        collected = []
        truncated = False
        for item in raw_entries:
            if not isinstance(item, dict):
                continue
            if len(collected) >= limit:
                truncated = True
                break
            entry = _clean_flat_entry(item, clean_url)
            if entry is not None:
                collected.append(entry)

        if not collected:
            return json.dumps({"ok": False, "error": "Playlist is empty or unavailable."})

        title = str(info.get("title") or info.get("playlist_title") or "Untitled Playlist").strip()
        uploader = str(
            info.get("uploader")
            or info.get("channel")
            or info.get("playlist_uploader")
            or ""
        ).strip()
        source_url = str(info.get("webpage_url") or clean_url)

        return json.dumps({
            "ok": True,
            "title": title,
            "uploader": uploader,
            "url": source_url,
            "entryCount": len(collected),
            "truncated": truncated,
            "entries": collected,
        })
    except Exception as exc:
        return json.dumps({"ok": False, "error": _error_text(exc)})


# ---------------------------------------------------------------- helpers


def _is_youtube_host(host):
    return host == "youtu.be" or host == "youtube.com" or host.endswith(".youtube.com")


def _clamp_max_items(value):
    try:
        n = int(value)
    except (TypeError, ValueError):
        return DEFAULT_MAX_ITEMS
    return max(1, min(HARD_MAX_ITEMS, n))


def _clean_flat_entry(entry, source_url):
    entry_id = str(entry.get("id") or "").strip()
    resolved_url = _resolve_entry_url(entry, source_url)
    if not resolved_url:
        return None
    if not entry_id:
        entry_id = resolved_url

    title = str(entry.get("title") or "Untitled").strip() or "Untitled"
    uploader = str(
        entry.get("uploader")
        or entry.get("channel")
        or entry.get("artist")
        or ""
    ).strip()

    raw_duration = entry.get("duration")
    try:
        duration_seconds = max(0, int(round(float(raw_duration)))) if raw_duration is not None else 0
    except (TypeError, ValueError):
        duration_seconds = 0

    return {
        "id": entry_id,
        "title": title,
        "url": resolved_url,
        "durationSeconds": duration_seconds,
        "uploader": uploader,
        "thumbnailUrl": _thumbnail(entry),
    }


def _resolve_entry_url(entry, source_url):
    for key in ("webpage_url", "original_url", "url"):
        candidate = entry.get(key)
        if isinstance(candidate, str) and candidate.strip().startswith(("http://", "https://")):
            return candidate.strip()

    entry_id = str(entry.get("id") or "").strip()
    ie_key = str(entry.get("ie_key") or "").lower()
    source_host = (urlsplit(source_url).hostname or "").lower()
    if entry_id and ("youtube" in ie_key or _is_youtube_host(source_host)):
        return f"https://www.youtube.com/watch?v={entry_id}"

    raw_url = entry.get("url")
    if isinstance(raw_url, str) and raw_url.strip():
        return raw_url.strip()
    return ""


def _thumbnail(entry):
    best = None
    for thumb in entry.get("thumbnails") or []:
        if not isinstance(thumb, dict) or not thumb.get("url"):
            continue
        if best is None or (thumb.get("width") or 0) > (best.get("width") or 0):
            best = thumb
    return str((best or {}).get("url") or entry.get("thumbnail") or "")


def _error_text(exc):
    text = str(exc).strip() or exc.__class__.__name__
    return text[:2000]


if __name__ == "__main__":
    import sys

    argv = sys.argv[1:]
    if len(argv) >= 2 and argv[0] == "is_playlist":
        print(json.dumps({"isPlaylist": is_playlist_url(argv[1])}))
    elif len(argv) >= 2 and argv[0] == "resolve":
        _limit = int(argv[2]) if len(argv) >= 3 else DEFAULT_MAX_ITEMS
        print(resolve_playlist(argv[1], max_items=_limit))
    else:
        print("usage: playlist_resolver.py is_playlist <url> | resolve <url> [max_items]")
        raise SystemExit(2)
