#!/usr/bin/env python3
"""
Live Android Emulator (`emulator-5556`) End-to-End Verification for Velo Browser 1.0.3:
1. Installs built `out/Velo-1.0.3-vi.apk` cleanly.
2. Verifies the Top Toolbar, Native 0ms New Tab Page, `⋮` Overflow Menu, and 2-Column Card-Grid Tab Switcher.
3. Serves a bright-RED (#FF0000) webpage wrapping a pure-GREEN (#00CC44) HTML5 `<video>` inside a CSS `transform` trap,
   triggers OS Picture-in-Picture, locates the OS PiP window bounds, and pixel-verifies that 0% of the red webpage
   or browser toolbar leaks into the PiP window (100% true video-only PiP).
"""
import http.server
import os
import re
import socketserver
import struct
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ADB = (
    "/root/android-sdk/platform-tools/adb"
    if os.path.isfile("/root/android-sdk/platform-tools/adb")
    else "/root/Android/Sdk/platform-tools/adb"
)
SERIAL = os.environ.get("ANDROID_SERIAL", "emulator-5556")

PIP_TEST_HTML = b"""<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Velo Fullscreen-Only PiP Test</title>
<style>
  html, body { margin: 0; padding: 0; background: #FF0000 !important; color: #FFFFFF; font-family: sans-serif; }
  .sticky-banner { position: fixed; top: 0; left: 0; right: 0; height: 90px; background: #FF0000; z-index: 9999;
                   display: flex; align-items: center; justify-content: center; font-size: 22px; font-weight: bold; }
  .sticky-footer { position: fixed; bottom: 0; left: 0; right: 0; height: 110px; background: #FF0000; z-index: 9999; }
  .transform-trap { margin: 105px 16px 20px; padding: 16px; background: #FF0000;
                    transform: translate3d(0, 0, 0); overflow: hidden; contain: layout paint; }
  #playerWrap { width: 100%; background: #000000; }
  video { width: 100%; height: 200px; display: block; background: #00CC44; }
  #playerWrap:fullscreen video, #playerWrap:-webkit-full-screen video,
  video:fullscreen, video:-webkit-full-screen { width: 100vw; height: 100vh; object-fit: contain; }
  #fsbtn { display: block; width: calc(100% - 32px); margin: 12px 16px 140px; height: 84px;
           background: #111111; color: #FFFFFF; font-size: 22px; font-weight: bold; border: 2px solid #FFFFFF; }
</style>
</head>
<body>
  <div class="sticky-banner">RED WEBPAGE HEADER (MUST NOT PIP)</div>
  <div class="transform-trap">
    <div id="playerWrap">
      <video id="vid" muted loop playsinline autoplay></video>
    </div>
  </div>
  <button id="fsbtn" aria-label="ENTER_FULLSCREEN_BTN">ENTER FULLSCREEN VIDEO</button>
  <div class="sticky-footer">RED WEBPAGE FOOTER</div>
  <script>
    (function() {
      var c = document.createElement('canvas');
      c.width = 640; c.height = 360;
      var ctx = c.getContext('2d');
      var tick = 0;
      function draw() {
        tick++;
        ctx.fillStyle = '#00CC44';
        ctx.fillRect(0, 0, 640, 360);
        ctx.fillStyle = '#00AA33';
        ctx.fillRect(40 + (tick % 120), 140, 80, 80);
      }
      draw();
      setInterval(draw, 60);
      var v = document.getElementById('vid');
      var stream = c.captureStream ? c.captureStream(15) : null;
      if (stream) {
        v.srcObject = stream;
        v.play().catch(function(){});
      }
      var btn = document.getElementById('fsbtn');
      btn.addEventListener('click', function() {
        v.play().catch(function(){});
        var wrap = document.getElementById('playerWrap');
        if (wrap.requestFullscreen) wrap.requestFullscreen();
        else if (wrap.webkitRequestFullscreen) wrap.webkitRequestFullscreen();
        else if (v.webkitEnterFullscreen) v.webkitEnterFullscreen();
      });
    })();
  </script>
</body>
</html>
"""


