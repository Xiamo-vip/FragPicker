"""Real FFmpeg tests use silent original visual fixtures, never generated music/audio."""
import hashlib
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import threading
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
import socket
import uvicorn
from unittest.mock import patch

from fastapi.testclient import TestClient
from imageio_ffmpeg import get_ffmpeg_exe

import main
import clips
from frames import InvalidVideo


def fixture(folder, fps=1):
    path = Path(folder)/"source.mp4"
    command = [get_ffmpeg_exe(), "-nostdin", "-hide_banner", "-loglevel", "error"]
    for color in ("red", "blue", "green", "white"):
        command += ["-f", "lavfi", "-i", f"color=c={color}:s=160x120:r={fps}:d=1"]
    subprocess.run(command+["-filter_complex", "concat=n=4:v=1:a=0", "-an", "-c:v", "libx264",
                            "-g", "999", "-keyint_min", "999", "-sc_threshold", "0", str(path)], check=True)
    return path


def pixel(path, at=0):
    result = subprocess.run([get_ffmpeg_exe(), "-nostdin", "-loglevel", "error", "-ss", str(at),
                             "-i", str(path), "-frames:v", "1", "-vf", "scale=1:1", "-pix_fmt", "rgb24",
                             "-f", "rawvideo", "-"], check=True, stdout=subprocess.PIPE)
    if len(result.stdout) != 3:
        raise AssertionError("Expected decoded video frame")
    return tuple(result.stdout)


