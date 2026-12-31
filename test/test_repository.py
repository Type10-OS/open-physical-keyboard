#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Checks what no compiler sees: names and numbers that stand in more than one place.

Usage: python3 test/test_repository.py
"""
import json
import re
import subprocess
import unittest
import xml.etree.ElementTree
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
EXAMPLE = ROOT / 'example/titan2elite'
APP = ROOT / 'app/src/org/type10/keyboard'
ANDROID = '{http://schemas.android.com/apk/res/android}'
# Set by the ROM, not by the user.
NOT_ON_THE_PAGE = {'display.width'}
# Read by the launcher.
NOT_IN_THE_DAEMON = {'swipe.shade'}


def read(name):
    return (ROOT / name).read_text()


def tracked():
    names = subprocess.run(['git', '-C', ROOT, 'ls-files', '-z'], check=True, capture_output=True, text=True).stdout
    return [name for name in names.split('\0') if (ROOT / name).is_file() and name]


def daemon_settings():
    """{name: (least, greatest, default)} in Settings::read."""
    text = read('daemon/src/main.rs')
    text = text[text.index('fn read(phone: Phone'):text.index('fn uses(')]
    modes = {name: int(value) for name, value in re.findall(r'^    (\w+) = (\d),$', read('daemon/src/surface.rs'), re.M)}
    settings = {name: (0, 1, int(default == 'true')) for name, default in re.findall(r'flag\("([\w.]+)", (\w+)\)', text)}
    settings |= {name: (0, 3, modes[mode]) for name, mode in re.findall(r'\bmode\("([\w.]+)", Mode::(\w+)\)', text)}
    settings |= {name: tuple(map(int, numbers)) for name, *numbers in
                 re.findall(r'number\("([\w.]+)", (\d+)\.\.=(\d+), (\d+)\)', text)}
    return settings


def page_settings():
    """The same in the table of KeyboardSettings.java."""
    text = (APP / 'KeyboardSettings.java').read_text()
    constants = dict(re.findall(r'\b([A-Z]+) = (\d)\b', text))
    found = re.findall(r'new Setting\("persist\.opk\.([\w.]+)", (\w+), (\w+), (\w+)\)', text)
    return {name: tuple(int(constants.get(n, n)) for n in numbers) for name, *numbers in found}


def documented_settings():
    """The same in the table of docs/settings.md."""
    rows = re.findall(r'^\| `persist\.opk\.([\w.]+)` \| (\d+)(?: to |, )(\d+) \| (\d+) \|', read('docs/settings.md'), re.M)
    return {name: tuple(map(int, numbers)) for name, *numbers in rows}


def example_properties():
    return dict(re.findall(r'\b(ro\.[\w.]+)=(\S+)', (EXAMPLE / 'keyboard.mk').read_text()))


class Settings(unittest.TestCase):
    def test_daemon_page_and_document_agree(self):
        daemon, page = daemon_settings(), page_settings()
        self.assertGreater(len(daemon), 10)
        self.assertEqual(set(page) - set(daemon), NOT_IN_THE_DAEMON)
        self.assertEqual({n: v for n, v in page.items() if n in daemon},
                         {n: v for n, v in daemon.items() if n not in NOT_ON_THE_PAGE})
        self.assertEqual(documented_settings(), page)

    def test_every_setting_has_a_label_and_a_type(self):
        labels = re.findall(r'^persist\.opk\.(\S+)\s+u:object_r:(\w+):s0 exact (.+)$', read('sepolicy/property_contexts'), re.M)
        everything = page_settings() | daemon_settings()
        everything['display.width'] = None
        self.assertEqual({name for name, _, _ in labels}, set(everything))
        for name, label, kind in labels:
            with self.subTest(name):
                self.assertEqual(label, 'opk_launcher_prop' if name in NOT_IN_THE_DAEMON else 'opk_prop')
                if kind != 'int':
                    least, greatest, _ = everything[name]
                    self.assertEqual(kind, 'enum ' + ' '.join(map(str, range(least, greatest + 1))))

    def test_the_page_shows_every_setting(self):
        page = xml.etree.ElementTree.parse(ROOT / 'app/res/xml/keyboard_settings.xml')
        keys = [e.get(ANDROID + 'key') or '' for e in page.iter()]
        shown = {key.removeprefix('persist.opk.') for key in keys if key.startswith('persist.')}
        self.assertEqual(shown, set(page_settings()))

    def test_lists_offer_values_that_the_daemon_accepts(self):
        page = page_settings()
        arrays = {e.get('name'): [i.text for i in e] for e in xml.etree.ElementTree.parse(ROOT / 'app/res/values/arrays.xml').iter('string-array')}
        for e in xml.etree.ElementTree.parse(ROOT / 'app/res/xml/keyboard_settings.xml').iter('ListPreference'):
            name = e.get(ANDROID + 'key').removeprefix('persist.opk.')
            with self.subTest(name):
                entries, values = (arrays[e.get(ANDROID + a).removeprefix('@array/')] for a in ('entries', 'entryValues'))
                least, greatest, default = page[name]
                self.assertEqual(len(entries), len(values))
                self.assertIn(str(default), values)
                self.assertTrue(all(least <= int(value) <= greatest for value in values))

    def test_pages_find_their_lines(self):
        """A name that is not on the page would stop the app when the page opens."""
        for java, page in (('Overview', 'overview'), ('KeySheet', 'key')):
            elements = xml.etree.ElementTree.parse(ROOT / f'app/res/xml/{page}.xml').iter()
            keys = {e.get(ANDROID + 'key') for e in elements} - {None}
            found = set(re.findall(r'(?:findPreference|showChoice)\("(\w+)"', (APP / f'{java}.java').read_text()))
            with self.subTest(java):
                self.assertGreater(len(found), 3)
                self.assertLessEqual(found, keys)

    def test_every_text_and_picture_is_used(self):
        res = ROOT / 'app/res'
        names = set()
        for path in (res / 'values').glob('*.xml'):
            names |= {('plurals' if e.tag == 'plurals' else 'string', e.get('name'))
                      for e in xml.etree.ElementTree.parse(path).getroot() if e.tag in ('string', 'plurals')}
        names |= {(folder, path.stem) for folder in ('drawable', 'layout') for path in (res / folder).glob('*.xml')}
        code = '\n'.join(p.read_text() for p in (ROOT / 'app').rglob('*') if p.suffix in ('.java', '.xml'))
        used = set(re.findall(r'\bR\.(\w+)\.(\w+)', code)) | set(re.findall(r'@(\w+)/(\w+)', code))
        self.assertEqual(names - used, set())

    def test_state_has_the_same_names_everywhere(self):
        def names(text):
            return set(re.findall(r'\bsys\.opk\.\w+', text))
        labels = names(read('sepolicy/property_contexts'))
        self.assertEqual(names(read('daemon/src/main.rs')), labels)
        self.assertEqual(names(''.join(p.read_text() for p in (ROOT / 'patches').rglob('*.patch'))), labels)
        self.assertEqual(names(read('docs/port.md')), labels)

    def test_virtual_devices_have_their_files(self):
        source = ''.join(p.read_text() for p in (ROOT / 'daemon/src').glob('*.rs'))
        devices = set(re.findall(r'create_device\("([\w-]+)"', source))
        self.assertEqual(devices, {'opk-touchscreen', 'opk-wheel', 'opk-cursor', 'opk-trackpad'})
        self.assertLessEqual({p.stem for p in (ROOT / 'daemon').glob('*.idc')}, devices)
        self.assertIn('"opk-touchscreen"', ''.join(p.read_text() for p in (ROOT / 'patches/packages/apps/Launcher3').iterdir()))


class Phone(unittest.TestCase):
    """The example in example/, and that docs/port.md names every property of a phone."""

    def test_every_property_is_documented(self):
        source = read('daemon/src/main.rs') + read('daemon/src/inputs.rs')
        known = {'ro.sf.lcd_density'} | set(re.findall(r'"(ro\.opk\.[\w.]+)"', source))
        known |= {'ro.opk.backlight.' + n for n in ('min', 'dimmest', 'max')}
        known |= {'ro.opk.input.' + n for n in re.findall(r'input\("(\w+)"\)', source)}
        self.assertEqual(set(re.findall(r'`(ro\.[\w.]+)`', read('docs/port.md'))), known)
        self.assertLessEqual(set(example_properties()), known)

    def test_files_belong_to_the_devices(self):
        ro = example_properties()
        self.assertTrue((EXAMPLE / (ro['ro.opk.input.keyboard'] + '.kl')).is_file())
        self.assertTrue((EXAMPLE / (ro['ro.opk.input.keyboard'] + '.kcm')).is_file())
        side = (EXAMPLE / (ro['ro.opk.input.side_keys'] + '.kl')).read_text()
        self.assertRegex(side, rf"(?m)^key {ro['ro.opk.key.side']} ")
        excluded = xml.etree.ElementTree.parse(EXAMPLE / 'excluded-input-devices.xml')
        self.assertEqual([e.get('name') for e in excluded.iter('device')], [ro['ro.opk.input.touchpad']])

    def test_the_policy_names_the_light(self):
        path = example_properties()['ro.opk.backlight.node']
        self.assertIn(f"genfscon sysfs {path.removeprefix('/sys')} u:object_r:opk_backlight_sysfs:s0\n",
                      (EXAMPLE / 'sepolicy/genfs_contexts').read_text())

    def test_rows_hold_every_key_once(self):
        path = EXAMPLE / 'overlay/packages/apps/OpenPhysicalKeyboard/app/res/values/rows.xml'
        rows = [[(int(code), float(width or 1)) for code, width in re.findall(r'(\d+)(?:\*([\d.]+))?', item.text)]
                for item in xml.etree.ElementTree.parse(path).iter('item')]
        self.assertEqual({sum(width for _, width in row) for row in rows}, {10})
        codes = [code for row in rows for code, _ in row]
        self.assertEqual(len(codes), len(set(codes)))
        layout = {int(code) for code in re.findall(r'^key (\d+)', (EXAMPLE / 'TitanKey.kl').read_text(), re.M)}
        fn = int(example_properties()['ro.opk.key.fn'])
        self.assertEqual(set(codes) | {fn}, layout | {fn})

    def test_letters_are_equal(self):
        """Android puts titan2elite.kcm over TitanKey.kcm, so both must have the same letters."""
        def letters(name):
            return dict(re.findall(r'^key ([A-Z]) \{\n(.*?)^\}', (EXAMPLE / name).read_text(), re.M | re.S))
        ours = letters('TitanKey.kcm')
        self.assertEqual(len(ours), 26)
        self.assertEqual(ours, letters('layout/res/raw/titan2elite.kcm'))


def patches(project):
    return ''.join(p.read_text() for p in (ROOT / 'patches' / project).glob('*.patch'))


class Shortcuts(unittest.TestCase):
    """The app, the key handler, the patches and the document use the same names."""

    def test_names_between_the_parts(self):
        app = ''.join(p.read_text() for p in APP.glob('*.java'))
        handler = ''.join(p.read_text() for p in (ROOT / 'handler/src').rglob('*.java'))
        launcher, android = patches('packages/apps/Launcher3'), patches('frameworks/base')
        document = read('docs/shortcuts.md')
        for name, places in {
                'org.opk.keyboard.shortcuts': (app, read('app/AndroidManifest.xml'), handler, launcher),
                'org.opk.keyboard.EDIT': (app, launcher),
                'org.opk.keyboard.TORCH': (app, handler),
                'org.opk.keyboard.letters': (app, launcher),
                'com.android.launcher3.trust': (app, launcher),
                'com.android.systemui.screencapture.toggle_recording': (app, android),
                'opk_keys': (app, handler)}.items():
            for place in (*places, document):
                with self.subTest(name):
                    self.assertIn(name, place)

    def test_the_home_app_reads_what_the_app_offers(self):
        app, launcher = (APP / 'ShortcutProvider.java').read_text(), patches('packages/apps/Launcher3')
        document = read('docs/shortcuts.md')
        for name in ('letter', 'long', 'component', 'work', 'enabled', 'search'):
            with self.subTest(name):
                self.assertIn(f'"{name}"', app)
                self.assertRegex(launcher, rf'(?:getColumnIndexOrThrow|getBoolean)\("{name}"\)')
                self.assertIn(f'`{name}`', document)

    def test_the_document_has_every_flag(self):
        table = (ROOT / 'handler/src/org/opk/keyhandler/KeyTable.java').read_text()
        flags = ''.join(re.findall(r'FLAGS = "(\w+)"', table))
        rows = re.search(r'\| Flag \| Meaning \|\n(.*?)\n\n', read('docs/shortcuts.md'), re.S)[1]
        self.assertEqual(sorted(flags), sorted(re.findall(r'`(\w)`', rows)))

    def test_the_page_names_everything_once(self):
        names, phone = (APP / 'Names.java').read_text(), (APP / 'Phone.java').read_text()

        def named(table, record):
            return re.findall(rf'new {record}\("(\w+)"', re.search(rf' {table} = List\.of\((.*?)\);', names, re.S)[1])

        def known(table):
            return re.findall(r'"(\w+)"', re.search(rf' {table} =\s+\w+\.of\((.*?)\);', phone, re.S)[1])
        actions = re.findall(r'^    ([A-Z_]+)\((?:true|false), ', (APP / 'SystemAction.java').read_text(), re.M)
        self.assertEqual(named('ACTIONS', 'Function'), [a.lower() for a in actions])
        self.assertEqual(sorted(named('KEYS', 'Name')), sorted(known('NAMES')))
        # What a key is by itself has a name too.
        self.assertEqual(sorted(named('WORKS_AS', 'Name')), sorted([*known('WORKS_AS'), 'fn', 'side', 'side2']))

    def test_the_document_has_every_action(self):
        actions = re.findall(r'^    ([A-Z_]+)\((?:true|false), ', (APP / 'SystemAction.java').read_text(), re.M)
        self.assertGreater(len(actions), 10)
        row = re.search(r'^\| `do` \| (.*) \|$', read('docs/shortcuts.md'), re.M)[1]
        self.assertEqual([n for n in re.findall(r'`(\w+)`', row)], [a.lower() for a in actions])

    def test_the_document_has_every_key(self):
        names = re.search(r'NAMES = Set\.of\((.*?)\);', (APP / 'Phone.java').read_text(), re.S)[1]
        row = re.search(r'^\| Keys \| (.*) \|$', read('docs/shortcuts.md'), re.M)[1]
        self.assertEqual(set(re.findall(r'"(\w+)"', names)), set(re.findall(r'`([a-z]\w+)`', row)))

    def test_the_example_file_is_valid(self):
        example = json.loads(re.search(r'```json\n(.*?)```', read('docs/shortcuts.md'), re.S)[1])
        self.assertEqual((example['format'], example['version']), ('open-physical-keyboard', 1))

    def test_the_keys_of_the_example_exist(self):
        overlay = EXAMPLE / 'overlay/packages/apps/OpenPhysicalKeyboard/app/res/values/config.xml'
        arrays = {e.get('name'): [i.text for i in e] for e in xml.etree.ElementTree.parse(overlay).iter('string-array')}
        keys = {name: code for code, name in (item.split('=') for item in arrays['opk_keys'])}
        ro = example_properties()
        self.assertEqual((keys['side'], keys['fn'], keys['sym']),
                         (ro['ro.opk.key.side'], ro['ro.opk.key.fn'], ro['ro.opk.key.quiet']))
        layouts = {name: (EXAMPLE / (ro['ro.opk.input.' + name] + '.kl')).read_text() for name in ('keyboard', 'side_keys')}
        for name, code in keys.items():
            with self.subTest(name):
                layout = layouts['side_keys' if name in arrays['opk_side_keys'] else 'keyboard']
                self.assertRegex(layout, rf'(?m)^key {code}\s')

    def test_lineage_loads_the_handler(self):
        overlay = xml.etree.ElementTree.parse(EXAMPLE / 'overlay/lineage-sdk/lineage/res/res/values/config.xml')
        libs, classes = ([i.text for i in e] for e in overlay.iter('string-array'))
        self.assertEqual(len(libs), len(classes))
        name = re.search(r'name: "(opk-[\w-]+)"', read('handler/Android.bp'))[1]
        self.assertEqual(libs[-1], f'/system_ext/framework/{name}.jar')
        self.assertTrue((ROOT / 'handler/src' / (classes[-1].replace('.', '/') + '.java')).is_file())
        self.assertRegex(read('keyboard.mk'), rf'(?m)^    {name} ')


class Files(unittest.TestCase):
    def test_xml(self):
        for name in tracked():
            if name.endswith('.xml'):
                with self.subTest(name):
                    xml.etree.ElementTree.parse(ROOT / name)

    def test_every_source_names_its_licence(self):
        for name in tracked():
            path = Path(name)
            if path.parts[0] in ('patches', 'LICENSES') or path.name in ('LICENSE', 'Cargo.lock', '.gitignore', '.gitattributes'):
                continue
            with self.subTest(name):
                self.assertIn('SPDX-License-Identifier: MIT', '\n'.join(read(name).splitlines()[:3]))

    def test_patch_dates(self):
        """All patches carry one fixed date."""
        for path in (ROOT / 'patches').rglob('*.patch'):
            with self.subTest(path.name):
                self.assertIn('\nDate: Thu, 1 Jan 2026 12:00:00 +0000\n', path.read_text())

    def test_links_lead_somewhere(self):
        for name in tracked():
            if name.endswith('.md'):
                for link in re.findall(r'\]\((?!https?:)([^)#]+)', read(name)):
                    with self.subTest(name, link=link):
                        self.assertTrue(((ROOT / name).parent / link).exists())


if __name__ == '__main__':
    unittest.main()
