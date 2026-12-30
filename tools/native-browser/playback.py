"""Measure CPU frame delivery outside Minecraft. Requires FFmpeg, Python 3 and a JDK."""
import functools
import http.server
import pathlib
import subprocess
import sys
import tempfile
import threading


def main(runtime):
    source = pathlib.Path(__file__).resolve().parent
    bridge = source.parents[1] / "src/main/java/com/Lilith/FMusic/fancy/browser/BrowserProcess.java"
    with tempfile.TemporaryDirectory(prefix="fmusic-playback-") as work:
        root = pathlib.Path(work)
        subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-d", work,
                        str(bridge), str(source / "BrowserPlaybackProbe.java")], check=True)
        public = root / "fixture"
        public.mkdir()
        subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                        "testsrc2=size=1920x1080:rate=30", "-f", "lavfi", "-i",
                        "anullsrc=r=48000:cl=stereo", "-t", "26", "-threads", "3",
                        "-c:v", "libx264", "-preset", "ultrafast", "-movflags", "+faststart",
                        "-c:a", "aac", str(public / "video.mp4")], check=True)
        (public / "index.html").write_text(
            '<!doctype html><style>body{margin:0}</style><video autoplay muted src=video.mp4></video>',
            encoding="utf-8")
        handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=public)
        with http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler) as server:
            threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                subprocess.run(["java", "-Djava.io.tmpdir=" + work, "-cp", work,
                                "BrowserPlaybackProbe", str(pathlib.Path(runtime).resolve()),
                                "http://127.0.0.1:%d/" % server.server_port], check=True, timeout=65)
            finally:
                server.shutdown()


if __name__ == "__main__":
    main(sys.argv[1])
