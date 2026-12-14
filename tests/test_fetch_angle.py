"""The ANGLE fetcher trusts only Termux's signing keys, then checksums down to each library."""
import gzip
import hashlib
import importlib.util
import json
import lzma
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location('fetch_angle', ROOT/'scripts/fetch-angle.py')
fetch_angle = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(fetch_angle)

ELF = b'\x7fELF\x02\x01\x01' + b'\x00'*11 + (183).to_bytes(2, 'little') + b'\x00'*40
MIRROR = 'https://mirror.test/apt/termux-main'


@unittest.skipUnless(shutil.which('gpg') and shutil.which('gpgv') and shutil.which('dpkg-deb'), 'needs gpg, gpgv and dpkg-deb')
class FetchAngleTest(unittest.TestCase):
    def setUp(self):
        self.work = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.work, ignore_errors=True)
        self.gnupg = self.work/'gnupg'
        self.gnupg.mkdir(mode=0o700)
        self.keyring = self.work/'keyring'
        self.keyring.mkdir()
        self.gpg('--quick-gen-key', 'Test Repository <repo@example.invalid>', 'ed25519', 'sign', 'never')
        (self.keyring/'test.gpg').write_bytes(self.gpg('--export'))
        self.files = {}
        self.original = (fetch_angle.KEYRING, fetch_angle.MIRRORS, fetch_angle.download)
        fetch_angle.KEYRING = self.keyring
        fetch_angle.MIRRORS = [MIRROR]
        fetch_angle.download = self.serve
        self.addCleanup(self.restore)

    def restore(self):
        fetch_angle.KEYRING, fetch_angle.MIRRORS, fetch_angle.download = self.original

    def gpg(self, *args, data=None):
        command = ['gpg', '--homedir', str(self.gnupg), '--batch', '--yes', '--pinentry-mode', 'loopback', '--passphrase', '']
        return subprocess.run(command+list(args), input=data, capture_output=True, check=True).stdout

    def serve(self, url, limit=0):
        if url not in self.files:
            raise OSError('404 '+url)
        return self.files[url]

    def publish(self, libraries=None, version=fetch_angle.VERSION, tamper_index=False, sign=True):
        root = self.work/'deb'
        shutil.rmtree(root, ignore_errors=True)
        (root/'DEBIAN').mkdir(parents=True)
        (root/'DEBIAN/control').write_text('Package: angle-android\nVersion: '+version+'\nArchitecture: aarch64\nMaintainer: test\nDescription: test\n')
        for variant, name, data in libraries or [('vulkan', 'libEGL_angle.so', ELF+b'egl'), ('vulkan', 'libGLESv2_angle.so', ELF+b'gles2'),
                                                 ('vulkan', 'libGLESv1_CM_angle.so', ELF+b'gles1'), ('gl', 'libEGL_angle.so', ELF+b'other variant')]:
            target = root/'data/data/com.termux/files/usr/opt/angle-android'/variant/name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
        package = self.work/'angle.deb'
        subprocess.run(['dpkg-deb', '--root-owner-group', '--build', str(root), str(package)], capture_output=True, check=True)
        deb = package.read_bytes()
        filename = 'pool/main/a/angle-android/angle-android_'+version+'_aarch64.deb'
        index = ('Package: other\nVersion: 1\nArchitecture: aarch64\n\nPackage: angle-android\nVersion: '+version+
                 '\nArchitecture: aarch64\nFilename: '+filename+'\nSize: '+str(len(deb))+'\nSHA256: '+hashlib.sha256(deb).hexdigest()+'\n\n').encode()
        packed = lzma.compress(index)
        release = ('Origin: test\nSHA256:\n '+hashlib.sha256(packed).hexdigest()+' '+str(len(packed))+' main/binary-aarch64/Packages.xz\n').encode()
        if tamper_index:
            packed = lzma.compress(index.replace(b'Package: other', b'Package: changed'))
        self.files = {MIRROR+'/'+filename: deb, MIRROR+'/dists/stable/main/binary-aarch64/Packages.xz': packed,
                      MIRROR+'/dists/stable/InRelease': self.gpg('--clearsign', data=release) if sign else b'-----BEGIN PGP SIGNED MESSAGE-----\n\n'+release}

    def run_fetch(self):
        output = self.work/'out'
        with unittest.mock.patch('sys.argv', ['fetch-angle.py', str(output)]):
            fetch_angle.main()
        return output

    def test_extracts_only_the_vulkan_variant_with_checksums(self):
        self.publish()
        output = self.run_fetch()
        names = sorted(p.name for p in output.glob('*.so'))
        self.assertEqual(names, ['libEGL_angle.so', 'libGLESv1_CM_angle.so', 'libGLESv2_angle.so'])
        self.assertEqual((output/'libEGL_angle.so').read_bytes(), ELF+b'egl')
        manifest = json.loads((output/'angle-bundle.json').read_text())
        self.assertEqual(manifest['version'], fetch_angle.VERSION)
        self.assertEqual(manifest['libraries']['libGLESv2_angle.so'], hashlib.sha256(ELF+b'gles2').hexdigest())

    def test_rejects_an_unsigned_release(self):
        self.publish(sign=False)
        with self.assertRaisesRegex(RuntimeError, 'signature did not verify'):
            self.run_fetch()

    def test_rejects_a_release_signed_by_another_key(self):
        self.publish()
        other = self.work/'other'
        other.mkdir(mode=0o700)
        subprocess.run(['gpg', '--homedir', str(other), '--batch', '--pinentry-mode', 'loopback', '--passphrase', '',
                        '--quick-gen-key', 'Other <other@example.invalid>', 'ed25519', 'sign', 'never'], capture_output=True, check=True)
        (self.keyring/'test.gpg').write_bytes(subprocess.run(['gpg', '--homedir', str(other), '--export'], capture_output=True, check=True).stdout)
        with self.assertRaisesRegex(RuntimeError, 'signature did not verify'):
            self.run_fetch()

    def test_rejects_a_changed_index(self):
        self.publish(tamper_index=True)
        with self.assertRaisesRegex(RuntimeError, 'checksum mismatch'):
            self.run_fetch()

    def test_requires_the_pinned_version(self):
        self.publish(version='2.1.99999-deadbeef-1')
        with self.assertRaisesRegex(RuntimeError, 'repository offers 2.1.99999-deadbeef-1'):
            self.run_fetch()

    def test_rejects_non_arm64_libraries(self):
        self.publish(libraries=[('vulkan', 'libEGL_angle.so', b'not an elf'), ('vulkan', 'libGLESv2_angle.so', ELF)])
        with self.assertRaisesRegex(RuntimeError, 'not an arm64 ELF'):
            self.run_fetch()

    def test_requires_egl_and_gles(self):
        self.publish(libraries=[('vulkan', 'libEGL_angle.so', ELF)])
        with self.assertRaisesRegex(RuntimeError, 'lacks libGLESv2_angle.so'):
            self.run_fetch()


import unittest.mock  # noqa: E402  (used through unittest.mock.patch)

if __name__ == '__main__':
    unittest.main()
