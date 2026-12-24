"""Subtitles, chapters, and SponsorBlock option builders for Fetchly's yt-dlp bridge.

This module is pure-Python and has no runtime dependency on yt-dlp itself,
so it can be unit-tested on any host Python 3.8+ environment and imported
directly by ``fetchly_yt.py`` on-device via Chaquopy.
"""

import copy
import json
import re

SUBTITLE_MODES = ("none", "embed", "srt", "vtt")
SPONSORBLOCK_CATEGORIES = ("sponsor", "intro", "outro", "selfpromo")
DEFAULT_SUBTITLE_LANG = "en"

_LANG_TOKEN_RE = re.compile(r"^[a-zA-Z]{2,3}(?:-[a-zA-Z0-9]{2,8})*$")


def _sanitize_lang_codes(lang):
    """Parse a language string or iterable into validated yt-dlp language codes."""
    if lang is None:
        return [DEFAULT_SUBTITLE_LANG]
    if isinstance(lang, str):
        raw_tokens = [tok.strip() for tok in lang.split(",")]
    elif isinstance(lang, (list, tuple, set)):
        raw_tokens = [str(tok).strip() for tok in lang]
    else:
        return [DEFAULT_SUBTITLE_LANG]

    cleaned = []
    for tok in raw_tokens:
        if not tok:
            continue
        if tok == "all" or _LANG_TOKEN_RE.match(tok):
            normalized = tok.lower() if tok == "all" else tok
            if normalized not in cleaned:
                cleaned.append(normalized)
    return cleaned or [DEFAULT_SUBTITLE_LANG]


def _sanitize_sponsorblock_categories(categories):
    """Filter and canonically order SponsorBlock categories."""
    if not categories:
        return []
    if isinstance(categories, str):
        raw = [c.strip().lower() for c in categories.split(",")]
    elif isinstance(categories, (list, tuple, set)):
        raw = [str(c).strip().lower() for c in categories]
    else:
        return []
    raw_set = set(raw)
    return [cat for cat in SPONSORBLOCK_CATEGORIES if cat in raw_set]


def normalize_extras_config(extras):
    """Normalize a dict, JSON string, or None into a canonical extras dict."""
    if extras is None:
        data = {}
    elif isinstance(extras, str):
        text = extras.strip()
        if not text:
            data = {}
        else:
            try:
                parsed = json.loads(text)
                data = parsed if isinstance(parsed, dict) else {}
            except (ValueError, TypeError):
                data = {}
    elif isinstance(extras, dict):
        data = extras
    else:
        data = {}

    raw_mode = str(data.get("subtitle_mode", "embed") or "embed").strip().lower()
    subtitle_mode = raw_mode if raw_mode in SUBTITLE_MODES else "embed"

    subtitles_enabled = bool(data.get("subtitles_enabled", False))
    if subtitle_mode == "none":
        subtitles_enabled = False

    subtitle_langs = _sanitize_lang_codes(data.get("subtitle_lang", DEFAULT_SUBTITLE_LANG))
    embed_chapters = bool(data.get("embed_chapters", False))
    sponsorblock_categories = _sanitize_sponsorblock_categories(
        data.get("sponsorblock_categories")
    )

    return {
        "subtitles_enabled": subtitles_enabled,
        "subtitle_lang": ",".join(subtitle_langs),
        "subtitle_langs": subtitle_langs,
        "subtitle_mode": subtitle_mode if subtitles_enabled else "none",
        "embed_chapters": embed_chapters,
        "sponsorblock_categories": sponsorblock_categories,
    }


def build_subtitle_opts(enabled, lang=DEFAULT_SUBTITLE_LANG, mode="embed"):
    """Build yt-dlp options for subtitles (embed vs sidecar .srt/.vtt)."""
    normalized_mode = str(mode or "none").strip().lower()
    if not enabled or normalized_mode not in ("embed", "srt", "vtt"):
        return {}

    langs = _sanitize_lang_codes(lang)
    opts = {
        "writesubtitles": True,
        "writeautomaticsub": True,
        "subtitleslangs": langs,
    }

    if normalized_mode == "embed":
        opts["embedsubtitles"] = True
        opts["postprocessors"] = [
            {
                "key": "FFmpegEmbedSubtitle",
                "already_have_subtitle": False,
            }
        ]
    else:
        opts["embedsubtitles"] = False
        opts["subtitlesformat"] = normalized_mode
        opts["postprocessors"] = [
            {
                "key": "FFmpegSubtitlesConvertor",
                "format": normalized_mode,
            }
        ]

    return opts


def build_chapter_opts(embed_chapters):
    """Build yt-dlp options for chapter metadata embedding."""
    if not embed_chapters:
        return {}
    return {
        "addchapters": True,
        "postprocessors": [
            {
                "key": "FFmpegMetadata",
                "add_chapters": True,
            }
        ],
    }


def build_sponsorblock_opts(categories):
    """Build yt-dlp options for SponsorBlock segment removal."""
    cats = _sanitize_sponsorblock_categories(categories)
    if not cats:
        return {}
    return {
        "sponsorblock_remove": list(cats),
        "postprocessors": [
            {
                "key": "SponsorBlock",
                "categories": list(cats),
                "when": "after_filter",
            },
            {
                "key": "ModifyChapters",
                "remove_sponsor_segments": list(cats),
                "force_keyframes": False,
            },
        ],
    }


def _merge_postprocessors(existing, additions):
    """Merge postprocessor dicts without mutating inputs or duplicating entries."""
    merged = [copy.deepcopy(pp) for pp in (existing or [])]
    for pp in additions or []:
        if pp not in merged:
            merged.append(copy.deepcopy(pp))
    return merged


def merge_media_extras(ydl_opts, extras):
    """Return a new yt-dlp options dict with subtitles, chapters, and SponsorBlock merged.

    Parameters
    ----------
    ydl_opts : dict | None
        Base yt-dlp options dictionary. Never mutated in place.
    extras : dict | str | None
        Media extras configuration dict or JSON string (as passed from Kotlin).
    """
    merged = copy.deepcopy(ydl_opts) if isinstance(ydl_opts, dict) else {}
    cfg = normalize_extras_config(extras)

    sections = [
        build_subtitle_opts(
            enabled=cfg["subtitles_enabled"],
            lang=cfg["subtitle_langs"],
            mode=cfg["subtitle_mode"],
        ),
        build_chapter_opts(cfg["embed_chapters"]),
        build_sponsorblock_opts(cfg["sponsorblock_categories"]),
    ]

    for section in sections:
        if not section:
            continue
        section_pps = section.get("postprocessors")
        for key, value in section.items():
            if key == "postprocessors":
                continue
            merged[key] = copy.deepcopy(value)
        if section_pps:
            merged["postprocessors"] = _merge_postprocessors(
                merged.get("postprocessors"), section_pps
            )

    return merged
