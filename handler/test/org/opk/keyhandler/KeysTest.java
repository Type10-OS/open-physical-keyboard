// SPDX-License-Identifier: MIT

package org.opk.keyhandler;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;

/** Presses keys with a clock of its own, and compares what runs and what Android gets back. */
public class KeysTest {
    private static final int SPACE = 57, BACK = 158, HOME = 102, SIDE = 249, FN = 251, SHIFT = 54;
    private static final int A = 30, M = 50, ENTER = 28;
    private static final Map<Integer, Integer> KEY_CODES = Map.of(SPACE, 62, BACK, 4, HOME, 3,
            SIDE, 0, FN, 119, SHIFT, 60, A, 29, M, 41, ENTER, 66);

    private static final int TIMER = 4, RESET = 5;

    private record Message(long when, long order, int what, int scanCode, int keyCode, int flags) {}

    private final List<String> mDone = new ArrayList<>();
    private final Map<Integer, Long> mDown = new HashMap<>();
    private final PriorityQueue<Message> mQueue = new PriorityQueue<>(
            Comparator.comparingLong(Message::when).thenComparingLong(Message::order));
    private long mOrder;
    private long mNow;
    private boolean mDisplayOn = true;
    private boolean mOutsideText = true;
    private boolean mBusy;

    private final KeyFilter mFilter = new KeyFilter(new KeyFilter.State() {
        @Override
        public boolean isDisplayOn() {
            return mDisplayOn;
        }

        @Override
        public boolean isOutsideText() {
            return mOutsideText;
        }
    }, (what, scanCode, keyCode, flags, time) ->
            mQueue.add(new Message(time, mOrder++, what, scanCode, keyCode, flags)));

    private final PressLogic mLogic = new PressLogic(new PressLogic.Effects() {
        @Override
        public void setTimer(long time) {
            mQueue.removeIf(message -> message.what == TIMER);
            if (time != 0) {
                mQueue.add(new Message(time, mOrder++, TIMER, 0, 0, 0));
            }
        }

        @Override
        public void run(String press) {
            mDone.add(press + "@" + mNow);
        }

        @Override
        public void vibrate() {
            mDone.add("vibrate");
        }

        @Override
        public void inject(boolean down, int scanCode, int keyCode, long downTime,
                boolean canceled) {
            mDone.add((canceled ? "cancel " : down ? "down " : "up ") + scanCode + "@" + mNow);
        }
    });

    private KeysTest table(String table) {
        mFilter.setTable(KeyTable.parse(table));
        mQueue.add(new Message(mNow, mOrder++, RESET, 0, 0, 0));
        return this;
    }

    /** Lets time pass. */
    private void at(long time) {
        while (!mBusy && !mQueue.isEmpty() && mQueue.peek().when <= time) {
            Message next = mQueue.remove();
            mNow = Math.max(mNow, next.when);
            switch (next.what) {
                case KeyFilter.OTHER -> mLogic.onOther();
                case KeyFilter.DOWN ->
                        mLogic.onDown(next.scanCode, next.keyCode, next.flags, next.when);
                case KeyFilter.UP -> mLogic.onUp(next.scanCode, next.when);
                case KeyFilter.CANCEL -> mLogic.onCancel(next.scanCode);
                case TIMER -> mLogic.onTimer();
                case RESET -> mLogic.reset(400);
                default -> throw new AssertionError();
            }
        }
        mNow = time;
    }

    /** Presses a key. Whether the apps get it. */
    private boolean down(long time, int scanCode) {
        return down(time, scanCode, false);
    }

    private boolean down(long time, int scanCode, boolean modifiers) {
        at(time);
        mDown.put(scanCode, time);
        return passes(true, scanCode, modifiers, time);
    }

    private boolean up(long time, int scanCode) {
        at(time);
        return passes(false, scanCode, false, mDown.get(scanCode));
    }

    /** As Android does: a key that is not taken is shown a second time, with the same answer. */
    private boolean passes(boolean down, int scanCode, boolean modifiers, long downTime) {
        int keyCode = KEY_CODES.get(scanCode);
        if (mFilter.take(down, false, scanCode, keyCode, modifiers, false, downTime, mNow)) {
            return false;
        }
        int before = mQueue.size();
        assertFalse(mFilter.take(down, false, scanCode, keyCode, modifiers, false, downTime, mNow));
        assertEquals(before, mQueue.size());
        return true;
    }