class QuietHandler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(PIP_TEST_HTML)))
        self.end_headers()
        self.wfile.write(PIP_TEST_HTML)

    def log_message(self, fmt, *args):
        pass


def adb(*args, check=True, binary=False):
    cmd = [ADB, "-s", SERIAL] + list(args)
    if binary:
        return subprocess.check_output(cmd)
    res = subprocess.run(cmd, capture_output=True, text=True)
    if check and res.returncode != 0:
        raise RuntimeError(f"ADB command failed ({cmd}): {res.stderr}")
    return res.stdout


def dump_ui_xml():
    for _ in range(4):
        adb("shell", "uiautomator", "dump", "/sdcard/velo_ui.xml", check=False)
        xml_txt = adb("shell", "cat", "/sdcard/velo_ui.xml", check=False)
        if "<hierarchy" in xml_txt:
            return ET.fromstring(xml_txt[xml_txt.index("<hierarchy") :])
        time.sleep(0.6)
    raise RuntimeError("Failed dumping UI hierarchy with uiautomator")


def parse_bounds(bounds_str):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", bounds_str or "")
    if not m:
        return None
    x1, y1, x2, y2 = (int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4)))
    return (x1, y1, x2, y2)


def find_node(root, text=None, desc=None):
    for node in root.iter("node"):
        if text is not None and node.attrib.get("text") == text:
            return node
        if desc is not None and node.attrib.get("content-desc") == desc:
            return node
    return None


def tap_node(node):
    assert node is not None, "Target UI node not found"
    x1, y1, x2, y2 = parse_bounds(node.attrib.get("bounds"))
    cx, cy = (x1 + x2) // 2, (y1 + y2) // 2
    adb("shell", "input", "tap", str(cx), str(cy))


def decode_png_rgba(png_bytes):
    assert png_bytes[:8] == b"\x89PNG\r\n\x1a\n", "Invalid PNG header"
    pos = 8
    width = height = bit_depth = color_type = 0
    idat_chunks = []
    while pos < len(png_bytes):
        length = struct.unpack(">I", png_bytes[pos : pos + 4])[0]
        ctype = png_bytes[pos + 4 : pos + 8]
        cdata = png_bytes[pos + 8 : pos + 8 + length]
        pos += 12 + length
        if ctype == b"IHDR":
            width, height, bit_depth, color_type, _, _, _ = struct.unpack(">IIBBBBB", cdata)
        elif ctype == b"IDAT":
            idat_chunks.append(cdata)
        elif ctype == b"IEND":
            break
    assert bit_depth == 8 and color_type in (2, 6), f"Unsupported PNG format depth={bit_depth} type={color_type}"
    bpp = 4 if color_type == 6 else 3
    raw = zlib.decompress(b"".join(idat_chunks))
    stride = width * bpp
    rows = []
    off = 0
    prev = bytearray(stride)
    for _ in range(height):
        ftype = raw[off]
        off += 1
        cur = bytearray(raw[off : off + stride])
        off += stride
        if ftype == 1:  # Sub
            for i in range(bpp, stride):
                cur[i] = (cur[i] + cur[i - bpp]) & 0xFF
        elif ftype == 2:  # Up
            for i in range(stride):
                cur[i] = (cur[i] + prev[i]) & 0xFF
        elif ftype == 3:  # Average
            for i in range(stride):
                left = cur[i - bpp] if i >= bpp else 0
                cur[i] = (cur[i] + ((left + prev[i]) >> 1)) & 0xFF
        elif ftype == 4:  # Paeth
            for i in range(stride):
                a = cur[i - bpp] if i >= bpp else 0
                b = prev[i]
                c = prev[i - bpp] if i >= bpp else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                cur[i] = (cur[i] + pr) & 0xFF
        rows.append((cur, bpp))
        prev = cur
    return width, height, rows


