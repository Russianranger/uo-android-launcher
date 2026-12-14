"""Fetch Termux's ANGLE build for Android (arm64, Vulkan backend) for experimental Mali support.

The chain of trust starts at Termux's repository signing keys, vendored from
termux/termux-packages: the signed InRelease names the Packages index by
SHA-256, the index names the pinned angle-android package by SHA-256, and the
package's libraries are written with their own SHA-256 to a manifest. Nothing
is trusted on first use; a different package version fails the build.

Usage: fetch-angle.py OUTPUT_DIR
"""
from pathlib import Path
import gzip
import hashlib
import io
import json
import lzma
import re
import subprocess
import sys
import tarfile
import tempfile
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
KEYRING = ROOT/'native/angle/termux-keyring'
MIRRORS = ['https://packages-cf.termux.dev/apt/termux-main', 'https://packages.termux.dev/apt/termux-main']
PACKAGE = 'angle-android'
# termux-packages packages/angle-android: ANGLE f09a19cebdaf04bddcd3101e9783207cb5cf3e13 (2025-02-23), revision 2.
VERSION = '2.1.24923-f09a19ce-2'
VARIANT = 'vulkan'
PREFIX = './data/data/com.termux/files/usr/opt/angle-android/'+VARIANT+'/'
REQUIRED = {'libEGL_angle.so', 'libGLESv2_angle.so'}


def download(url, limit=256*1024*1024):
    request = urllib.request.Request(url, headers={'User-Agent': 'uo-memento-mobile-ci'})
    with urllib.request.urlopen(request, timeout=120) as response:
        data = response.read(limit+1)
    if len(data) > limit:
        raise ValueError('Download is larger than expected: '+url)
    return data


def fetch(path):
    errors = []
    for mirror in MIRRORS:
        try:
            return mirror, download(mirror+'/'+path)
        except Exception as error:  # try the next official mirror
            errors.append(mirror+': '+str(error))
    raise RuntimeError('Termux repository unavailable: '+'; '.join(errors))


def verified_release():
    mirror, signed = fetch('dists/stable/InRelease')
    keys = sorted(KEYRING.glob('*.gpg'))
    if not keys:
        raise RuntimeError('Termux keyring is missing from '+str(KEYRING))
    with tempfile.TemporaryDirectory() as home:
        source = Path(home)/'InRelease'
        source.write_bytes(signed)
        command = ['gpgv', '--homedir', home, '--status-fd', '1', '--output', str(Path(home)/'Release')]
        for key in keys:
            command += ['--keyring', str(key.resolve())]
        result = subprocess.run(command+[str(source)], capture_output=True, text=True)
        if result.returncode != 0 or '[GNUPG:] VALIDSIG' not in result.stdout:
            raise RuntimeError('Termux InRelease signature did not verify:\n'+result.stdout+result.stderr)
        fingerprint = re.search(r'\[GNUPG:\] VALIDSIG ([0-9A-F]{40})', result.stdout).group(1)
        print('Termux repository signed by '+fingerprint)
        return mirror, (Path(home)/'Release').read_text()


def sha256_entries(release):
    entries, section = {}, None
    for line in release.splitlines():
        if line and not line[0].isspace():
            section = line.split(':', 1)[0]
            continue
        if section == 'SHA256':
            digest, size, name = line.split()
            entries[name] = (digest, int(size))
    return entries


def packages_index(mirror, release):
    entries = sha256_entries(release)
    for name, decode in (('main/binary-aarch64/Packages.xz', lzma.decompress),
                         ('main/binary-aarch64/Packages.gz', gzip.decompress),
                         ('main/binary-aarch64/Packages', lambda data: data)):
        if name not in entries:
            continue
        digest, size = entries[name]
        data = download(mirror+'/dists/stable/'+name)
        if len(data) != size or hashlib.sha256(data).hexdigest() != digest:
            raise RuntimeError('Packages index checksum mismatch: '+name)
        return decode(data).decode('utf-8')
    raise RuntimeError('InRelease lists no aarch64 Packages index')


def package_entry(index):
    versions = []
    for paragraph in index.split('\n\n'):
        fields = {}
        for line in paragraph.splitlines():
            if ':' in line and not line.startswith(' '):
                key, value = line.split(':', 1)
                fields[key] = value.strip()
        if fields.get('Package') != PACKAGE:
            continue
        versions.append(fields.get('Version'))
        if fields.get('Version') == VERSION and fields.get('Architecture') == 'aarch64':
            return fields
    raise RuntimeError('Pinned '+PACKAGE+' '+VERSION+' is not published; the repository offers '+', '.join(filter(None, versions))+
                       '. Update VERSION only after qualifying the new build.')


def elf_aarch64(data):
    return len(data) > 20 and data[:4] == b'\x7fELF' and data[4] == 2 and data[5] == 1 and int.from_bytes(data[18:20], 'little') == 183


def extract(deb, output):
    with tempfile.TemporaryDirectory() as work:
        package = Path(work)/'package.deb'
        package.write_bytes(deb)
        tar_bytes = subprocess.run(['dpkg-deb', '--fsys-tarfile', str(package)], capture_output=True, check=True).stdout
    found = {}
    with tarfile.open(fileobj=io.BytesIO(tar_bytes)) as archive:
        for member in archive.getmembers():
            if not member.name.startswith(PREFIX) or not member.isfile():
                continue
            name = member.name[len(PREFIX):]
            if '/' in name or not re.fullmatch(r'lib[A-Za-z0-9_+.-]+\.so', name):
                raise RuntimeError('Unexpected ANGLE file: '+member.name)
            data = archive.extractfile(member).read()
            if not elf_aarch64(data):
                raise RuntimeError(name+' is not an arm64 ELF library')
            (output/name).write_bytes(data)
            found[name] = hashlib.sha256(data).hexdigest()
    missing = REQUIRED-set(found)
    if missing:
        raise RuntimeError('ANGLE package lacks '+', '.join(sorted(missing)))
    return found


def main():
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    output = Path(sys.argv[1])
    output.mkdir(parents=True, exist_ok=True)
    mirror, release = verified_release()
    fields = package_entry(packages_index(mirror, release))
    deb = download(mirror+'/'+fields['Filename'])
    if str(len(deb)) != fields['Size'] or hashlib.sha256(deb).hexdigest() != fields['SHA256']:
        raise RuntimeError('angle-android package checksum mismatch')
    libraries = extract(deb, output)
    manifest = {'format': 1, 'package': PACKAGE, 'version': VERSION, 'variant': VARIANT,
                'deb_sha256': fields['SHA256'], 'libraries': libraries}
    (output/'angle-bundle.json').write_text(json.dumps(manifest, indent=2, sort_keys=True)+'\n')
    print(json.dumps(manifest, indent=2, sort_keys=True))


if __name__ == '__main__':
    main()
