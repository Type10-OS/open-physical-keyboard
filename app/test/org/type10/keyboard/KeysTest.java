// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class KeysTest {
    private static final Action MAIL = new Action.App("org.example.mail/.Main", false);
    private static final Action CHAT = new Action.App("org.example.chat/.Main", true);
    private static final Action ANNA = new Action.Contact("Anna", "555 0100");
    private static final Action TORCH = new Action.Do("torch");
    private static final Action LOCK = new Action.Do("lock");

    private static final String[] TITAN = {"42=shift_left", "102=home", "158=back", "57=space",
            "580=recents", "251=fn", "54=shift_right", "56=alt", "253=sym", "249=side"};

    @Rule
    public final TemporaryFolder mFolder = new TemporaryFolder();

    private final FakeAndroid mAndroid = new FakeAndroid();

    private static final class FakeAndroid implements Keys.Android {
        final Map<String, String> worksAs = new TreeMap<>();
        final List<String> warnings = new ArrayList<>();
        List<String> actions = List.of("torch", "lock", "home", "extra:org.example/.Tall");
        boolean mayRemap = true;
        String table = "never written";
        int changes;

        @Override
        public Map<String, String> readWorksAs() {
            return new TreeMap<>(worksAs);
        }

        @Override
        public void setWorksAs(String key, String as) {
            assertTrue(mayRemap);
            // As Android does: the key itself removes the entry.
            if (as.equals(new Phone(TITAN, new String[0]).defaultOf(key))) {
                worksAs.remove(key);
            } else {
                worksAs.put(key, as);
            }
        }

        @Override
        public boolean mayRemap() {
            return mayRemap;
        }

        @Override
        public void writeTable(String table) {
            this.table = table;
        }

        @Override
        public void onLettersChanged() {
            changes++;
        }

        @Override
        public List<String> actions() {
            return actions;
        }

        @Override
        public void warn(String message, Exception e) {
            StringWriter log = new StringWriter();
            e.printStackTrace(new PrintWriter(log));
            warnings.add(message + log);
        }
    }

    private File file() {
        return new File(mFolder.getRoot(), "shortcuts.json");
    }

    private Keys keys(String... phone) {
        return new Keys(file(), new Phone(phone.length > 0 ? phone : TITAN, new String[] {"side"}),
                mAndroid);
    }

    /** Everything that is set. */
    private int count(Keys keys) {
        return keys.shortcuts().count() + mAndroid.worksAs.size();
    }

    private static Keys.Import read(Keys keys, String text) throws IOException {
        return keys.read(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static String file(String keys) {
        return "{\"format\": \"open-physical-keyboard\", \"version\": 1, \"keys\": {" + keys + "}}";
    }

    private static byte[] export(Keys keys) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        keys.exportTo(out);
        return out.toByteArray();
    }

    @Test
    public void nothingIsSetAtFirst() {
        Keys keys = keys();
        assertTrue(keys.letters());
        assertFalse(keys.search());
        assertFalse(keys.call());
        assertEquals(0, count(keys));
        assertFalse(file().exists());
        keys.announce();
        assertNull(mAndroid.table);
        assertFalse(keys.canUndo());
    }

    @Test
    public void everythingIsSavedAtOnce() {
        Keys keys = keys();
        keys.set("M", Press.SHORT, MAIL);
        keys.set("M", Press.LONG, ANNA);
        keys.set("Z", Press.LONG, CHAT);
        keys.set("side", Press.PRESS, TORCH);
        keys.setWorksAs("fn", "shortcut", null);
        keys.setWorksAs("sym", "ptt", "org.example.radio");
        keys.setLetters(false);
        keys.setSearch(true);
        keys.setCall(true);
        assertEquals(keys.shortcuts(), keys().shortcuts());
        assertEquals(6, count(keys()));
        assertEquals("org.example.radio", keys().pttPackage("sym"));
        assertEquals(9, mAndroid.changes);
        assertEquals(List.of("shortcuts.json"), List.of(mFolder.getRoot().list()));
        assertEquals(List.of(), mAndroid.warnings);
    }

    @Test
    public void theTableNamesNoLetterAppOrContact() {
        Keys keys = keys();
        keys.set("M", Press.SHORT, MAIL);
        assertNull(mAndroid.table);
        keys.set("side", Press.PRESS, LOCK);
        keys.set("side", Press.LONG, TORCH);
        keys.setWorksAs("fn", "shortcut", null);
        keys.set("shift_right", Press.PRESS, MAIL);
        keys.set("shift_right", Press.DOUBLE, ANNA);
        keys.set("space", Press.PRESS, new Action.Do("home"));
        keys.set("space", Press.DOUBLE, LOCK);
        keys.setWorksAs("sym", "ptt", "org.example.radio");
        keys.set("home", Press.LONG, TORCH);
        assertEquals("1;102=lr;57=pdrs;251=m;54=pd;253=t;249=pLr", mAndroid.table);
        keys.setWorksAs("side", "ptt", "org.example.radio");
        keys.setLetters(false);
        assertEquals("1;102=lr;57=pdrs;54=pd;253=t;249=T", mAndroid.table);
        keys.resetAll();
        assertNull(mAndroid.table);
        assertFalse(keys.letters());
    }

    @Test
    public void aKeyIsAKeyOrRunsActions() {
        Keys keys = keys();
        keys.setWorksAs("shift_right", "ctrl", null);
        assertEquals("ctrl", mAndroid.worksAs.get("shift_right"));
        keys.set("shift_right", Press.PRESS, TORCH);
        assertEquals("shift", keys.worksAs("shift_right"));
        assertEquals(Map.of(), mAndroid.worksAs);
        keys.setWorksAs("shift_right", "tab", null);
        assertNull(keys.action("shift_right", Press.PRESS));
        assertNull(mAndroid.table);
        keys.setWorksAs("shift_right", "shortcut", null);
        assertEquals("shortcut", keys.worksAs("shift_right"));
        assertEquals(Map.of(), mAndroid.worksAs);
        keys.setWorksAs("shift_right", "shift", null);
        assertEquals(0, count(keys));
    }

    @Test
    public void shiftAltHomeAndBackRemainOnOneKey() {
        Keys keys = keys();
        assertTrue(keys.canWorkAs("shift_left", "ctrl"));
        keys.setWorksAs("shift_right", "ctrl", null);
        assertFalse(keys.canWorkAs("shift_left", "ctrl"));
        assertFalse(keys.canSet("shift_left", Press.PRESS));
        assertFalse(keys.canSet("alt", Press.LONG));
        assertFalse(keys.canWorkAs("back", "none"));
        assertFalse(keys.canWorkAs("home", "back"));
        assertThrows(IllegalArgumentException.class, () -> keys.setWorksAs("home", "back", null));
        assertThrows(IllegalArgumentException.class, () -> keys.set("alt", Press.PRESS, TORCH));

        keys.setWorksAs("recents", "back", null);
        assertTrue(keys.canWorkAs("back", "recents"));
        keys.setWorksAs("back", "recents", null);
        assertFalse(keys.canReset("recents"));
        assertFalse(keys.canSet("recents", Press.PRESS));
        assertThrows(IllegalArgumentException.class, () -> keys.reset("recents"));
        // A long press leaves the key its function, but the function is then its own.
        assertFalse(keys.canSet("recents", Press.LONG));
        assertTrue(keys.canSet("back", Press.LONG));
        keys.reset("back");
        keys.reset("recents");
        assertEquals(1, count(keys));
        // The right Shift key works as Ctrl. To make it Shift again is always possible.
        assertTrue(keys.canReset("shift_right"));
        assertFalse(keys.canReset("shift_left"));
    }

    @Test
    public void whatIsMissingAlreadyBlocksNothing() {
        mAndroid.worksAs.putAll(Map.of("shift_left", "ctrl", "shift_right", "ctrl"));
        Keys keys = keys();
        assertTrue(keys.canWorkAs("shift_left", "tab"));
        assertFalse(keys.canWorkAs("back", "tab"));
        mAndroid.worksAs.clear();
        keys.refresh();
        assertEquals("shift", keys.worksAs("shift_left"));
    }

    @Test
    public void pressesThatAreNotOffered() {
        Keys keys = keys();
        assertFalse(keys.canSet("A", Press.DOUBLE));
        assertFalse(keys.canSet("A", Press.PRESS));
        assertFalse(keys.canSet("home", Press.PRESS));
        assertFalse(keys.canSet("back", Press.PRESS));
        keys.setWorksAs("recents", "back", null);
        assertFalse(keys.canSet("back", Press.PRESS));
        assertFalse(keys.canSet("space", Press.LONG));
        assertFalse(keys.canSet("side2", Press.PRESS));
        assertTrue(keys.canSet("side", Press.DOUBLE));
        assertFalse(keys.canWorkAs("side", "ctrl"));
        assertFalse(keys.canWorkAs("space", "ctrl"));
        assertFalse(keys.canWorkAs("A", "ctrl"));
        assertEquals(List.of("side", "shortcut", "ptt"), keys.choices("side"));
        assertEquals("fn", keys.choices("fn").get(0));
        assertThrows(IllegalArgumentException.class, () -> keys.set("A", Press.SHORT, ANNA));
        assertThrows(IllegalArgumentException.class, () -> keys.setWorksAs("fn", "ptt", null));
        assertThrows(IllegalArgumentException.class, () -> keys.setWorksAs("fn", "tab", "x"));
    }

    @Test
    public void onlyTheMainUserMakesAKeyAnother() {
        mAndroid.worksAs.put("shift_right", "ctrl");
        mAndroid.mayRemap = false;
        Keys keys = keys();
        assertEquals("ctrl", keys.worksAs("shift_right"));
        assertFalse(keys.canWorkAs("sym", "tab"));
        assertFalse(keys.canWorkAs("shift_right", "shift"));
        assertTrue(keys.canWorkAs("fn", "fn"));
        keys.setWorksAs("fn", "shortcut", null);
        assertFalse(keys.canReset("shift_right"));
        keys.set("shift_right", Press.PRESS, TORCH);
        assertTrue(keys.canReset("shift_right"));
        keys.resetAll();
        assertEquals("ctrl", mAndroid.worksAs.get("shift_right"));
        mAndroid.worksAs.put("shift_right", "tab");
        keys.refresh();
        keys.undo();
        assertEquals("tab", mAndroid.worksAs.get("shift_right"));
        assertEquals(TORCH, keys.action("shift_right", Press.PRESS));
    }

    @Test
    public void aSlowFileBlocksNoKey() throws Exception {
        Keys keys = keys();
        byte[] file = export(keys);
        // Fails after the time limit if the lock is held meanwhile.
        Runnable press = () -> assertTimely(() -> keys.action("M", Press.SHORT));
        keys.exportTo(new OutputStream() {
            @Override
            public void write(int b) {
                press.run();
            }
        });
        keys.read(new InputStream() {
            private int mNext;

            @Override
            public int read() {
                if (mNext == 0) {
                    press.run();
                }
                return mNext < file.length ? file[mNext++] : -1;
            }
        });
    }

    private static void assertTimely(Runnable task) {
        try {
            CompletableFuture.runAsync(task).get(5, TimeUnit.SECONDS);
        } catch (InterruptedException | ExecutionException | TimeoutException e) {
            throw new AssertionError("blocked", e);
        }
    }

    @Test
    public void aRestoredListIsAnnounced() {
        keys().set("side", Press.PRESS, TORCH);
        mAndroid.table = null;
        mAndroid.changes = 0;
        keys().announce();
        assertEquals("1;249=Pr", mAndroid.table);
        assertEquals(1, mAndroid.changes);
    }

    @Test
    public void undoGoesOneStepBack() throws IOException {
        Keys keys = keys();
        keys.set("M", Press.SHORT, MAIL);
        keys.setWorksAs("shift_right", "ctrl", null);
        keys.set("shift_right", Press.PRESS, TORCH);
        keys.undo();
        assertEquals("ctrl", keys.worksAs("shift_right"));
        assertEquals("ctrl", mAndroid.worksAs.get("shift_right"));
        assertNull(mAndroid.table);
        assertFalse(keys.canUndo());

        keys.resetAll();
        assertEquals(0, count(keys));
        assertEquals(Map.of(), mAndroid.worksAs);
        keys.undo();
        assertEquals(2, count(keys));

        keys.apply(read(keys, file("")));
        assertEquals(0, count(keys));
        keys.undo();
        assertEquals(MAIL, keys().action("M", Press.SHORT));

        keys.setSearch(true);
        keys.forgetUndo();
        assertFalse(keys.canUndo());
    }

    @Test
    public void anExportComesBackAsItWas() throws IOException {
        Keys keys = keys();
        keys.set("M", Press.SHORT, MAIL);
        keys.set("M", Press.LONG, CHAT);
        keys.set("Q", Press.LONG, new Action.Contact("Zo\u00eb \"B\" \\ {[", "555 0100"));
        keys.set("side", Press.DOUBLE, new Action.Do("extra:org.example/.Tall"));
        keys.setWorksAs("fn", "shortcut", null);
        keys.setWorksAs("sym", "ptt", "org.example.radio");
        keys.setWorksAs("shift_right", "ctrl", null);
        keys.setSearch(true);
        byte[] file = export(keys);
        Shortcuts before = keys.shortcuts();
        assertFalse(new String(Files.readAllBytes(file().toPath()), StandardCharsets.UTF_8)
                .contains("ctrl"));

        keys.resetAll();
        keys.setCall(true);
        Keys.Import read = keys.read(new ByteArrayInputStream(file));
        assertEquals(0, count(keys));
        assertEquals(7, read.shortcuts());
        assertEquals(0, read.leftOut());
        assertTrue(read.contacts());
        keys.apply(read);
        assertEquals(before, keys.shortcuts());
        assertEquals("ctrl", mAndroid.worksAs.get("shift_right"));
        assertArrayEquals(file, export(keys));
    }

    @Test
    public void anImportCannotCallAtOnce() throws IOException {
        Keys keys = keys();
        keys.apply(read(keys, "{\"format\": \"open-physical-keyboard\", \"version\": 1,"
                + "\"contacts\": \"call\", \"keys\": {}}"));
        assertFalse(keys.call());
    }

    @Test
    public void anImportLeavesOutWhatThePhoneLacks() throws IOException {
        Keys keys = keys("42=shift_left", "54=shift_right", "56=alt");
        Keys.Import read = read(keys, file("""
                "M": {"short": {"app": "org.example/.A"}, "double": {"do": "torch"}},
                "side": {"press": {"do": "torch"}, "long": {"do": "lock"}},
                "fn": {"as": "shortcut"},
                "sym": {"as": "ptt", "app": "org.example"},
                "knob": {"turn": {"do": "torch"}},
                "B": {"long": {"do": "photo"}, "short": {"do": "brew_coffee"}},
                "C": {"short": {"number": "123"}},
                "recents": {"as": "tab"},
                "alt": {"as": "warp"},
                "space": {"as": "tab"}"""));
        assertEquals(13, read.shortcuts());
        assertEquals(12, read.leftOut());
        keys.apply(read);
        assertEquals(1, count(keys));
    }

    /** Android would not know what to do with it. */
    @Test
    public void anImportMakesNoKeyWhatItCannotBe() throws IOException {
        Keys keys = keys();
        Keys.Import read = read(keys, file("""
                "fn": {"as": "warp"},
                "sym": {"as": "fn"},
                "side": {"as": "ctrl"}"""));
        assertEquals(3, read.leftOut());
        keys.apply(read);
        assertEquals(Map.of(), mAndroid.worksAs);
    }

    @Test
    public void anImportLeavesAShiftKey() throws IOException {
        Keys keys = keys();
        Keys.Import read = read(keys, file("""
                "shift_left": {"as": "ctrl"},
                "shift_right": {"press": {"do": "torch"}},
                "home": {"as": "back"},
                "back": {"as": "home"}"""));
        assertEquals(4, read.shortcuts());
        assertEquals(2, read.leftOut());
        keys.apply(read);
        assertEquals("shift", keys.worksAs("shift_left"));
        assertNull(keys.action("shift_right", Press.PRESS));
        assertEquals("back", keys.worksAs("home"));
        assertEquals("home", keys.worksAs("back"));
    }

    @Test
    public void anImportThatMovesKeysLeavesOneOfEachKind() throws IOException {
        Keys keys = keys();
        keys.apply(read(keys, file("""
                "alt": {"as": "ctrl"},
                "back": {"as": "alt"}""")));
        assertEquals("alt", keys.worksAs("alt"));
        assertEquals("back", keys.worksAs("back"));

        // For another user Alt is where the main user has put it.
        mAndroid.worksAs.putAll(Map.of("alt", "ctrl", "fn", "alt"));
        mAndroid.mayRemap = false;
        keys.refresh();
        keys.apply(read(keys, file("""
                "fn": {"press": {"do": "torch"}},
                "alt": {"press": {"do": "torch"}}""")));
        assertNull(keys.action("fn", Press.PRESS));
        assertEquals("alt", keys.worksAs("fn"));
        assertEquals(TORCH, keys.action("alt", Press.PRESS));
    }

    @Test
    public void anotherUserImportsNoOtherKeys() throws IOException {
        mAndroid.worksAs.put("sym", "tab");
        mAndroid.mayRemap = false;
        Keys keys = keys();
        Keys.Import read = read(keys, file("""
                "shift_left": {"as": "ctrl"},
                "M": {"short": {"do": "torch"}}"""));
        assertEquals(2, read.shortcuts());
        assertEquals(1, read.leftOut());
        keys.apply(read);
        assertEquals(Map.of("sym", "tab"), mAndroid.worksAs);
    }

    @Test
    public void badFilesChangeNothing() throws IOException {
        Keys keys = keys();
        keys.set("M", Press.SHORT, MAIL);
        String good = new String(export(keys), StandardCharsets.UTF_8);
        for (String bad : new String[] {"", "x", "[]", "{}", "null", "\"text\"",
                good.substring(0, good.length() / 2),
                good.replace("open-physical-keyboard", "other"),
                good.replace("\"version\": 1", "\"version\": 0"),
                good.replace("\"version\": 1", "\"version\": \"one\""),
                file("""
                        "M": []"""),
                file("""
                        "M": {"short": "torch"}"""),
                file("""
                        "M": {"short": {"app": "no slash"}}"""),
                file("""
                        "M": {"long": {"number": " "}}"""),
                file("""
                        "M": {"long": {"number": "%s"}}""".formatted("1".repeat(201))),
                file("""
                        "M": {"short": {"do": "extra:x; rm"}}"""),
                file("""
                        "fn": {"as": "ptt"}"""),
                "[".repeat(100_000),
                "{\"a\":".repeat(40_000),
                file(" ".repeat(ShortcutFile.MAX_BYTES))}) {
            Keys.BadFile e = assertThrows(Keys.BadFile.class, () -> read(keys, bad));
            assertFalse(e.newer);
        }
        assertTrue(assertThrows(Keys.BadFile.class,
                () -> read(keys, good.replace("\"version\": 1", "\"version\": 2"))).newer);
        assertEquals(MAIL, keys.action("M", Press.SHORT));
        assertEquals(1, count(keys));
    }

    @Test
    public void aDamagedListStartsEmpty() throws IOException {
        Files.write(file().toPath(), new byte[] {1, 2, 3});
        assertEquals(0, count(keys()));
        assertEquals(1, mAndroid.warnings.size());
    }

    /** What is logged ends up in bug reports. */
    @Test
    public void aDamagedListIsNotLogged() throws IOException {
        Files.writeString(file().toPath(), file("""
                "A": {"long": {"contact": "Anna", "number": "555 0100"}""").replace("}}", ""));
        assertEquals(0, count(keys()));
        assertFalse(mAndroid.warnings.toString(), mAndroid.warnings.toString().contains("Anna"));
    }

    @Test
    public void onlySomeActionsRunLockedOrDark() {
        for (SystemAction system : SystemAction.values()) {
            Action action = new Action.Do(system.id);
            assertEquals(system.id, !system.id.equals("record"), action.whenLocked());
            assertEquals(system.id, List.of("torch", "silent", "vibrate", "play_pause", "next")
                    .contains(system.id), action.whenDark());
        }
        for (Action action : List.of(MAIL, ANNA, new Action.Do("record"), new Action.Do("gone"),
                new Action.Do("extra:org.example/.Tall"))) {
            assertFalse(action.whenLocked());
            assertFalse(action.whenDark());
        }
    }

    @Test
    public void lettersGoByWhatIsPrinted() {
        Phone phone = keys().phone();
        assertEquals("A", phone.nameOf(/* KEYCODE_A */ 29, /* Q on QWERTY */ 16));
        assertEquals("side", phone.nameOf(0, 249));
        assertNull(phone.nameOf(/* KEYCODE_ENTER */ 66, 28));
    }

    @Test
    public void theDescriptionOfThePhoneMustBeRight() {
        assertThrows(IllegalArgumentException.class, () -> keys("249"));
        assertThrows(IllegalArgumentException.class, () -> keys("249=turbo"));
        assertThrows(IllegalArgumentException.class, () -> keys("x=side"));
    }
}
