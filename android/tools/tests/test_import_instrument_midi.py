import importlib.util
from pathlib import Path
import struct
import unittest

spec=importlib.util.spec_from_file_location('midi',Path(__file__).parents[1]/'import_instrument_midi.py')
m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
def vlq(v):
    b=[v&127];v >>= 7
    while v:b.insert(0,(v&127)|128);v >>= 7
    return bytes(b)
def smf(*tracks,ppq=96):
    return b'MThd'+struct.pack('>IHHH',6,1,len(tracks),ppq)+b''.join(b'MTrk'+struct.pack('>I',len(t))+t for t in tracks)
end=b'\0\xff\x2f\0'
class ImportTest(unittest.TestCase):
    def test_running_status_sustain_and_source_velocity(self):
        d=smf(b'\0\xff\x51\3\x07\xa1\x20'+b'\0\x90\x3c\x40'+vlq(48)+b'\x3e\x60'+b'\0\xb0\x40\x7f'+vlq(48)+b'\x80\x3c\0'+b'\0\x3e\0'+vlq(96)+b'\xb0\x40\0'+end)
        s=m.convert(d,'Test',[[],[],[],[0]])
        self.assertEqual(s['session']['bpm'],120)
        self.assertEqual(s['session']['grid'],0)
        notes=s['session']['patterns'][0]['clips'][3]['notes']
        self.assertEqual([n[:3] for n in notes],[[0,192,60],[48,144,62]])
        self.assertAlmostEqual(notes[0][3],64/127,places=6)
    def test_split_long_notes_across_sections_and_scale_ppq(self):
        d=smf(b'\0\x90\x3c\x64'+vlq(33*384)+b'\x80\x3c\0'+end,ppq=384)
        s=m.convert(d,'Test',[[],[0],[],[]])['session']['patterns']
        self.assertEqual(s[0]['clips'][1]['notes'][0][:3],[0,3072,60])
        self.assertEqual(s[1]['clips'][1]['notes'][0][:3],[0,96,60])
        self.assertEqual(s[1]['bars'],1)
    def test_refuses_lost_tracks_and_duplicate_assignment(self):
        d=smf(b'\0\x90\x3c\x64'+vlq(96)+b'\x80\x3c\0'+end)
        for groups in [[[],[],[],[]],[[0],[0],[],[]],[[1],[],[],[]]]:
            with self.assertRaises(ValueError):m.convert(d,'Test',groups)
    def test_tempo_map_pitch_bend_and_wrong_meter_are_explicit_errors(self):
        for event in [b'\0\xff\x51\3\x07\xa1\x20'+vlq(96)+b'\xff\x51\3\x09\x27\xc0',b'\0\xe0\0\x50',b'\0\xff\x58\4\3\2\x18\x08']:
            with self.assertRaises(ValueError):m.read_midi(smf(event+end))
    def test_truncated_or_invalid_data_is_rejected(self):
        for d in [b'',b'MThd',smf(b'\0\x90\x3c'),smf(b'\0\x3c\x40')]:
            with self.assertRaises((ValueError,struct.error)):m.read_midi(d)
    def test_identical_layered_notes_merge_without_changing_the_pitch(self):
        a=b'\0\x90\x3c\x40'+vlq(96)+b'\x80\x3c\0'+end
        s=m.convert(smf(a,a),'Test',[[],[],[],[0,1]])
        self.assertEqual(len(s['session']['patterns'][0]['clips'][3]['notes']),1)
if __name__=='__main__':unittest.main()
