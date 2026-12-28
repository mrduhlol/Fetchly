"""Bridge regressions. Run: python -m unittest discover -s app/src/test/python."""
import importlib.util
import json
import pathlib
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest.mock import patch, Mock

MODULE = pathlib.Path(__file__).parents[2] / 'main/python/fetchly_yt.py'
spec = importlib.util.spec_from_file_location('fetchly_yt', MODULE)
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)


class BridgeTests(unittest.TestCase):
    def setUp(self):
        bridge._MEDIA_CACHE.clear()

    def extract(self, info):
        with patch.object(bridge, 'yt_dlp') as engine:
            engine.YoutubeDL.return_value.__enter__.return_value.extract_info.return_value = info
            result = json.loads(bridge.extract('https://example.com/post'))
            params = engine.YoutubeDL.call_args.args[0]
        return result, params

    def test_metadata_requests_reuse_a_connection(self):
        from yt_dlp import YoutubeDL

        class Server(ThreadingHTTPServer):
            connections = 0

            def get_request(self):
                connection = super().get_request()
                self.connections += 1
                return connection

        class Handler(BaseHTTPRequestHandler):
            protocol_version = 'HTTP/1.1'

            def do_GET(self):
                self.send_response(200)
                self.send_header('Content-Length', '2')
                self.end_headers()
                self.wfile.write(b'{}')

            def log_message(self, *args):
                pass

        server = Server(('127.0.0.1', 0), Handler)
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            params = bridge._preview_params('https://example.com/post')
            params['proxy'] = ''  # Keep the local test independent of host proxies.
            with YoutubeDL(params) as ydl:
                for index in range(3):
                    with ydl.urlopen(f'http://127.0.0.1:{server.server_port}/metadata/{index}') as response:
                        self.assertEqual(b'{}', response.read())
                self.assertEqual(1, server.connections)
        finally:
            server.shutdown()
            server.server_close()
            worker.join(timeout=5)

    def test_repeated_preview_reuses_recent_success_instead_of_extracting_again(self):
        with patch.object(bridge, 'yt_dlp') as engine:
            downloader = engine.YoutubeDL.return_value.__enter__.return_value
            downloader.extract_info.return_value = {'title': 'Clip', 'url': 'https://cdn.example/v.mp4', 'ext': 'mp4'}
            first = bridge.extract('https://example.com/post')
            second = bridge.extract('https://example.com/post')
            self.assertEqual(first, second)
            downloader.extract_info.assert_called_once()

    def test_preview_does_not_test_download_streams_or_probe_merge_tools(self):
        # Exercise real yt-dlp processing: skip_download alone does not stop
        # __needs_testing formats from downloading test bytes before returning.
        from yt_dlp import YoutubeDL
        info = {'id': 'clip', 'title': 'Clip', 'extractor': 'test', 'formats': [
            {'format_id': 'hd', 'url': 'https://cdn.example/video.mp4',
             'ext': 'mp4', 'vcodec': 'h264', 'acodec': 'aac', 'height': 720,
             '__needs_testing': True},
            {'format_id': 'sd', 'url': 'https://cdn.example/sd.mp4',
             'ext': 'mp4', 'vcodec': 'h264', 'acodec': 'aac', 'height': 360},
        ]}
        with YoutubeDL(bridge._preview_params('https://example.com/post')) as ydl, \
                patch.object(ydl, 'dl', side_effect=AssertionError('Preview downloaded media')), \
                patch.object(ydl, '_default_format_spec', side_effect=AssertionError('Preview probed merge tools')):
            result = ydl.process_ie_result(info, download=False)
        self.assertEqual({'hd', 'sd'}, {f['format_id'] for f in result['formats']})
        self.assertNotIn('check_formats', bridge._base_params())

    def test_download_uses_the_fetched_stream_metadata_without_resolving_page_again(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(bridge, 'yt_dlp') as engine:
            downloader = engine.YoutubeDL.return_value.__enter__.return_value
            downloader.extract_info.return_value = {'title': 'Clip', 'url': 'https://cdn.example/v.mp4', 'ext': 'mp4'}
            bridge.extract('https://example.com/post')
            def transfer(info, download):
                pathlib.Path(directory, 'media.mp4').write_bytes(b'actual downloaded bytes')
            downloader.process_ie_result.side_effect = transfer
            result = json.loads(bridge.download('https://example.com/post', 'best', directory, 'media', None))
            self.assertTrue(result['ok'], result)
            downloader.extract_info.assert_called_once()
            downloader.download.assert_not_called()
            downloader.process_ie_result.assert_called_once()

    def test_failed_cached_transfer_invalidates_metadata_for_the_next_fetch(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(bridge, 'yt_dlp') as engine:
            downloader = engine.YoutubeDL.return_value.__enter__.return_value
            downloader.extract_info.return_value = {'title': 'Clip', 'url': 'https://cdn.example/v.mp4', 'ext': 'mp4'}
            bridge.extract('https://example.com/post')
            downloader.process_ie_result.side_effect = Exception('HTTP Error 403: Forbidden')
            bridge.download('https://example.com/post', 'best', directory, 'media', None)
            bridge.extract('https://example.com/post')
            self.assertEqual(2, downloader.extract_info.call_count)
            downloader.download.assert_called_once_with(['https://example.com/post'])

    def test_warmup_loads_extractors_without_fetching_a_page(self):
        with patch.object(bridge, 'yt_dlp') as engine:
            downloader = engine.YoutubeDL.return_value.__enter__.return_value
            bridge.warmup()
            downloader.get_info_extractor.assert_not_called()
            downloader.add_info_extractor.assert_not_called()
            downloader.extract_info.assert_not_called()
            downloader.download.assert_not_called()

    def test_sharing_does_not_import_unrelated_site_overrides(self):
        with patch.object(bridge, '_register_tiktok') as tiktok, \
                patch.object(bridge, '_register_twitter') as twitter:
            bridge._register_extractors(Mock(), 'https://www.instagram.com/reel/clip/')
            tiktok.assert_not_called()
            twitter.assert_not_called()
            bridge._register_extractors(Mock(), 'https://x.com/user/status/123')
            twitter.assert_called_once()
            tiktok.assert_not_called()
            bridge._register_extractors(Mock(), 'https://vm.tiktok.com/clip/')
            tiktok.assert_called_once()

    def test_preview_has_short_retries_without_changing_download_policy(self):
        preview = bridge._preview_params('https://www.instagram.com/reel/clip/')
        self.assertEqual(8, preview['socket_timeout'])
        self.assertEqual(1, preview['extractor_retries'])
        self.assertEqual(1, preview['retries'])
        self.assertEqual(20, bridge._base_params()['socket_timeout'])
        self.assertEqual(3, bridge._base_params()['retries'])
        self.assertNotIn('extractor_args', preview)

    def test_youtube_preview_skips_optional_requests_but_keeps_manifests(self):
        for url in ('https://youtu.be/clip', 'https://m.youtube.com/shorts/clip'):
            params = bridge._preview_params(url)
            youtube = params['extractor_args']['youtube']
            self.assertEqual(['js', 'initial_data'], youtube['player_skip'])
            self.assertNotIn('skip', youtube)
            self.assertNotIn('player_client', youtube)
        self.assertNotIn('extractor_args', bridge._preview_params('https://youtube.com.example/clip'))

    def test_youtube_missing_fast_formats_uses_full_extraction(self):
        url = 'https://youtu.be/clip'
        with patch.object(bridge, 'yt_dlp') as engine:
            downloader = engine.YoutubeDL.return_value.__enter__.return_value
            downloader.extract_info.side_effect = [
                Exception('Requested format is not available'),
                {'title': 'Clip', 'url': 'https://cdn.example/v.mp4', 'ext': 'mp4'},
            ]
            result = json.loads(bridge.extract(url))
            self.assertTrue(result['ok'], result)
            self.assertEqual(2, downloader.extract_info.call_count)
            first, fallback = engine.YoutubeDL.call_args_list
            self.assertIn('extractor_args', first.args[0])
            self.assertNotIn('extractor_args', fallback.args[0])
            self.assertEqual('1', fallback.args[0]['playlist_items'])

    def test_youtube_source_restriction_is_not_retried_as_missing_formats(self):
        with patch.object(bridge, 'yt_dlp') as engine:
            downloader = engine.YoutubeDL.return_value.__enter__.return_value
            downloader.extract_info.side_effect = Exception('Video unavailable')
            result = json.loads(bridge.extract('https://youtu.be/private'))
            self.assertFalse(result['ok'])
            downloader.extract_info.assert_called_once()
            engine.YoutubeDL.assert_called_once()

    def test_content_length_is_read_from_encoded_youtube_playlist_path(self):
        result = bridge._clean_format({'ext': 'mp4', 'url': 'https://manifest.googlevideo.com/api/sgoap/clen%3D3449447%3Bdur%3D213.089/playlist/index.m3u8'})
        self.assertEqual(3449447, result['filesize'])

    def test_content_length_is_read_from_regular_source_query(self):
        result = bridge._clean_format({'ext': 'm4a', 'url': 'https://example.com/audio?clen=123456'})
        self.assertEqual(123456, result['filesize'])

    def test_size_estimate_uses_reported_bitrate_and_duration(self):
        result = bridge._clean_format({'ext': 'mp4', 'tbr': 1200}, 60)
        self.assertEqual(9_000_000, result['filesize_approx'])
        result = bridge._clean_format({'ext': 'mp4', 'tbr': 1200, 'filesize': 1234}, 60)
        self.assertEqual(1234, result['filesize'])
        self.assertIsNone(result['filesize_approx'])

    def test_x_photo_attachments_use_original_urls_and_ignore_other_hosts(self):
        photos = bridge._x_photos({'full_text': 'Photos', 'extended_entities': {'media': [
            {'type': 'photo', 'media_url_https': 'https://pbs.twimg.com/media/a.jpg'},
            {'type': 'photo', 'media_url_https': 'https://example.com/a.jpg'},
            {'type': 'video', 'media_url_https': 'https://pbs.twimg.com/media/b.jpg'},
        ]}})
        self.assertEqual(1, len(photos))
        self.assertEqual('https://pbs.twimg.com/media/a.jpg?name=orig', photos[0]['formats'][0]['url'])
        self.assertEqual('direct', photos[0]['formats'][0]['format_id'])

    def test_x_photo_only_post_still_provides_bulk_entries(self):
        with patch.object(bridge, 'yt_dlp') as engine:
            downloader = engine.YoutubeDL.return_value.__enter__.return_value
            downloader.extract_info.side_effect = Exception('No video could be found in this tweet')
            downloader._fetchly_x_status = {'extended_entities': {'media': [
                {'type': 'photo', 'media_url_https': 'https://pbs.twimg.com/media/a.jpg'},
                {'type': 'photo', 'media_url_https': 'https://pbs.twimg.com/media/b.png'},
            ]}}
            result = json.loads(bridge.extract('https://x.com/person/status/123'))
        self.assertTrue(result['ok'])
        self.assertEqual(2, len(result['entries']))
        self.assertEqual('jpg', result['formats'][0]['ext'])

    def test_x_bulk_video_download_selects_its_own_playlist_item(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(bridge, 'yt_dlp') as engine:
            bridge.download('https://x.com/person/status/123', 'x-entry-2::hd', directory, 'item', None)
            params = engine.YoutubeDL.call_args.args[0]
        self.assertEqual('2', params['playlist_items'])
        self.assertEqual('hd', params['format'])
        self.assertFalse(params['noplaylist'])

    def test_single_url_extractor_produces_a_download_option(self):
        result, _ = self.extract({'title': 'A pin', 'url': 'https://cdn.example/a.jpg', 'ext': 'jpg'})
        self.assertTrue(result['ok'])
        self.assertEqual('best', result['formats'][0]['id'])
        self.assertEqual('jpg', result['formats'][0]['ext'])

    def test_nested_multi_video_resolves_same_first_item(self):
        result, params = self.extract({'_type': 'multi_video', 'entries': [None, {
            '_type': 'playlist', 'entries': [{'title': 'First', 'url': 'https://cdn.example/a.mp4', 'ext': 'mp4'}]
        }]})
        self.assertEqual('First', result['title'])
        self.assertEqual('1', params['playlist_items'])

    def test_unknown_video_codec_keeps_reported_quality(self):
        result, _ = self.extract({'formats': [{'format_id': 'hd', 'url': 'https://cdn.example/a.mp4',
                                              'ext': 'mp4', 'height': 1080}]})
        self.assertEqual('unknown', result['formats'][0]['vcodec'])
        self.assertEqual(1080, result['formats'][0]['height'])

    def test_image_dimensions_do_not_make_it_a_video(self):
        result, _ = self.extract({'url': 'https://cdn.example/a.jpg', 'ext': 'jpg', 'height': 1080})
        self.assertEqual('none', result['formats'][0]['vcodec'])

    def test_tiktok_country_redirect_is_recognized_without_matching_other_hosts(self):
        self.assertTrue(bridge._tiktok_region_redirect('https://www.tiktok.com/in/about'))
        self.assertFalse(bridge._tiktok_region_redirect('https://example.com/in/about'))
        self.assertFalse(bridge._tiktok_region_redirect('https://www.tiktok.com/@person/video/123'))

    def test_tiktok_override_reports_region_instead_of_challenge_error(self):
        from yt_dlp.extractor.tiktok import TikTokIE
        from yt_dlp.utils import GeoRestrictedError
        downloader = Mock()
        bridge._register_extractors(downloader)
        extractor = downloader.add_info_extractor.call_args.args[0]
        handle = Mock(url='https://www.tiktok.com/in/about')
        with patch.object(TikTokIE, '_download_webpage_handle', return_value=('<html/>', handle)):
            with self.assertRaises(GeoRestrictedError):
                extractor._download_webpage_handle('https://www.tiktok.com/@person/video/123', '123')

    def test_missing_codecs_keep_unknown_audio_on_social_video(self):
        result, _ = self.extract({'formats': [
            {'format_id': 'mp4', 'url': 'https://cdn.example/a.mp4', 'ext': 'mp4'},
            {'format_id': 'webm', 'url': 'https://cdn.example/a.webm', 'ext': 'webm'},
        ]})
        self.assertEqual(2, len(result['formats']))
        for stream in result['formats']:
            self.assertEqual('unknown', stream['vcodec'])
            self.assertEqual('unknown', stream['acodec'])

    def test_explicit_silent_codec_is_preserved_and_audio_ext_is_recognized(self):
        video = bridge._clean_format({'ext': 'mp4', 'height': 720, 'acodec': 'none'})
        self.assertEqual('none', video['acodec'])
        audio = bridge._clean_format({'ext': 'm4a'})
        self.assertEqual('none', audio['vcodec'])
        self.assertEqual('unknown', audio['acodec'])

    def test_storage_failure_returns_json_instead_of_throwing(self):
        with tempfile.NamedTemporaryFile() as existing_file:
            result = json.loads(bridge.download('https://example.com/video', 'best', existing_file.name, 'test', None))
        self.assertFalse(result['ok'])
        self.assertFalse(result['cancelled'])
        self.assertTrue(result['error'])

    def test_download_enables_bounded_fragment_parallelism(self):
        with tempfile.TemporaryDirectory() as directory:
            with patch.object(bridge, 'yt_dlp') as engine:
                bridge.download('https://example.com/video', 'best', directory, 'test', None)
                params = engine.YoutubeDL.call_args.args[0]
                self.assertEqual(4, params['concurrent_fragment_downloads'])
                self.assertFalse(params['skip_unavailable_fragments'])

    def test_empty_collection_returns_explicit_failure(self):
        result, _ = self.extract({'_type': 'playlist', 'entries': []})
        self.assertFalse(result['ok'])
        self.assertIn('No media', result['error'])

    def test_thumbnail_uses_highest_resolution(self):
        result, _ = self.extract({'thumbnail': 'fallback', 'thumbnails': [
            {'url': 'small', 'width': 100}, {'url': 'large', 'width': 1000}, {'width': 2000}]})
        self.assertEqual('large', result['thumbnail'])

    def test_download_rejects_unsafe_prefixes(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(bridge, 'yt_dlp') as engine:
            for bad in ('', '.', '..', 'a..b', '../escape', 'sub/file', 'sub\\file',
                        'item%(ext)s', 'a' * 121, None):
                result = json.loads(bridge.download('https://example.com/v', 'best', directory, bad, None))
                self.assertFalse(result['ok'], msg=bad)
                self.assertFalse(result['cancelled'], msg=bad)
            engine.YoutubeDL.assert_not_called()

    def test_x_photos_guards_missing_extension_and_uses_format_query(self):
        photos = bridge._x_photos({'full_text': 'Photos', 'extended_entities': {'media': [
            {'type': 'photo', 'media_url_https': 'https://pbs.twimg.com/media/noext'},
            {'type': 'photo', 'media_url_https': 'https://pbs.twimg.com/media/noext?format=png'},
            {'type': 'photo', 'media_url_https': 'https://pbs.twimg.com/media/hasext.webp'},
            {'type': 'photo', 'media_url_https': 'https://pbs.twimg.com/media/trailingdot.'},
        ]}})
        self.assertEqual(['jpg', 'png', 'webp', 'jpg'], [p['formats'][0]['ext'] for p in photos])

    def test_duration_parsing_handles_float_strings_and_invalid_values(self):
        for raw, expected in (('12.5', 12), (19.9, 19), ('bad', 0), (None, 0), ('-5', 0), (float('nan'), 0)):
            bridge._MEDIA_CACHE.clear()
            result, _ = self.extract({'title': 'Clip', 'url': 'https://cdn.example/v.mp4',
                                      'ext': 'mp4', 'duration': raw})
            self.assertTrue(result['ok'], msg=raw)
            self.assertEqual(expected, result['duration'], msg=raw)
        entry = bridge._clean_entry({'title': 'Clip', 'duration': '42.7',
                                     'url': 'https://cdn.example/v.mp4', 'ext': 'mp4'})
        self.assertEqual(42, entry['duration'])

    def test_clean_format_treats_non_positive_filesize_and_tbr_as_missing(self):
        with_clen = bridge._clean_format({'ext': 'mp4', 'filesize': 0,
                                          'url': 'https://example.com/v?clen=54321'})
        self.assertEqual(54321, with_clen['filesize'])
        with_approx = bridge._clean_format({'ext': 'mp4', 'filesize': -1, 'filesize_approx': 9999})
        self.assertIsNone(with_approx['filesize'])
        self.assertEqual(9999, with_approx['filesize_approx'])
        from_parts = bridge._clean_format({'ext': 'mp4', 'filesize': 0, 'filesize_approx': 0,
                                           'tbr': 0, 'vbr': 800, 'abr': 200}, 40)
        self.assertEqual(5_000_000, from_parts['filesize_approx'])
        neg_tbr = bridge._clean_format({'ext': 'mp4', 'tbr': -5, 'vbr': 1000}, 60)
        self.assertEqual(7_500_000, neg_tbr['filesize_approx'])

    def test_clean_format_video_abr_and_empty_ext_handling(self):
        explicit_video = bridge._clean_format({'ext': 'mp4', 'vcodec': 'h264', 'abr': 128}, 60)
        self.assertIsNone(explicit_video['filesize_approx'])
        unknown_video = bridge._clean_format({'ext': 'mp4', 'abr': 128}, 60)
        self.assertIsNone(unknown_video['filesize_approx'])
        audio_only = bridge._clean_format({'ext': 'm4a', 'abr': 128}, 60)
        self.assertEqual(960_000, audio_only['filesize_approx'])
        empty_ext = bridge._clean_format({'ext': ''})
        self.assertEqual('unknown', empty_ext['vcodec'])

    def test_cached_download_retries_only_on_expired_or_transport_errors(self):
        url = 'https://example.com/post'
        for non_retryable in (
            OSError('No space left on device'),
            Exception('HTTP Error 429: Too Many Requests'),
            Exception('Requested format is not available'),
        ):
            with tempfile.TemporaryDirectory() as directory, patch.object(bridge, 'yt_dlp') as engine:
                downloader = engine.YoutubeDL.return_value.__enter__.return_value
                downloader.extract_info.return_value = {'title': 'Clip', 'url': 'https://cdn.example/v.mp4', 'ext': 'mp4'}
                bridge.extract(url)
                downloader.process_ie_result.side_effect = non_retryable
                result = json.loads(bridge.download(url, 'best', directory, 'media', None))
                self.assertFalse(result['ok'], msg=non_retryable)
                downloader.download.assert_not_called()

        for retryable in (
            Exception('HTTP Error 403: Forbidden'),
            Exception('Connection reset by peer'),
        ):
            with tempfile.TemporaryDirectory() as directory, patch.object(bridge, 'yt_dlp') as engine:
                downloader = engine.YoutubeDL.return_value.__enter__.return_value
                downloader.extract_info.return_value = {'title': 'Clip', 'url': 'https://cdn.example/v.mp4', 'ext': 'mp4'}
                bridge.extract(url)
                downloader.process_ie_result.side_effect = retryable
                bridge.download(url, 'best', directory, 'media', None)
                downloader.download.assert_called_once_with([url])

    def test_download_rejects_invalid_and_out_of_bounds_playlist_items(self):
        url = 'https://x.com/person/status/123'
        with tempfile.TemporaryDirectory() as directory, patch.object(bridge, 'yt_dlp') as engine:
            for selector in ('x-entry-0::hd', 'x-entry--1::hd', 'x-entry-abc::hd'):
                result = json.loads(bridge.download(url, selector, directory, 'item', None))
                self.assertFalse(result['ok'], msg=selector)
            engine.YoutubeDL.assert_not_called()

        with tempfile.TemporaryDirectory() as directory, patch.object(bridge, 'yt_dlp') as engine:
            downloader = engine.YoutubeDL.return_value.__enter__.return_value
            downloader.extract_info.return_value = {
                '_type': 'playlist',
                'entries': [
                    {'title': 'One', 'url': 'https://cdn.example/1.mp4', 'ext': 'mp4'},
                    {'title': 'Two', 'url': 'https://cdn.example/2.mp4', 'ext': 'mp4'},
                ],
            }
            bridge.extract(url)
            result = json.loads(bridge.download(url, 'x-entry-3::hd', directory, 'item', None))
            self.assertFalse(result['ok'])
            downloader.process_ie_result.assert_not_called()
            downloader.download.assert_not_called()

        with tempfile.TemporaryDirectory() as directory, patch.object(bridge, 'yt_dlp') as engine:
            downloader = engine.YoutubeDL.return_value.__enter__.return_value
            downloader.extract_info.return_value = {
                'title': 'Single', 'url': 'https://cdn.example/1.mp4', 'ext': 'mp4',
            }
            bridge.extract('https://x.com/person/status/456')
            result = json.loads(bridge.download('https://x.com/person/status/456', 'x-entry-2::hd', directory, 'item', None))
            self.assertFalse(result['ok'])
            downloader.process_ie_result.assert_not_called()

    def test_media_cache_uses_lru_eviction_and_prunes_expired_entries(self):
        from collections import OrderedDict
        self.assertIsInstance(bridge._MEDIA_CACHE, OrderedDict)
        with patch.object(bridge.time, 'monotonic', return_value=1000.0):
            for i in range(8):
                bridge._remember_media(f'https://example.com/{i}', {}, '{}')
        with patch.object(bridge.time, 'monotonic', return_value=1010.0):
            self.assertIsNotNone(bridge._cached_media('https://example.com/0', bridge._PREVIEW_TTL))
            bridge._remember_media('https://example.com/8', {}, '{}')
        self.assertIn('https://example.com/0', bridge._MEDIA_CACHE)
        self.assertNotIn('https://example.com/1', bridge._MEDIA_CACHE)

        # Entry expired for preview TTL stays available for download TTL until _DOWNLOAD_TTL passes.
        with patch.object(bridge.time, 'monotonic', return_value=1060.0):
            self.assertIsNone(bridge._cached_media('https://example.com/0', bridge._PREVIEW_TTL))
            self.assertIsNotNone(bridge._cached_media('https://example.com/0', bridge._DOWNLOAD_TTL))

        # Expired entries older than _DOWNLOAD_TTL are pruned on insert.
        with patch.object(bridge.time, 'monotonic', return_value=2000.0):
            bridge._remember_media('https://example.com/fresh', {}, '{}')
        self.assertEqual(['https://example.com/fresh'], list(bridge._MEDIA_CACHE.keys()))

    def test_twitter_override_preserves_primary_status_over_quoted_tweet(self):
        from yt_dlp.extractor.twitter import TwitterIE
        downloader = Mock()
        downloader._fetchly_x_status = None
        bridge._register_extractors(downloader, 'https://x.com/person/status/123')
        extractor = downloader.add_info_extractor.call_args.args[0]
        extractor._downloader = downloader
        primary = {'id_str': '123', 'full_text': 'Primary tweet'}
        quoted = {'id_str': '999', 'full_text': 'Quoted tweet'}
        with patch.object(TwitterIE, '_extract_status', side_effect=[{}, primary, quoted]):
            extractor._extract_status('000')
            self.assertIsNone(downloader._fetchly_x_status)
            extractor._extract_status('123')
            extractor._extract_status('999')
        self.assertEqual(primary, downloader._fetchly_x_status)


if __name__ == '__main__':
    unittest.main()