def find_pip_window_bounds():
    win_dump = adb("shell", "dumpsys", "window", "windows")
    blocks = win_dump.split("Window #")
    for blk in blocks:
        if "com.netease.cloudmusic/com.netease.cloudmusic.VeloBrowserActivity" not in blk:
            continue
        if "windowingMode=2" not in blk and "inPictureInPicture" not in blk and "Pinned" not in blk and "pinned" not in blk:
            continue
        for pat in (
            r"Frames:\s*containing=\[\d+,\d+\]\[\d+,\d+\]\s*parent=\[\d+,\d+\]\[\d+,\d+\]\s*display=\[\d+,\d+\]\[\d+,\d+\].*?frame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]",
            r"mFrame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]",
            r"Frames:\s*frame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]",
        ):
            m = re.search(pat, blk, re.DOTALL)
            if m:
                b = tuple(int(m.group(i)) for i in range(1, 5))
                if 100 < (b[2] - b[0]) < 680 and 60 < (b[3] - b[1]) < 900:
                    return b
    act_dump = adb("shell", "dumpsys", "activity", "activities")
    for line in act_dump.splitlines():
        if ("Pinned" in line or "pinned" in line or "windowingMode=2" in line) and "velo" in line.lower():
            m = re.search(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", line)
            if m:
                b = tuple(int(m.group(i)) for i in range(1, 5))
                if 100 < (b[2] - b[0]) < 680 and 60 < (b[3] - b[1]) < 900:
                    return b
    return None


def main():
    os.chdir(ROOT)
    with open("VERSION", encoding="utf-8") as f:
        version = f.read().strip()
    apk = os.path.join(ROOT, "out", f"Velo-{version}-vi.apk")
    assert os.path.isfile(apk), f"Missing APK: {apk}"

    print(f"[E2E 1/5] Installing {apk} onto {SERIAL}...", flush=True)
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP", check=False)
    adb("shell", "wm", "dismiss-keyguard", check=False)
    adb("logcat", "-c", check=False)
    adb("uninstall", "com.netease.cloudmusic", check=False)
    adb("install", "-r", apk)

    print("[E2E 2/5] Launching VeloBrowserActivity & verifying NTP + Top Toolbar...", flush=True)
    adb("shell", "am", "start", "-W", "-n", "com.netease.cloudmusic/.VeloBrowserActivity")
    time.sleep(1.5)
    with open("/tmp/velo_103_ntp.png", "wb") as f:
        f.write(adb("exec-out", "screencap", "-p", binary=True))

    root = dump_ui_xml()
    assert find_node(root, desc="Trang chủ") is not None, "Missing Home button"
    assert find_node(root, text="Tìm kiếm hoặc nhập địa chỉ web") is not None, "Missing Omnibox/Search prompt"
    assert find_node(root, desc="Chuyển tab") is not None, "Missing Tab Switcher button"
    assert find_node(root, text="1") is not None, "Tab counter must show '1'"
    assert find_node(root, desc="Tùy chọn khác") is not None, "Missing 3-dot Overflow Menu button"
    assert find_node(root, text="Velo") is not None, "Missing Velo NTP wordmark"
    print("[E2E 2/5 PASS] Top Toolbar & Native 0ms New Tab Page verified")

    print("[E2E 3/5] Verifying `⋮` Overflow Menu & 2-Column Card-Grid Tab Switcher...", flush=True)
    tap_node(find_node(root, desc="Tùy chọn khác"))
    time.sleep(1.1)
    menu_xml = dump_ui_xml()
    with open("/tmp/velo_103_menu.png", "wb") as f:
        f.write(adb("exec-out", "screencap", "-p", binary=True))
    for expected_label in ("Tab mới", "Tab ẩn danh mới", "Trang web cho máy tính", "Chặn quảng cáo", "DNS bảo mật", "Cài đặt"):
        assert find_node(menu_xml, text=expected_label) is not None, f"Missing menu item: {expected_label}"
    for quick_desc in ("Tiến tới", "Đánh dấu trang", "Thông tin trang"):
        assert find_node(menu_xml, desc=quick_desc) is not None, f"Missing quick action icon: {quick_desc}"

    # Tap "Tab mới" -> tab count becomes "2"
    tap_node(find_node(menu_xml, text="Tab mới"))
    time.sleep(0.8)
    after_new_tab = dump_ui_xml()
    assert find_node(after_new_tab, text="2") is not None, "Tab counter must increment to '2'"

    # Open Tab Switcher
    tap_node(find_node(after_new_tab, desc="Chuyển tab"))
    time.sleep(0.8)
    with open("/tmp/velo_103_tab_switcher.png", "wb") as f:
        f.write(adb("exec-out", "screencap", "-p", binary=True))
    sw_xml = dump_ui_xml()
    assert find_node(sw_xml, text="Thường (2)") is not None, "Tab Switcher must display 'Thường (2)'"
    assert find_node(sw_xml, text="Ẩn danh") is not None, "Tab Switcher must display 'Ẩn danh' toggle"
    tap_node(find_node(sw_xml, desc="Đóng trình chuyển tab"))
    time.sleep(0.5)
    print("[E2E 3/5 PASS] Overflow Menu & 2-Column Card-Grid Tab Switcher verified")

    print("[E2E 4/5] Verifying True Video-Only PiP (Green video inside Red webpage transform-trap)...", flush=True)
    socketserver.TCPServer.allow_reuse_address = True
    httpd = socketserver.TCPServer(("127.0.0.1", 0), QuietHandler)
    port = httpd.server_address[1]
    srv_thread = threading.Thread(target=httpd.serve_forever, daemon=True)
    srv_thread.start()
    try:
        adb("reverse", f"tcp:{port}", f"tcp:{port}")
        adb(
            "shell",
            "am",
            "start",
            "-a",
            "android.intent.action.VIEW",
            "-d",
            f"http://127.0.0.1:{port}/pip_test.html",
            "-n",
            "com.netease.cloudmusic/.VeloBrowserActivity",
        )
        page_xml = None
        for attempt in range(6):
            time.sleep(1.5)
            page_xml = dump_ui_xml()
            if find_node(page_xml, desc="Video trên trang") is not None:
                break
            if attempt == 2:
                pre_png = adb("exec-out", "screencap", "-p", binary=True)
                sw, sh, _ = decode_png_rgba(pre_png)
                adb("shell", "input", "tap", str(sw // 5), str(int(sh * 0.30)))
        assert find_node(page_xml, desc="Video trên trang") is not None, "Omnibox Video Chip did not appear on HTML5 video!"

        # 4A. Press HOME while video plays INLINE (not fullscreen) -> MUST NOT enter PiP!
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        time.sleep(1.6)
        inline_pip_bounds = find_pip_window_bounds()
        assert inline_pip_bounds is None, (
            f"INLINE WEBPAGE ENTERED PIP ON HOME! Expected None when not fullscreen, got {inline_pip_bounds}"
        )
        print("   [4A PASS] Pressing Home on inline non-fullscreen video did NOT enter PiP (0% webpage PiP)")

        # Re-open Velo to the video tab, tap ENTER FULLSCREEN VIDEO, then press HOME -> MUST enter pure video PiP!
        adb("shell", "am", "start", "-n", "com.netease.cloudmusic/.VeloBrowserActivity")
        time.sleep(1.5)
        fs_xml = dump_ui_xml()
        fs_node = find_node(fs_xml, text="ENTER FULLSCREEN VIDEO") or find_node(fs_xml, desc="ENTER_FULLSCREEN_BTN")
        if fs_node is not None:
            tap_node(fs_node)
        else:
            pre_png2 = adb("exec-out", "screencap", "-p", binary=True)
            sw2, sh2, _ = decode_png_rgba(pre_png2)
            adb("shell", "input", "tap", str(sw2 // 2), str(int(sh2 * 0.56)))
        time.sleep(1.8)

        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        time.sleep(4.2)

        png = adb("exec-out", "screencap", "-p", binary=True)
        with open("/tmp/velo_103_pip_verify.png", "wb") as f:
            f.write(png)

        bounds = find_pip_window_bounds()
        w, h, rows = decode_png_rgba(png)
        if bounds is None:
            # Locate green video cluster directly if window dump format differs on API 35/36
            gx1, gy1, gx2, gy2 = w, h, 0, 0
            for y in range(h):
                row_buf, bpp = rows[y]
                for x in range(0, w, 2):
                    r, g, b = row_buf[x * bpp], row_buf[x * bpp + 1], row_buf[x * bpp + 2]
                    if g > 140 and r < 60 and b < 110:
                        gx1, gy1 = min(gx1, x), min(gy1, y)
                        gx2, gy2 = max(gx2, x), max(gy2, y)
            assert gx2 > gx1 + 100 and gy2 > gy1 + 60, "PiP green video window not found on screen!"
            assert (gx2 - gx1) < int(w * 0.85) and (gy2 - gy1) < int(h * 0.55), (
                f"Video was not shrunk into floating OS PiP window: bounds=({gx1},{gy1})-({gx2},{gy2}) screen={w}x{h}"
            )
            bounds = (gx1, gy1, gx2, gy2)

        x1, y1, x2, y2 = bounds
        # Inset 10px to avoid rounded OS PiP window corners/shadow blending with launcher wallpaper
        ix1, iy1 = max(0, x1 + 10), max(0, y1 + 10)
        ix2, iy2 = min(w, x2 - 10), min(h, y2 - 10)
        total_px = 0
        green_or_black_px = 0
        red_webpage_px = 0
        for y in range(iy1, iy2, 2):
            row_buf, bpp = rows[y]
            for x in range(ix1, ix2, 2):
                r, g, b = row_buf[x * bpp], row_buf[x * bpp + 1], row_buf[x * bpp + 2]
                total_px += 1
                if r > 180 and g < 55 and b < 55:
                    red_webpage_px += 1
                elif (g > 120 and r < 80) or (r < 48 and g < 48 and b < 48):
                    green_or_black_px += 1

        assert total_px > 200, f"PiP sample area too small: {bounds}"
        red_ratio = red_webpage_px / total_px
        video_ratio = green_or_black_px / total_px
        print(
            f"   PiP bounds={bounds}, sampled={total_px}px, video/letterbox={video_ratio * 100:.1f}%, red_webpage={red_ratio * 100:.2f}%",
            flush=True,
        )
        assert red_webpage_px == 0, (
            f"WEBPAGE LEAKED INTO PIP! Found {red_webpage_px}/{total_px} bright-red webpage banner pixels in PiP!"
        )
        assert video_ratio > 0.75, (
            f"Expected pure video/letterbox pixels to dominate PiP (>75%), got {video_ratio * 100:.1f}%"
        )
    finally:
        httpd.shutdown()
        httpd.server_close()
        adb("reverse", "--remove", f"tcp:{port}", check=False)

    print("[E2E 5/5] Checking crash logcat buffer...", flush=True)
    crash_log = adb("logcat", "-b", "crash", "-d", check=False)
    assert "com.netease.cloudmusic" not in crash_log, f"Crash detected in logcat:\n{crash_log}"
    print("[E2E 4/5 & 5/5 PASS] Zero crashes & 100% True Video-Only PiP pixel-verified!")
    print("EMULATOR_E2E_UI_AND_VIDEO_ONLY_PIP_PASSED")


if __name__ == "__main__":
    sys.exit(main() or 0)
