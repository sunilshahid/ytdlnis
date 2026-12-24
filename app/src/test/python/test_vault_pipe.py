"""Offline checks for the exact Python script embedded in VaultDownloadWorker."""
import io
import json
import struct
import sys
import textwrap
import unittest
from pathlib import Path
from types import ModuleType
from unittest.mock import patch

WORKER = (Path(__file__).resolve().parents[2] /
          "main/java/com/deniscerri/ytdl/work/VaultDownloadWorker.kt")
SCRIPT = textwrap.dedent(WORKER.read_text(encoding="utf-8").split(
    'private val VAULT_PIPE = """', 1)[1].split('""".trimIndent()', 1)[0])
VIDEO = dict(protocol="https", url="https://example.invalid/v", vcodec="avc1", acodec="none")
AUDIO = dict(protocol="https", url="https://example.invalid/a", vcodec="none", acodec="opus")
HLS_AAC_AUDIO = dict(protocol="m3u8_native", url="https://example.invalid/a.m3u8", vcodec="none", acodec=None)
VP8_VIDEO = dict(protocol="https", url="https://example.invalid/v8", vcodec="vp8", acodec="none")


class _FakeResp:
    def __init__(self, status=200, data=b"\x00" * 64):
        self.status = status
        self._data = data

    def __enter__(self):
        return self

    def __exit__(self, *args):
        pass

    def read(self, n=-1):
        return self._data if n < 0 else self._data[:n]