    /** Android ends a press, and the user releases the key later. */
    private void cancel(long time, int scanCode) {
        at(time);
        assertTrue(mFilter.take(false, false, scanCode, KEY_CODES.get(scanCode), false, true,
                mDown.get(scanCode), mNow));
    }

    private void tap(long time, int scanCode, long held) {
        down(time, scanCode);
        up(time + held, scanCode);
    }

    private void expect(String... done) {
        at(mNow + 60_000);
        assertEquals(List.of(done), mDone);
        mDone.clear();
    }

    @Test
    public void nothingIsTakenWithoutATable() {
        for (int key : KEY_CODES.keySet()) {
            assertTrue(down(1000 + key, key));
            assertTrue(up(1050 + key, key));
        }
        expect();
    }

    @Test
    public void onlyTheKeysOfTheTableAreTaken() {
        table("1;249=p");
        assertFalse(down(1000, SIDE));
        assertFalse(up(1100, SIDE));
        assertTrue(down(2000, A));
        assertTrue(up(2100, A));
        expect("249.press@1100");
    }

    @Test
    public void aPressRunsOnRelease() {
        table("1;54=p");
        tap(1000, SHIFT, 100);
        expect("54.press@1100");
        // Without a long press, holding the key is a press too.
        tap(100_000, SHIFT, 3000);
        expect("54.press@103000");
    }

    @Test
    public void aLongPressRunsAtTheHoldTime() {
        table("1;54=pl");
        tap(1000, SHIFT, 399);
        tap(2000, SHIFT, 900);
        expect("54.press@1399", "vibrate", "54.long@2400");
    }

    @Test
    public void aPressWaitsOnlyForADoublePress() {
        table("1;54=pd");
        tap(1000, SHIFT, 50);
        expect("54.press@1350");
        tap(100_000, SHIFT, 50);
        tap(100_349, SHIFT, 50);
        expect("54.double@100349");
        tap(200_000, SHIFT, 50);
        tap(200_351, SHIFT, 50);
        expect("54.press@200350", "54.press@200701");
        table("1;54=pd;251=pd");
        tap(250_000, SHIFT, 50);
        tap(250_100, FN, 50);
        expect("54.press@250100", "251.press@250450");
        tap(300_000, SHIFT, 50);
        tap(300_100, SHIFT, 50);
        tap(300_200, SHIFT, 50);
        expect("54.double@300100", "54.press@300550");
    }

    @Test
    public void anotherKeyEndsThePress() {
        table("1;54=pld");
        down(1000, SHIFT);
        assertTrue(down(1100, A));
        assertTrue(up(1150, A));
        assertFalse(up(1200, SHIFT));
        expect();
        // The first press is complete, so it runs, but no longer waits.
        tap(100_000, SHIFT, 50);
        down(100_100, A);
        expect("54.press@100100");
    }

    @Test
    public void whatIsNotSetGoesBackToAndroid() {
        table("1;158=lr;102=dr;249=pr");
        tap(1000, BACK, 100);
        expect("down 158@1100", "up 158@1100");
        tap(100_000, BACK, 1000);
        expect("vibrate", "158.long@100400");
        tap(200_000, HOME, 100);
        expect("down 102@200400", "up 102@200400");
        tap(300_000, HOME, 1000);
        expect("down 102@300400", "up 102@301000");
        tap(400_000, SIDE, 1000);
        expect("down 249@400400", "up 249@401000");
    }

    @Test
    public void androidGetsTheReleaseIfAnotherKeyTakesOver() {
        table("1;102=dr;54=p");
        down(1000, HOME);
        down(1500, SHIFT);
        up(1600, HOME);
        up(1700, SHIFT);
        expect("down 102@1400", "cancel 102@1500", "54.press@1700");
    }

    @Test
    public void spaceIsTakenOnlyOutsideText() {
        table("1;57=pdrs");
        tap(1000, SPACE, 50);
        expect("57.press@1350");
        assertTrue(down(100_000, SPACE, true));
        assertTrue(up(100_050, SPACE));
        mOutsideText = false;
        assertTrue(down(200_000, SPACE));
        // The focus moves while the key is held. The app got the press, so it gets the release.
        mOutsideText = true;
        assertTrue(up(200_050, SPACE));
        assertFalse(down(300_000, SPACE));
        mOutsideText = false;
        assertFalse(up(300_050, SPACE));
        expect("57.press@300350");
    }

