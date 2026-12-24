import json
import os
import sys
import unittest

sys.path.insert(
    0,
    os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", "main", "python")),
)

import media_extras


class TestMediaExtras(unittest.TestCase):
    def test_default_config_produces_no_extra_options(self):
        base = {"format": "best", "quiet": True}
        merged = media_extras.merge_media_extras(base, None)
        self.assertEqual(merged, base)
        self.assertIsNot(merged, base)

    def test_embed_subtitles_options(self):
        opts = media_extras.build_subtitle_opts(True, lang="ja", mode="embed")
        self.assertTrue(opts["writesubtitles"])
        self.assertTrue(opts["writeautomaticsub"])
        self.assertEqual(opts["subtitleslangs"], ["ja"])
        self.assertTrue(opts["embedsubtitles"])
        self.assertEqual(
            opts["postprocessors"],
            [{"key": "FFmpegEmbedSubtitle", "already_have_subtitle": False}],
        )

    def test_sidecar_srt_and_vtt_subtitles(self):
        for fmt in ("srt", "vtt"):
            opts = media_extras.build_subtitle_opts(True, lang="en,es", mode=fmt)
            self.assertFalse(opts["embedsubtitles"])
            self.assertEqual(opts["subtitlesformat"], fmt)
            self.assertEqual(opts["subtitleslangs"], ["en", "es"])
            self.assertEqual(
                opts["postprocessors"],
                [{"key": "FFmpegSubtitlesConvertor", "format": fmt}],
            )

    def test_disabled_or_none_subtitles_returns_empty(self):
        self.assertEqual(media_extras.build_subtitle_opts(False, "en", "embed"), {})
        self.assertEqual(media_extras.build_subtitle_opts(True, "en", "none"), {})

    def test_chapter_embedding_options(self):
        self.assertEqual(media_extras.build_chapter_opts(False), {})
        opts = media_extras.build_chapter_opts(True)
        self.assertTrue(opts["addchapters"])
        self.assertEqual(
            opts["postprocessors"],
            [{"key": "FFmpegMetadata", "add_chapters": True}],
        )

    def test_sponsorblock_filtering_and_ordering(self):
        opts = media_extras.build_sponsorblock_opts(["outro", "invalid", "sponsor", "outro"])
        self.assertEqual(opts["sponsorblock_remove"], ["sponsor", "outro"])
        keys = [pp["key"] for pp in opts["postprocessors"]]
        self.assertEqual(keys, ["SponsorBlock", "ModifyChapters"])

    def test_merge_combines_all_features_from_json_without_mutating_base(self):
        base = {
            "format": "bestvideo+bestaudio",
            "postprocessors": [{"key": "FFmpegVideoRemuxer", "preferedformat": "mp4"}],
        }
        payload = json.dumps({
            "subtitles_enabled": True,
            "subtitle_lang": "en-US",
            "subtitle_mode": "embed",
            "embed_chapters": True,
            "sponsorblock_categories": ["selfpromo", "sponsor", "intro"],
        })
        merged = media_extras.merge_media_extras(base, payload)

        # Base dict must remain untouched
        self.assertEqual(len(base["postprocessors"]), 1)
        self.assertNotIn("addchapters", base)

        self.assertTrue(merged["writesubtitles"])
        self.assertTrue(merged["embedsubtitles"])
        self.assertEqual(merged["subtitleslangs"], ["en-US"])
        self.assertTrue(merged["addchapters"])
        self.assertEqual(merged["sponsorblock_remove"], ["sponsor", "intro", "selfpromo"])
        pp_keys = [pp["key"] for pp in merged["postprocessors"]]
        self.assertEqual(
            pp_keys,
            [
                "FFmpegVideoRemuxer",
                "FFmpegEmbedSubtitle",
                "FFmpegMetadata",
                "SponsorBlock",
                "ModifyChapters",
            ],
        )

    def test_malformed_json_and_bad_lang_fall_back_safely(self):
        merged = media_extras.merge_media_extras({"quiet": True}, "{not-valid-json")
        self.assertEqual(merged, {"quiet": True})

        opts = media_extras.build_subtitle_opts(True, lang="!!invalid!!", mode="srt")
        self.assertEqual(opts["subtitleslangs"], ["en"])


if __name__ == "__main__":
    unittest.main()
