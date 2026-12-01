#!/usr/bin/env python3
"""Restore the runtime assets locked by this checkout from a trusted APK."""

import argparse
import hashlib
import json
from pathlib import Path
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'app/src/main/assets'
LOCK = ROOT / 'catalogs/runtime-assets.lock.json'


def matching_file(path, asset):
    if not path.is_file() or path.stat().st_size != asset['bytes']:
        return False
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest() == asset['sha256']


def restore(apk):
    assets = json.loads(LOCK.read_text(encoding='utf-8'))['assets']
    if ASSETS.resolve() != ASSETS:
        raise ValueError('The assets directory must not traverse symlinks')
    ASSETS.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(apk) as archive, tempfile.TemporaryDirectory(dir=ASSETS) as temp:
        entries = archive.namelist()
        staged = []
        for asset in assets:
            target = ROOT / asset['path']
            entry = asset['apkEntry']
            if (target.parent != ASSETS or target.is_symlink()
                    or entry != f'assets/{target.name}' or entries.count(entry) != 1):
                raise ValueError(f'Invalid asset location or duplicate/missing APK entry: {entry}')
            if archive.getinfo(entry).file_size != asset['bytes']:
                raise ValueError(f'APK asset size differs from the lock: {entry}')
            digest = hashlib.sha256()
            tmp = Path(temp) / target.name
            with archive.open(entry) as source, tmp.open('xb') as destination:
                while chunk := source.read(1024 * 1024):
                    digest.update(chunk)
                    destination.write(chunk)
            if digest.hexdigest() != asset['sha256']:
                raise ValueError(f'APK asset digest differs from the lock: {entry}')
            staged.append((tmp, target, asset))
        restored = 0
        for tmp, target, asset in staged:
            if not matching_file(target, asset):
                tmp.replace(target)
                restored += 1
        print(f'Verified {len(staged)} locked APK assets, restored {restored}.')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path, help='Trusted release APK matching this checkout’s lock')
    args = parser.parse_args()
    try:
        restore(args.apk)
    except (OSError, KeyError, ValueError, zipfile.BadZipFile) as error:
        parser.exit(1, f'{error}\n')


if __name__ == '__main__':
    main()
