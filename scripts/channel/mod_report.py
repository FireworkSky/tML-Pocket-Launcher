"""Read a reported method from a public Workshop mod, without loading its DLL."""

import hashlib
import io
import json
import re
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import zipfile
import zlib
from pathlib import Path


TOOL = "/opt/tml-channel/inspector/ModInspector"
SOCKET = "/run/tml-mod-inspect.sock"
VERSION = r"[0-9]{1,5}(?:\.[0-9]{1,5}){1,3}"
IDENT = r"[A-Za-z_][A-Za-z0-9_]{0,100}"
FRAME = rf"{IDENT}(?:\.{IDENT}){{2,12}}"
MAX_PACKAGE = 512 * 1024**2


def report(text):
    if not re.search(r"报错|崩溃|闪退|出错|异常|无法加载|加载失败|出现问题|exception|crash|error", text, re.I):
        return None
    item = re.search(r"steamcommunity\.com/(?:sharedfiles|workshop)/filedetails/\?id=([0-9]{1,19})\b|(?:工坊|workshop)\s*(?:ID|编号)\s*[:：#]?\s*([0-9]{1,19})\b", text, re.I)
    name = re.search(rf"(?:模组|\bmod\b)\s*[:：]?\s*(?!version\b)({IDENT})\b", text, re.I | re.ASCII)
    if not name:
        name = re.search(rf"\b({IDENT})\s*(?:这个)?(?:模组|崩溃|闪退|报错)", text, re.ASCII)
    frames = list(dict.fromkeys(re.findall(rf"(?<![\w.])({FRAME})\s*\(", text, re.ASCII)))
    frames = [f for f in frames if not f.startswith(("Terraria.", "System.", "Microsoft.", "MonoMod."))]
    if not (item or name or frames or "模组" in text):
        return None
    target = next((v for v in item.groups() if v), "") if item else ""
    if not target:
        target = name[1] if name else (frames[0].split(".")[0] if frames else "")
    version = re.search(rf"(?:模组版本|mod version)\s*[:：v ]*({VERSION})", text, re.I)
    loader = re.search(rf"(?:tModLoader|\btML)\s*(?:版本)?\s*[:：v ]*({VERSION})", text, re.I)
    return dict(item=target, frames=frames[:4], version=version[1] if version else "", loader=loader[1] if loader else "")


def number(stream):
    return struct.unpack("<i", stream.read(4))[0]


def string(stream):
    length = 0
    for shift in range(0, 35, 7):
        byte = stream.read(1)
        if not byte:
            break
        length |= (byte[0] & 127) << shift
        if byte[0] < 128 and length <= 4096:
            data = stream.read(length)
            if len(data) == length:
                return data.decode("utf-8")
            break
        if byte[0] < 128:
            break
    raise ValueError("invalid TMOD string")


def header(stream):
    if stream.read(4) != b"TMOD":
        raise ValueError("invalid TMOD")
    loader = string(stream)
    digest = stream.read(20)
    stream.read(256)
    length = number(stream)
    start = stream.tell()
    name, version = string(stream), string(stream)
    if not re.fullmatch(IDENT, name) or not all(re.fullmatch(VERSION, v) for v in (loader, version)):
        raise ValueError("invalid TMOD metadata")
    return loader, name, version, digest, start, length


def extract_dll(package, output):
    with package.open("rb") as stream:
        loader, name, version, digest, start, length = header(stream)
        if length != package.stat().st_size - start:
            raise ValueError("invalid payload size")
        count = number(stream)
        if not 0 < count <= 100000:
            raise ValueError("invalid table size")
        member = None
        offset = 0
        for _ in range(count):
            path, size, packed = string(stream), number(stream), number(stream)
            if min(size, packed) < 0 or offset + packed > length:
                raise ValueError("invalid member size")
            if path == name + ".dll":
                if member or max(size, packed) > 48 * 1024**2:
                    raise ValueError("invalid main assembly")
                member = offset, size, packed
            offset += packed
        base = stream.tell()
        if not member or base + offset != start + length:
            raise ValueError("invalid assembly table")
        stream.seek(start)
        sha = hashlib.sha1()
        for block in iter(lambda: stream.read(1024**2), b""):
            sha.update(block)
        if sha.digest() != digest:
            raise ValueError("invalid package digest")
        pos, size, packed = member
        stream.seek(base + pos)
        data = stream.read(packed)
        if packed != size:
            inflater = zlib.decompressobj(-15)
            data = inflater.decompress(data, size+1)
            if not inflater.eof or inflater.unused_data:
                raise ValueError("invalid compressed assembly")
        if len(data) != size or not data.startswith(b"MZ"):
            raise ValueError("invalid assembly")
        output.write_bytes(data)
    return name, version, loader


