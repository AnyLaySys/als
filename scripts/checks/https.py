#!/usr/bin/env python3
"""One verified IPv4 HTTPS GET over the OS route. Print timings, never headers or body."""
import argparse
import asyncio
import re
import socket
import ssl
import time


async def probe(host, timeout):
    context = ssl.create_default_context()
    loop = asyncio.get_running_loop()
    started = loop.time()
    stamp = int(time.time() * 1000)
    phase = "dns"
    times = ["-", "-", "-"]

    def elapsed():
        return round((loop.time() - started) * 1000)

    async def request():
        nonlocal phase
        addresses = await loop.getaddrinfo(host, 443, family=socket.AF_INET, type=socket.SOCK_STREAM)
        times[0] = elapsed()
        phase = "tcp"
        sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        sock.setblocking(False)
        try:
            await loop.sock_connect(sock, addresses[0][4])
            times[1] = elapsed()
            phase = "tls"
            reader, writer = await asyncio.open_connection(sock=sock, ssl=context, server_hostname=host)
        except BaseException:
            sock.close()
            raise
        try:
            times[2] = elapsed()
            phase = "http"
            writer.write(f"GET / HTTP/1.1\r\nHost: {host}\r\nConnection: close\r\n\r\n".encode("ascii"))
            await writer.drain()
            line = await reader.readline()
            match = re.match(rb"HTTP/1\.[01] (\d{3})\b", line)
            return match[1].decode() if match else "NoStatus"
        finally:
            writer.close()

    try:
        result = await asyncio.wait_for(request(), timeout)
    except asyncio.TimeoutError:
        result = "timeout"
    except (OSError, ValueError) as error:
        result = type(error).__name__
    print(stamp, phase, result, *times, elapsed())
    return 0 if result.isdigit() and 200 <= int(result) < 400 else 1


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("host", help="DNS name, no scheme or path")
    parser.add_argument("--timeout", type=float, default=5)
    args = parser.parse_args()
    if not re.fullmatch(r"[a-zA-Z0-9.-]{1,253}", args.host) or not 0 < args.timeout <= 120:
        parser.error("Expected an ASCII host name and 0 < timeout <= 120 seconds")
    raise SystemExit(asyncio.run(probe(args.host, args.timeout)))
