package tsukihimemobile;

import javax.microedition.lcdui.*;
import javax.microedition.lcdui.game.*;
import javax.microedition.rms.*;
import java.io.*;
import java.util.Hashtable;
import java.util.Vector;

public class GameScreen extends GameCanvas
        implements Runnable, ScriptHost {

    private static final boolean DEV_SKIP = true;

    private static final int W = 220;
    private static final int H = 176;

    private static final int ST_LOADING = 0;
    private static final int ST_NOVEL = 1;
    private static final int ST_TITLE = 2;
    private static final int ST_CHOICE = 3;
    private static final int ST_END = 4;
    private static final int ST_SLOTS = 5;

    private static final int BOX_Y = 126;
    private static final int BOX_H = 50;
    private static final int TEXT_X = 8;
    private static final int TEXT_W = 204;
    private static final int TEXT_LINES = 3;
    private static final int LINE_STEP = 14;

    private static final int CHOICE_W = 188;
    private static final int CHOICE_ROWS = 10;
    private static final int CHOICE_H = 15;

    private static final int WAIT_CAP_MS = 250;
    private static final int FREE_MAX = 32;
    private static final int CACHE_MAX = 12;
    private static final int HISTORY_MAX = 8;
    private static final long KEY_REPEAT_MS = 800L;

    private static final int SAVE_MAGIC = 0x54534B32;
    private static final int NEW_MAGIC = 0x54534B34;
    private static final String SAVE_STORE = "tsuki_save";

    private static final int SLOT_COUNT = 5;
    private static final int AUTO_SLOT = 0;
    private static final int OLD_SLOT = 6;
    private static final int MAX_SAVE = 1048576;

    private static final String[] MENU_LABELS = {
        "Новая игра",
        "Загрузить игру",
        "Выход"
    };

    private final Midlet midlet;

    private BitmapFont font;
    private Audio audio = new Audio();
    private ScriptParser parser;

    private Image buffer;
    private Graphics vg;
    private int[] boxPixels;

    private volatile int state = ST_LOADING;
    private volatile boolean running = true;
    private volatile boolean busy;
    private volatile boolean jumping;

    private boolean restoring;
    private boolean skip;
    private boolean skipConfirm;
    private boolean soundOn = true;
    private boolean uiVisible = true;

    private final Vector history = new Vector();
    private final Hashtable heldKeys = new Hashtable();

    private Image bgImage;
    private int bgColor = 0x000033;
    private String bgPath;
    private String bgHint;

    private Image[] spr = new Image[3];
    private String[] sprPath = new String[3];

    private Image[] freeImg = new Image[FREE_MAX];
    private String[] freePath = new String[FREE_MAX];

    private int[] freeX = new int[FREE_MAX];
    private int[] freeY = new int[FREE_MAX];
    private int[] freeOrigX = new int[FREE_MAX];
    private int[] freeOrigY = new int[FREE_MAX];

    private Hashtable imgCache = new Hashtable();
    private Vector imgOrder = new Vector();

    private String bgmPath;
    private boolean bgmLoop;

    private int menuSel;

    private String remaining = "";
    private String lastRaw = "";
    private StringBuffer pageBuf = new StringBuffer();

    private boolean waiting;
    private char pending = ' ';

    private String[] choiceText;
    private int choiceSel;
    private int choiceTop;
    private int[] choiceStart;
    private Vector choiceRows = new Vector();

    private int slotSel = 1;
    private int slotReturnState;
    private boolean slotSaving;
    private boolean overwriteConfirm;
    private String[] slotInfo = new String[7];

    private String message;
    private String toastText;

    private final Object lock = new Object();

    private int[] queue = new int[32];
    private int qHead;
    private int qTail;

    private Thread engineThread;

    private static class Snapshot {
        byte[] parserState;

        String bgPath;
        String bgHint;
        int bgColor;

        String[] sprPath;
        String[] freePath;
        int[] freeOrigX;
        int[] freeOrigY;

        String bgmPath;
        boolean bgmLoop;

        String lastRaw;
        String remaining;
        String page;
        boolean waiting;
        char pending;

        int state;
        int choiceSel;
    }

    public GameScreen(Midlet midlet) {
        super(false);

        this.midlet = midlet;

        setFullScreenMode(true);

        buffer = Image.createImage(W, H);
        vg = buffer.getGraphics();

        boxPixels = new int[W * BOX_H];

        for (int i = 0; i < boxPixels.length; i++) {
            boxPixels[i] = 0xC0101018;
        }

        font = new BitmapFont();

        engineThread = new Thread(this);
        engineThread.start();
    }

    public void run() {
        try {
            message = "Loading...";
            render();

            if (!Res.init()) {
                fatal("tsuki_res folder not found");
            } else {
                parser = new ScriptParser(
                        new FileScriptSource(), this);

                int ev = parser.boot();

                message = null;

                if (ev == ScriptParser.EV_BOOTED) {
                    state = ST_NOVEL;
                    advance();
                } else if (ev == ScriptParser.EV_TITLE) {
                    enterTitle();
                } else {
                    fatal("Script boot failed");
                }
            }

        } catch (Throwable t) {
            t.printStackTrace();
            fatal("Init error: " + t);
        }

        while (running) {
            int key = 0;
            boolean have = false;

            synchronized (lock) {
                if (running && qHead == qTail) {
                    try {
                        lock.wait(skip ? 15 : 0);
                    } catch (InterruptedException ignored) {}
                }

                if (!running) break;

                if (qHead != qTail) {
                    key = queue[qHead];
                    qHead = (qHead + 1) % queue.length;
                    have = true;
                }

                busy = true;
            }

            try {
                if (!running) break;

                if (have) {
                    handleKey(key);
                } else if (skip) {
                    skipTick();
                }

            } catch (Throwable t) {
                scriptError(t);

            } finally {
                busy = false;
            }
        }

        audio.stopAll();
    }

    public Thread getEngineThread() {
        return engineThread;
    }

    private void fatal(String msg) {
        System.out.println("FATAL: " + msg);
        message = msg;
        state = ST_LOADING;
        render();
    }

    private void scriptError(Throwable t) {
        skip = false;
        skipConfirm = false;
        jumping = false;
        restoring = false;
        uiVisible = true;
        clearHistory();

        System.out.println("[ERROR] "
                + (parser == null ? "?" : parser.where())
                + ": " + t);

        t.printStackTrace();

        resetTextState();
        state = ST_END;

        pageBuf.append("ERROR: ");
        pageBuf.append(font.normalize(String.valueOf(t)));

        render();
    }

    public void stop() {
        boolean canSave;
        int originalState;

        synchronized (lock) {
            if (!running) return;

            originalState = state;

            if (originalState == ST_SLOTS) {
                originalState = slotReturnState;
            }

            canSave = !busy && !jumping && !restoring
                    && (originalState == ST_NOVEL
                    || originalState == ST_CHOICE);

            running = false;
            skip = false;

            lock.notifyAll();
        }

        if (canSave) {
            state = originalState;

            try {
                writeSlot(AUTO_SLOT, false);
            } catch (Throwable ignored) {}
        }

        audio.stopAll();
    }

    protected void keyPressed(int keyCode) {
        if (!running || jumping) return;

        Integer keyObj = new Integer(keyCode);
        long now = System.currentTimeMillis();

        synchronized (lock) {
            Long held = (Long) heldKeys.get(keyObj);

            // A held key sends repeated keyPressed events on most phones.
            // Accept one press until keyReleased (or a long pause).
            if (held != null
                    && now - held.longValue() < KEY_REPEAT_MS) {
                return;
            }

            int next = (qTail + 1) % queue.length;

            if (next == qHead) return;

            heldKeys.put(keyObj, new Long(now));

            queue[qTail] = keyCode;
            qTail = next;

            lock.notifyAll();
        }
    }

    protected void keyReleased(int keyCode) {
        synchronized (lock) {
            heldKeys.remove(new Integer(keyCode));
        }
    }

    private void handleKey(int code) {
        if (state == ST_LOADING) {
            if (message != null) midlet.quit();
            return;
        }

        int ga = 0;

        try {
            ga = getGameAction(code);
        } catch (IllegalArgumentException ignored) {}

        boolean fire = ga == FIRE
                || code == KEY_NUM5
                || code == -5
                || code == 8
                || code == 10;

        boolean up = ga == UP || code == KEY_NUM2;
        boolean down = ga == DOWN || code == KEY_NUM8;

        // 4 / joystick left / soft keys (codes -6 and -7 on most phones)
        boolean back = ga == LEFT
                || code == KEY_NUM4
                || code == -6
                || code == -7;

        if (code == KEY_NUM7) {
            toggleSound();
            return;
        }

        if (skipConfirm) {
            if (fire) {
                skipConfirm = false;
                jumpToChoice();
            } else if (code == KEY_NUM0 || back) {
                skipConfirm = false;
                render();
            }

            return;
        }

        if (state == ST_SLOTS) {
            handleSlotKey(code, up, down, fire, back);
            return;
        }

        if (code == KEY_NUM9) {
            skip = !skip && state == ST_NOVEL;
            uiVisible = true;
            render();
            return;
        }

        skip = false;

        if (DEV_SKIP && code == KEY_NUM3
                && state == ST_NOVEL) {
            skipConfirm = true;
            uiVisible = true;
            render();
            return;
        }

        if (code == KEY_STAR) {
            if (state == ST_NOVEL || state == ST_CHOICE) {
                openSlots(true);
            }
            return;
        }

        if (code == KEY_POUND) {
            openSlots(false);
            return;
        }

        if (back) {
            if (state == ST_NOVEL || state == ST_CHOICE
                    || state == ST_END) {
                rollback();
            }
            return;
        }

        if (code == KEY_NUM0) {
            if (state == ST_NOVEL || state == ST_CHOICE) {
                writeSlot(AUTO_SLOT, false);
            }

            if (state != ST_TITLE) enterTitle();
            return;
        }

        if (state == ST_TITLE) {
            if (up) {
                menuSel = (menuSel + 2) % 3;
                render();

            } else if (down) {
                menuSel = (menuSel + 1) % 3;
                render();

            } else if (fire) {
                if (menuSel == 0) {
                    startNewGame();
                } else if (menuSel == 1) {
                    openSlots(false);
                } else {
                    midlet.quit();
                }
            }

            return;
        }

        if (state == ST_CHOICE) {
            if (up) {
                moveChoice(-1);
            } else if (down) {
                moveChoice(1);
            } else if (fire) {
                pickChoice();
            }

            return;
        }

        if (code == KEY_NUM1) {
            uiVisible = !uiVisible;
            render();
            return;
        }

        if (fire || up) {
            if (!uiVisible) {
                uiVisible = true;
                render();
            } else {
                onFire();
            }
        }
    }

    private void toggleSound() {
        soundOn = !soundOn;
        audio.setEnabled(soundOn);

        if (soundOn && bgmPath != null && bgmLoop) {
            bgm(bgmPath, true);
        }

        toast(soundOn ? "Звук вкл" : "Звук выкл");
    }

    private void skipTick() {
        if (state == ST_NOVEL) {
            onFire();
        } else {
            skip = false;
        }
    }

    private void onFire() {
        if (state == ST_END) {
            enterTitle();
            return;
        }

        if (state != ST_NOVEL) return;

        if (waiting) {
            waiting = false;

            if (pending == '\\' || pending == 'm') {
                clearWindow();
            }

            pending = ' ';
        }

        advance();
    }

    private void advance() {
        try {
            int guard = 0;

            while (running) {
                if (++guard > 200000) {
                    throw new RuntimeException("Event loop");
                }

                if (remaining.length() > 0) {
                    if (processText()) break;
                    continue;
                }

                int ev = parser.next();

                if (ev == ScriptParser.EV_TEXT) {
                    lastRaw = parser.getText();
                    remaining = font.normalize(lastRaw);

                } else if (ev == ScriptParser.EV_CHOICE) {
                    startChoice();
                    pushSnapshot();
                    return;

                } else if (ev == ScriptParser.EV_TITLE) {
                    enterTitle();
                    return;

                } else if (ev == ScriptParser.EV_END) {
                    state = ST_END;
                    skip = false;
                    uiVisible = true;

                    resetTextState();
                    pageBuf.append("--- END ---");

                    break;
                }
            }

        } catch (Throwable t) {
            scriptError(t);
            return;
        }

        if (state == ST_NOVEL) {
            pushSnapshot();
        }

        render();
    }

    private void jumpToChoice() {
        if (!DEV_SKIP || jumping || state != ST_NOVEL) {
            return;
        }

        skip = false;
        skipConfirm = false;
        jumping = true;
        uiVisible = true;

        audio.stopAll();

        resetTextState();
        render();

        int steps = 0;
        int event = -1;

        long started = System.currentTimeMillis();

        try {
            while (running) {
                if (++steps > 100000) {
                    throw new RuntimeException("DEV skip limit");
                }

                event = parser.next();

                if (event == ScriptParser.EV_TEXT
                        || event == ScriptParser.EV_BOOTED) {
                    continue;
                }

                break;
            }

            jumping = false;

            if (!running) return;

            System.out.println("[DEV] Events: " + steps
                    + " Time: "
                    + (System.currentTimeMillis() - started)
                    + " ms At: " + parser.where());

            if (event == ScriptParser.EV_CHOICE) {
                restoreVisuals();
                startChoice();
                pushSnapshot();
                return;
            }

            if (event == ScriptParser.EV_TITLE) {
                enterTitle();
                return;
            }

            if (event == ScriptParser.EV_END) {
                restoreVisuals();

                state = ST_END;
                resetTextState();

                pageBuf.append("--- END ---");

                render();
                return;
            }

        } catch (Throwable t) {
            scriptError(t);

        } finally {
            jumping = false;

            synchronized (lock) {
                qHead = qTail;
            }
        }
    }

    private void clearHistory() {
        history.removeAllElements();
    }

    private void pushSnapshot() {
        if (parser == null || restoring || jumping || !running) {
            return;
        }

        if (state != ST_NOVEL && state != ST_CHOICE) {
            return;
        }

        try {
            Snapshot s = new Snapshot();

            s.parserState = parser.saveState(false);

            s.bgPath = bgPath;
            s.bgHint = bgHint;
            s.bgColor = bgColor;

            s.sprPath = new String[] {
                sprPath[0], sprPath[1], sprPath[2]
            };

            s.freePath = new String[FREE_MAX];
            s.freeOrigX = new int[FREE_MAX];
            s.freeOrigY = new int[FREE_MAX];

            System.arraycopy(freePath, 0, s.freePath, 0, FREE_MAX);
            System.arraycopy(freeOrigX, 0, s.freeOrigX, 0, FREE_MAX);
            System.arraycopy(freeOrigY, 0, s.freeOrigY, 0, FREE_MAX);

            s.bgmPath = bgmPath;
            s.bgmLoop = bgmLoop;

            s.lastRaw = lastRaw;
            s.remaining = remaining;
            s.page = pageBuf.toString();
            s.waiting = waiting;
            s.pending = pending;

            s.state = state;
            s.choiceSel = choiceSel;

            if (history.size() >= HISTORY_MAX) {
                history.removeElementAt(0);
            }

            history.addElement(s);

        } catch (Throwable t) {
            System.out.println("[HIST] " + t);
        }
    }

    private void rollback() {
        if (parser == null || restoring || jumping) return;

        if (state != ST_NOVEL && state != ST_CHOICE
                && state != ST_END) {
            return;
        }

        if (history.size() == 0) return;

        int index;

        if (state == ST_END) {
            index = history.size() - 1;
        } else {
            index = history.size() - 2;
        }

        if (index < 0) return;

        Snapshot s = (Snapshot) history.elementAt(index);

        if (restoreSnapshot(s)) {
            while (history.size() > index + 1) {
                history.removeElementAt(history.size() - 1);
            }
        }
    }

    private boolean restoreSnapshot(Snapshot s) {
        skip = false;
        skipConfirm = false;
        uiVisible = true;

        ScriptParser candidate;

        restoring = true;

        try {
            candidate = new ScriptParser(
                    new FileScriptSource(), this);

            if (candidate.boot() != ScriptParser.EV_BOOTED) {
                throw new IOException("Parser boot failed");
            }

            if (!candidate.loadState(s.parserState)) {
                throw new IOException("Invalid parser state");
            }

        } catch (Throwable t) {
            System.out.println("[BACK] " + t);
            return false;

        } finally {
            restoring = false;
        }

        parser = candidate;

        audio.stopAll();

        clearChoice();
        clearVisuals();
        resetTextState();

        bgPath = s.bgPath;
        bgHint = s.bgHint;
        bgColor = s.bgColor;

        for (int i = 0; i < 3; i++) {
            sprPath[i] = s.sprPath[i];
        }

        for (int i = 0; i < FREE_MAX; i++) {
            freePath[i] = s.freePath[i];
            freeOrigX[i] = s.freeOrigX[i];
            freeOrigY[i] = s.freeOrigY[i];
        }

        bgmPath = s.bgmPath;
        bgmLoop = s.bgmLoop;

        restoreVisuals();

        lastRaw = s.lastRaw;
        remaining = s.remaining;

        if (s.page != null) {
            pageBuf.append(s.page);
        }

        waiting = s.waiting;
        pending = s.pending;

        state = ST_NOVEL;

        if (parser.hasChoice()) {
            startChoice();

            choiceSel = s.choiceSel;

            if (choiceSel < 0 || choiceSel >= choiceText.length) {
                choiceSel = 0;
            }

            choiceTop = choiceStart[choiceSel];
            clampChoiceTop();
            render();

        } else {
            render();
        }

        return true;
    }

    private boolean processText() {
        while (remaining.length() > 0) {
            int stop = -1;
            char cmd = ' ';

            for (int i = 0; i < remaining.length(); i++) {
                char c = remaining.charAt(i);

                if (c == '@' || c == '\\') {
                    stop = i;
                    cmd = c;
                    break;
                }
            }

            String seg = stop < 0
                    ? remaining
                    : remaining.substring(0, stop);

            String rest = stop < 0
                    ? ""
                    : remaining.substring(stop + 1);

            appendText(seg);

            Vector rows = wrapAll(pageBuf.toString());

            if (rows.size() > TEXT_LINES) {
                StringBuffer keep = new StringBuffer();
                StringBuffer over = new StringBuffer();

                for (int i = 0; i < TEXT_LINES; i++) {
                    if (i > 0) keep.append('\n');

                    keep.append((String) rows.elementAt(i));
                }

                for (int i = TEXT_LINES; i < rows.size(); i++) {
                    if (over.length() > 0) over.append(' ');

                    over.append((String) rows.elementAt(i));
                }

                pageBuf.setLength(0);
                pageBuf.append(keep.toString());

                if (stop >= 0) over.append(cmd);

                over.append(rest);

                remaining = over.toString();

                waiting = true;
                pending = 'm';

                return true;
            }

            remaining = rest;

            if (stop >= 0) {
                waiting = true;
                pending = cmd;
                return true;
            }
        }

        return false;
    }

    private void appendText(String seg) {
        int i = 0;
        int n = seg.length();

        while (i < n) {
            char c = seg.charAt(i);

            if (c == '\n') {
                int len = pageBuf.length();

                if (len > 0 && pageBuf.charAt(len - 1) != '\n') {
                    pageBuf.append('\n');
                }

                i++;

            } else if (c == ' ' || c == '\t') {
                while (i < n && (seg.charAt(i) == ' '
                        || seg.charAt(i) == '\t')) {
                    i++;
                }

                int len = pageBuf.length();

                if (len > 0) {
                    char last = pageBuf.charAt(len - 1);

                    if (last != ' ' && last != '\n') {
                        pageBuf.append(' ');
                    }
                }

            } else {
                pageBuf.append(c);
                i++;
            }
        }
    }

    private Vector wrapAll(String s) {
        return wrapWidth(s, TEXT_W);
    }

    private Vector wrap(String s) {
        return wrapWidth(s, TEXT_W);
    }

    private Vector wrapWidth(String s, int maxWidth) {
        Vector result = new Vector();

        int pos = 0;
        int len = s.length();

        while (pos < len) {
            while (pos < len) {
                char c = s.charAt(pos);

                if (c != ' ' && c != '\n'
                        && c != '\r' && c != '\t') {
                    break;
                }

                pos++;
            }

            if (pos >= len) break;

            int end = pos;
            int width = 0;
            int space = -1;

            while (end < len) {
                char c = s.charAt(end);

                if (c == '\n' || c == '\r') break;

                int cw = font.getCharWidth(c);

                if (width + cw > maxWidth) break;

                if (c == ' ') space = end;

                width += cw;
                end++;
            }

            int cut = end;

            if (end < len) {
                char c = s.charAt(end);

                if (c != ' ' && c != '\n'
                        && c != '\r' && space > pos) {
                    cut = space;
                }
            }

            if (cut <= pos) cut = pos + 1;

            result.addElement(s.substring(pos, cut).trim());

            pos = cut;
        }

        return result;
    }

    private void clearWindow() {
        pageBuf.setLength(0);
    }

    private void resetTextState() {
        clearWindow();
        remaining = "";
        waiting = false;
        pending = ' ';
    }

    private void startChoice() {
        String[] source = parser.getChoices();

        skip = false;
        skipConfirm = false;
        uiVisible = true;

        if (source == null || source.length == 0) {
            throw new RuntimeException("Empty choice");
        }

        choiceText = new String[source.length];
        choiceStart = new int[source.length + 1];

        choiceRows.removeAllElements();

        choiceSel = 0;
        choiceTop = 0;

        for (int i = 0; i < source.length; i++) {
            choiceText[i] = font.normalize(source[i]);

            choiceStart[i] = choiceRows.size();

            Vector rows = wrapWidth(choiceText[i], CHOICE_W);

            for (int j = 0; j < rows.size(); j++) {
                choiceRows.addElement(rows.elementAt(j));
            }

            if (choiceRows.size() == choiceStart[i]) {
                choiceRows.addElement(" ");
            }
        }

        choiceStart[source.length] = choiceRows.size();

        state = ST_CHOICE;
        render();
    }

    private void moveChoice(int dir) {
        if (choiceText == null) return;

        int n = choiceText.length;
        int first = choiceStart[choiceSel];
        int end = choiceStart[choiceSel + 1];

        if (dir > 0 && end > choiceTop + CHOICE_ROWS) {
            choiceTop++;
            render();
            return;
        }

        if (dir < 0 && first < choiceTop) {
            choiceTop--;
            render();
            return;
        }

        choiceSel = (choiceSel + dir + n) % n;

        first = choiceStart[choiceSel];
        end = choiceStart[choiceSel + 1];

        if (end - first > CHOICE_ROWS) {
            choiceTop = dir > 0 ? first : end - CHOICE_ROWS;
        } else {
            if (first < choiceTop) choiceTop = first;

            if (end > choiceTop + CHOICE_ROWS) {
                choiceTop = end - CHOICE_ROWS;
            }
        }

        clampChoiceTop();
        render();
    }

    private void clampChoiceTop() {
        int max = choiceRows.size() - CHOICE_ROWS;

        if (choiceTop > max) choiceTop = max;
        if (choiceTop < 0) choiceTop = 0;
    }

    private void clearChoice() {
        choiceText = null;
        choiceStart = null;
        choiceRows.removeAllElements();
        choiceSel = 0;
        choiceTop = 0;
    }

    private void pickChoice() {
        int selected = choiceSel;

        // Remember which option was picked, so "back" returns
        // to the choice with the same option highlighted.
        if (history.size() > 0) {
            Snapshot top = (Snapshot) history.elementAt(
                    history.size() - 1);

            if (top.state == ST_CHOICE) {
                top.choiceSel = selected;
            }
        }

        if (DEV_SKIP) {
            System.out.println("[CHOICE] " + (selected + 1)
                    + ": " + choiceText[selected]);
        }

        parser.choose(selected);

        clearChoice();

        state = ST_NOVEL;

        resetTextState();
        advance();
    }

    private void enterTitle() {
        state = ST_TITLE;
        skip = false;
        skipConfirm = false;
        jumping = false;
        uiVisible = true;

        menuSel = 0;

        clearHistory();
        clearChoice();
        resetTextState();
        clearVisuals();

        audio.stopAll();

        bgmPath = null;
        bgmLoop = false;

        background("title1", "title");

        render();
    }

    private void startNewGame() {
        skip = false;
        skipConfirm = false;
        jumping = false;
        uiVisible = true;

        lastRaw = "";

        clearHistory();

        audio.stopAll();

        bgmPath = null;
        bgmLoop = false;

        clearChoice();
        clearVisuals();
        resetTextState();

        int ev = parser.newGame();

        state = ST_NOVEL;

        if (ev == ScriptParser.EV_TITLE) {
            enterTitle();
            return;
        }

        if (ev == ScriptParser.EV_END) {
            state = ST_END;
            pageBuf.append("--- END ---");
            render();
            return;
        }

        advance();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String nullable(String s) {
        return s == null || s.length() == 0 ? null : s;
    }

    private String storeName(int slot) {
        if (slot == OLD_SLOT) return SAVE_STORE;
        if (slot == AUTO_SLOT) return "tsuki_auto";

        return "tsuki_slot" + slot;
    }

    private byte[] readSlot(int slot) {
        RecordStore rs = null;
        RecordEnumeration re = null;

        try {
            rs = RecordStore.openRecordStore(
                    storeName(slot), false);

            if (rs.getNumRecords() == 0) return null;

            re = rs.enumerateRecords(null, null, false);

            if (!re.hasNextElement()) return null;

            int id = re.nextRecordId();
            int size = rs.getRecordSize(id);

            if (size <= 0 || size > MAX_SAVE) return null;

            return rs.getRecord(id);

        } catch (RecordStoreNotFoundException e) {
            return null;

        } catch (Exception e) {
            System.out.println("[SAVE] Read error: " + e);
            return null;

        } finally {
            try {
                if (re != null) re.destroy();
            } catch (Exception ignored) {}

            try {
                if (rs != null) rs.closeRecordStore();
            } catch (Exception ignored) {}
        }
    }

    private String savePreview() {
        String s;

        if (state == ST_CHOICE && choiceText != null) {
            s = choiceText[choiceSel];
        } else {
            s = pageBuf.toString();
        }

        s = s.replace('\n', ' ').replace('\r', ' ').trim();

        if (s.length() == 0) s = parser.where();

        if (s.length() > 70) {
            s = s.substring(0, 70);
        }

        return s;
    }

    private void writeSlot(int slot, boolean showToast) {
        if (parser == null || jumping || restoring) return;
        if (slot < 0 || slot > SLOT_COUNT) return;

        if (state != ST_NOVEL && state != ST_CHOICE) {
            return;
        }

        RecordStore rs = null;
        RecordEnumeration re = null;
        boolean success = false;

        try {
            byte[] ps = parser.saveState();

            ByteArrayOutputStream bo =
                    new ByteArrayOutputStream(ps.length + 1024);

            DataOutputStream d = new DataOutputStream(bo);

            d.writeInt(NEW_MAGIC);
            d.writeUTF(savePreview());

            d.writeInt(ps.length);
            d.write(ps);

            d.writeUTF(nz(bgPath));
            d.writeUTF(nz(bgHint));
            d.writeInt(bgColor);

            for (int i = 0; i < 3; i++) {
                d.writeUTF(nz(sprPath[i]));
            }

            d.writeUTF(nz(bgmPath));
            d.writeBoolean(bgmLoop);

            d.writeUTF(nz(lastRaw));
            d.writeUTF(nz(remaining));
            d.writeUTF(pageBuf.toString());

            d.writeBoolean(waiting);
            d.writeChar(pending);

            d.writeInt(state);
            d.writeInt(choiceSel);

            for (int i = 0; i < FREE_MAX; i++) {
                d.writeUTF(nz(freePath[i]));
                d.writeInt(freeOrigX[i]);
                d.writeInt(freeOrigY[i]);
            }

            d.flush();

            byte[] all = bo.toByteArray();

            if (all.length > MAX_SAVE) {
                throw new IOException("Save too large");
            }

            rs = RecordStore.openRecordStore(
                    storeName(slot), true);

            if (rs.getNumRecords() == 0) {
                rs.addRecord(all, 0, all.length);
            } else {
                re = rs.enumerateRecords(null, null, false);

                int id = re.nextRecordId();

                rs.setRecord(id, all, 0, all.length);
            }

            success = true;

            System.out.println("[SAVE] Slot " + slot
                    + " " + parser.where()
                    + " " + all.length + " bytes");

        } catch (Throwable t) {
            System.out.println("[SAVE] Error: " + t);

        } finally {
            try {
                if (re != null) re.destroy();
            } catch (Exception ignored) {}

            try {
                if (rs != null) rs.closeRecordStore();
            } catch (Exception ignored) {}
        }

        if (showToast) {
            toast(success ? "Сохранено" : "Ошибка сохранения");
        }
    }

    private void loadSlot(int slot) {
        byte[] all = readSlot(slot);

        if (all == null) {
            toast("Нет сохранения");
            return;
        }

        try {
            DataInputStream d = new DataInputStream(
                    new ByteArrayInputStream(all));

            int magic = d.readInt();

            boolean old = magic == SAVE_MAGIC;

            if (!old && magic != NEW_MAGIC) {
                toast("Неверный формат");
                return;
            }

            if (!old) d.readUTF();

            int len = d.readInt();

            if (len <= 0 || len > all.length || len > MAX_SAVE) {
                throw new IOException("Bad parser state size");
            }

            byte[] ps = new byte[len];

            d.readFully(ps);

            String sbg = d.readUTF();
            String shint = d.readUTF();

            int scol = d.readInt();

            String[] ssp = new String[3];

            for (int i = 0; i < 3; i++) {
                ssp[i] = d.readUTF();
            }

            String sbgm = d.readUTF();

            boolean sloop = d.readBoolean();

            String sraw = d.readUTF();

            String sremaining = "";
            String spage = "";
            boolean swait = false;
            char spend = ' ';

            int sstate = ST_NOVEL;
            int ssel = 0;

            String[] sf = new String[FREE_MAX];

            int[] sx = new int[FREE_MAX];
            int[] sy = new int[FREE_MAX];

            if (!old) {
                sremaining = d.readUTF();
                spage = d.readUTF();

                swait = d.readBoolean();
                spend = d.readChar();

                sstate = d.readInt();
                ssel = d.readInt();

                if (sstate != ST_NOVEL
                        && sstate != ST_CHOICE) {
                    throw new IOException("Invalid screen state");
                }

                if (spend != ' ' && spend != '@'
                        && spend != '\\' && spend != 'm') {
                    throw new IOException("Invalid text state");
                }

                for (int i = 0; i < FREE_MAX; i++) {
                    sf[i] = d.readUTF();
                    sx[i] = d.readInt();
                    sy[i] = d.readInt();
                }
            }

            ScriptParser candidate;

            restoring = true;

            try {
                candidate = new ScriptParser(
                        new FileScriptSource(), this);

                if (candidate.boot() != ScriptParser.EV_BOOTED) {
                    throw new IOException("Parser boot failed");
                }

                if (!candidate.loadState(ps)) {
                    throw new IOException("Invalid parser state");
                }

            } finally {
                restoring = false;
            }

            if (!old && ((sstate == ST_CHOICE)
                    != candidate.hasChoice())) {
                throw new IOException("Choice state mismatch");
            }

            if (candidate.hasChoice()) {
                String[] options = candidate.getChoices();

                if (options == null || options.length == 0
                        || ssel < 0 || ssel >= options.length) {
                    throw new IOException("Invalid choice");
                }
            }

            parser = candidate;

            audio.stopAll();

            skip = false;
            skipConfirm = false;
            jumping = false;
            uiVisible = true;

            clearHistory();

            clearChoice();
            clearVisuals();
            resetTextState();

            bgPath = nullable(sbg);
            bgHint = nullable(shint);
            bgColor = scol;

            for (int i = 0; i < 3; i++) {
                sprPath[i] = nullable(ssp[i]);
            }

            bgmPath = nullable(sbgm);
            bgmLoop = sloop;

            for (int i = 0; i < FREE_MAX; i++) {
                freePath[i] = nullable(sf[i]);
                freeOrigX[i] = sx[i];
                freeOrigY[i] = sy[i];
            }

            restoreVisuals();

            lastRaw = sraw;
            state = ST_NOVEL;

            if (parser.hasChoice()) {
                startChoice();

                choiceSel = ssel;
                choiceTop = choiceStart[choiceSel];

                clampChoiceTop();
                render();
                pushSnapshot();

            } else if (old) {
                remaining = font.normalize(sraw);
                advance();

            } else {
                remaining = sremaining;

                pageBuf.append(spage);

                waiting = swait;
                pending = spend;

                render();
                pushSnapshot();
            }

            System.out.println("[LOAD] Slot " + slot
                    + " " + parser.where());

            toast("Загружено");

        } catch (Throwable t) {
            restoring = false;

            System.out.println("[LOAD] Error: " + t);
            t.printStackTrace();

            toast("Ошибка загрузки");
        }
    }

    private void openSlots(boolean saving) {
        skip = false;
        skipConfirm = false;

        slotReturnState = state;
        slotSaving = saving;

        overwriteConfirm = false;
        slotSel = 1;

        for (int i = 0; i <= OLD_SLOT; i++) {
            slotInfo[i] = null;

            if (saving && (i == AUTO_SLOT || i == OLD_SLOT)) {
                continue;
            }

            byte[] data = readSlot(i);

            if (data == null) continue;

            try {
                DataInputStream d = new DataInputStream(
                        new ByteArrayInputStream(data));

                int magic = d.readInt();

                if (magic == NEW_MAGIC) {
                    slotInfo[i] = font.normalize(d.readUTF());
                } else if (magic == SAVE_MAGIC) {
                    slotInfo[i] = "Старое сохранение";
                } else {
                    slotInfo[i] = "Повреждено";
                }

            } catch (Exception e) {
                slotInfo[i] = "Повреждено";
            }
        }

        state = ST_SLOTS;
        render();
    }

    private void handleSlotKey(int code, boolean up,
            boolean down, boolean fire, boolean back) {

        if (code == KEY_NUM0 || back) {
            if (overwriteConfirm) {
                overwriteConfirm = false;
            } else {
                state = slotReturnState;
            }

            render();
            return;
        }

        if (overwriteConfirm) {
            if (fire) {
                overwriteConfirm = false;

                state = slotReturnState;

                writeSlot(slotSel, true);
                render();
            }

            return;
        }

        int first = slotSaving ? 1 : 0;

        int last = slotSaving ? SLOT_COUNT
                : (slotInfo[OLD_SLOT] == null
                ? SLOT_COUNT : OLD_SLOT);

        if (up || down) {
            slotSel += up ? -1 : 1;

            if (slotSel < first) slotSel = last;
            if (slotSel > last) slotSel = first;

            render();
            return;
        }

        if (!fire) return;

        if (slotSaving) {
            if (slotInfo[slotSel] != null) {
                overwriteConfirm = true;
                render();
            } else {
                state = slotReturnState;

                writeSlot(slotSel, true);
                render();
            }

        } else {
            if (slotInfo[slotSel] == null) {
                toast("Пустой слот");
                return;
            }

            loadSlot(slotSel);
        }
    }

    public void background(String path, String hint) {
        if (restoring || !running) return;

        if (jumping) {
            bgPath = path;
            bgHint = hint;
            bgImage = null;
            return;
        }

        Image im = loadImage(path,
                hint == null ? "bg" : hint);

        if (im == null) {
            System.out.println("background missing: " + path);
            return;
        }

        bgImage = im;
        bgPath = path;
        bgHint = hint;
    }

    public void backgroundColor(int rgb) {
        if (restoring) return;

        bgImage = null;
        bgPath = null;
        bgHint = null;
        bgColor = rgb;
    }

    public void sprite(String path, char pos) {
        if (restoring || !running) return;

        int slot = pos == 'l' ? 0 : pos == 'r' ? 2 : 1;

        if (jumping) {
            spr[slot] = null;
            sprPath[slot] = path;
            return;
        }

        Image im = loadPicture(path, "tachi");

        if (im == null) {
            System.out.println("sprite missing: " + path);
            return;
        }

        spr[slot] = im;
        sprPath[slot] = path;
    }

    public void clearSprite(char pos) {
        if (restoring) return;

        if (pos == 'a') {
            clearSprites();
            return;
        }

        int slot = pos == 'l' ? 0 : pos == 'r' ? 2 : 1;

        spr[slot] = null;
        sprPath[slot] = null;
    }

    public void freeSprite(int id, String path, int x, int y) {
        if (restoring || !running) return;
        if (id < 0 || id >= FREE_MAX) return;

        freePath[id] = path;
        freeOrigX[id] = x;
        freeOrigY[id] = y;

        if (jumping) {
            freeImg[id] = null;
            return;
        }

        Image im = loadPicture(path, "word");

        if (im == null) {
            System.out.println("sprite missing: " + path);

            freeImg[id] = null;
            freePath[id] = null;

            return;
        }

        freeImg[id] = im;

        freeX[id] = x * W / 640;
        freeY[id] = y * sceneBottom() / 480;
    }

    public void clearFreeSprite(int id) {
        if (restoring) return;

        if (id < 0) {
            for (int i = 0; i < FREE_MAX; i++) {
                freeImg[i] = null;
                freePath[i] = null;
            }

        } else if (id < FREE_MAX) {
            freeImg[id] = null;
            freePath[id] = null;
        }
    }

    public void bgm(String path, boolean loop) {
        if (restoring || !running || path == null) return;

        if (jumping) {
            bgmPath = path;
            bgmLoop = loop;
            return;
        }

        String name = path.trim();

        if (name.startsWith("*")) {
            int n = 0;

            for (int i = 1; i < name.length(); i++) {
                char c = name.charAt(i);

                if (c < '0' || c > '9') break;

                n = n * 10 + c - '0';
            }

            name = "track" + (n < 10 ? "0" : "") + n;
        }

        String rel = Res.find(name, "tracks");

        if (rel == null) {
            System.out.println("music missing: " + path);
            return;
        }

        bgmPath = path;
        bgmLoop = loop;

        audio.playBgm(rel, loop);
    }

    public void bgmStop() {
        if (restoring) return;

        bgmPath = null;
        bgmLoop = false;

        if (!jumping) audio.stopBgm();
    }

    public void se(String path, boolean loop) {
        if (restoring || jumping || !running) return;

        String rel = Res.find(path, "samples");

        if (rel == null) {
            System.out.println("sound missing: " + path);
            return;
        }

        audio.playSe(rel, loop);
    }

    public void seStop() {
        if (restoring || jumping) return;

        audio.stopSe();
    }

    public void clearText() {
        if (!restoring) resetTextState();
    }

    public void sleep(int ms) {
        if (skip || jumping || restoring || !running) return;
        if (ms <= 0) return;

        render();

        try {
            Thread.sleep(ms > WAIT_CAP_MS ? WAIT_CAP_MS : ms);
        } catch (InterruptedException ignored) {}
    }

    public void log(String msg) {
        System.out.println(msg);
    }

    private void clearSprites() {
        for (int i = 0; i < 3; i++) {
            spr[i] = null;
            sprPath[i] = null;
        }

        clearFreeSprite(-1);
    }

    private void clearVisuals() {
        bgImage = null;
        bgPath = null;
        bgHint = null;
        bgColor = 0x000033;

        clearSprites();
    }

    private void restoreVisuals() {
        bgImage = null;

        if (bgPath != null) {
            bgImage = loadImage(bgPath,
                    bgHint == null ? "bg" : bgHint);
        }

        for (int i = 0; i < 3; i++) {
            spr[i] = null;

            if (sprPath[i] != null) {
                spr[i] = loadPicture(sprPath[i], "tachi");
            }
        }

        for (int i = 0; i < FREE_MAX; i++) {
            freeImg[i] = null;

            if (freePath[i] != null) {
                freeImg[i] = loadPicture(freePath[i], "word");

                freeX[i] = freeOrigX[i] * W / 640;
                freeY[i] = freeOrigY[i] * sceneBottom() / 480;
            }
        }

        if (bgmPath != null && bgmLoop) {
            bgm(bgmPath, true);
        }
    }

    private Image loadImage(String path, String hint) {
        return loadPicture(path, hint, false);
    }

    private Image loadPicture(String path, String hint) {
        if (path == null) return null;

        return loadPicture(path, hint,
                path.trim().startsWith(":a;"));
    }

    private Image loadPicture(String path,
            String hint, boolean alpha) {

        if (path == null || path.length() == 0) return null;

        String rel = Res.find(path, hint);

        if (rel == null) return null;

        String key = alpha ? rel + "|a" : rel;

        Image im = (Image) imgCache.get(key);

        if (im != null) return im;

        if (imgOrder.size() >= CACHE_MAX) {
            Object old = imgOrder.elementAt(0);

            imgOrder.removeElementAt(0);
            imgCache.remove(old);
        }

        try {
            byte[] data = Res.readAll(rel);

            if (data == null) return null;

            im = Image.createImage(data, 0, data.length);

            data = null;

            if (alpha && im.getWidth() >= 2) {
                im = mergeAlpha(im);
            }

            imgCache.put(key, im);
            imgOrder.addElement(key);

            return im;

        } catch (OutOfMemoryError e) {
            imgCache.clear();
            imgOrder.removeAllElements();

            System.out.println("[IMAGE] Low memory: " + rel);

            return null;

        } catch (Exception e) {
            System.out.println("bad image " + rel + ": " + e);
            return null;
        }
    }

    private Image mergeAlpha(Image im) {
        int w = im.getWidth();
        int h = im.getHeight();
        int hw = w / 2;

        if (hw <= 0 || h <= 0) return im;

        int[] row = new int[w];
        int[] dst = new int[hw * h];

        for (int y = 0; y < h; y++) {
            im.getRGB(row, 0, w, 0, y, w, 1);

            int offset = y * hw;

            for (int x = 0; x < hw; x++) {
                int mask = 255 - (row[hw + x] & 255);

                dst[offset + x] = (mask << 24)
                        | (row[x] & 0x00FFFFFF);
            }
        }

        return Image.createRGBImage(dst, hw, h, true);
    }

    private int sceneBottom() {
        if (bgImage != null) {
            int bh = bgImage.getHeight();

            if (bh >= 100 && bh <= H) return bh;
        }

        return 165;
    }

    private void toast(String s) {
        toastText = font.normalize(s);

        render();

        try {
            Thread.sleep(650);
        } catch (InterruptedException ignored) {}

        toastText = null;

        render();
    }

    private synchronized void render() {
        if (vg == null || !running) return;

        vg.setColor(bgColor);
        vg.fillRect(0, 0, W, H);

        if (message != null) {
            vg.setColor(0x000000);
            vg.fillRect(0, 0, W, H);

            drawCentered(message, H / 2 - 6);
            blit();

            return;
        }

        if (bgImage != null) {
            vg.drawImage(bgImage, 0, 0,
                    Graphics.TOP | Graphics.LEFT);
        }

        if (state == ST_TITLE) {
            drawTitle();

        } else if (state == ST_SLOTS) {
            if (slotReturnState == ST_TITLE) {
                drawTitle();
            } else {
                drawSprites();
            }

            drawSlots();

        } else {
            drawSprites();

            if (state == ST_CHOICE) {
                drawChoices();

            } else if (uiVisible) {
                drawTextBox();
            }
        }

        if (skipConfirm) {
            drawDialog("Пропустить до выбора?",
                    "5 - Да    0 - Нет");
        }

        if (skip || jumping) {
            int x = W - 24;

            vg.setColor(0x101522);
            vg.fillRect(x - 2, 2, 24, 15);

            vg.setColor(jumping ? 0xFFD060 : 0xFFFFFF);

            vg.fillTriangle(
                    x + 1, 5,
                    x + 1, 13,
                    x + 9, 9);

            vg.fillTriangle(
                    x + 10, 5,
                    x + 10, 13,
                    x + 18, 9);
        }

        if (toastText != null) {
            vg.setColor(0x000000);
            vg.fillRect(0, 0, W, 17);

            font.drawString(vg, toastText, 5, 2);
        }

        blit();
    }

    private void drawTitle() {
        int bw = 144;
        int bh = 19;

        int x = (W - bw) / 2;
        int y0 = 101;

        for (int i = 0; i < MENU_LABELS.length; i++) {
            int y = y0 + i * 23;

            boolean selected = i == menuSel;

            vg.setColor(selected ? 0x344B82 : 0x101522);
            vg.fillRect(x, y, bw, bh);

            vg.setColor(selected ? 0xFFFFFF : 0x7484A0);
            vg.drawRect(x, y, bw - 1, bh - 1);

            String label = font.normalize(MENU_LABELS[i]);

            int tx = (W - font.getStringWidth(label)) / 2;
            int ty = y + (bh - font.getLineHeight()) / 2;

            font.drawString(vg, label, tx, ty);

            if (selected) {
                vg.setColor(0xFFFFFF);

                vg.fillTriangle(
                        x + 6, y + 5,
                        x + 6, y + 13,
                        x + 11, y + 9);

                vg.fillTriangle(
                        x + bw - 7, y + 5,
                        x + bw - 7, y + 13,
                        x + bw - 12, y + 9);
            }
        }
    }

    private void drawSprites() {
        int base = sceneBottom();

        for (int i = 0; i < 3; i++) {
            Image im = spr[i];

            if (im == null) continue;

            int cx = i == 0 ? 55 : i == 1 ? 110 : 165;
            int y = base - im.getHeight();

            vg.drawImage(
                    im,
                    cx - im.getWidth() / 2,
                    y,
                    Graphics.TOP | Graphics.LEFT);
        }

        for (int i = 0; i < FREE_MAX; i++) {
            if (freeImg[i] != null) {
                vg.drawImage(
                        freeImg[i],
                        freeX[i],
                        freeY[i],
                        Graphics.TOP | Graphics.LEFT);
            }
        }
    }

    private void drawTextBox() {
        if (pageBuf.length() > 0) {
            Vector rows = wrapAll(pageBuf.toString());

            vg.drawRGB(
                    boxPixels, 0, W,
                    0, BOX_Y, W, BOX_H, true);

            int y = BOX_Y + 4;

            for (int i = 0; i < rows.size()
                    && i < TEXT_LINES; i++) {

                font.drawString(
                        vg,
                        (String) rows.elementAt(i),
                        TEXT_X, y);

                y += LINE_STEP;
            }
        }

        if (waiting) {
            vg.setColor(0xFFFFFF);

            vg.fillTriangle(
                    W - 14, H - 10,
                    W - 6, H - 10,
                    W - 10, H - 5);
        }
    }

    private void drawChoices() {
        if (choiceText == null || choiceStart == null) return;

        int count = choiceRows.size();

        int visible = count > CHOICE_ROWS
                ? CHOICE_ROWS : count;

        int total = visible * CHOICE_H + 14;
        int y0 = (H - total) / 2;

        vg.setColor(0x10121E);
        vg.fillRect(5, y0, W - 10, total);

        vg.setColor(0xC8D4F0);
        vg.drawRect(5, y0, W - 11, total - 1);

        for (int i = 0; i < visible; i++) {
            int row = choiceTop + i;
            int y = y0 + 7 + i * CHOICE_H;

            boolean selected = row >= choiceStart[choiceSel]
                    && row < choiceStart[choiceSel + 1];

            if (selected) {
                vg.setColor(0x354A84);

                vg.fillRect(8, y, W - 16, CHOICE_H);
            }

            if (selected && (row == choiceStart[choiceSel]
                    || i == 0)) {

                vg.setColor(0xFFFFFF);

                vg.fillTriangle(
                        10, y + 3,
                        10, y + 11,
                        14, y + 7);
            }

            font.drawString(
                    vg,
                    (String) choiceRows.elementAt(row),
                    17, y + 1);
        }

        vg.setColor(0xFFFFFF);

        if (choiceTop > 0) {
            vg.fillTriangle(
                    106, y0 + 5,
                    114, y0 + 5,
                    110, y0 + 2);
        }

        if (choiceTop + visible < count) {
            int y = y0 + total - 5;

            vg.fillTriangle(
                    106, y,
                    114, y,
                    110, y + 3);
        }
    }

    private void drawSlots() {
        int first = slotSaving ? 1 : 0;

        int last = slotSaving ? SLOT_COUNT
                : (slotInfo[OLD_SLOT] == null
                ? SLOT_COUNT : OLD_SLOT);

        vg.setColor(0x101522);
        vg.fillRect(5, 3, W - 10, H - 6);

        vg.setColor(0xA0B8E0);
        vg.drawRect(5, 3, W - 11, H - 7);

        String heading = slotSaving
                ? "СОХРАНЕНИЕ" : "ЗАГРУЗКА";

        heading = font.normalize(heading);

        font.drawString(
                vg,
                heading,
                (W - font.getStringWidth(heading)) / 2,
                7);

        vg.setColor(0x687B9C);
        vg.drawLine(10, 21, W - 11, 21);

        int y = 26;

        for (int i = first; i <= last; i++) {
            if (i == slotSel) {
                vg.setColor(0x354D87);
                vg.fillRect(9, y - 2, W - 18, 17);
            }

            String label;

            if (i == AUTO_SLOT) {
                label = "A: ";
            } else if (i == OLD_SLOT) {
                label = "OLD: ";
            } else {
                label = i + ": ";
            }

            String info = slotInfo[i] == null
                    ? "[Пусто]" : slotInfo[i];

            String line = font.normalize(label + info);

            font.drawString(
                    vg, fit(line, W - 27), 13, y);

            y += 18;
        }

        vg.setColor(0x687B9C);
        vg.drawLine(10, 153, W - 11, 153);

        font.drawString(
                vg,
                font.normalize("5 - OK   0 - Назад"),
                15, 156);

        if (overwriteConfirm) {
            drawDialog("Перезаписать слот "
                    + slotSel + "?",
                    "5 - Да    0 - Нет");
        }
    }

    private void drawDialog(String line1, String line2) {
        vg.setColor(0x080B14);
        vg.fillRect(19, 57, W - 38, 62);

        vg.setColor(0xFFFFFF);
        vg.drawRect(19, 57, W - 39, 61);

        drawCentered(line1, 70);
        drawCentered(line2, 93);
    }

    private String fit(String s, int maxW) {
        if (s == null) return "";

        if (font.getStringWidth(s) <= maxW) {
            return s;
        }

        int max = maxW - font.getStringWidth("...");
        int width = 0;
        int i = 0;

        while (i < s.length()) {
            int cw = font.getCharWidth(s.charAt(i));

            if (width + cw > max) break;

            width += cw;
            i++;
        }

        return s.substring(0, i) + "...";
    }

    private void drawCentered(String s, int y) {
        Vector lines = wrap(font.normalize(s));

        int yy = y - (lines.size() - 1) * 7;

        for (int i = 0; i < lines.size(); i++) {
            String line = (String) lines.elementAt(i);

            font.drawString(
                    vg,
                    line,
                    (W - font.getStringWidth(line)) / 2,
                    yy);

            yy += LINE_STEP;
        }
    }

    private void blit() {
        Graphics g = getGraphics();

        int cw = getWidth();
        int ch = getHeight();

        g.setColor(0x000000);
        g.fillRect(0, 0, cw, ch);

        if (ch > cw) {
            g.drawRegion(
                    buffer,
                    0, 0, W, H,
                    Sprite.TRANS_ROT90,
                    (cw - H) / 2,
                    (ch - W) / 2,
                    Graphics.TOP | Graphics.LEFT);
        } else {
            g.drawImage(
                    buffer,
                    (cw - W) / 2,
                    (ch - H) / 2,
                    Graphics.TOP | Graphics.LEFT);
        }

        flushGraphics();
    }
}