    @Test
    public void withTheDisplayOffOnlyCapitalsWork() {
        table("1;249=pLr;54=pl;251=m;158=lr;30=T;50=t");
        mDisplayOn = false;
        assertTrue(down(1000, SHIFT));
        assertTrue(down(2000, BACK));
        assertTrue(down(3000, FN));
        assertTrue(down(3500, M));
        tap(4000, SIDE, 1000);
        expect("vibrate", "249.long@4400");
        tap(100_000, SIDE, 100);
        expect("down 249@100100", "up 249@100100");
        tap(200_000, A, 100);
        expect("30.down@200000", "30.up@200100");
    }

    @Test
    public void lettersRunWithTheShortcutKey() {
        table("1;251=m");
        assertFalse(down(1000, FN));
        assertFalse(down(1100, M));
        assertFalse(up(1200, M));
        assertFalse(down(2000, A));
        assertFalse(up(2900, A));
        // Only letters.
        assertTrue(down(3000, ENTER));
        assertFalse(up(3100, FN));
        assertTrue(down(3200, M));
        expect("M.short@1200", "A.long@2400");
    }

    @Test
    public void rolloverWithTheShortcutKey() {
        table("1;251=m");
        down(1000, FN);
        assertFalse(down(1100, M));
        assertFalse(up(1150, FN));
        assertTrue(down(1160, A));
        // The letter was taken, so its release is, although another key has ended the press.
        assertFalse(up(1170, M));
        assertTrue(up(1180, A));
        expect();
    }

    @Test
    public void aLostReleaseDoesNotBlockTyping() {
        table("1;251=m");
        down(1000, FN);
        for (long time = 2000; time < 11_000; time += 500) {
            assertFalse(down(time, A));
            up(time + 50, A);
        }
        assertTrue(down(11_000, A));
        assertTrue(up(11_050, A));
        // The next press works again.
        assertFalse(down(20_000, FN));
        assertFalse(down(20_100, A));
    }

    @Test
    public void pushToTalkReportsBoth() {
        table("1;251=t;54=p");
        down(1000, FN);
        assertTrue(down(1100, A));
        tap(2000, SHIFT, 100);
        up(5000, FN);
        expect("251.down@1000", "54.press@2100", "251.up@5000");
        down(100_000, FN);
        at(101_000);
        table("");
        at(102_000);
        assertFalse(up(103_000, FN));
        expect("251.down@100000", "251.up@101000");
    }

    @Test
    public void aNewTableWhileKeysAreHeld() {
        table("1;158=lr;54=p");
        down(1000, BACK);
        down(1100, SHIFT);
        at(1200);
        table("");
        assertFalse(up(1300, SHIFT));
        assertFalse(up(1400, BACK));
        expect();
        table("1;102=dr");
        down(100_000, HOME);
        at(101_000);
        table("1;54=p");
        assertFalse(up(102_000, HOME));
        expect("down 102@100400", "cancel 102@101000");
        // Held since before the table: Android repeats it, and the app gets all of it.
        table("");
        mFilter.setTable(KeyTable.EMPTY);
        table("1;54=p");
        assertFalse(mFilter.take(true, true, SHIFT, 60, false, false, 150_000, 151_000));
        assertFalse(mFilter.take(false, false, SHIFT, 60, false, false, 150_000, 152_000));
        expect();
    }

    @Test
    public void nothingOfAnOldTableRemains() {
        table("1;251=m;54=pl");
        down(1000, FN);
        table("1;54=p");
        assertTrue(down(1100, A));
        assertTrue(up(1150, A));
        up(1200, FN);
        table("1;54=pl");
        down(2000, SHIFT);
        at(2100);
        table("1;54=p");
        up(2150, SHIFT);
        tap(2200, SHIFT, 1000);
        expect("54.press@3200");
    }

    @Test
    public void aLateThreadDecidesTheSame() {
        table("1;54=pl");
        at(500);
        mBusy = true;
        tap(1000, SHIFT, 100);
        tap(2000, SHIFT, 500);
        at(5000);
        mBusy = false;
        expect("54.press@5000", "vibrate", "54.long@5000");
    }

    /** The keyboard was switched off, for example. */
    @Test
    public void aCanceledPressDoesNothing() {
        table("1;54=pld;102=dr;251=t");
        down(1000, SHIFT);
        cancel(1100, SHIFT);
        expect();
        down(100_000, HOME);
        cancel(100_500, HOME);
        expect("down 102@100400", "cancel 102@100500");
        down(200_000, FN);
        cancel(201_000, FN);
        expect("251.down@200000", "251.up@201000");
        // The next press is a new one.
        tap(300_000, SHIFT, 100);
        expect("54.press@300400");
    }

