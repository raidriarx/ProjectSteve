"""Record the running Minecraft tour window cleanly to MP4 via imageio_ffmpeg + Win32 gdigrab desktop region."""
import ctypes
import ctypes.wintypes as wt
import subprocess
import sys
import time
from pathlib import Path

import imageio_ffmpeg

OUT_MP4 = Path("steve-client/build/record/steve-world-tour.mp4").resolve()
STOP_FILE = Path("steve-client/build/record/stop.tour_record").resolve()

user32 = ctypes.windll.user32
try:
    ctypes.windll.shcore.SetProcessDpiAwareness(2)  # Per-monitor DPI aware
except Exception:
    try:
        user32.SetProcessDPIAware()
    except Exception:
        pass


def find_minecraft_rect() -> tuple[int, int, int, int, str]:
    found = []

    @ctypes.WINFUNCTYPE(ctypes.c_bool, wt.HWND, wt.LPARAM)
    def enum_cb(hwnd, _lparam):
        if not user32.IsWindowVisible(hwnd):
            return True
        length = user32.GetWindowTextLengthW(hwnd)
        if length <= 0:
            return True
        buf = ctypes.create_unicode_buffer(length + 1)
        user32.GetWindowTextW(hwnd, buf, length + 1)
        title = buf.value
        if "Minecraft" in title and "1.21.1" in title:
            rect = wt.RECT()
            pt = wt.POINT(0, 0)
            user32.GetClientRect(hwnd, ctypes.byref(rect))
            user32.ClientToScreen(hwnd, ctypes.byref(pt))
            w = rect.right - rect.left
            h = rect.bottom - rect.top
            if w > 200 and h > 200:
                found.append((pt.x, pt.y, w, h, title))
        return True

    user32.EnumWindows(enum_cb, 0)
    if not found:
        raise RuntimeError("Could not find visible Minecraft 1.21.1 window.")
    x, y, w, h, title = found[0]
    # H.264 requires even width/height
    w -= w % 2
    h -= h % 2
    return max(0, x), max(0, y), w, h, title


def main() -> int:
    ffmpeg = imageio_ffmpeg.get_ffmpeg_exe()
    OUT_MP4.parent.mkdir(parents=True, exist_ok=True)
    STOP_FILE.unlink(missing_ok=True)

    x, y, w, h, title = find_minecraft_rect()
    print(f"[rec] Capturing '{title}' at ({x},{y}) {w}x{h} -> {OUT_MP4}", flush=True)

    cmd = [
        ffmpeg,
        "-y",
        "-f", "gdigrab",
        "-framerate", "15",
        "-draw_mouse", "1",
        "-offset_x", str(x),
        "-offset_y", str(y),
        "-video_size", f"{w}x{h}",
        "-i", "desktop",
        "-c:v", "libx264",
        "-preset", "veryfast",
        "-crf", "23",
        "-pix_fmt", "yuv420p",
        "-movflags", "+faststart",
        str(OUT_MP4),
    ]
    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    print(f"[rec] RECORDING_STARTED pid={proc.pid}", flush=True)
    try:
        while proc.poll() is None:
            if STOP_FILE.exists():
                print("[rec] Stop file detected; finalizing MP4...", flush=True)
                try:
                    if proc.stdin:
                        proc.stdin.write(b"q\n")
                        proc.stdin.flush()
                except Exception:
                    pass
                proc.wait(timeout=15)
                STOP_FILE.unlink(missing_ok=True)
                break
            time.sleep(0.25)
    finally:
        if proc.poll() is None:
            proc.terminate()
    size_mb = OUT_MP4.stat().st_size / (1024 * 1024) if OUT_MP4.exists() else 0.0
    print(f"[rec] RECORDING_FINISHED size={size_mb:.2f}MB path={OUT_MP4}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
