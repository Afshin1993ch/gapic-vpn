#!/usr/bin/env python3
"""
Gapic VPN Pro Backend Picker (4-Stage Quality Engine)
Stage 1: Parallel collection from curated GitHub + 15 active Telegram V2Ray channels + async TCP probe.
Stage 2: Real Xray 26.x double-request connectivity + steady-state latency test (Google generate_204).
Stage 3: Real download bandwidth test (Mbps) through Xray (512 KB payload via Cloudflare/CacheFly).
Stage 4: Real exit IP geo + cleanliness/residential/ISP verification (ip-api.com) + composite 0-100 quality score.
"""

import argparse
import asyncio
import base64
import hashlib
import ipaddress
import json
import os
import platform
import random
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.parse
import urllib.request
import zipfile
from collections import defaultdict
from pathlib import Path

BACKEND_DIR = Path(__file__).resolve().parent
REPO_ROOT = BACKEND_DIR.parent
SOURCES_FILE = BACKEND_DIR / "sources.json"
OUTPUT_DIR = REPO_ROOT / "output"
BIN_DIR = BACKEND_DIR / "bin"

URI_PATTERN = re.compile(r"(?:vless|trojan|vmess)://[^\s<>\"'`]+", re.IGNORECASE)
UUID_RE = re.compile(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
HEX_SID_RE = re.compile(r"^[0-9a-fA-F]{0,16}$")
VALID_FLOWS = {"", "xtls-rprx-vision", "xtls-rprx-vision-udp443"}
VALID_FPS = {"chrome", "firefox", "safari", "ios", "android", "edge", "360", "qq", "random", "randomized"}

COUNTRY_INFO = {
    "US": ("🇺🇸", "آمریکا", "United States"),
    "DE": ("🇩🇪", "آلمان", "Germany"),
    "NL": ("🇳🇱", "هلند", "Netherlands"),
    "GB": ("🇬🇧", "انگلیس", "United Kingdom"),
    "FI": ("🇫🇮", "فنلاند", "Finland"),
    "FR": ("🇫🇷", "فرانسه", "France"),
    "CA": ("🇨🇦", "کانادا", "Canada"),
    "SE": ("🇸🇪", "سوئد", "Sweden"),
    "CH": ("🇨🇭", "سوئیس", "Switzerland"),
    "TR": ("🇹🇷", "ترکیه", "Turkey"),
    "SG": ("🇸🇬", "سنگاپور", "Singapore"),
    "JP": ("🇯🇵", "ژاپن", "Japan"),
    "KR": ("🇰🇷", "کره جنوبی", "South Korea"),
    "HK": ("🇭🇰", "هنگ‌کنگ", "Hong Kong"),
    "AT": ("🇦🇹", "اتریش", "Austria"),
    "PL": ("🇵🇱", "لهستان", "Poland"),
    "IT": ("🇮🇹", "ایتالیا", "Italy"),
    "ES": ("🇪🇸", "اسپانیا", "Spain"),
    "NO": ("🇳🇴", "نروژ", "Norway"),
    "IE": ("🇮🇪", "ایرلند", "Ireland"),
    "AE": ("🇦🇪", "امارات", "UAE"),
    "UA": ("🇺🇦", "اوکراین", "Ukraine"),
    "RO": ("🇷🇴", "رومانی", "Romania"),
    "CZ": ("🇨🇿", "چک", "Czechia"),
    "BG": ("🇧🇬", "بلغارستان", "Bulgaria"),
    "LV": ("🇱🇻", "لتونی", "Latvia"),
    "LT": ("🇱🇹", "لیتوانی", "Lithuania"),
    "EE": ("🇪🇪", "استونی", "Estonia"),
    "AU": ("🇦🇺", "استرالیا", "Australia"),
    "IN": ("🇮🇳", "هند", "India"),
    "BE": ("🇧🇪", "بلژیک", "Belgium"),
    "DK": ("🇩🇰", "دانمارک", "Denmark"),
    "PT": ("🇵🇹", "پرتغال", "Portugal"),
    "LU": ("🇱🇺", "لوکزامبورگ", "Luxembourg"),
    "MD": ("🇲🇩", "مولداوی", "Moldova"),
    "BR": ("🇧🇷", "برزیل", "Brazil"),
    "KZ": ("🇰🇿", "قزاقستان", "Kazakhstan"),
    "CY": ("🇨🇾", "قبرس", "Cyprus"),
    "SK": ("🇸🇰", "اسلواکی", "Slovakia"),
    "HU": ("🇭🇺", "مجارستان", "Hungary"),
    "GR": ("🇬🇷", "یونان", "Greece"),
    "TW": ("🇹🇼", "تایوان", "Taiwan"),
    "MY": ("🇲🇾", "مالزی", "Malaysia"),
    "SA": ("🇸🇦", "عربستان", "Saudi Arabia"),
}

BLOCKED_EXIT_COUNTRIES = {"IR", "CN", "KP", "TM"}


def country_meta(cc: str) -> tuple[str, str, str]:
    cc = (cc or "XX").upper()
    if cc in COUNTRY_INFO:
        return COUNTRY_INFO[cc]
    if len(cc) == 2 and cc.isalpha():
        fl = chr(0x1F1E6 + ord(cc[0]) - ord("A")) + chr(0x1F1E6 + ord(cc[1]) - ord("A"))
        return (fl, cc, cc)
    return ("🌐", "سایر کشورها", "Other")


def is_valid_reality_pbk(pbk: str) -> bool:
    if not pbk or len(pbk) < 42 or len(pbk) > 45:
        return False
    try:
        s = pbk.replace("-", "+").replace("_", "/")
        s += "=" * ((-len(s)) % 4)
        return len(base64.b64decode(s)) == 32
    except Exception:
        return False


def safe_b64decode(text: str) -> str:
    cleaned = re.sub(r"\s+", "", text.strip())
    if not cleaned:
        return ""
    cleaned = cleaned.replace("-", "+").replace("_", "/")
    cleaned += "=" * ((-len(cleaned)) % 4)
    try:
        return base64.b64decode(cleaned).decode("utf-8", errors="ignore")
    except Exception:
        return ""


def fetch_url(url: str, timeout: int = 10) -> str:
    req = urllib.request.Request(
        url,
        headers={
            "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
            "Accept": "*/*",
        },
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read().decode("utf-8", errors="ignore")


def extract_uris_from_text(raw: str) -> list[str]:
    uris = URI_PATTERN.findall(raw)
    if len(uris) < 3:
        decoded = safe_b64decode(raw)
        if decoded:
            uris.extend(URI_PATTERN.findall(decoded))
    return [u.rstrip(".,;)]}") for u in uris]


def is_private_or_bad_host(host: str) -> bool:
    if not host or len(host) > 253:
        return True
    low = host.lower().strip("[]")
    if low in ("localhost", "0.0.0.0", "::", "::1") or low.endswith(".local"):
        return True
    try:
        ip = ipaddress.ip_address(low)
        return (
            ip.is_private
            or ip.is_loopback
            or ip.is_link_local
            or ip.is_multicast
            or ip.is_reserved
            or ip.is_unspecified
        )
    except ValueError:
        if "." not in low or " " in low:
            return True
        return False


def _detect_hints(remark: str, source_hint: str) -> tuple[bool, bool]:
    us_hint = (
        source_hint == "US"
        or bool(re.search(r"🇺🇸|\bUS\b|\bUSA\b|United.?States|Los.?Angeles|New.?York|Chicago|Dallas|Seattle|Miami", remark, re.I))
    )
    uk_hint = (
        source_hint == "GB"
        or bool(re.search(r"🇬🇧|\bUK\b|\bGB\b|United.?Kingdom|London|England", remark, re.I))
    )
    return us_hint, uk_hint


def parse_config(uri: str, source_hint: str = "") -> dict | None:
    uri = uri.strip()
    if uri.startswith("vless://"):
        return parse_vless(uri, source_hint)
    if uri.startswith("trojan://"):
        return parse_trojan(uri, source_hint)
    if uri.startswith("vmess://"):
        return parse_vmess(uri, source_hint)
    return None


def parse_vless(uri: str, source_hint: str = "") -> dict | None:
    try:
        p = urllib.parse.urlsplit(uri)
        uid = urllib.parse.unquote(p.username or "").strip()
        if not UUID_RE.match(uid):
            return None
        host = (p.hostname or "").strip()
        port = p.port
        if not port or port <= 0 or port > 65535 or is_private_or_bad_host(host):
            return None
        q = {k.lower(): v[0] for k, v in urllib.parse.parse_qs(p.query, keep_blank_values=True).items() if v}
        net = q.get("type", "tcp").lower()
        if net == "raw":
            net = "tcp"
        if net not in ("tcp", "ws", "grpc", "xhttp", "splithttp", "httpupgrade"):
            return None
        sec = q.get("security", "none").lower()
        if sec not in ("reality", "tls", "none"):
            return None
        if sec == "reality":
            pbk = q.get("pbk", "").strip()
            sni = q.get("sni", "").strip()
            sid = q.get("sid", "").strip()
            if not is_valid_reality_pbk(pbk) or not sni or not HEX_SID_RE.match(sid) or (len(sid) % 2 != 0):
                return None
        if sec == "none" and net == "tcp":
            return None

        remark = urllib.parse.unquote(p.fragment or "")
        score = 0
        if sec == "reality":
            score += 45
        elif sec == "tls":
            score += 25
        if net in ("tcp", "xhttp", "grpc"):
            score += 15
        elif net == "ws":
            score += 10
        if port == 443:
            score += 5
        # Reject Russian-whitelist / DCI-throttled SNIs that stall to <0.1 Mbps in Iran
        sni_val = (q.get("sni") or q.get("host") or "").lower().strip()
        if sni_val.endswith(".ru") or ".ru." in sni_val or any(
            bad in sni_val for bad in ("yandex", "vk.com", "mail.ru", "ozon", "sber", "gosuslugi", "fuck.rkn")
        ):
            return None
        if any(d in sni_val for d in ("apple.com", "microsoft.com", "google.com", "cloudflare.com", "samsung.com", "yahoo.com", "mozilla.org", "github.com", "amazon.com")):
            score += 14
        if host.startswith(("104.", "172.64.", "172.65.", "172.66.", "172.67.", "162.159.", "188.114.")):
            score += 16  # Cloudflare anycast IP — very rarely IP-blocked in Iran
        if q.get("flow", "").strip() == "xtls-rprx-vision":
            score += 14  # Proven multi-Mbps throughput directly on Iran DCI ISP!
        us_hint, uk_hint = _detect_hints(remark, source_hint)

        return {
            "proto": "vless",
            "uri": uri,
            "host": host,
            "port": port,
            "uid": uid,
            "net": "xhttp" if net == "splithttp" else net,
            "sec": sec,
            "params": q,
            "remark": remark,
            "score": score,
            "us_hint": us_hint,
            "uk_hint": uk_hint,
            "dedup_key": f"vless|{host.lower()}|{port}|{uid.lower()}|{net}|{sec}|{q.get('path','')}|{q.get('sni','')}",
        }
    except Exception:
        return None


def parse_trojan(uri: str, source_hint: str = "") -> dict | None:
    try:
        p = urllib.parse.urlsplit(uri)
        pw = urllib.parse.unquote(p.username or "").strip()
        if not pw or len(pw) > 128:
            return None
        host = (p.hostname or "").strip()
        port = p.port
        if not port or port <= 0 or port > 65535 or is_private_or_bad_host(host):
            return None
        q = {k.lower(): v[0] for k, v in urllib.parse.parse_qs(p.query, keep_blank_values=True).items() if v}
        net = q.get("type", "tcp").lower()
        if net == "raw":
            net = "tcp"
        if net not in ("tcp", "ws", "grpc"):
            return None
        sec = q.get("security", "tls").lower()
        if sec not in ("tls", "reality"):
            return None
        if sec == "reality":
            pbk = q.get("pbk", "").strip()
            sni = q.get("sni", "").strip()
            sid = q.get("sid", "").strip()
            if not is_valid_reality_pbk(pbk) or not sni or not HEX_SID_RE.match(sid) or (len(sid) % 2 != 0):
                return None
        remark = urllib.parse.unquote(p.fragment or "")
        us_hint, uk_hint = _detect_hints(remark, source_hint)
        t_score = 36 if sec == "tls" else 46
        if host.startswith(("104.", "172.64.", "172.65.", "172.66.", "172.67.", "162.159.", "188.114.")):
            t_score += 18
        return {
            "proto": "trojan",
            "uri": uri,
            "host": host,
            "port": port,
            "password": pw,
            "net": net,
            "sec": sec,
            "params": q,
            "remark": remark,
            "score": t_score,
            "us_hint": us_hint,
            "uk_hint": uk_hint,
            "dedup_key": f"trojan|{host.lower()}|{port}|{pw}|{net}|{sec}|{q.get('sni','')}",
        }
    except Exception:
        return None


def parse_vmess(uri: str, source_hint: str = "") -> dict | None:
    try:
        raw = safe_b64decode(uri[len("vmess://"):])
        if not raw:
            return None
        obj = json.loads(raw)
        host = str(obj.get("add", "")).strip()
        port = int(obj.get("port", 0))
        uid = str(obj.get("id", "")).strip()
        if not port or port <= 0 or port > 65535 or is_private_or_bad_host(host) or not UUID_RE.match(uid):
            return None
        net = str(obj.get("net", "tcp")).lower()
        tls = str(obj.get("tls", "")).lower()
        if net not in ("tcp", "ws", "grpc"):
            return None
        if tls != "tls":
            return None
        remark = str(obj.get("ps", ""))
        us_hint, uk_hint = _detect_hints(remark, source_hint)
        v_score = 26
        if host.startswith(("104.", "172.64.", "172.65.", "172.66.", "172.67.", "162.159.", "188.114.")):
            v_score += 18
        return {
            "proto": "vmess",
            "uri": uri,
            "host": host,
            "port": port,
            "uid": uid,
            "aid": int(obj.get("aid", 0) or 0),
            "net": net,
            "sec": "tls",
            "vmess_obj": obj,
            "params": {
                "sni": str(obj.get("sni") or obj.get("host") or host),
                "host": str(obj.get("host") or ""),
                "path": str(obj.get("path") or "/"),
                "fp": str(obj.get("fp") or "chrome"),
            },
            "remark": remark,
            "score": v_score,
            "us_hint": us_hint,
            "uk_hint": uk_hint,
            "dedup_key": f"vmess|{host.lower()}|{port}|{uid.lower()}|{net}|{obj.get('path','')}",
        }
    except Exception:
        return None


def build_xray_outbound(cfg: dict, tag: str = "proxy") -> dict | None:
    try:
        q = cfg["params"]
        net = cfg["net"]
        sec = cfg["sec"]
        host = cfg["host"]
        port = cfg["port"]

        stream: dict = {"network": net, "security": sec}

        if sec == "tls":
            sni = q.get("sni") or q.get("host") or host
            fp = (q.get("fp") or "chrome").lower().strip()
            if fp not in VALID_FPS:
                fp = "chrome"
            alpn_raw = q.get("alpn", "")
            alpn = [a.strip() for a in urllib.parse.unquote(alpn_raw).split(",") if a.strip() in ("h2", "http/1.1", "h3")] if alpn_raw else None
            tls_set: dict = {"serverName": sni, "fingerprint": fp}
            if alpn:
                tls_set["alpn"] = alpn
            stream["tlsSettings"] = tls_set
        elif sec == "reality":
            fp = (q.get("fp") or "chrome").lower().strip()
            if fp not in VALID_FPS:
                fp = "chrome"
            sid = q.get("sid", "").strip()
            if not HEX_SID_RE.match(sid) or len(sid) % 2 != 0:
                return None
            pbk = q.get("pbk", "").strip()
            if not is_valid_reality_pbk(pbk):
                return None
            stream["realitySettings"] = {
                "serverName": q.get("sni", "").strip(),
                "fingerprint": fp,
                "publicKey": pbk,
                "shortId": sid,
                "spiderX": urllib.parse.unquote(q.get("spx", "/")) or "/",
            }

        if net == "ws":
            ws_path = urllib.parse.unquote(q.get("path", "/")) or "/"
            ws_host = q.get("host") or q.get("sni") or host
            stream["wsSettings"] = {"path": ws_path, "host": ws_host}
        elif net == "grpc":
            sn = urllib.parse.unquote(q.get("servicename", ""))
            stream["grpcSettings"] = {"serviceName": sn, "multiMode": q.get("mode", "") == "multi"}
        elif net == "xhttp":
            xp = urllib.parse.unquote(q.get("path", "/")) or "/"
            xh = q.get("host", "")
            xm = q.get("mode", "auto") or "auto"
            if xm not in ("auto", "packet-up", "stream-up", "stream-one"):
                xm = "auto"
            stream["xhttpSettings"] = {"path": xp, "host": xh, "mode": xm}
        elif net == "httpupgrade":
            hp = urllib.parse.unquote(q.get("path", "/")) or "/"
            hh = q.get("host") or q.get("sni") or host
            stream["httpupgradeSettings"] = {"path": hp, "host": hh}

        if cfg["proto"] == "vless":
            enc = (q.get("encryption", "none") or "none").strip()
            if enc != "none":
                return None
            settings_obj: dict = {
                "address": host,
                "port": port,
                "id": cfg["uid"],
                "encryption": "none",
            }
            flow = q.get("flow", "").strip()
            if flow in VALID_FLOWS and flow and net == "tcp" and sec in ("reality", "tls"):
                settings_obj["flow"] = flow
            elif flow and flow not in VALID_FLOWS:
                return None
            return {
                "tag": tag,
                "protocol": "vless",
                "settings": settings_obj,
                "streamSettings": stream,
            }

        if cfg["proto"] == "trojan":
            return {
                "tag": tag,
                "protocol": "trojan",
                "settings": {"address": host, "port": port, "password": cfg["password"]},
                "streamSettings": stream,
            }

        if cfg["proto"] == "vmess":
            return {
                "tag": tag,
                "protocol": "vmess",
                "settings": {"address": host, "port": port, "id": cfg["uid"], "security": "auto"},
                "streamSettings": stream,
            }
    except Exception:
        return None
    return None


def rewrite_remark(cfg: dict, new_remark: str) -> str:
    uri = cfg["uri"]
    if cfg["proto"] in ("vless", "trojan"):
        base = uri.split("#", 1)[0]
        return f"{base}#{urllib.parse.quote(new_remark)}"
    if cfg["proto"] == "vmess":
        obj = dict(cfg["vmess_obj"])
        obj["ps"] = new_remark
        encoded = base64.b64encode(json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode("utf-8")).decode("ascii")
        return f"vmess://{encoded}"
    return uri


async def tcp_probe(cfg: dict, sem: asyncio.Semaphore, timeout: float) -> tuple[dict, float | None]:
    async with sem:
        t0 = time.perf_counter()
        try:
            _, writer = await asyncio.wait_for(
                asyncio.open_connection(cfg["host"], cfg["port"]),
                timeout=timeout,
            )
            ms = (time.perf_counter() - t0) * 1000.0
            writer.close()
            try:
                await writer.wait_closed()
            except Exception:
                pass
            return cfg, round(ms, 1)
        except Exception:
            return cfg, None


def find_free_ports(count: int) -> list[int]:
    ports = []
    socks = []
    try:
        for _ in range(count):
            s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            s.bind(("127.0.0.1", 0))
            ports.append(s.getsockname()[1])
            socks.append(s)
    finally:
        for s in socks:
            s.close()
    return ports


async def http_proxy_get(
    local_port: int,
    target_url: str,
    timeout: float,
    max_bytes: int = 16384,
) -> tuple[int | None, float | None, bytes]:
    parsed = urllib.parse.urlsplit(target_url)
    host = parsed.hostname or ""
    t0 = time.perf_counter()
    try:
        reader, writer = await asyncio.wait_for(
            asyncio.open_connection("127.0.0.1", local_port),
            timeout=timeout,
        )
        req = (
            f"GET {target_url} HTTP/1.1\r\n"
            f"Host: {host}\r\n"
            f"User-Agent: Mozilla/5.0\r\n"
            f"Connection: close\r\n\r\n"
        ).encode("ascii")
        writer.write(req)
        await writer.drain()

        chunks = []
        total_len = 0
        header_done = False
        body_bytes = 0
        body_start_t = None
        deadline = time.perf_counter() + timeout

        while total_len < max_bytes:
            rem = deadline - time.perf_counter()
            if rem <= 0:
                break
            try:
                part = await asyncio.wait_for(reader.read(32768), timeout=rem)
            except asyncio.TimeoutError:
                break
            if not part:
                break
            chunks.append(part)
            total_len += len(part)
            if not header_done:
                joined = b"".join(chunks)
                sep = joined.find(b"\r\n\r\n")
                if sep != -1:
                    header_done = True
                    body_start_t = time.perf_counter()
                    body_bytes = len(joined) - (sep + 4)
                    if target_url.endswith("generate_204"):
                        break
            else:
                body_bytes += len(part)

        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        writer.close()
        try:
            await writer.wait_closed()
        except Exception:
            pass
        raw = b"".join(chunks)
        if not raw:
            return None, None, b""
        sep = raw.find(b"\r\n\r\n")
        head = raw[:sep] if sep != -1 else raw
        body = raw[sep + 4 :] if sep != -1 else b""
        first_line = head.split(b"\r\n", 1)[0].decode("ascii", errors="ignore")
        parts = first_line.split(" ")
        status = int(parts[1]) if len(parts) >= 2 and parts[1].isdigit() else None
        return status, round(elapsed_ms, 1), body
    except Exception:
        return None, None, b""


async def measure_bandwidth_mbps(
    local_port: int,
    payload_bytes: int,
    timeout: float,
) -> float:
    """Measures real download throughput (Mbps) through the Xray local HTTP proxy."""
    test_urls = [
        f"http://speed.cloudflare.com/__down?bytes={payload_bytes}",
        "http://cachefly.cachefly.net/1mb.test",
        "http://dl.google.com/dl/android/studio/ide-zips/2024.1.1.11/android-studio-2024.1.1.11-linux.tar.gz",
    ]
    range_end = max(payload_bytes - 1, 65535)
    for url in test_urls:
        parsed = urllib.parse.urlsplit(url)
        host = parsed.hostname or ""
        try:
            reader, writer = await asyncio.wait_for(
                asyncio.open_connection("127.0.0.1", local_port),
                timeout=min(timeout, 3.5),
            )
            req = (
                f"GET {url} HTTP/1.1\r\n"
                f"Host: {host}\r\n"
                f"Range: bytes=0-{range_end}\r\n"
                f"User-Agent: Mozilla/5.0\r\n"
                f"Connection: close\r\n\r\n"
            ).encode("ascii")
            writer.write(req)
            await writer.drain()

            buf = bytearray()
            header_done = False
            body_len = 0
            t_body_start = None
            deadline = time.perf_counter() + timeout

            while body_len < payload_bytes:
                rem = deadline - time.perf_counter()
                if rem <= 0:
                    break
                try:
                    part = await asyncio.wait_for(reader.read(65536), timeout=rem)
                except asyncio.TimeoutError:
                    break
                if not part:
                    break
                if not header_done:
                    buf.extend(part)
                    sep = buf.find(b"\r\n\r\n")
                    if sep != -1:
                        first_line = bytes(buf[:sep]).split(b"\r\n", 1)[0].decode("ascii", errors="ignore")
                        sp = first_line.split(" ")
                        st = int(sp[1]) if len(sp) >= 2 and sp[1].isdigit() else 0
                        if st not in (200, 206):
                            break
                        header_done = True
                        t_body_start = time.perf_counter()
                        body_len = len(buf) - (sep + 4)
                else:
                    body_len += len(part)

            t_end = time.perf_counter()
            writer.close()
            try:
                await writer.wait_closed()
            except Exception:
                pass

            if header_done and t_body_start is not None and body_len >= 32768:
                dt = max(t_end - t_body_start, 0.025)
                mbps = (body_len * 8.0) / (dt * 1_000_000.0)
                return round(min(mbps, 500.0), 1)
        except Exception:
            continue
    return 0.0


def compute_quality_score(
    speed_mbps: float,
    latency_ms: float,
    proto: str,
    net: str,
    sec: str,
    is_proxy: bool,
    is_hosting: bool,
) -> int:
    # 1. Real download throughput (0 - 45 pts)
    speed_pts = min(45.0, max(0.0, speed_mbps * 1.8))

    # 2. Steady-state latency (0 - 25 pts)
    if latency_ms <= 80:
        lat_pts = 25.0
    elif latency_ms >= 1800:
        lat_pts = 2.0
    else:
        lat_pts = max(2.0, 25.0 - ((latency_ms - 80.0) / 1720.0) * 23.0)

    # 3. Anti-censorship protocol suitability for Iran (0 - 20 pts)
    if proto == "vless" and sec == "reality":
        proto_pts = 20.0
    elif proto == "vless" and net in ("xhttp", "grpc") and sec == "tls":
        proto_pts = 16.0
    elif proto == "trojan" and sec == "tls":
        proto_pts = 14.0
    elif proto == "vless" and sec == "tls":
        proto_pts = 12.0
    else:
        proto_pts = 7.0

    # 4. Exit IP cleanliness (0 - 10 pts)
    if not is_proxy and not is_hosting:
        ip_pts = 10.0  # clean residential/ISP IP!
    elif not is_proxy:
        ip_pts = 7.5   # clean datacenter VPS IP
    else:
        ip_pts = 2.0   # flagged proxy IP

    return int(round(min(100.0, max(1.0, speed_pts + lat_pts + proto_pts + ip_pts))))


def find_xray_binary(explicit_path: str | None = None) -> Path | None:
    if explicit_path and Path(explicit_path).is_file():
        return Path(explicit_path)

    exe_name = "xray.exe" if platform.system() == "Windows" else "xray"
    for candidate in (
        BIN_DIR / exe_name,
        REPO_ROOT.parent / "free-vpn-picker" / "bin" / exe_name,
    ):
        if candidate.is_file():
            return candidate

    in_path = shutil.which(exe_name) or shutil.which("xray")
    if in_path:
        return Path(in_path)
    return None


def download_xray_binary() -> Path | None:
    BIN_DIR.mkdir(parents=True, exist_ok=True)
    is_win = platform.system() == "Windows"
    asset_name = "Xray-windows-64.zip" if is_win else "Xray-linux-64.zip"
    exe_name = "xray.exe" if is_win else "xray"
    dest = BIN_DIR / exe_name
    url = f"https://github.com/XTLS/Xray-core/releases/latest/download/{asset_name}"
    print(f"[*] Downloading official Xray-core ({asset_name})...")
    try:
        with tempfile.TemporaryDirectory() as td:
            zpath = Path(td) / asset_name
            req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
            with urllib.request.urlopen(req, timeout=45) as resp, open(zpath, "wb") as f:
                shutil.copyfileobj(resp, f)
            with zipfile.ZipFile(zpath, "r") as zf:
                zf.extract(exe_name, BIN_DIR)
        if not is_win:
            os.chmod(dest, 0o755)
        print(f"[+] Xray ready at {dest}")
        return dest
    except Exception as e:
        print(f"[!] Could not download Xray: {e}")
        return None


def _build_batch_xray_config(items: list[tuple[dict, dict]], ports: list[int]) -> dict:
    inbounds = []
    outbounds = []
    rules = []
    for i, ((_, ob), port) in enumerate(zip(items, ports)):
        in_tag = f"in_{i}"
        out_tag = f"out_{i}"
        ob_copy = dict(ob)
        ob_copy["tag"] = out_tag
        inbounds.append(
            {
                "tag": in_tag,
                "listen": "127.0.0.1",
                "port": port,
                "protocol": "http",
                "settings": {"timeout": 12},
            }
        )
        outbounds.append(ob_copy)
        rules.append({"type": "field", "inboundTag": [in_tag], "outboundTag": out_tag})
    outbounds.append({"tag": "direct", "protocol": "freedom"})
    return {
        "log": {"loglevel": "error"},
        "inbounds": inbounds,
        "outbounds": outbounds,
        "routing": {"rules": rules},
    }


def _filter_valid_xray_items(xray_bin: Path, items: list[tuple[dict, dict]], tmp_dir: Path) -> list[tuple[dict, dict]]:
    if not items:
        return []
    dummy_ports = list(range(30000, 30000 + len(items)))
    cfg_path = tmp_dir / "validate.json"
    cfg_path.write_text(json.dumps(_build_batch_xray_config(items, dummy_ports)), encoding="utf-8")
    res = subprocess.run(
        [str(xray_bin), "run", "-test", "-c", str(cfg_path)],
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        timeout=15,
    )
    if res.returncode == 0:
        return items
    if len(items) == 1:
        return []
    mid = len(items) // 2
    return _filter_valid_xray_items(xray_bin, items[:mid], tmp_dir) + _filter_valid_xray_items(xray_bin, items[mid:], tmp_dir)


async def run_xray_batch_test(
    xray_bin: Path,
    candidates: list[dict],
    timeout: float,
    speedtest_bytes: int,
    speedtest_timeout: float,
    min_speed_mbps: float,
) -> list[dict]:
    valid_items = []
    for cfg in candidates:
        ob = build_xray_outbound(cfg, "proxy")
        if ob:
            valid_items.append((cfg, ob))
    if not valid_items:
        return []

    working: list[dict] = []
    with tempfile.TemporaryDirectory() as td:
        td_path = Path(td)
        valid_items = await asyncio.to_thread(_filter_valid_xray_items, xray_bin, valid_items, td_path)
        if not valid_items:
            return []

        ports = find_free_ports(len(valid_items))
        xray_cfg = _build_batch_xray_config(valid_items, ports)
        cfg_path = td_path / "test_config.json"
        cfg_path.write_text(json.dumps(xray_cfg), encoding="utf-8")

        proc = subprocess.Popen(
            [str(xray_bin), "run", "-c", str(cfg_path)],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
        )
        try:
            await asyncio.sleep(1.2)
            if proc.poll() is not None:
                err_txt = (proc.stdout.read() or b"").decode("utf-8", errors="ignore")[:300]
                print(f"[!] Xray batch exited early: {err_txt}")
                return []

            conn_sem = asyncio.Semaphore(50)
            bw_sem = asyncio.Semaphore(14)

            async def test_one(cfg: dict, ob: dict, port: int):
                # Stage 2: Double-request connectivity + steady-state RTT
                async with conn_sem:
                    st1, ms1, _ = await http_proxy_get(port, "http://www.gstatic.com/generate_204", timeout)
                    if st1 not in (200, 204) or ms1 is None:
                        return None
                    st2, ms2, _ = await http_proxy_get(port, "http://www.gstatic.com/generate_204", min(timeout, 3.5))
                    if st2 not in (200, 204) or ms2 is None:
                        return None
                    steady_ms = round(min(ms1, ms2), 1)

                # Stage 3: Real download bandwidth test (Mbps)
                async with bw_sem:
                    speed_mbps = await measure_bandwidth_mbps(port, speedtest_bytes, speedtest_timeout)
                if speed_mbps < min_speed_mbps:
                    return None

                # Stage 4: Exit IP Geo + Cleanliness + ISP check
                cc = ""
                exit_ip = ""
                city = ""
                isp = ""
                is_proxy = False
                is_hosting = True

                async with conn_sem:
                    st_geo, _, body_geo = await http_proxy_get(
                        port,
                        "http://ip-api.com/json/?fields=status,countryCode,city,isp,org,proxy,hosting,query",
                        min(timeout, 4.0),
                    )
                    if st_geo == 200 and body_geo:
                        try:
                            txt = body_geo.decode("utf-8", errors="ignore")
                            j0, j1 = txt.find("{"), txt.rfind("}")
                            if j0 != -1 and j1 != -1:
                                j = json.loads(txt[j0 : j1 + 1])
                                if j.get("status") == "success":
                                    cc = str(j.get("countryCode", "")).strip().upper()
                                    exit_ip = str(j.get("query", "")).strip()
                                    city = str(j.get("city", "")).strip()
                                    isp = str(j.get("isp") or j.get("org") or "").strip()
                                    is_proxy = bool(j.get("proxy", False))
                                    is_hosting = bool(j.get("hosting", True))
                        except Exception:
                            pass

                    if not cc:
                        st_alt, _, body_alt = await http_proxy_get(port, "http://ipwho.is/", 3.5)
                        if st_alt == 200 and body_alt:
                            try:
                                txt = body_alt.decode("utf-8", errors="ignore")
                                j0, j1 = txt.find("{"), txt.rfind("}")
                                if j0 != -1 and j1 != -1:
                                    j = json.loads(txt[j0 : j1 + 1])
                                    cc = str(j.get("country_code", "")).strip().upper()
                                    exit_ip = exit_ip or str(j.get("ip", "")).strip()
                                    city = city or str(j.get("city", "")).strip()
                                    conn_obj = j.get("connection") or {}
                                    isp = isp or str(conn_obj.get("isp") or conn_obj.get("org") or "").strip()
                            except Exception:
                                pass

                if cc in BLOCKED_EXIT_COUNTRIES:
                    return None

                quality = compute_quality_score(
                    speed_mbps=speed_mbps,
                    latency_ms=steady_ms,
                    proto=cfg["proto"],
                    net=cfg["net"],
                    sec=cfg["sec"],
                    is_proxy=is_proxy,
                    is_hosting=is_hosting,
                )

                item = dict(cfg)
                item["real_ms"] = steady_ms
                item["speed_mbps"] = speed_mbps
                item["quality_score"] = quality
                item["exit_cc"] = cc or "XX"
                item["exit_ip"] = exit_ip
                item["city"] = city
                item["isp"] = isp[:40]
                item["clean_ip"] = not is_proxy
                item["is_residential"] = (not is_proxy) and (not is_hosting)
                item["xray_outbound"] = ob
                return item

            tasks = [test_one(cfg, ob, port) for (cfg, ob), port in zip(valid_items, ports)]
            results = await asyncio.gather(*tasks)
            working = [r for r in results if r is not None]
        finally:
            proc.terminate()
            try:
                proc.wait(timeout=3)
            except Exception:
                proc.kill()

    working.sort(key=lambda x: (-x["quality_score"], -x["speed_mbps"], x["real_ms"]))
    return working


async def main_async(args):
    cfg_data = json.loads(SOURCES_FILE.read_text(encoding="utf-8"))
    settings = cfg_data.get("settings", {})
    max_tcp = args.max_tcp or int(settings.get("max_tcp_candidates", 1100))
    max_xray = args.max_xray or int(settings.get("max_xray_candidates", 540))
    top_count = args.top or int(settings.get("top_count", 60))
    top_us_count = args.top_us or int(settings.get("top_us_count", 18))
    max_per_country = int(settings.get("max_per_country", 12))
    tcp_timeout = float(settings.get("tcp_timeout_sec", 2.0))
    xray_timeout = float(settings.get("xray_timeout_sec", 5.0))
    speedtest_bytes = int(settings.get("speedtest_bytes", 524288))
    speedtest_timeout = float(settings.get("speedtest_timeout_sec", 6.5))
    min_speed_mbps = float(settings.get("min_speed_mbps", 0.4))

    print("[1/4] Fetching configs in parallel from curated GitHub & 15 Telegram channels...")

    async def fetch_gh(url: str) -> list[tuple[str, int, str]]:
        try:
            body = await asyncio.to_thread(fetch_url, url, 10)
            found = extract_uris_from_text(body)
            bonus = 30 if any(k in url for k in ("igareck", "zieng2", "miladtahanian")) else 0
            hint = ""
            if "United_States" in url:
                hint = "US"
                bonus += 15
            elif "United_Kingdom" in url:
                hint = "GB"
                bonus += 12
            short = "/".join(url.split("/")[-2:])
            print(f"      + {len(found):4d} <- GH:{short}")
            return [(u, bonus, hint) for u in found]
        except Exception as e:
            print(f"      - Failed GH {url.split('/')[-1]}: {e}")
            return []

    async def fetch_tg(ch: str) -> list[tuple[str, int, str]]:
        ch_clean = ch.lstrip("@").strip()
        if not ch_clean:
            return []
        try:
            html = await asyncio.to_thread(fetch_url, f"https://t.me/s/{ch_clean}", 9)
            html = html.replace("&amp;", "&").replace("<br/>", "\n").replace("<br>", "\n")
            found = extract_uris_from_text(html)
            # Take newest posts (bottom of t.me/s/ page) first with strong Iran-freshness boost!
            newest = list(reversed(found[-50:]))
            print(f"      + {len(newest):4d} <- TG:@{ch_clean}")
            return [(u, 72 - min(idx // 3, 18), "") for idx, u in enumerate(newest)]
        except Exception:
            return []

    fetch_tasks = [fetch_gh(u) for u in cfg_data.get("github_sources", [])] + [
        fetch_tg(ch) for ch in cfg_data.get("telegram_channels", [])
    ]
    fetched_lists = await asyncio.gather(*fetch_tasks)
    raw_entries: list[tuple[str, int, str]] = []
    for lst in fetched_lists:
        raw_entries.extend(lst)

    print(f"[2/4] Parsing & deduplicating {len(raw_entries)} raw URIs...")
    seen = set()
    parsed: list[dict] = []
    for u, bonus, hint in raw_entries:
        item = parse_config(u, hint)
        if not item:
            continue
        if item["dedup_key"] in seen:
            continue
        seen.add(item["dedup_key"])
        item["score"] += bonus
        parsed.append(item)

    if not parsed:
        print("[!] No valid configs collected.")
        sys.exit(1)

    us_pool = [c for c in parsed if c["us_hint"]]
    uk_pool = [c for c in parsed if c["uk_hint"] and not c["us_hint"]]
    other_pool = [c for c in parsed if not c["us_hint"] and not c["uk_hint"]]
    random.shuffle(us_pool)
    random.shuffle(uk_pool)
    random.shuffle(other_pool)
    us_pool.sort(key=lambda x: x["score"], reverse=True)
    uk_pool.sort(key=lambda x: x["score"], reverse=True)
    other_pool.sort(key=lambda x: x["score"], reverse=True)

    us_quota = min(len(us_pool), int(max_tcp * 0.34))
    uk_quota = min(len(uk_pool), int(max_tcp * 0.14))
    rem_quota = max_tcp - us_quota - uk_quota
    tcp_candidates = us_pool[:us_quota] + uk_pool[:uk_quota] + other_pool[:rem_quota]
    print(f"      Unique valid: {len(parsed)} | Stage-1 TCP probing {len(tcp_candidates)} candidates...")

    sem = asyncio.Semaphore(180)
    tcp_results = await asyncio.gather(*(tcp_probe(c, sem, tcp_timeout) for c in tcp_candidates))
    tcp_alive = []
    for c, ms in tcp_results:
        if ms is not None:
            c2 = dict(c)
            c2["tcp_ms"] = ms
            tcp_alive.append(c2)

    tcp_alive.sort(key=lambda x: (-x["score"], x["tcp_ms"]))
    print(f"      TCP reachable: {len(tcp_alive)}/{len(tcp_candidates)}")

    xray_bin = find_xray_binary(args.xray)
    if not xray_bin and args.download_xray:
        xray_bin = download_xray_binary()
    if not xray_bin:
        print("[!] Xray binary not found! Use --download-xray.")
        sys.exit(1)

    alive_us = [c for c in tcp_alive if c["us_hint"]]
    alive_uk = [c for c in tcp_alive if c["uk_hint"] and not c["us_hint"]]
    alive_other = [c for c in tcp_alive if not c["us_hint"] and not c["uk_hint"]]
    q_us = min(len(alive_us), int(max_xray * 0.36))
    q_uk = min(len(alive_uk), int(max_xray * 0.14))
    q_other = max_xray - q_us - q_uk
    batch = alive_us[:q_us] + alive_uk[:q_uk] + alive_other[:q_other]

    seen_hp = set()
    diverse_batch = []
    for c in batch:
        hp = (c["host"], c["port"])
        if hp not in seen_hp:
            seen_hp.add(hp)
            diverse_batch.append(c)

    print(
        f"[3/4] Running REAL 4-stage Xray test (2x 204 + 512KB bandwidth + IP cleanliness) "
        f"on {len(diverse_batch)} servers..."
    )
    final_working: list[dict] = []
    for idx in range(0, len(diverse_batch), 60):
        chunk = diverse_batch[idx : idx + 60]
        res = await run_xray_batch_test(
            xray_bin=xray_bin,
            candidates=chunk,
            timeout=xray_timeout,
            speedtest_bytes=speedtest_bytes,
            speedtest_timeout=speedtest_timeout,
            min_speed_mbps=min_speed_mbps,
        )
        final_working.extend(res)
        us_now = sum(1 for x in final_working if x.get("exit_cc") == "US")
        top_spd = max((x["speed_mbps"] for x in final_working), default=0.0)
        print(
            f"      Batch {idx // 60 + 1}: {len(res)}/{len(chunk)} high-speed passed "
            f"(total={len(final_working)}, US={us_now}, max_speed={top_spd} Mbps)"
        )
        if len(final_working) >= top_count + 20 and us_now >= 12:
            break

    # Sort all winners by composite quality score -> speed -> ping
    final_working.sort(key=lambda x: (-x["quality_score"], -x["speed_mbps"], x["real_ms"]))

    # Deduplicate by exit IP
    dedup_winners = []
    seen_exit = set()
    for w in final_working:
        if w["real_ms"] > 3500:
            continue
        k = w["exit_ip"] if w.get("exit_ip") else f"{w['host']}:{w['port']}"
        if k in seen_exit:
            continue
        seen_exit.add(k)
        dedup_winners.append(w)

    known_cc = [w for w in dedup_winners if w.get("exit_cc", "XX") != "XX"]
    if len(known_cc) >= 12:
        dedup_winners = known_cc

    # Country-balanced elite selection
    per_cc_count: dict[str, int] = defaultdict(int)
    balanced: list[dict] = []
    for w in dedup_winners:
        cc = w.get("exit_cc", "XX")
        cap = top_us_count if cc == "US" else max_per_country
        if per_cc_count[cc] >= cap:
            continue
        per_cc_count[cc] += 1
        balanced.append(w)
        if len(balanced) >= top_count:
            break

    if len(balanced) < top_count:
        bal_keys = {w.get("exit_ip") or f"{w['host']}:{w['port']}" for w in balanced}
        for w in dedup_winners:
            k = w.get("exit_ip") or f"{w['host']}:{w['port']}"
            if k not in bal_keys:
                balanced.append(w)
                bal_keys.add(k)
                if len(balanced) >= top_count:
                    break

    top_all = balanced
    top_us = [w for w in dedup_winners if w.get("exit_cc") == "US"][:top_us_count]

    OUTPUT_DIR.mkdir(parents=True, exist_ok=True)
    if not top_all:
        print("[!] Warning: 0 passing servers in this run — preserving previous output.")
        sys.exit(0)

    def format_links(items: list[dict]) -> list[str]:
        out = []
        for idx, item in enumerate(items, 1):
            cc = item.get("exit_cc", "XX")
            fl, _, _ = country_meta(cc)
            ms = int(round(item["real_ms"]))
            spd = item.get("speed_mbps", 0.0)
            qsc = item.get("quality_score", 0)
            tag = f"{fl} {cc} | {spd}Mbps | {ms}ms | Q{qsc} #{idx}"
            out.append(rewrite_remark(item, tag))
        return out

    all_links = format_links(top_all)
    us_links = format_links(top_us)

    (OUTPUT_DIR / "best_all.txt").write_text("\n".join(all_links) + "\n", encoding="utf-8")
    (OUTPUT_DIR / "sub_all.txt").write_text(
        base64.b64encode("\n".join(all_links).encode("utf-8")).decode("ascii"),
        encoding="utf-8",
    )
    (OUTPUT_DIR / "best_us.txt").write_text("\n".join(us_links) + ("\n" if us_links else ""), encoding="utf-8")
    (OUTPUT_DIR / "sub_us.txt").write_text(
        base64.b64encode("\n".join(us_links).encode("utf-8")).decode("ascii"),
        encoding="utf-8",
    )

    now_epoch = int(time.time())
    now_utc = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(now_epoch))

    per_cc_idx: dict[str, int] = defaultdict(int)
    country_groups: dict[str, list[dict]] = defaultdict(list)
    app_servers: list[dict] = []

    for w in top_all:
        cc = w.get("exit_cc", "XX")
        fl, name_fa, name_en = country_meta(cc)
        per_cc_idx[cc] += 1
        ms = int(round(w["real_ms"]))
        short_hash = hashlib.sha1(w["dedup_key"].encode("utf-8")).hexdigest()[:8]
        srv_id = f"{cc.lower()}-{short_hash}"
        clean_uri = rewrite_remark(w, f"{fl} {name_fa} #{per_cc_idx[cc]}")
        proto_label = (
            f"{w['proto'].upper()} · {w['sec'].upper()}"
            if w["sec"] != "none"
            else f"{w['proto'].upper()} · {w['net'].upper()}"
        )
        entry = {
            "id": srv_id,
            "name": f"{name_fa} #{per_cc_idx[cc]}",
            "country_code": cc,
            "country_name_fa": name_fa,
            "country_name_en": name_en,
            "flag": fl,
            "delay_ms": ms,
            "speed_mbps": w.get("speed_mbps", 0.0),
            "quality_score": w.get("quality_score", 0),
            "clean_ip": bool(w.get("clean_ip", True)),
            "is_residential": bool(w.get("is_residential", False)),
            "city": w.get("city", ""),
            "isp": w.get("isp", ""),
            "protocol": w["proto"],
            "network": w["net"],
            "security": w["sec"],
            "proto_label": proto_label,
            "host": w["host"],
            "port": w["port"],
            "exit_ip": w.get("exit_ip", ""),
            "uri": clean_uri,
            "xray_outbound": w["xray_outbound"],
        }
        app_servers.append(entry)
        country_groups[cc].append(entry)

    countries_summary = []
    for cc, srv_list in country_groups.items():
        fl, name_fa, name_en = country_meta(cc)
        best_ms = min(s["delay_ms"] for s in srv_list)
        best_speed = max(s["speed_mbps"] for s in srv_list)
        best_quality = max(s["quality_score"] for s in srv_list)
        countries_summary.append(
            {
                "code": cc,
                "name_fa": name_fa,
                "name_en": name_en,
                "flag": fl,
                "count": len(srv_list),
                "best_delay_ms": best_ms,
                "best_speed_mbps": best_speed,
                "best_quality": best_quality,
            }
        )
    priority_order = {"US": 0, "GB": 1, "DE": 2, "NL": 3, "FI": 4, "FR": 5, "CA": 6}
    countries_summary.sort(key=lambda c: (priority_order.get(c["code"], 99), -c["best_quality"], c["best_delay_ms"]))

    servers_payload = {
        "version": 2,
        "updated_utc": now_utc,
        "updated_epoch": now_epoch,
        "verified_with_xray": True,
        "total_servers": len(app_servers),
        "countries": countries_summary,
        "servers": app_servers,
    }
    (OUTPUT_DIR / "servers.json").write_text(
        json.dumps(servers_payload, ensure_ascii=False, separators=(",", ":")),
        encoding="utf-8",
    )

    report = {
        "updated_utc": now_utc,
        "verified_with_xray": True,
        "total_collected": len(parsed),
        "working_unique_ips": len(dedup_winners),
        "saved_all": len(app_servers),
        "saved_us": len(top_us),
        "countries": countries_summary,
    }
    (OUTPUT_DIR / "report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")

    print("\n[4/4] Done!")
    print(f"      Saved {len(app_servers)} elite speed-verified servers across {len(countries_summary)} countries!")
    for c in countries_summary:
        print(
            f"        {c['code']:3s}  {c['name_en']:16s}  count={c['count']:2d}  "
            f"max={c['best_speed_mbps']:5.1f}Mbps  best={c['best_delay_ms']:4d}ms  Q={c['best_quality']}"
        )


def main():
    parser = argparse.ArgumentParser(description="Gapic VPN Pro 4-Stage Backend Picker")
    parser.add_argument("--top", type=int, default=None)
    parser.add_argument("--top-us", type=int, default=None)
    parser.add_argument("--max-tcp", type=int, default=None)
    parser.add_argument("--max-xray", type=int, default=None)
    parser.add_argument("--xray", type=str, default=None)
    parser.add_argument("--download-xray", action="store_true")
    args = parser.parse_args()
    asyncio.run(main_async(args))


if __name__ == "__main__":
    main()
