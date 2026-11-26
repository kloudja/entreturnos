import argparse
from zipfile import ZipFile


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("apk")
    args = parser.parse_args()
    expected = ["assets/demo-1.xlsx", "assets/demo-2.xlsx"]
    with ZipFile(args.apk) as apk:
        assets = sorted(
            entry.filename for entry in apk.infolist()
            if entry.filename.startswith("assets/") and not entry.is_dir()
        )
        if assets != expected:
            raise SystemExit("Unexpected APK assets. A public APK must only carry the synthetic workbooks.")
        if apk.testzip() is not None:
            raise SystemExit("Invalid APK ZIP archive.")
    print("APK assets verified: two synthetic workbooks.")


if __name__ == "__main__":
    main()
