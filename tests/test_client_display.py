"""The client's X cookie and X server command need no hard links (Android 16+)."""
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'backend'))
import uo_client_runner as runner

COOKIE=bytes(range(16))


def entries(data):
    """Parse an Xauthority file: family, address, display number, name, data."""
    out,offset=[],0
    while offset<len(data):
        (family,),offset=struct.unpack_from('>H',data,offset),offset+2
        fields=[]
        for _ in range(4):
            (size,),offset=struct.unpack_from('>H',data,offset),offset+2
            fields.append(data[offset:offset+size]);offset+=size
        out.append((family,*fields))
    return out


class CookieTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup)
        self.path=Path(self.temp.name)/'Xauthority'

    def test_one_wild_mit_cookie_for_display_8(self):
        runner.write_xauthority(self.path,'8',COOKIE)
        self.assertEqual(self.path.read_bytes(),b'\xff\xff\x00\x00\x00\x018\x00\x12MIT-MAGIC-COOKIE-1\x00\x10'+COOKIE)
        self.assertEqual(entries(self.path.read_bytes()),[(0xFFFF,b'',b'8',b'MIT-MAGIC-COOKIE-1',COOKIE)])
        self.assertEqual(self.path.stat().st_mode&0o777,0o600)

    def test_replaces_old_file_and_never_writes_through_a_symlink(self):
        runner.write_xauthority(self.path,'8',bytes(16))
        runner.write_xauthority(self.path,'8',COOKIE)
        self.assertEqual(entries(self.path.read_bytes())[0][4],COOKIE)
        victim=Path(self.temp.name)/'victim';victim.write_text('keep')
        self.path.unlink();self.path.symlink_to(victim)
        runner.write_xauthority(self.path,'8',COOKIE)
        self.assertEqual(victim.read_text(),'keep')
        self.assertFalse(self.path.is_symlink())

    def test_cookie_must_be_16_bytes(self):
        with self.assertRaisesRegex(ValueError,'16 bytes'):runner.write_xauthority(self.path,'8',b'short')
        self.assertFalse(self.path.exists())

    @unittest.skipUnless(shutil.which('xauth'),'xauth is not installed')
    def test_xauth_reads_the_cookie(self):
        runner.write_xauthority(self.path,'8',COOKIE)
        # -i reads without xauth's link(2) lock.
        listing=subprocess.run(['xauth','-i','-f',str(self.path),'list'],capture_output=True,text=True,check=True).stdout
        self.assertIn(':8',listing);self.assertIn('MIT-MAGIC-COOKIE-1',listing);self.assertIn(COOKIE.hex(),listing)


class DisplayCommandTests(unittest.TestCase):
    def test_x_server_skips_its_link_lock_and_uses_the_cookie(self):
        command=runner.display_command({'resolution':'1280x720','display_fps':30},'/session/Xauthority')
        self.assertEqual(command[:2],['Xtigervnc',':8'])
        self.assertIn('-nolock',command)
        self.assertEqual(command[command.index('-auth')+1],'/session/Xauthority')
        self.assertEqual(command[command.index('-FrameRate')+1],'30')
        self.assertEqual(command[command.index('-CompareFB')+1],'2')
        native=runner.display_command({'resolution':'800x600','display_fps':60,'presentation_mode':'native_surface'},'/a')
        self.assertEqual(native[native.index('-CompareFB')+1],'0')
        self.assertEqual(native[native.index('-geometry')+1],'800x600')


if __name__=='__main__':
    unittest.main()
