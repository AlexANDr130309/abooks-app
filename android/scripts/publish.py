"""Build and publish a signed ABooks release to its isolated Vercel project."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time

ANDROID = Path(__file__).resolve().parents[1]
HOST = "https://abooks-android-updates.vercel.app"
SIGNER = "1d7e227b9699adc88acf6c94c467d8a52180f8418085ca88614e566f495ee80b"
PROJECT = "prj_pnOQfoVE9fcnvjklD6SlUFxc5TdA"
TEAM = "team_iD22KvmwGz4pxFKLIOa741IH"


def fetch(path, initial=False):
    result = subprocess.run(
        ["curl", "-sS", "--max-time", "120", "--retry", "2", "-w", "%{http_code}",
         "-H", "Cache-Control: no-cache", HOST + "/" + path],
        check=True, stdout=subprocess.PIPE,
    ).stdout
    status = result[-3:]
    if initial and status == b"404":
        return None
    if status != b"200":
        raise RuntimeError(f"{path}: HTTP {status.decode()}")
    return result[:-3]


def publish(apk, initial):
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools/35.0.0"
    certs = subprocess.check_output([tools / "apksigner", "verify", "--print-certs", apk], text=True)
    if f"Signer #1 certificate SHA-256 digest: {SIGNER}" not in certs:
        raise ValueError("Unexpected signing certificate")
    info = subprocess.check_output([tools / "aapt2", "dump", "badging", apk], text=True)
    match = re.search(r"package: name='app\.abooks' versionCode='(\d+)' versionName='([0-9.]+)'", info)
    if not match or "application-debuggable" in info:
        raise ValueError("Expected ABooks release APK")
    code, name = int(match[1]), match[2]
    filename = f"ABooks-{code}.apk"
    manifest = dict(versionCode=code, versionName=name, size=apk.stat().st_size,
                    sha256=hashlib.sha256(apk.read_bytes()).hexdigest())
    previous = fetch("latest.json", initial)
    if previous and json.loads(previous) == manifest:
        verify_live(apk, filename, manifest)
        return
    if previous and json.loads(previous)["versionCode"] >= code:
        raise ValueError("Increase versionCode before publishing")
    with tempfile.TemporaryDirectory() as temp:
        stage = Path(temp)
        public = stage / "public"
        public.mkdir()
        shutil.copyfile(apk, public / filename)
        (public / "latest.json").write_text(json.dumps(manifest) + "\n")
        headers = [
            {"source": "/latest.json", "headers": [{"key": "Cache-Control", "value": "no-store"}]},
            {"source": "/" + filename, "headers": [
                {"key": "Content-Type", "value": "application/vnd.android.package-archive"},
                {"key": "Content-Disposition", "value": f'attachment; filename="ABooks-{name}.apk"'}]},
        ]
        (stage / "vercel.json").write_text(json.dumps({"headers": headers, "outputDirectory": "public"}))
        subprocess.run(["vercel", "deploy", "--prod", "--yes", "--scope", "alexandr-shalanin"],
                       cwd=stage, check=True, env=dict(os.environ, VERCEL_ORG_ID=TEAM, VERCEL_PROJECT_ID=PROJECT))
    verify_live(apk, filename, manifest)


def verify_live(apk, filename, manifest):
    # Production alias propagation can lag behind a successful Vercel deployment.
    for attempt in range(12):
        current = fetch("latest.json", initial=True)
        if current and json.loads(current) == manifest:
            break
        time.sleep(3)
    else:
        raise RuntimeError("The new release manifest is not live yet")
    if hashlib.sha256(fetch(filename)).hexdigest() != manifest["sha256"]:
        raise RuntimeError("Published files do not match the build")
    dist = ANDROID.parent / "dist"
    dist.mkdir(exist_ok=True)
    shutil.copyfile(apk, dist / "ABooks.apk")
    print(f"Verified ABooks {manifest['versionName']}: {HOST}/{filename}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--built", action="store_true", help="Use the already tested release build")
    parser.add_argument("--initial", action="store_true", help="Allow the first deployment on an empty domain")
    args = parser.parse_args()
    if not args.built:
        subprocess.run(["./gradlew", "testDebugUnitTest", "assembleRelease",
                        "-PAPI_BASE_URL=https://abooks-app.vercel.app"], check=True, cwd=ANDROID)
    publish(ANDROID / "app/build/outputs/apk/release/app-release.apk", args.initial)
