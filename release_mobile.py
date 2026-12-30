"""모바일 릴리스: APK 빌드 → Drive 업로드 → 업데이트 채널 갱신.

  python release_mobile.py                         # 빌드만 (업로드 없음)
  python release_mobile.py --upload full --notes "…"   # 본인용 채널
  python release_mobile.py --upload staff --notes "…"  # 직원용 채널 + 첫 설치 APK
업데이트용 APK 에는 API 키 시드를 넣지 않는다. 같은/낮은 versionCode 는 다시 배포하지 않는다.
"""
import argparse, hashlib, io, json, os, re, shutil, subprocess, sys, zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
OUT = ROOT.parent
PC = ROOT.parent.parent / "회의녹음요약"
sys.path[:0] = [str(PC), str(PC / "app_dist")]
import release  # noqa: E402  Drive 인증·공개 링크·폴더를 PC 릴리스와 같이 쓴다


def version():
    s = (ROOT / "app/build.gradle.kts").read_text("utf-8")
    return (int(re.search(r"\?: (\d+)", s).group(1)),
            re.search(r'versionName = "([^"]+)"', s).group(1))


def build(out: Path, *flags):
    env = dict(os.environ, JAVA_HOME=r"C:\Program Files\Android\Android Studio\jbr")
    r = subprocess.run([str(ROOT / "gradlew.bat"), "assembleDebug", "-q", *flags], cwd=ROOT, env=env)
    if r.returncode != 0:
        release.die("gradle 빌드 실패")
    shutil.copy2(ROOT / "app/build/outputs/apk/debug/app-debug.apk", out)
    seeded = "assets/seed_config.json" in zipfile.ZipFile(out).namelist()
    if seeded == ("-Pnoseed" in flags):
        release.die(f"API 키 시드 포함 여부가 예상과 다릅니다: {out.name} (seed={seeded})")
    return out


def put(svc, folder, path):
    from googleapiclient.http import MediaFileUpload
    f = svc.files().create(body={"name": path.name, "parents": [folder]},
                           media_body=MediaFileUpload(str(path), mimetype="application/vnd.android.package-archive",
                                                      resumable=True), fields="id").execute()
    release.make_public(svc, f["id"])
    return f["id"]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--upload", choices=["full", "staff"])
    ap.add_argument("--notes", default="")
    a = ap.parse_args()
    code, name = version()
    base = f"Roundtable_Mobile_{name}"
    svc = channel = None
    if a.upload:
        from googleapiclient.http import MediaIoBaseUpload
        import google_drive as gd
        channels = dict(l.split("=", 1) for l in (ROOT / "update_channels.properties").read_text("utf-8").split())
        channel = channels[a.upload]
        svc = release.drive()
        cur = json.loads(svc.files().get_media(fileId=channel).execute().decode("utf-8-sig") or "{}")
        if cur.get("versionCode", 0) >= code:
            release.die(f"versionCode {cur['versionCode']} 가 이미 배포돼 있습니다. {code} 는 다시 배포하지 않습니다.")

    staff = ["-Pstaff"]
    if a.upload in (None, "staff"):
        upd_staff = build(OUT / f"{base}_직원용_업데이트.apk", *staff, "-Pnoseed")
        first_staff = build(OUT / f"{base}_직원용_첫설치.apk", *staff)
    if a.upload in (None, "full"):
        upd_full = build(OUT / f"{base}_본인용_업데이트.apk", "-Pnoseed")
    if not a.upload:
        print("빌드 완료 (업로드 안 함)")
        return

    ok, folder, msg = gd.ensure_folder(release.FOLDER)
    if not ok:
        release.die(msg)
    apk = upd_full if a.upload == "full" else upd_staff
    info = {"versionCode": code, "versionName": name, "apk_id": put(svc, folder, apk),
            "sha256": hashlib.sha256(apk.read_bytes()).hexdigest(), "size": apk.stat().st_size, "notes": a.notes}
    body = MediaIoBaseUpload(io.BytesIO(json.dumps(info, ensure_ascii=False).encode("utf-8")),
                             mimetype="application/json")
    svc.files().update(fileId=channel, media_body=body).execute()
    print(f"{a.upload} 채널 배포 완료: v{name} ({code})")
    if a.upload == "staff":
        print(f"첫 설치 링크: https://drive.google.com/file/d/{put(svc, folder, first_staff)}/view")


if __name__ == "__main__":
    main()