class VaultPipeTest(unittest.TestCase):
    def run_pipe(self, formats, success=True, extra_payload=None, responses=None, run_check_formats=False):
        self.calls = []
        self.options = {}
        self.probed_urls = []
        module = ModuleType("yt_dlp")
        networking = ModuleType("yt_dlp.networking")
        external = ModuleType("yt_dlp.downloader.external")

        class FakeRequest:
            def __init__(self, url, headers=None):
                self.url = url
                self.headers = headers or {}

        networking.Request = FakeRequest
        module.networking = networking
        module.parse_options = lambda args: (None, None, [VIDEO["url"]], self.options)
        test = self
        resp_map = responses or {}

        class Resolver:
            def __init__(self, options):
                test.assertIsNone(options["check_formats"])
                for key in ("writesubtitles", "writeautomaticsub", "writethumbnail",
                            "writeinfojson", "cachedir", "allow_playlist_files"):
                    test.assertIs(options[key], False)
                test.assertIsInstance(options["cookiefile"], io.StringIO)

            def __enter__(self):
                return self

            def __exit__(self, *args):
                pass

            def urlopen(self, req):
                url = getattr(req, "url", req)
                test.probed_urls.append(url)
                res = resp_map.get(url)
                if isinstance(res, Exception):
                    raise res
                return res or _FakeResp(200, b"ok")

            def extract_info(self, url, download):
                test.assertFalse(download)
                selected = self._select_formats(formats, None)
                if run_check_formats:
                    checked = []
                    for fmt in selected:
                        if fmt.get("__needs_testing"):
                            checked.extend(self._check_formats([fmt]))
                        else:
                            checked.append(fmt)
                    selected = checked
                return dict(requested_formats=selected, duration=5)

            def _select_formats(self, candidates, selector):
                return candidates

        class Pipe:
            def __init__(self, ydl, opts):
                self.opts = opts

            def download(self, target, info):
                test.calls.append((target, info["requested_formats"], dict(self.opts.get("external_downloader_args") or {})))
                return success, None

        module.YoutubeDL = Resolver
        external.FFmpegFD = Pipe
        payload_dict = {"args": [], "cookies": "synthetic"}
        if extra_payload:
            payload_dict.update(extra_payload)
        payload = json.dumps(payload_dict)
        output = io.TextIOWrapper(io.BytesIO())
        with patch.dict(sys.modules, {
            "yt_dlp": module,
            "yt_dlp.networking": networking,
            "yt_dlp.downloader.external": external,
        }), \
                patch.object(sys, "path", sys.path.copy()), \
                patch.object(sys, "argv", ["-c", "synthetic"]), \
                patch.object(sys, "stdin", io.StringIO(payload)), \
                patch.object(sys, "stdout", output):
            exec(SCRIPT, {})
            return output.buffer.getvalue()

    def test_stream_to_stdout_mkv_with_tls_and_reconnect(self):
        out = self.run_pipe(
            [VIDEO, AUDIO],
            extra_payload={"want_mp4": False, "ca_file": "/etc/tls/cert.pem", "ffmpeg_threads": 2},
        )
        self.assertEqual(out, struct.pack(">4sqB", b"VST2", 5000, 0))
        self.assertEqual(len(self.calls), 1)
        target, fmts, ext_args = self.calls[0]
        self.assertEqual(target, "-")
        self.assertEqual(fmts, [VIDEO, AUDIO])
        self.assertIn("-ca_file", ext_args["ffmpeg_i1"])
        self.assertIn("/etc/tls/cert.pem", ext_args["ffmpeg_i1"])
        self.assertIn("-tls_verify", ext_args["ffmpeg_i1"])
        self.assertIn("-reconnect_streamed", ext_args["ffmpeg_i1"])
        self.assertIn("-f", ext_args["ffmpeg_o"])
        self.assertIn("matroska", ext_args["ffmpeg_o"])
        self.assertIn("-loglevel", ext_args["ffmpeg_o"])
        self.assertIn("error", ext_args["ffmpeg_o"])
        self.assertNotIn("aac_adtstoasc", ext_args["ffmpeg_o"])

    def test_hls_adts_aac_switches_to_fmp4_with_bsf(self):
        out = self.run_pipe([VIDEO, HLS_AAC_AUDIO], extra_payload={"want_mp4": False})
        self.assertEqual(out, struct.pack(">4sqB", b"VST2", 5000, 1))
        _, _, ext_args = self.calls[0]
        self.assertIn("mp4", ext_args["ffmpeg_o"])
        self.assertIn("aac_adtstoasc", ext_args["ffmpeg_o"])

    def test_vp8_forces_matroska_even_when_mp4_requested(self):
        out = self.run_pipe([VP8_VIDEO, AUDIO], extra_payload={"want_mp4": True})
        self.assertEqual(out, struct.pack(">4sqB", b"VST2", 5000, 0))
        _, _, ext_args = self.calls[0]
        self.assertIn("matroska", ext_args["ffmpeg_o"])
        self.assertNotIn("mp4", ext_args["ffmpeg_o"])

    def test_in_memory_check_formats_skips_403_and_passes_valid_m3u8(self):
        broken_616 = dict(protocol="m3u8_native", url="https://example.invalid/616.m3u8",
                          vcodec="vp09", acodec="none", __needs_testing=True)
        good_hls = dict(protocol="m3u8_native", url="https://example.invalid/270.m3u8",
                        vcodec="avc1", acodec="none", __needs_testing=True)
        responses = {
            "https://example.invalid/616.m3u8": _FakeResp(403, b""),
            "https://example.invalid/270.m3u8": _FakeResp(200, b"#EXTM3U\n#EXTINF:5.0,\nseg0.ts\n"),
            "https://example.invalid/seg0.ts": _FakeResp(200, b"\x47" * 64),
        }
        out = self.run_pipe([broken_616, good_hls, AUDIO], responses=responses, run_check_formats=True)
        self.assertEqual(out, struct.pack(">4sqB", b"VST2", 5000, 0))
        _, fmts, _ = self.calls[0]
        self.assertEqual([f["url"] for f in fmts], ["https://example.invalid/270.m3u8", AUDIO["url"]])
        self.assertIn("https://example.invalid/seg0.ts", self.probed_urls)

    def test_reject_unsafe_formats_before_output(self):
        bad_dash = dict(protocol="http_dash_segments", url="https://example.invalid/init.m4s", vcodec="avc1")
        bad_aes = dict(VIDEO, protocol="m3u8_native", hls_aes={"uri": "https://example.invalid/k"})
        for formats in ([dict(VIDEO, has_drm=True)], [dict(VIDEO, protocol="file")], [AUDIO], [bad_dash], [bad_aes]):
            with self.subTest(formats=formats), self.assertRaises(SystemExit):
                self.run_pipe(formats)
            self.assertEqual(self.calls, [])

    def test_mux_failure_is_fatal(self):
        with self.assertRaises(SystemExit) as error:
            self.run_pipe([VIDEO], success=False)
        self.assertEqual(error.exception.code, 5)

    def test_filter_before_selecting_without_disk_probes(self):
        self.run_pipe([dict(VIDEO, protocol="file"), dict(VIDEO, has_drm=True), VIDEO, AUDIO])
        self.assertEqual(self.calls[0][0], "-")
        self.assertEqual(self.calls[0][1], [VIDEO, AUDIO])


if __name__ == "__main__":
    unittest.main()