def version_key(value):
    return tuple(map(int, value.split(".")))


def select_package(download, target, job):
    if not zipfile.is_zipfile(download):
        if download.stat().st_size > MAX_PACKAGE:
            raise ValueError("package too large")
        return download
    with zipfile.ZipFile(download) as archive:
        candidates = []
        items = [z for z in archive.infolist() if z.filename.lower().endswith(".tmod")]
        if len(items) > 100:
            raise ValueError("too many packages")
        for z in items:
            if not 0 < z.file_size <= MAX_PACKAGE:
                continue
            with archive.open(z) as src:
                loader, _, version, *_ = header(io.BytesIO(src.read(16384)))
            if job["version"] and version_key(job["version"]) != version_key(version):
                continue
            if job["loader"] and version_key(loader)[:2] > version_key(job["loader"])[:2]:
                continue
            candidates.append((version_key(loader), version_key(version), z))
        if not candidates:
            return None
        _, _, selected = max(candidates, key=lambda c: c[:2])
        with archive.open(selected) as src, target.open("wb") as out:
            shutil.copyfileobj(src, out)
    return target


def inspect(job):
    if not re.fullmatch(rf"(?:[0-9]{{1,19}}|{IDENT})", job["item"]) or len(job["frames"]) > 4:
        raise ValueError("invalid report")
    if not all(re.fullmatch(FRAME, f) for f in job["frames"]):
        raise ValueError("invalid frames")
    if not all(not v or re.fullmatch(VERSION, v) for v in (job["version"], job["loader"])):
        raise ValueError("invalid version")
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        proc = subprocess.run([TOOL, "download", job["item"], directory], capture_output=True, timeout=190)
        cached = proc.returncode != 0
        if cached:
            cache = Path("/opt/tml-channel/workshop-cache")
            item_id = job["item"]
            if not item_id.isdecimal() and (cache/"names.json").is_file():
                item_id = json.loads((cache/"names.json").read_text()).get(item_id, "")
            if not re.fullmatch("[0-9]{1,19}", item_id):
                return {"status": "unavailable"}
            archive = cache / (item_id + ".zip")
            if not archive.is_file():
                return {"status": "unavailable"}
            item = {"file": str(archive), "id": item_id}
        else:
            item = json.loads(proc.stdout)
        if not item:
            return {"status": "unmatched"}
        package = select_package(Path(item["file"]), root/"selected.tmod", job)
        if not package:
            return {"status": "version"}
        assembly = root/"mod.dll"
        name, version, loader = extract_dll(package, assembly)
        if job["version"] and version_key(job["version"]) != version_key(version):
            return {"status": "version"}
        if job["loader"] and version_key(loader)[:2] > version_key(job["loader"])[:2]:
            return {"status": "version"}
        metadata = dict(id=item["id"], name=name, version=version, loader=loader, cached=cached)
        for frame in job["frames"]:
            proc = subprocess.run([TOOL, "method", str(assembly), frame], capture_output=True, check=True, timeout=30)
            result = json.loads(proc.stdout)
            if result:
                return dict(status="found", **metadata, **result)
        return dict(status="method", **metadata)


def request_inspection(job):
    with socket.socket(socket.AF_UNIX) as sock:
        sock.settimeout(330)
        sock.connect(SOCKET)
        sock.sendall(json.dumps(job).encode()+b"\n")
        with sock.makefile("rb") as io_file:
            return json.loads(io_file.readline(65536))


if __name__ == "__main__":
    try:
        result = inspect(json.loads(sys.stdin.buffer.readline(8192)))
    except (ValueError, OSError, KeyError, TypeError, struct.error, zlib.error, zipfile.BadZipFile, subprocess.SubprocessError):
        result = {"status": "unavailable"}
    print(json.dumps(result), flush=True)