    /** While a window opens, for example, the keys before are dispatched much later. */
    @Test
    public void aPressThatIsDispatchedLateIsNotDecidedAgain() {
        table("1;251=m;57=prs");
        mOutsideText = false;
        assertTrue(down(1000, SPACE));
        assertTrue(up(1050, SPACE));
        assertTrue(down(1100, M));
        assertTrue(up(1150, M));
        mOutsideText = true;
        assertFalse(down(1200, FN));
        assertFalse(down(1300, M));
        assertFalse(mFilter.take(true, false, SPACE, 62, false, false, 1000, 1000));
        assertFalse(mFilter.take(false, false, SPACE, 62, false, false, 1000, 1050));
        assertFalse(mFilter.take(true, false, M, 41, false, false, 1100, 1100));
        assertFalse(mFilter.take(false, false, M, 41, false, false, 1100, 1150));
        assertFalse(up(1350, M));
        expect("M.short@1350");
    }

    @Test
    public void repeatsAreNotReported() {
        table("1;54=p");
        down(1000, SHIFT);
        for (int i = 0; i < 5; i++) {
            assertTrue(mFilter.take(true, i > 2, SHIFT, 60, false, false, 1000, 1500 + i));
        }
        up(2000, SHIFT);
        expect("54.press@2000");
    }

    @Test
    public void tablesThatAreNotUnderstood() {
        assertTrue(KeyTable.parse(null).isEmpty());
        assertTrue(KeyTable.parse("").isEmpty());
        for (String bad : new String[] {"1", "2;54=p", "1;", "1;54", "1;54=", "1;54=x", "1;x=p",
                "1;54=p;", "1;54=R", "1;54=M", "1;54=p=l", "p", "1" + ";54=p".repeat(17)}) {
            assertThrows(bad, IllegalArgumentException.class, () -> KeyTable.parse(bad));
        }
        assertEquals(KeyTable.PRESS | KeyTable.LONG | KeyTable.LONG << KeyTable.DARK_SHIFT
                | KeyTable.GIVE_BACK, KeyTable.parse("1;54=p;249=pLr").flags(249));
    }

    /**
     * Whatever is pressed: an app never gets half a press, letters pass unless the shortcut key is
     * held, and at the end nothing is held that Android got.
     */
    @Test
    public void randomTyping() {
        String[] tables = {"", "1;54=pld;158=lr;57=pdrs;249=pLr", "1;251=m;102=dr;57=ps",
                "1;251=t;54=d;102=lr"};
        List<Integer> keys = new ArrayList<>(KEY_CODES.keySet());
        for (int seed = 0; seed < 500; seed++) {
            Random random = new Random(seed);
            Map<Integer, Boolean> held = new HashMap<>();
            long time = mNow + 100_000;
            for (int i = 0; i < 200; i++) {
                time += 1 + random.nextInt(random.nextInt(4) == 0 ? 700 : 60);
                int key = keys.get(random.nextInt(keys.size()));
                switch (random.nextInt(40)) {
                    case 0 -> table(tables[random.nextInt(tables.length)]);
                    case 1 -> mOutsideText = !mOutsideText;
                    case 2 -> mDisplayOn = !mDisplayOn;
                    default -> {
                        if (held.containsKey(key)) {
                            assertEquals(held.remove(key), up(time, key));
                        } else {
                            boolean passes = down(time, key);
                            boolean letter = key == A || key == M;
                            assertTrue(passes || !letter || !held.getOrDefault(FN, true));
                            held.put(key, passes);
                        }
                    }
                }
            }
            for (int key : held.keySet()) {
                assertEquals(held.get(key), up(++time, key));
            }
            at(time + 60_000);
            for (int key : keys) {
                long down = mDone.stream().filter(s -> s.startsWith("down " + key + "@")).count();
                long ends = mDone.stream().filter(s -> s.startsWith("up " + key + "@")
                        || s.startsWith("cancel " + key + "@")).count();
                assertEquals(down, ends);
                assertEquals(mDone.stream().filter(s -> s.startsWith(key + ".down")).count(),
                        mDone.stream().filter(s -> s.startsWith(key + ".up")).count());
            }
            mDone.clear();
        }
    }
}
