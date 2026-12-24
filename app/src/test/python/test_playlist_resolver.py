import json
import os
import sys
import unittest
from unittest.mock import MagicMock, patch

sys.path.insert(
    0,
    os.path.abspath(os.path.join(os.path.dirname(__file__), "../../main/python")),
)

import playlist_resolver  # noqa: E402


class _FakeYoutubeDL:
    def __init__(self, params, info=None, error=None):
        self.params = params
        self._info = info
        self._error = error

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc, tb):
        return False

    def extract_info(self, url, download=False):
        if self._error is not None:
            raise self._error
        return self._info


class PlaylistResolverTests(unittest.TestCase):

    def test_is_playlist_url_detects_supported_urls(self):
        self.assertTrue(playlist_resolver.is_playlist_url("https://www.youtube.com/playlist?list=PL123"))
        self.assertTrue(playlist_resolver.is_playlist_url("https://www.youtube.com/watch?v=abc&list=PL123"))
        self.assertTrue(playlist_resolver.is_playlist_url("https://www.youtube.com/@mkbhd/videos"))
        self.assertTrue(playlist_resolver.is_playlist_url("https://soundcloud.com/artist/sets/mix"))
        self.assertTrue(playlist_resolver.is_playlist_url("https://band.bandcamp.com/album/lp"))
        self.assertTrue(playlist_resolver.is_playlist_url("https://vimeo.com/showcase/999"))
        self.assertTrue(playlist_resolver.is_playlist_url("https://www.twitch.tv/collections/abc"))

    def test_is_playlist_url_rejects_single_videos_and_invalid(self):
        self.assertFalse(playlist_resolver.is_playlist_url("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        self.assertFalse(playlist_resolver.is_playlist_url("https://youtu.be/dQw4w9WgXcQ"))
        self.assertFalse(playlist_resolver.is_playlist_url(""))
        self.assertFalse(playlist_resolver.is_playlist_url("not a url"))

    def test_resolve_playlist_extracts_flat_entries_and_normalizes_youtube_ids(self):
        fake_info = {
            "title": "Synthwave Classics",
            "uploader": "Retro Channel",
            "webpage_url": "https://www.youtube.com/playlist?list=PL123",
            "entries": iter([
                {
                    "id": "vid1",
                    "title": "Nightcall",
                    "url": "vid1",
                    "ie_key": "Youtube",
                    "duration": 258.4,
                    "uploader": "Kavinsky",
                    "thumbnails": [
                        {"url": "https://img/small.jpg", "width": 120},
                        {"url": "https://img/large.jpg", "width": 640},
                    ],
                },
                {
                    "id": "vid2",
                    "title": "A Real Hero",
                    "webpage_url": "https://www.youtube.com/watch?v=vid2",
                    "duration": None,
                    "channel": "College",
                    "thumbnail": "https://img/fallback.jpg",
                },
            ]),
        }
        captured_params = {}

        def fake_ydl_ctor(params):
            captured_params.update(params)
            return _FakeYoutubeDL(params, info=fake_info)

        fake_module = MagicMock(YoutubeDL=fake_ydl_ctor)
        with patch.object(playlist_resolver, "yt_dlp", fake_module):
            raw = playlist_resolver.resolve_playlist(
                "https://www.youtube.com/playlist?list=PL123", max_items=50
            )

        data = json.loads(raw)
        self.assertTrue(data["ok"])
        self.assertEqual(captured_params["extract_flat"], "in_playlist")
        self.assertFalse(captured_params["noplaylist"])
        self.assertEqual(captured_params["playlistend"], 51)
        self.assertEqual(data["title"], "Synthwave Classics")
        self.assertEqual(data["uploader"], "Retro Channel")
        self.assertEqual(data["entryCount"], 2)
        self.assertFalse(data["truncated"])
        self.assertEqual(data["entries"][0]["url"], "https://www.youtube.com/watch?v=vid1")
        self.assertEqual(data["entries"][0]["durationSeconds"], 258)
        self.assertEqual(data["entries"][0]["thumbnailUrl"], "https://img/large.jpg")
        self.assertEqual(data["entries"][1]["durationSeconds"], 0)
        self.assertEqual(data["entries"][1]["uploader"], "College")
        self.assertEqual(data["entries"][1]["thumbnailUrl"], "https://img/fallback.jpg")

    def test_resolve_playlist_marks_truncated_when_exceeding_max_items(self):
        fake_info = {
            "title": "Huge Playlist",
            "entries": [
                {"id": f"v{i}", "title": f"Item {i}", "url": f"https://www.youtube.com/watch?v=v{i}"}
                for i in range(4)
            ],
        }
        fake_module = MagicMock(YoutubeDL=lambda params: _FakeYoutubeDL(params, info=fake_info))
        with patch.object(playlist_resolver, "yt_dlp", fake_module):
            data = json.loads(
                playlist_resolver.resolve_playlist("https://www.youtube.com/playlist?list=PLbig", max_items=2)
            )

        self.assertTrue(data["ok"])
        self.assertTrue(data["truncated"])
        self.assertEqual(data["entryCount"], 2)
        self.assertEqual([e["id"] for e in data["entries"]], ["v0", "v1"])

    def test_resolve_playlist_handles_errors_and_missing_yt_dlp(self):
        with patch.object(playlist_resolver, "yt_dlp", None):
            data = json.loads(playlist_resolver.resolve_playlist("https://www.youtube.com/playlist?list=PL1"))
        self.assertFalse(data["ok"])
        self.assertIn("yt-dlp", data["error"])

        fake_module = MagicMock(
            YoutubeDL=lambda params: _FakeYoutubeDL(params, error=RuntimeError("Private playlist"))
        )
        with patch.object(playlist_resolver, "yt_dlp", fake_module):
            data = json.loads(playlist_resolver.resolve_playlist("https://www.youtube.com/playlist?list=PL1"))
        self.assertFalse(data["ok"])
        self.assertEqual(data["error"], "Private playlist")


if __name__ == "__main__":
    unittest.main()
