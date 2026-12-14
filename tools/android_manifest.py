"""从已签名的 Next 管理器 APK 生成可部署的 android/ 目录。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import urllib.request

APP = "cc.iccmc.epassnext.manager"
BASE = "https://epmanifest.iccmc.cc/android/"
LINKS = "https://epnext.iccmc.cc/.well-known/assetlinks.json"


def approved_certificate(cert, statements):
    for entry in statements:
        target = entry.get("target", {})
        if ("delegate_permission/common.handle_all_urls" in entry.get("relation", [])
                and target.get("namespace") == "android_app" and target.get("package_name") == APP
                and any(value.replace(":", "").lower() == cert for value in target.get("sha256_cert_fingerprints", []))):
            return True
    return False


def build(apk, tools, statements, changelog):
    verification = subprocess.check_output(
        [tools / "apksigner", "verify", "--print-certs", apk], text=True)
    cert, = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", verification, re.M)
    if not approved_certificate(cert, statements):
        raise ValueError("APK 签名证书与 Next 站点关联文件不一致")
    info = subprocess.check_output([tools / "aapt", "dump", "badging", apk], text=True)
    package = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='(\d+\.\d+\.\d+)'", info, re.M)
    if not package or package[1] != APP or "application-debuggable" in info or "native-code: 'arm64-v8a'" not in info:
        raise ValueError("需要 Next 的 ARM64 非调试版安装包")
    name = f"ePass-Next-{package[3]}.apk"
    with apk.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    return dict(applicationId=APP, available=True, versionCode=int(package[2]), versionName=package[3],
                apkUrl=BASE + name, bytes=apk.stat().st_size, sha256=digest,
                certificateSha256=cert, changelog=changelog)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--changelog", required=True)
    parser.add_argument("--build-tools", type=Path,
                        default=Path(os.environ.get("ANDROID_HOME", "")) / "build-tools/36.1.0")
    parser.add_argument("--assetlinks", type=Path, help="离线时使用已核实的站点关联文件")
    args = parser.parse_args()
    if args.assetlinks:
        statements = json.loads(args.assetlinks.read_text())
    else:
        with urllib.request.urlopen(LINKS, timeout=15) as response:
            statements = json.load(response)
    release = build(args.apk, args.build_tools, statements, args.changelog)
    dest = args.output / "android"
    dest.mkdir(parents=True, exist_ok=True)
    target = dest / release["apkUrl"].split("/")[-1]
    if target.exists() and hashlib.sha256(target.read_bytes()).hexdigest() != release["sha256"]:
        raise ValueError("同一版本已存在其他内容，请提升版本号")
    if not target.exists():
        shutil.copyfile(args.apk, target)
    if hashlib.sha256(target.read_bytes()).hexdigest() != release["sha256"]:
        raise ValueError("复制后 APK 摘要不一致")
    manifest = dest / "manifest.json"
    temp = manifest.with_suffix(".tmp")
    temp.write_text(json.dumps(release, ensure_ascii=False, indent=2) + "\n")
    temp.replace(manifest)
    print(manifest)


if __name__ == "__main__":
    main()
