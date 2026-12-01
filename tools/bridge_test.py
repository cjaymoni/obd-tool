#!/usr/bin/env python3
"""
Test the OBD Reader Wi-Fi bridge from a laptop (no extra packages needed).

    python3 tools/bridge_test.py 192.168.1.23          # one-off check
    python3 tools/bridge_test.py 192.168.1.23 --live   # stream RPM / speed / coolant

The phone must be connected to the adapter (or demo mode) with the bridge started,
and the laptop must be on the same Wi-Fi or on the phone's hotspot.
"""
import argparse
import socket
import sys
import time

PORT = 35000


class Elm:
    def __init__(self, host, port=PORT, timeout=15):
        self.sock = socket.create_connection((host, port), timeout=timeout)

    def cmd(self, c):
        """Send one command; return the reply lines (prompt and echo removed)."""
        self.sock.sendall((c + "\r").encode("ascii"))
        buf = b""
        while not buf.endswith(b">"):
            chunk = self.sock.recv(1024)
            if not chunk:
                raise ConnectionError("bridge closed the connection")
            buf += chunk
        text = buf[:-1].decode("ascii", "replace")
        lines = [l.strip() for l in text.replace("\n", "\r").split("\r") if l.strip()]
        return [l for l in lines if l.replace(" ", "") != c.replace(" ", "")]

    def close(self):
        self.sock.close()


def data_bytes(lines, prefix):
    """Find the reply line starting with e.g. '41 0C' and return the bytes after it."""
    for l in lines:
        h = l.replace(" ", "")
        if h.startswith(prefix):
            h = h[len(prefix):]
            return [int(h[i:i + 2], 16) for i in range(0, len(h) - 1, 2)]
    return None


def decode_dtcs(lines):
    codes = []
    for l in lines:
        h = l.replace(" ", "")
        if ":" in h:
            h = h.split(":", 1)[1]
        if not h.startswith("43"):
            continue
        b = [int(h[i:i + 2], 16) for i in range(2, len(h) - 1, 2)]
        count, b = (b[0], b[1:]) if len(b) % 2 == 1 else (len(b) // 2, b)
        for i in range(0, min(len(b), count * 2), 2):
            if b[i] == 0 and b[i + 1] == 0:
                continue
            letter = "PCBU"[b[i] >> 6]
            codes.append(f"{letter}{(b[i] >> 4) & 3}{b[i] & 0xF:X}{b[i + 1]:02X}")
    return codes


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("host", help="phone IP address shown on the Bridge tab")
    ap.add_argument("--port", type=int, default=PORT)
    ap.add_argument("--live", action="store_true", help="stream live values until Ctrl+C")
    a = ap.parse_args()

    print(f"Connecting to {a.host}:{a.port} …")
    try:
        elm = Elm(a.host, a.port)
    except OSError as e:
        sys.exit(f"Could not connect: {e}\nIs the bridge started, and is the laptop on the same network?")

    print("Adapter :", " ".join(elm.cmd("ATZ")))
    for c in ("ATE0", "ATL0", "ATS1", "ATH0"):
        elm.cmd(c)
    print("Battery :", " ".join(elm.cmd("ATRV")))
    elm.cmd("ATSP0")
    elm.cmd("0100")  # makes the adapter find the car's protocol (can take ~10 s)
    print("Protocol:", " ".join(elm.cmd("ATDP")))

    rpm = data_bytes(elm.cmd("010C"), "410C")
    spd = data_bytes(elm.cmd("010D"), "410D")
    clt = data_bytes(elm.cmd("0105"), "4105")
    print("RPM     :", (rpm[0] * 256 + rpm[1]) / 4 if rpm else "n/a")
    print("Speed   :", f"{spd[0]} km/h" if spd else "n/a")
    print("Coolant :", f"{clt[0] - 40} °C" if clt else "n/a")
    codes = decode_dtcs(elm.cmd("03"))
    print("Codes   :", ", ".join(codes) if codes else "none")

    if a.live:
        print("\nLive data (Ctrl+C to stop)")
        try:
            while True:
                rpm = data_bytes(elm.cmd("010C"), "410C")
                spd = data_bytes(elm.cmd("010D"), "410D")
                clt = data_bytes(elm.cmd("0105"), "4105")
                r = (rpm[0] * 256 + rpm[1]) / 4 if rpm else 0
                print(f"\r  RPM {r:6.0f}   speed {spd[0] if spd else 0:3d} km/h   "
                      f"coolant {clt[0] - 40 if clt else 0:3d} °C", end="", flush=True)
                time.sleep(0.2)
        except KeyboardInterrupt:
            print()

    elm.close()
    print("Done.")


if __name__ == "__main__":
    main()
