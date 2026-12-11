"""Build a locally staged, signed IPTV SDK v1 repository."""
import argparse
import base64
import hashlib
import io
import json
import re
from pathlib import Path
from urllib.parse import urlsplit
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("playlist", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("key", type=Path)
    parser.add_argument("--revision", type=int, default=1)
    parser.add_argument("--version", default="3.0.0")
    parser.add_argument("--min-app", type=int)
    parser.add_argument("--release", action="store_true", help="Stage a release from an explicit playlist and an existing external key")
    parser.add_argument("--package-id", default="iptv001")
    parser.add_argument("--repository-id")
    parser.add_argument("--repository-name")
    parser.add_argument("--media-host", action="append", default=[], help="Exact host verified in a live playlist or redirect")
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    output = args.output.resolve()
    key_path = args.key.resolve()
    if output.parent != root / "reports" or output.exists() or key_path.is_relative_to(root):
        parser.error("Use a new directory directly under reports and a key outside the repository")
    if args.revision < 1 or not re.fullmatch(r"\d{1,4}\.\d{1,4}\.\d{1,4}", args.version):
        parser.error("Invalid revision or version")
    if not re.fullmatch(r"iptv[0-9]{3}", args.package_id):
        parser.error("Invalid IPTV package code")
    repository_id = args.repository_id or "qa-iptv-sdk"
    if not re.fullmatch(r"[a-z][a-z0-9-]{0,63}", repository_id):
        parser.error("Invalid repository ID")
    if args.release and (not key_path.is_file() or not args.min_app or not args.repository_id
                         or not args.repository_name or repository_id.startswith("qa-")):
        parser.error("Release staging requires an existing key and explicit application version and repository identity")
    if args.min_app is not None and args.min_app < 1:
        parser.error("Invalid minimum application version")
    if args.playlist.stat().st_size > 512 * 1024:
        parser.error("Playlist exceeds 512 KiB")
    lines = args.playlist.read_text(encoding="utf-8-sig").splitlines()
    if not lines or not lines[0].startswith("#EXTM3U"):
        parser.error("Expected an extended M3U channel list")

    hosts, channels, skipped, media_count, web_count = set(), [], 0, 0, 0
    metadata = None
    web = False
    for line in map(str.strip, lines[1:]):
        if line.startswith("#EXTINF:"):
            if metadata:
                skipped += 1
            metadata = line
            web = False
        elif metadata and line == "#EXTFM-WEB":
            web = True
        elif metadata and line and not line.startswith("#"):
            try:
                url = urlsplit(line)
                host = url.hostname
                permitted = (url.scheme == "https" and host and "." in host and
                             not host.endswith(".local") and not url.username and not url.password and
                             url.port in (443, None) and not url.fragment and len(line) <= 4096 and
                             (web or re.search(r"\.(m3u8|mpd|mp4|ts)$", url.path, re.I)))
            except ValueError:
                permitted = False
            if permitted:
                if web:
                    channels.extend([metadata, "#EXTFM-WEB", line])
                    web_count += 1
                else:
                    hosts.add(host)
                    channels.extend([metadata, line])
                    media_count += 1
            else:
                skipped += 1
            metadata = None
    if metadata:
        skipped += 1
    if not hosts:
        parser.error("No usable HTTPS media entries")
    for host in args.media_host:
        if not re.fullmatch(r"(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]{1,62}", host):
            parser.error("Use a lowercase DNS hostname for --media-host")
        hosts.add(host)
    if args.release and skipped:
        parser.error(f"Release playlist has {skipped} invalid entries")
    if not args.release:
        for name, url in (
            ("Star TV", "https://www.startv.com.tr/canli-yayin"),
            ("atv", "https://www.atv.com.tr/canli-yayin"),
        ):
            channels.extend([f'#EXTINF:-1 group-title="Resmî yayın sayfaları",{name}', "#EXTFM-WEB", url])
            web_count += 1

    if not key_path.exists():
        key_path.parent.mkdir(parents=True, exist_ok=True)
        key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        with key_path.open("xb") as dest:
            dest.write(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                         serialization.NoEncryption()))
    else:
        key = serialization.load_pem_private_key(key_path.read_bytes(), None)
    public = base64.b64encode(key.public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)).decode()
    production = root.parent / "Android-Eklentiler" / "filmmerkezi-android-repository.json"
    if not args.release and production.is_file() and json.loads(production.read_text(encoding="utf-8-sig"))["publicKey"] == public:
        parser.error("A production publishing key cannot sign QA fixtures")

    package_id, min_app = args.package_id, args.min_app or 54
    contract = dict(schemaVersion=1, platform="android", runtime="iptv-m3u-v1")
    package = dict(id=package_id, name=package_id, type="iptv", version=args.version, minAppVersionCode=min_app)
    folder = f"packages/{package_id}/{args.version}"

    def write(relative, data):
        path = output / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        return dict(path=relative, sha256=hashlib.sha256(data).hexdigest(), size=len(data))

    def sign(relative, obj):
        data = (json.dumps(obj, ensure_ascii=False, indent=2) + "\n").encode()
        signature = key.sign(data, padding.PKCS1v15(), hashes.SHA256())
        write(relative[:-5] + ".sig", base64.b64encode(signature) + b"\n")
        return write(relative, data)

    buf = io.BytesIO()
    playlist = ("#EXTM3U\n" + "\n".join(channels) + "\n").encode()
    if len(playlist) > 512 * 1024 or media_count + web_count > 1500:
        parser.error("Normalized playlist exceeds IPTV application bounds")
    with ZipFile(buf, "w") as archive:
        archive.writestr(ZipInfo("channels.m3u"), playlist, compress_type=ZIP_DEFLATED)
    artifact = write(folder + "/channels.zip", buf.getvalue())
    policy = sign(f"network-policy/{args.revision}/network-policy.json", dict(
        schemaVersion=1, revision=args.revision, rules=[
            dict(id=f"iptv-{i}", host=host, match="exact", uses=["media"])
            for i, host in enumerate(sorted(hosts), 1)
        ]))
    manifest = sign(folder + "/manifest.json", contract | package | dict(
        sdkMin=1, sdkMax=2, minSdk=23, minNetworkPolicyRevision=args.revision, artifact=artifact))
    sign("filmmerkezi-android-repository.json", contract | dict(
        id=repository_id, name=args.repository_name or "Film Merkezi Canlı TV QA", publicKey=public, revision=args.revision,
        networkPolicy=policy | dict(revision=args.revision),
        packages=[package | dict(manifest=manifest["path"], manifestSha256=manifest["sha256"])]))
    print(f"{package_id} {args.version}: {media_count} media, {web_count} web pages, {skipped} skipped, {len(hosts)} media hosts")


if __name__ == "__main__":
    main()