class ClipTests(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.dict(os.environ, MEDIA_WORKER_TOKEN="clip-fixture"))
        self.client = self.enterContext(TestClient(main.app))
        self.headers = {"Authorization": "Bearer clip-fixture", "Content-Type": "video/mp4"}

    def send(self, body, query="startMs=400&endMs=1400"):
        return self.client.post("/internal/v1/clips?"+query, content=body, headers=self.headers)

    def test_auth_precedes_input_and_service_is_internal_only(self):
        self.assertEqual(401, self.client.post("/internal/v1/clips").status_code)
        with patch.dict(os.environ, MEDIA_WORKER_TOKEN=""):
            self.assertEqual(503, self.send(b"").status_code)
        for query in ("startMs=0&endMs=1000&url=http://example.invalid", "startMs=0&startMs=1&endMs=1000",
                      "startMs=-1&endMs=1000", "startMs=0.5&endMs=1000", "startMs=0&endMs=1000&path=/file"):
            self.assertEqual(422, self.send(b"", query).status_code)

    def test_ranges_size_and_shared_cpu_slot(self):
        for start, end in ((0, 0), (-1, 500), (0, 249), (0, 120001), (14400000, 14401000)):
            with self.assertRaises(InvalidVideo):
                clips.bounds(start, end)
        self.assertEqual(422, self.send(b"not video").status_code)
        with patch.object(main, "MAX_BYTES", 2):
            self.assertEqual(413, self.send(b"abc").status_code)
        with patch.object(main.slot, "locked", return_value=True):
            self.assertEqual(429, self.send(b"").status_code)
        self.headers["Content-Type"] = "application/json"
        self.assertEqual(415, self.send(b"{}").status_code)

    def test_real_non_keyframe_clip_keeps_requested_content_and_silence(self):
        with TemporaryDirectory() as d:
            source = fixture(d, 1);original = source.read_bytes()
            response = self.send(original)
            self.assertEqual(200, response.status_code, response.text[:200] if response.status_code != 200 else "")
            self.assertEqual("CPU_MP4_CLIP_V1", response.headers["x-clip-version"])
            self.assertEqual("400", response.headers["x-clip-start-ms"])
            self.assertEqual("1400", response.headers["x-clip-end-ms"])
            self.assertEqual(hashlib.sha256(response.content).hexdigest(), response.headers["x-content-sha256"])
            out = Path(d)/"result.mp4";out.write_bytes(response.content)
            duration, audio = clips.probe(out, threading.Event());self.assertLessEqual(abs(duration-1000), 100)
            self.assertFalse(audio, "Silent input must not gain an audio track")
            first, later = pixel(out), pixel(out, .8)
            self.assertGreater(first[0], 180);self.assertLess(first[2], 70)
            self.assertGreater(later[2], 180);self.assertLess(later[0], 70)
            self.assertEqual(original, source.read_bytes())

    def test_long_gop_late_clip_and_no_output_outside_source(self):
        with TemporaryDirectory() as d:
            source = fixture(d, 30)
            response = self.send(source.read_bytes(), "startMs=2400&endMs=3400")
            self.assertEqual(200, response.status_code)
            out = Path(d)/"result.mp4";out.write_bytes(response.content)
            first = pixel(out);self.assertGreater(first[1], 70);self.assertLess(first[0], 50)
            self.assertEqual(422, self.send(source.read_bytes(), "startMs=3500&endMs=4500").status_code)

    def test_cleanup_after_success_invalid_and_cancel(self):
        with TemporaryDirectory() as d:
            source = fixture(d)
            with patch("main.TemporaryDirectory", side_effect=lambda: TemporaryDirectory(dir=d)):
                self.assertEqual(200, self.send(source.read_bytes()).status_code)
                self.assertEqual(422, self.send(b"invalid").status_code)
                with patch.object(main, "render_clip", side_effect=clips.ClipCancelled):
                    self.assertEqual(499, self.send(source.read_bytes()).status_code)
            self.assertEqual([source], list(Path(d).iterdir()))

    def test_output_cap_and_timeout_do_not_return_partial_success(self):
        with TemporaryDirectory() as d:
            source = fixture(d)
            with patch.object(clips, "MAX_CLIP_BYTES", 64):
                self.assertIn(self.send(source.read_bytes()).status_code, (413, 422))
            with patch.object(main, "render_clip", side_effect=subprocess.TimeoutExpired("redacted", 1)):
                self.assertEqual(504, self.send(source.read_bytes()).status_code)

    def test_owned_child_is_killed_before_cancellation_returns(self):
        stop = threading.Event()
        with patch.object(clips.subprocess, "Popen") as constructor:
            process = constructor.return_value;process.poll.return_value = None
            with patch.object(clips.time, "sleep", side_effect=lambda _:stop.set()):
                with self.assertRaises(clips.ClipCancelled):
                    clips.execute(["fixture"], stop, 10)
            process.kill.assert_called_once();process.wait.assert_called_once()

    def test_actual_owned_ffmpeg_child_stops_without_killing_another(self):
        command=[get_ffmpeg_exe(),"-nostdin","-hide_banner","-loglevel","fatal","-re","-f","lavfi","-i","color=s=32x32:r=10","-an","-t","60","-f","null","-"]
        real_popen=subprocess.Popen
        other=real_popen(command,stdin=subprocess.DEVNULL,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        ready=threading.Event();stop=threading.Event();children=[]
        def tracked(*args,**kwargs):
            child=real_popen(*args,**kwargs);children.append(child);ready.set();return child
        try:
            with patch.object(clips.subprocess,"Popen",side_effect=tracked),ThreadPoolExecutor(max_workers=1) as pool:
                pending=pool.submit(clips.execute,command,stop,5)
                self.assertTrue(ready.wait(2));self.assertIsNone(children[0].poll());stop.set()
                with self.assertRaises(clips.ClipCancelled):pending.result(2)
                self.assertIsNotNone(children[0].poll());self.assertIsNone(other.poll())
        finally:
            stop.set()
            for child in children:
                if child.poll() is None:child.kill()
                child.wait()
            if other.poll() is None:other.terminate()
            other.wait()

    def test_real_http_disconnect_propagates_stop_and_releases_slot_and_files(self):
        entered=threading.Event();stopped=threading.Event()
        def blocked(source,target,start,end,stop):
            entered.set()
            if not stop.wait(5):raise AssertionError("Disconnect did not reach renderer")
            stopped.set();raise clips.ClipCancelled()
        with TemporaryDirectory() as d,socket.socket() as listener:
            source=fixture(d);work=Path(d)/"work";work.mkdir();body=source.read_bytes()
            listener.bind(("127.0.0.1",0));port=listener.getsockname()[1]
            worker=uvicorn.Server(uvicorn.Config(main.app,log_level="error"))
            with patch.object(main,"render_clip",side_effect=blocked),patch("main.TemporaryDirectory",side_effect=lambda:TemporaryDirectory(dir=work)):
                thread=threading.Thread(target=worker.run,kwargs={"sockets":[listener]},daemon=True);thread.start()
                peer=None
                try:
                    for _ in range(100):
                        if worker.started:break
                        time.sleep(.02)
                    self.assertTrue(worker.started)
                    peer=socket.create_connection(("127.0.0.1",port),timeout=2)
                    header=("POST /internal/v1/clips?startMs=400&endMs=1400 HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer clip-fixture\r\nContent-Type: video/mp4\r\nContent-Length: "+str(len(body))+"\r\n\r\n").encode()
                    peer.sendall(header+body);self.assertTrue(entered.wait(2));peer.close();peer=None
                    self.assertTrue(stopped.wait(3))
                    for _ in range(100):
                        if not main.slot.locked() and not list(work.iterdir()):break
                        time.sleep(.02)
                    self.assertFalse(main.slot.locked());self.assertEqual([],list(work.iterdir()))
                finally:
                    if peer is not None:peer.close()
                    worker.should_exit=True;thread.join(5);self.assertFalse(thread.is_alive())

    def test_precancelled_job_does_not_spawn_or_touch_source(self):
        stop = threading.Event();stop.set()
        with patch.object(clips.subprocess, "Popen") as constructor:
            with self.assertRaises(clips.ClipCancelled):clips.execute(["fixture"], stop, 10)
            constructor.assert_not_called()


if __name__ == "__main__":
    unittest.main()
