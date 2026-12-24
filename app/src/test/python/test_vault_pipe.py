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
VIDEO = dict(protocol="https", url="https://example.invalid/v", vcodec="avc1",
             __needs_testing=True)
AUDIO = dict(protocol="https", url="https://example.invalid/a", vcodec="none")


class VaultPipeTest(unittest.TestCase):
    def run_pipe(self, formats, success=True):
        self.calls = []
        self.options = {}
        module = ModuleType("yt_dlp")
        external = ModuleType("yt_dlp.downloader.external")
        module.parse_options = lambda args: (None, None, [VIDEO["url"]], self.options)
        test = self

        class Resolver:
            def __init__(self, options):
                test.assertIs(options["check_formats"], False)
                for key in ("writesubtitles", "writeautomaticsub", "writethumbnail",
                            "writeinfojson", "cachedir", "allow_playlist_files"):
                    test.assertIs(options[key], False)
                test.assertIsInstance(options["cookiefile"], io.StringIO)

            def __enter__(self):
                return self

            def __exit__(self, *args):
                pass

            def extract_info(self, url, download):
                test.assertFalse(download)
                return dict(requested_formats=self._select_formats(formats, None), duration=5)

            def _select_formats(self, candidates, selector):
                return candidates

        class Pipe:
            def __init__(self, ydl, opts):
                pass

            def download(self, target, info):
                test.calls.append((target, info["requested_formats"]))
                return success, None

        module.YoutubeDL = Resolver
        external.FFmpegFD = Pipe
        payload = json.dumps({"args": [], "cookies": "synthetic"})
        output = io.TextIOWrapper(io.BytesIO())
        with patch.dict(sys.modules, {"yt_dlp": module, "yt_dlp.downloader.external": external}), \
                patch.object(sys, "path", sys.path.copy()), \
                patch.object(sys, "argv", ["-c", "synthetic"]), \
                patch.object(sys, "stdin", io.StringIO(payload)), \
                patch.object(sys, "stdout", output):
            exec(SCRIPT, {})
            return output.buffer.getvalue()

    def test_stream_to_stdout(self):
        self.assertEqual(self.run_pipe([VIDEO, AUDIO]), struct.pack(">4sq", b"VST1", 5000))
        self.assertEqual(self.calls, [("-", [VIDEO, AUDIO])])

    def test_reject_unsafe_formats_before_output(self):
        for formats in ([dict(VIDEO, has_drm=True)], [dict(VIDEO, protocol="file")], [AUDIO]):
            with self.subTest(formats=formats), self.assertRaises(SystemExit):
                self.run_pipe(formats)
            self.assertEqual(self.calls, [])

    def test_mux_failure_is_fatal(self):
        with self.assertRaises(SystemExit) as error:
            self.run_pipe([VIDEO], success=False)
        self.assertEqual(error.exception.code, 5)

    def test_filter_before_selecting_without_disk_probes(self):
        self.run_pipe([dict(VIDEO, protocol="file"), dict(VIDEO, has_drm=True), VIDEO, AUDIO])
        self.assertEqual(self.calls, [("-", [VIDEO, AUDIO])])


if __name__ == "__main__":
    unittest.main()
