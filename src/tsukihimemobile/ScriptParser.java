package tsukihimemobile;

import java.io.*;
import java.util.*;
import javax.microedition.rms.*;

public class ScriptParser {

    public static final int EV_END = 0;
    public static final int EV_TEXT = 1;
    public static final int EV_CHOICE = 2;
    public static final int EV_TITLE = 3;
    public static final int EV_BOOTED = 4;

    private static final int R_NEXT = 0;
    private static final int R_SKIP = 1;
    private static final int R_JUMP = 2;
    private static final int R_EVENT = 3;

    private static final int MAX_STEPS = 200000;
    private static final int MAX_STACK = 64;
    private static final int MAX_CHOICES = 128;
    private static final int MAX_ARGS = 128;
    private static final int MAX_VARIABLES = 32768;
    private static final int CACHE_MAX = 16;

    private static final boolean DEBUG = true;
    private static final boolean DEBUG_FLAGS = true;
    private static final boolean STRICT_LABELS = true;

    private static final int SAVE_VERSION = 3;
    private static final int GLOBAL_FIRST = 200;
    private static final int GLOBAL_MAGIC = 0x54534732;

    private static final String GLOBAL_STORE =
            "tsuki_progress";

    private final ScriptSource src;
    private final ScriptHost host;

    private String[] files = new String[0];

    private Hashtable labelToFile = new Hashtable();
    private Hashtable cache = new Hashtable();
    private Vector cacheOrder = new Vector();

    private int curFile = -1;
    private String[] lines = new String[0];
    private int pc;

    private int[] stFile = new int[MAX_STACK];
    private int[] stPc = new int[MAX_STACK];

    private String[] stRest = new String[MAX_STACK];
    private Object[][] stArgs = new Object[MAX_STACK][];

    private int sp;

    private Hashtable nums = new Hashtable();
    private Hashtable strs = new Hashtable();

    private Hashtable globalNums = new Hashtable();
    private Hashtable globalStrs = new Hashtable();

    private Hashtable fileLog = new Hashtable();
    private Hashtable labelLog = new Hashtable();

    private Hashtable numAlias = new Hashtable();
    private Hashtable strConst = new Hashtable();
    private Hashtable userSubs = new Hashtable();
    private Hashtable unknownSeen = new Hashtable();

    private String continueLabel;
    private String continuation = "";
    private String statementRest = "";

    private Object[] callArgs = new Object[0];

    private Random rnd = new Random();

    private boolean bootMode;
    private boolean globalEnabled;
    private boolean fileLogEnabled;
    private boolean labelLogEnabled;

    private boolean globalLoaded;
    private boolean globalDirty;
    private boolean logDirty;
    private boolean globalReadFailed;

    private int evKind = EV_END;
    private int pendingEv = -1;

    private String text = "";

    private String[] choiceText;
    private String[] choiceLabel;

    private boolean choiceGosub;

    public ScriptParser(ScriptSource src, ScriptHost host) {
        this.src = src;
        this.host = host;

        buildIndex();
    }

    private void buildIndex() {
        String[] names = src.list();
        Vector v = new Vector();

        if (names != null) {
            for (int i = 0; i < names.length; i++) {
                String n = names[i];

                if (n != null
                        && n.toLowerCase().endsWith(".txt")) {
                    v.addElement(n);
                }
            }
        }

        files = new String[v.size()];
        v.copyInto(files);

        for (int gap = files.length / 2;
                gap > 0; gap /= 2) {

            for (int i = gap; i < files.length; i++) {
                String item = files[i];
                int j = i;

                while (j >= gap
                        && files[j - gap].compareTo(item) > 0) {
                    files[j] = files[j - gap];
                    j -= gap;
                }

                files[j] = item;
            }
        }

        for (int i = 0; i < files.length; i++) {
            String lb = labelOf(files[i]);

            if (!labelToFile.containsKey(lb)) {
                labelToFile.put(lb, new Integer(i));
            } else {
                host.log("[PARSER] Duplicate label: " + lb);
            }
        }

        host.log("[PARSER] Scenes indexed: " + files.length);
    }

    static String labelOf(String fileName) {
        String s = fileName;

        int dot = s.lastIndexOf('.');

        if (dot > 0) s = s.substring(0, dot);

        s = s.toLowerCase();

        if (s.startsWith("sc_")) {
            int i = 3;

            while (i < s.length() && digit(s.charAt(i))) {
                i++;
            }

            while (i < s.length() && s.charAt(i) == '_') {
                i++;
            }

            if (i < s.length()) return s.substring(i);
        }

        return s;
    }

    private String[] load(int idx) {
        if (idx < 0 || idx >= files.length) {
            throw error("Invalid scene index: " + idx);
        }

        Integer key = new Integer(idx);

        String[] r = (String[]) cache.get(key);

        if (r != null) return r;

        byte[] data = src.read(files[idx]);

        if (data == null) {
            throw error("Cannot read scene " + files[idx]);
        }

        String decoded = Text.decode(data);

        data = null;

        r = splitLines(decoded);

        if (cacheOrder.size() >= CACHE_MAX) {
            Object old = cacheOrder.elementAt(0);

            cacheOrder.removeElementAt(0);
            cache.remove(old);
        }

        cache.put(key, r);
        cacheOrder.addElement(key);

        return r;
    }

    public void clearCache() {
        cache.clear();
        cacheOrder.removeAllElements();
    }

    private static String[] splitLines(String s) {
        Vector v = new Vector();

        int start = 0;
        int n = s.length();

        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);

            if (c == '\r' || c == '\n') {
                v.addElement(s.substring(start, i));

                if (c == '\r' && i + 1 < n
                        && s.charAt(i + 1) == '\n') {
                    i++;
                }

                start = i + 1;
            }
        }

        if (start < n) {
            v.addElement(s.substring(start));
        }

        String[] result = new String[v.size()];

        v.copyInto(result);

        return result;
    }

    private RuntimeException error(String msg) {
        return new RuntimeException(msg + " at " + where());
    }

    public int boot() {
        if (globalLoaded && (globalDirty || logDirty)) {
            flushGlobals();
        }

        resetState();

        if (files.length == 0) {
            host.log("[PARSER] No scene files");
            return EV_END;
        }

        if (!globalLoaded) {
            readGlobals();
        }

        Integer d = (Integer) labelToFile.get("define");

        curFile = d == null ? 0 : d.intValue();
        lines = load(curFile);

        pc = 0;
        bootMode = true;

        int ev;

        try {
            ev = next();
        } finally {
            bootMode = false;
        }

        if (ev == EV_BOOTED) {
            String k = key("%execution_cnt");

            if (isGlobal(k)) {
                if (getNum("%execution_cnt") <= 0) {
                    globalNums.put(k, new Integer(1));
                    globalDirty = true;
                }
            } else {
                nums.put(k, new Integer(1));
            }
        }

        if (DEBUG) {
            host.log("[PARSER] Boot: " + ev
                    + " global=" + globalEnabled);
        }

        return ev;
    }

    public int newGame() {
        int ev = boot();

        if (ev != EV_BOOTED) return ev;

        continueLabel = "f20";

        int r = gotoLabel("openning", false);

        if (DEBUG) {
            host.log("[PARSER] New game: openning -> f20");
            printProgress();
        }

        return r == R_EVENT ? evKind : EV_BOOTED;
    }

    public int next() {
        if (pendingEv >= 0) {
            int ev = pendingEv;
            pendingEv = -1;

            return finishEvent(ev);
        }

        if (choiceLabel != null) {
            return EV_CHOICE;
        }

        int steps = 0;

        while (true) {
            if (++steps > MAX_STEPS) {
                throw error("Script step limit");
            }

            if (curFile < 0) {
                return finishEvent(EV_END);
            }

            String line;

            if (continuation.length() > 0) {
                line = continuation;
                continuation = "";

            } else {
                if (pc >= lines.length) {
                    int r = fallThrough();

                    if (r == R_EVENT) {
                        return finishEvent(evKind);
                    }

                    continue;
                }

                line = lines[pc++].trim();
            }

            if (line.length() == 0) continue;

            char c0 = line.charAt(0);

            if (c0 == ';') continue;

            if (c0 == '`') {
                text = cleanText(line.substring(1));

                if (text.length() == 0) continue;

                return finishEvent(EV_TEXT);
            }

            if (line.equalsIgnoreCase("br")) {
                text = "\n";
                return finishEvent(EV_TEXT);
            }

            if (c0 == '!' && standaloneWait(line)) {
                continue;
            }

            if (!letter(c0) && c0 != '_'
                    && c0 != '*' && c0 != '~'
                    && c0 != '%' && c0 != '$') {

                text = cleanText(line);

                if (text.length() == 0) continue;

                return finishEvent(EV_TEXT);
            }

            line = stripComment(line);

            if (line.length() == 0) continue;

            int joined = 0;

            while (line.endsWith(",") && pc < lines.length) {
                if (++joined > 256) {
                    throw error("Too many continued lines");
                }

                String tail = stripComment(lines[pc++].trim());

                if (tail.length() > 0) {
                    line = line + " " + tail;
                }
            }

            int r = execLine(line);

            if (r == R_EVENT) {
                return finishEvent(evKind);
            }
        }
    }

    private boolean standaloneWait(String s) {
        if (s.equals("!sd")) return true;

        if (s.length() < 3) return false;

        char c = s.charAt(1);

        if (c != 'w' && c != 'd' && c != 's') {
            return false;
        }

        for (int i = 2; i < s.length(); i++) {
            if (!digit(s.charAt(i))) return false;
        }

        if (c != 's') {
            int ms = atoi(s.substring(2));

            if (ms > 0) host.sleep(ms);
        }

        return true;
    }

    private int finishEvent(int ev) {
        if (!bootMode) {
            if (globalDirty
                    || (logDirty && (ev == EV_CHOICE
                    || ev == EV_TITLE || ev == EV_END))) {
                flushGlobals();
            }

            if (DEBUG && (ev == EV_TITLE || ev == EV_END)) {
                host.log("[PARSER] "
                        + (ev == EV_TITLE ? "TITLE" : "END")
                        + " at " + where());

                printProgress();
            }
        }

        return ev;
    }

    public String getText() {
        return text;
    }

    public String[] getChoices() {
        return choiceText;
    }

    public boolean hasChoice() {
        return choiceLabel != null;
    }

    public boolean hasLabel(String name) {
        return labelToFile.containsKey(normalLabel(name));
    }

    public String where() {
        if (curFile < 0 || curFile >= files.length) {
            return "(none)";
        }

        return files[curFile] + ":" + pc;
    }

    public void choose(int i) {
        if (choiceLabel == null
                || i < 0 || i >= choiceLabel.length) {
            throw error("Invalid choice " + i);
        }

        String target = choiceLabel[i];
        boolean g = choiceGosub;

        if (DEBUG) {
            host.log("[ROUTE] Choice " + (i + 1)
                    + " -> " + target);
        }

        choiceText = null;
        choiceLabel = null;
        choiceGosub = false;

        statementRest = continuation;
        continuation = "";

        int r = gotoLabel(target, g);

        statementRest = "";

        if (r == R_EVENT) {
            pendingEv = evKind;
        }
    }

    public int jumpToLabel(String label) {
        statementRest = "";
        continuation = "";

        int r = gotoLabel(label, false);

        return r == R_EVENT ? evKind : EV_BOOTED;
    }

    private static String normalLabel(String label) {
        if (label == null) return "";

        String lb = label.trim();

        int comma = lb.indexOf(',');

        if (comma >= 0) {
            lb = lb.substring(0, comma).trim();
        }

        if (lb.startsWith("*")) {
            lb = lb.substring(1);
        }

        return lb.trim().toLowerCase();
    }

    private int fallThrough() {
        String lb = labelOf(files[curFile]);

        if (lb.equals("start")) {
            evKind = EV_TITLE;
            return R_EVENT;
        }

        if (curFile + 1 >= files.length) {
            evKind = EV_END;
            return R_EVENT;
        }

        curFile++;
        lines = load(curFile);
        pc = 0;

        markLabel(labelOf(files[curFile]));

        return R_JUMP;
    }

    private int gotoLabel(String label, boolean gosub) {
        String raw = label.trim();

        if (raw.startsWith("$")) {
            raw = evalStr(raw);
        }

        String lb = normalLabel(raw);

        if (lb.equals("title_tochu")
                || lb.equals("title")
                || lb.equals("title2")
                || lb.equals("gamestart_menu")) {

            evKind = EV_TITLE;
            return R_EVENT;
        }

        if (lb.equals("imagemode")
                || lb.equals("gallery")
                || lb.equals("option")
                || lb.equals("gameopt")) {
            return R_NEXT;
        }

        Integer idx = (Integer) labelToFile.get(lb);

        if (idx == null) {
            if (STRICT_LABELS) {
                throw error("Missing label: " + lb);
            }

            host.log("[PARSER] Missing label: "
                    + lb + " at " + where());

            return R_NEXT;
        }

        if (gosub) {
            if (sp >= MAX_STACK) {
                throw error("Gosub stack overflow");
            }

            stFile[sp] = curFile;
            stPc[sp] = pc;
            stRest[sp] = statementRest;
            stArgs[sp] = callArgs;

            sp++;
        }

        curFile = idx.intValue();
        lines = load(curFile);
        pc = 0;

        continuation = "";

        markLabel(lb);

        if (DEBUG && isImportantLabel(lb)) {
            host.log("[ROUTE] Enter *" + lb);
        }

        return R_JUMP;
    }

    private boolean isImportantLabel(String lb) {
        return lb.indexOf("ending") >= 0
                || lb.indexOf("badend") >= 0
                || lb.indexOf("deadend") >= 0
                || lb.indexOf("trueend") >= 0
                || lb.indexOf("goodend") >= 0
                || lb.equals("eclipse")
                || lb.equals("staffroll");
    }

    private int doReturn(String args) {
        if (sp == 0) {
            if (args.trim().startsWith("*")) {
                return gotoLabel(args, false);
            }

            if (continueLabel != null) {
                String target = continueLabel;

                continueLabel = null;
                continuation = "";

                if (DEBUG) {
                    host.log("[PARSER] Prologue -> " + target);
                }

                return gotoLabel(target, false);
            }

            evKind = EV_TITLE;
            return R_EVENT;
        }

        sp--;

        curFile = stFile[sp];
        pc = stPc[sp];

        lines = load(curFile);

        continuation = stRest[sp] == null
                ? "" : stRest[sp];

        callArgs = stArgs[sp] == null
                ? new Object[0] : stArgs[sp];

        stRest[sp] = null;
        stArgs[sp] = null;

        if (args.trim().startsWith("*")) {
            continuation = "";
            return gotoLabel(args, false);
        }

        return R_JUMP;
    }

    private int execLine(String line) {
        int i = 0;

        while (i < line.length()) {
            int j = findStmtEnd(line, i);

            String st = line.substring(i, j).trim();

            i = j + 1;

            if (st.length() == 0) continue;

            statementRest = i < line.length()
                    ? line.substring(i).trim() : "";

            int r = execStatement(st);

            if (r == R_EVENT && evKind == EV_CHOICE) {
                continuation = statementRest;
            }

            statementRest = "";

            if (r != R_NEXT) return r;
        }

        return R_NEXT;
    }

    private static int findStmtEnd(String s, int from) {
        char q = 0;

        for (int i = from; i < s.length(); i++) {
            char c = s.charAt(i);

            if (c == '"' || c == '`') {
                if (q == 0) q = c;
                else if (q == c) q = 0;

            } else if (c == ':' && q == 0) {
                return i;
            }
        }

        return s.length();
    }

    private static String stripComment(String s) {
        char q = 0;

        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);

            if (c == '"' || c == '`') {
                if (q == 0) q = c;
                else if (q == c) q = 0;

            } else if (c == ';' && q == 0) {
                return s.substring(0, i).trim();
            }
        }

        return s;
    }

    private int execStatement(String st) {
        if (st.length() == 0) return R_NEXT;

        char c0 = st.charAt(0);

        if (c0 == '*' || c0 == '~') return R_NEXT;

        int k = 0;

        while (k < st.length() && identChar(st.charAt(k))) {
            k++;
        }

        if (k == 0) {
            noteUnknown(st);
            return R_NEXT;
        }

        String cmd = st.substring(0, k).toLowerCase();
        String args = st.substring(k).trim();

        if (cmd.equals("mov")) {
            doMov(args);
            return R_NEXT;
        }

        if (cmd.equals("add")) {
            doArith(args, '+');
            return R_NEXT;
        }

        if (cmd.equals("sub")) {
            doArith(args, '-');
            return R_NEXT;
        }

        if (cmd.equals("mul")) {
            doArith(args, '*');
            return R_NEXT;
        }

        if (cmd.equals("div")) {
            doArith(args, '/');
            return R_NEXT;
        }

        if (cmd.equals("mod")) {
            doArith(args, '%');
            return R_NEXT;
        }

        if (cmd.equals("inc")) {
            setNum(args, getNum(args) + 1);
            return R_NEXT;
        }

        if (cmd.equals("dec")) {
            setNum(args, getNum(args) - 1);
            return R_NEXT;
        }

        if (cmd.equals("rnd") || cmd.equals("rnd2")) {
            doRnd(args);
            return R_NEXT;
        }

        if (cmd.equals("if")) return doIf(args, false);
        if (cmd.equals("notif")) return doIf(args, true);

        if (cmd.equals("goto")) {
            return gotoLabel(args, false);
        }

        if (cmd.equals("gosub")) {
            return gotoLabel(args, true);
        }

        if (cmd.equals("return")) {
            return doReturn(args);
        }

        if (cmd.equals("jumpf")) {
            doJumpF();
            return R_JUMP;
        }

        if (cmd.equals("skip")) return doSkip(args);

        if (cmd.equals("cmp")) {
            doCmp(args);
            return R_NEXT;
        }

        if (cmd.equals("select")
                || cmd.equals("selgosub")) {
            return doSelect(args, cmd.equals("selgosub"));
        }

        if (cmd.equals("game")) return doGame();

        if (cmd.equals("end") || cmd.equals("reset")) {
            if (DEBUG) {
                host.log("[ROUTE] " + cmd + " at " + where());
            }

            evKind = EV_TITLE;
            return R_EVENT;
        }

        if (cmd.equals("numalias")) {
            doAlias(args, false);
            return R_NEXT;
        }

        if (cmd.equals("stralias")) {
            doAlias(args, true);
            return R_NEXT;
        }

        if (cmd.equals("globalon")) {
            globalEnabled = true;
            return R_NEXT;
        }

        if (cmd.equals("filelog")) {
            fileLogEnabled = true;
            return R_NEXT;
        }

        if (cmd.equals("labellog")) {
            labelLogEnabled = true;
            return R_NEXT;
        }

        if (cmd.equals("defsub")) {
            userSubs.put(args.trim().toLowerCase(), "1");
            return R_NEXT;
        }

        if (cmd.equals("getparam")) {
            doGetParam(args);
            return R_NEXT;
        }

        if (cmd.equals("bg")) {
            doBg(args);
            return R_NEXT;
        }

        if (cmd.equals("ld")) {
            doLd(args);
            return R_NEXT;
        }

        if (cmd.equals("cl")) {
            doCl(args);
            return R_NEXT;
        }

        if (cmd.equals("csp")) {
            int id = evalNum(args);

            if (id < 0) {
                host.clearSprite('a');
                host.clearFreeSprite(-1);
            } else {
                host.clearFreeSprite(id);
            }

            return R_NEXT;
        }

        if (cmd.equals("lsp")) {
            doLsp(args);
            return R_NEXT;
        }

        if (cmd.equals("textclear")) {
            host.clearText();
            return R_NEXT;
        }

        if (cmd.equals("wait") || cmd.equals("delay")
                || cmd.equals("waittimer")) {

            int ms = evalNum(args);

            if (ms > 0) host.sleep(ms);

            return R_NEXT;
        }

        if (cmd.equals("bgm")
                || cmd.equals("mp3loop")
                || cmd.equals("play")
                || cmd.equals("bgmloop")) {

            playMusic(args, true);
            return R_NEXT;
        }

        if (cmd.equals("mp3")
                || cmd.equals("playonce")
                || cmd.equals("bgmonce")) {

            playMusic(args, false);
            return R_NEXT;
        }

        if (cmd.equals("bgmstop")
                || cmd.equals("mp3stop")
                || cmd.equals("playstop")) {

            host.bgmStop();
            return R_NEXT;
        }

        if (cmd.equals("dwave")
                || cmd.equals("dwaveplay")
                || cmd.equals("wave")) {

            playSe(args, cmd.equals("wave"), false);
            return R_NEXT;
        }

        if (cmd.equals("dwaveloop")
                || cmd.equals("waveloop")) {

            playSe(args, cmd.equals("waveloop"), true);
            return R_NEXT;
        }

        if (cmd.equals("dwavestop")
                || cmd.equals("wavestop")) {

            host.seStop();
            return R_NEXT;
        }

        if (cmd.equals("br")) return R_NEXT;

        if (userSubs.containsKey(cmd)) {
            return callUserSub(cmd, args);
        }

        if (QUIET.indexOf(" " + cmd + " ") >= 0) {
            return R_NEXT;
        }

        noteUnknown(cmd);

        return R_NEXT;
    }

    private static final String QUIET =
            " setwindow windoweffect setcursor autoclick click"
            + " btndef btn btnwait monocro quakex quakey"
            + " effect effectblank print resettimer systemcall"
            + " versionstr caption nsa clickstr selectcolor"
            + " menusetwindow menuselectcolor rmenu savenumber"
            + " savename lookbackbutton lookbackcolor"
            + " msp vsp repaint refreshmouse cursor"
            + " textoff texton transmode getversion "
            + " kidokuskip kidokumode saveon saveoff ";

    private void noteUnknown(String cmd) {
        if (!unknownSeen.containsKey(cmd)) {
            unknownSeen.put(cmd, "1");

            host.log("[UNKNOWN] " + cmd + " at " + where());
        }
    }

    private int doGame() {
        int r = gotoLabel("start", false);

        if (bootMode) {
            evKind = EV_BOOTED;
            return R_EVENT;
        }

        return r;
    }

    private int doSkip(String args) {
        int n = evalNum(args);

        if (n == 0) return R_NEXT;

        int cf = curFile;
        long target = (long) pc + n;

        if (n > 0) {
            while (target > load(cf).length) {
                if (labelOf(files[cf]).equals("start")) {
                    evKind = EV_TITLE;
                    return R_EVENT;
                }

                target -= load(cf).length + 1L;

                cf++;

                if (cf >= files.length) {
                    throw error("Skip past end of script");
                }
            }

        } else {
            while (target < 0) {
                cf--;

                if (cf < 0) {
                    throw error("Skip before script");
                }

                target += load(cf).length + 1L;
            }
        }

        curFile = cf;
        lines = load(cf);

        pc = target > 0 ? (int) target - 1 : 0;

        continuation = "";

        return R_JUMP;
    }

    private void doJumpF() {
        for (int i = pc; i < lines.length; i++) {
            if (lines[i].trim().startsWith("~")) {
                pc = i + 1;
                return;
            }
        }

        host.log("[WARN] jumpf target missing at " + where());
    }

    private void doCmp(String args) {
        Vector a = splitArgs(args);

        if (a.size() < 3) return;

        String left = evalStr((String) a.elementAt(1));
        String right = evalStr((String) a.elementAt(2));

        int c = left.compareTo(right);

        setNum((String) a.elementAt(0),
                c < 0 ? -1 : c > 0 ? 1 : 0);
    }

    private int callUserSub(String name, String args) {
        Vector a = splitArgs(args);

        if (a.size() > MAX_ARGS) {
            throw error("Too many arguments");
        }

        Object[] values = new Object[a.size()];

        for (int i = 0; i < values.length; i++) {
            String t = ((String) a.elementAt(i)).trim();

            if (isStringOperand(t)) {
                values[i] = evalStr(t);
            } else {
                values[i] = new Integer(evalNum(t));
            }
        }

        int r = gotoLabel(name, true);

        if (r == R_JUMP) {
            callArgs = values;
        }

        return r;
    }

    private void doGetParam(String args) {
        Vector a = splitArgs(args);

        for (int i = 0; i < a.size(); i++) {
            String dst = ((String) a.elementAt(i)).trim();

            Object v = i < callArgs.length
                    ? callArgs[i] : null;

            if (dst.startsWith("%")) {
                int value = 0;

                if (v instanceof Integer) {
                    value = ((Integer) v).intValue();
                } else if (v instanceof String) {
                    value = atoi((String) v);
                }

                setNum(dst, value);

            } else if (dst.startsWith("$")) {
                setStr(dst, v == null ? "" : v.toString());
            }
        }
    }

    private void doAlias(String args, boolean string) {
        Vector a = splitArgs(args);

        if (a.size() < 2) return;

        String name = ((String) a.elementAt(0))
                .trim().toLowerCase();

        String val = (String) a.elementAt(1);

        if (string) {
            strConst.put(name, unquote(val));
        } else {
            numAlias.put(name, new Integer(evalNum(val)));
        }
    }

    private String key(String ref) {
        ref = ref.trim();

        if (ref.length() == 0) {
            throw error("Empty variable");
        }

        char sig = ref.charAt(0);

        int e = 1;

        while (e < ref.length()
                && identChar(ref.charAt(e))) {
            e++;
        }

        String body = ref.substring(1, e).toLowerCase();

        Integer alias = (Integer) numAlias.get(body);

        if (alias != null) {
            return sig + alias.toString();
        }

        if (allDigits(body)) {
            return sig + String.valueOf(atoi(body));
        }

        return sig + body;
    }

    private boolean isGlobal(String k) {
        if (!globalEnabled || k.length() < 2) {
            return false;
        }

        String body = k.substring(1);

        return allDigits(body)
                && atoi(body) >= GLOBAL_FIRST;
    }

    private int getNum(String ref) {
        if (ref == null || ref.trim().length() == 0) {
            return 0;
        }

        String k = key(ref);

        Hashtable table = isGlobal(k) ? globalNums : nums;

        Integer value = (Integer) table.get(k);

        return value == null ? 0 : value.intValue();
    }

    private void setNum(String ref, int value) {
        ref = ref.trim();

        if (!ref.startsWith("%")) return;

        String k = key(ref);

        boolean global = isGlobal(k);

        Hashtable table = global ? globalNums : nums;

        Integer previous = (Integer) table.get(k);

        int old = previous == null ? 0 : previous.intValue();

        if (old == value && previous != null) return;

        if (table.size() >= MAX_VARIABLES
                && previous == null) {
            throw error("Too many variables");
        }

        table.put(k, new Integer(value));

        if (global) globalDirty = true;

        if (DEBUG_FLAGS && !bootMode && old != value) {
            traceVariable(k, old, value);
        }
    }

    private String getStr(String ref) {
        String k = key(ref);

        Hashtable table = isGlobal(k) ? globalStrs : strs;

        String value = (String) table.get(k);

        return value == null ? "" : value;
    }

    private void setStr(String ref, String value) {
        ref = ref.trim();

        if (!ref.startsWith("$")) return;

        String k = key(ref);

        boolean global = isGlobal(k);

        Hashtable table = global ? globalStrs : strs;

        String old = (String) table.get(k);

        if (value == null) value = "";

        if (value.equals(old)) return;

        if (table.size() >= MAX_VARIABLES && old == null) {
            throw error("Too many string variables");
        }

        table.put(k, value);

        if (global) globalDirty = true;
    }

    private void traceVariable(String k, int old, int value) {
        if (k.length() < 2) return;

        int n = atoi(k.substring(1));

        String name = null;

        switch (n) {
            case 50: name = "ark_regard"; break;
            case 51: name = "ciel_regard"; break;
            case 52: name = "akiha_regard"; break;
            case 53: name = "kohaku_regard"; break;
            case 54: name = "hisui_regard"; break;

            case 210: name = "clear_ark"; break;
            case 211: name = "clear_ciel"; break;
            case 212: name = "clear_akiha"; break;
            case 213: name = "clear_kohaku"; break;
            case 214: name = "clear_hisui"; break;

            case 215: name = "cleared"; break;

            case 300: name = "ciel_amulet"; break;
            case 450: name = "ark_normalcleared"; break;
        }

        if (name == null && n >= 216 && n <= 225) {
            name = "ending_flag_" + n;
        }

        if (name == null && n >= 100 && n <= 134) {
            name = "route_flag_" + n;
        }

        if (name != null) {
            host.log("[FLAG] " + name + " "
                    + old + " -> " + value);
        }
    }

    private void printProgress() {
        host.log("[PROGRESS] Ark=" + getNum("%210")
                + " Ciel=" + getNum("%211")
                + " Akiha=" + getNum("%212")
                + " Kohaku=" + getNum("%213")
                + " Hisui=" + getNum("%214")
                + " Cleared=" + getNum("%215"));
    }

    private static boolean letter(char c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z');
    }

    private static boolean digit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean identChar(char c) {
        return letter(c) || digit(c) || c == '_';
    }

    private static boolean allDigits(String s) {
        if (s.length() == 0) return false;

        for (int i = 0; i < s.length(); i++) {
            if (!digit(s.charAt(i))) return false;
        }

        return true;
    }

    private static boolean isIdent(String s) {
        if (s.length() == 0) return false;

        if (!letter(s.charAt(0)) && s.charAt(0) != '_') {
            return false;
        }

        for (int i = 1; i < s.length(); i++) {
            if (!identChar(s.charAt(i))) return false;
        }

        return true;
    }

    private static String unquote(String s) {
        s = s.trim();

        if (s.length() > 0) {
            char c = s.charAt(0);

            if (c == '"' || c == '`') {
                int end = s.indexOf(c, 1);

                return end < 0
                        ? s.substring(1)
                        : s.substring(1, end);
            }
        }

        return s;
    }

    static int atoi(String s) {
        if (s == null) return 0;

        s = s.trim();

        int i = 0;
        int n = s.length();

        boolean negative = false;

        if (i < n && (s.charAt(i) == '-'
                || s.charAt(i) == '+')) {
            negative = s.charAt(i) == '-';
            i++;
        }

        int value = 0;

        while (i < n && digit(s.charAt(i))) {
            value = value * 10 + s.charAt(i) - '0';
            i++;
        }

        return negative ? -value : value;
    }

    private int evalNum(String s) {
        s = s.trim();

        if (s.length() == 0) return 0;

        Expr expr = new Expr(s);

        int value = expr.sum();

        expr.spaces();

        if (expr.p < s.length() && DEBUG) {
            String tail = s.substring(expr.p).trim();

            if (tail.length() > 0) {
                noteUnknown("expression: " + s);
            }
        }

        return value;
    }

    private String evalStr(String s) {
        s = s.trim();

        if (s.length() == 0) return "";

        char c = s.charAt(0);

        if (c == '"' || c == '`') {
            return unquote(s);
        }

        if (c == '$') return getStr(s);

        if (c == '%') return String.valueOf(evalNum(s));

        if (isIdent(s)) {
            String val = (String) strConst.get(s.toLowerCase());

            if (val != null) return val;
        }

        return s;
    }

    private boolean isStringOperand(String s) {
        s = s.trim();

        if (s.length() == 0) return false;

        char c = s.charAt(0);

        if (c == '"' || c == '`' || c == '$') {
            return true;
        }

        return strConst.containsKey(s.toLowerCase());
    }

    private final class Expr {
        String s;
        int p;
        int depth;

        Expr(String s) {
            this.s = s;
        }

        void spaces() {
            while (p < s.length() && s.charAt(p) <= ' ') {
                p++;
            }
        }

        boolean take(String token) {
            spaces();

            if (s.startsWith(token, p)) {
                p += token.length();
                return true;
            }

            return false;
        }

        int sum() {
            int value = product();

            while (true) {
                if (take("+")) {
                    value += product();
                } else if (take("-")) {
                    value -= product();
                } else {
                    return value;
                }
            }
        }

        int product() {
            int value = primary();

            while (true) {
                spaces();

                if (take("*")) {
                    value *= primary();

                } else if (take("/")) {
                    int rhs = primary();

                    if (rhs == 0) {
                        throw error("Division by zero");
                    }

                    value /= rhs;

                } else if (s.startsWith("mod", p)
                        && (p + 3 >= s.length()
                        || !identChar(s.charAt(p + 3)))) {

                    p += 3;

                    int rhs = primary();

                    if (rhs == 0) {
                        throw error("Modulo by zero");
                    }

                    value %= rhs;

                } else {
                    return value;
                }
            }
        }

        int primary() {
            if (++depth > 48) {
                throw error("Expression nesting");
            }

            try {
                spaces();

                if (p >= s.length()) return 0;

                char c = s.charAt(p);

                if (c == '-') {
                    p++;
                    return -primary();
                }

                if (c == '+') {
                    p++;
                    return primary();
                }

                if (c == '(') {
                    p++;

                    int value = sum();

                    if (!take(")")) {
                        throw error("Missing ) in " + s);
                    }

                    return value;
                }

                if (c == '%' || c == '$') {
                    int start = p++;

                    if (p < s.length()
                            && s.charAt(p) == '%') {

                        int index = primary();

                        String ref = String.valueOf(c)
                                + String.valueOf(index);

                        return c == '%'
                                ? getNum(ref)
                                : atoi(getStr(ref));
                    }

                    while (p < s.length()
                            && identChar(s.charAt(p))) {
                        p++;
                    }

                    String ref = s.substring(start, p);

                    return c == '%'
                            ? getNum(ref)
                            : atoi(getStr(ref));
                }

                if (digit(c)) {
                    int value = 0;

                    while (p < s.length()
                            && digit(s.charAt(p))) {
                        value = value * 10 + s.charAt(p) - '0';
                        p++;
                    }

                    return value;
                }

                if (c == '"' || c == '`') {
                    return atoi(quoted());
                }

                if (letter(c) || c == '_') {
                    String name = identifier().toLowerCase();

                    Integer val = (Integer) numAlias.get(name);

                    if (val != null) return val.intValue();

                    String str = (String) strConst.get(name);

                    if (str != null) return atoi(str);

                    noteUnknown("constant " + name);

                    return 0;
                }

                throw error("Invalid expression: " + s);

            } finally {
                depth--;
            }
        }

        String identifier() {
            spaces();

            int start = p;

            while (p < s.length()
                    && identChar(s.charAt(p))) {
                p++;
            }

            return s.substring(start, p);
        }

        String quoted() {
            spaces();

            if (p >= s.length()) return "";

            char q = s.charAt(p++);

            int start = p;

            while (p < s.length() && s.charAt(p) != q) {
                p++;
            }

            String value = s.substring(start, p);

            if (p < s.length()) p++;

            return value;
        }

        boolean stringAhead() {
            spaces();

            if (p >= s.length()) return false;

            char c = s.charAt(p);

            if (c == '"' || c == '`' || c == '$') {
                return true;
            }

            int old = p;
            String name = identifier();
            p = old;

            return name.length() > 0
                    && strConst.containsKey(name.toLowerCase());
        }

        String stringValue() {
            spaces();

            if (p >= s.length()) return "";

            char c = s.charAt(p);

            if (c == '"' || c == '`') {
                return quoted();
            }

            if (c == '$') {
                int start = p++;

                while (p < s.length()
                        && identChar(s.charAt(p))) {
                    p++;
                }

                return getStr(s.substring(start, p));
            }

            if (letter(c) || c == '_') {
                String name = identifier();

                String value = (String) strConst.get(
                        name.toLowerCase());

                if (value != null) return value;

                Integer num = (Integer) numAlias.get(
                        name.toLowerCase());

                return num == null ? name : num.toString();
            }

            return String.valueOf(sum());
        }

        String operator() {
            spaces();

            if (take("==")) return "==";
            if (take("!=")) return "!=";
            if (take("<>")) return "<>";
            if (take(">=")) return ">=";
            if (take("<=")) return "<=";
            if (take("=")) return "=";
            if (take(">")) return ">";
            if (take("<")) return "<";

            return "";
        }

        boolean comparison() {
            spaces();

            if (s.startsWith("fchk", p)
                    && boundary(p + 4)) {

                p += 4;

                String path = stringValue();

                return fileLog.containsKey(normalPath(path));
            }

            if (s.startsWith("lchk", p)
                    && boundary(p + 4)) {

                p += 4;
                spaces();

                String lb;

                if (p < s.length() && s.charAt(p) == '*') {
                    p++;
                    lb = identifier();
                } else {
                    lb = stringValue();
                }

                return labelLog.containsKey(normalLabel(lb));
            }

            boolean str = stringAhead();

            int x = 0;
            String a = null;

            if (str) {
                a = stringValue();
            } else {
                x = sum();
            }

            String op = operator();

            if (op.length() == 0) {
                return str ? a.length() != 0 : x != 0;
            }

            int cmp;

            if (str || stringAhead()) {
                String left = str ? a : String.valueOf(x);
                String right = stringValue();

                cmp = left.compareTo(right);

            } else {
                int y = sum();

                cmp = x < y ? -1 : x > y ? 1 : 0;
            }

            if (op.equals("==") || op.equals("=")) {
                return cmp == 0;
            }

            if (op.equals("!=") || op.equals("<>")) {
                return cmp != 0;
            }

            if (op.equals(">=")) return cmp >= 0;
            if (op.equals("<=")) return cmp <= 0;
            if (op.equals(">")) return cmp > 0;
            if (op.equals("<")) return cmp < 0;

            return false;
        }

        boolean boundary(int index) {
            return index >= s.length()
                    || !identChar(s.charAt(index));
        }

        boolean andCondition() {
            boolean result = comparison();

            while (true) {
                if (take("&&") || take("&")) {
                    boolean rhs = comparison();
                    result = result && rhs;
                } else {
                    return result;
                }
            }
        }

        boolean condition() {
            boolean result = andCondition();

            while (true) {
                if (take("||") || take("|")) {
                    boolean rhs = andCondition();
                    result = result || rhs;
                } else {
                    return result;
                }
            }
        }
    }

    private int doIf(String rest, boolean negate) {
        Expr e = new Expr(rest);

        boolean ok = e.condition();

        if (negate) ok = !ok;

        if (!ok) return R_SKIP;

        e.spaces();

        if (e.p >= rest.length()) return R_NEXT;

        String command = rest.substring(e.p).trim();

        if (command.length() == 0) return R_NEXT;

        return execStatement(command);
    }

    private void doMov(String args) {
        Vector a = splitArgs(args);

        if (a.size() < 2) return;

        String dst = ((String) a.elementAt(0)).trim();
        String val = ((String) a.elementAt(1)).trim();

        if (dst.startsWith("%")) {
            setNum(dst, evalNum(val));

        } else if (dst.startsWith("$")) {
            setStr(dst, evalStr(val));
        }
    }

    private void doArith(String args, char op) {
        Vector a = splitArgs(args);

        if (a.size() < 2) return;

        String dst = ((String) a.elementAt(0)).trim();
        String val = ((String) a.elementAt(1)).trim();

        if (dst.startsWith("$")) {
            if (op == '+') {
                setStr(dst, getStr(dst) + evalStr(val));
            }

            return;
        }

        int x = getNum(dst);
        int y = evalNum(val);

        int result = x;

        if (op == '+') result = x + y;
        else if (op == '-') result = x - y;
        else if (op == '*') result = x * y;
        else if (op == '/') {
            if (y == 0) throw error("Division by zero");
            result = x / y;

        } else if (op == '%') {
            if (y == 0) throw error("Modulo by zero");
            result = x % y;
        }

        setNum(dst, result);
    }

    private void doRnd(String args) {
        Vector a = splitArgs(args);

        if (a.size() < 2) return;

        String dst = ((String) a.elementAt(0)).trim();

        int lo = 0;
        int hi = evalNum((String) a.elementAt(1));

        if (a.size() >= 3) {
            lo = hi;
            hi = evalNum((String) a.elementAt(2));
        } else {
            hi--;
        }

        int span = hi - lo + 1;

        if (span <= 0) {
            setNum(dst, lo);
            return;
        }

        setNum(dst, lo
                + ((rnd.nextInt() & 0x7FFFFFFF) % span));
    }

    private int doSelect(String args, boolean gosub) {
        Vector a = splitArgs(args);

        if (a.size() < 2 || (a.size() & 1) != 0) {
            throw error("Invalid select arguments: " + a.size());
        }

        int n = a.size() / 2;

        if (n > MAX_CHOICES) {
            throw error("Too many choices");
        }

        choiceText = new String[n];
        choiceLabel = new String[n];

        for (int i = 0; i < n; i++) {
            String option = (String) a.elementAt(i * 2);

            String target = ((String) a.elementAt(i * 2 + 1))
                    .trim();

            choiceText[i] = cleanText(evalStr(option));
            choiceLabel[i] = target;

            if (target.length() == 0) {
                throw error("Empty choice target");
            }
        }

        choiceGosub = gosub;

        evKind = EV_CHOICE;

        return R_EVENT;
    }

    private void doBg(String args) {
        Vector a = splitArgs(args);

        if (a.size() == 0) return;

        String v = evalStr((String) a.elementAt(0)).trim();

        host.clearSprite('a');
        host.clearFreeSprite(-1);

        if (v.length() == 0) return;

        String lower = v.toLowerCase();

        if (lower.equals("black")) {
            host.backgroundColor(0x000000);

        } else if (lower.equals("white")) {
            host.backgroundColor(0xFFFFFF);

        } else if (lower.charAt(0) == '#'
                && lower.length() == 7) {

            host.backgroundColor(parseHex(lower.substring(1)));

        } else {
            markFile(v);
            host.background(v, null);
        }
    }

    private static int parseHex(String s) {
        int v = 0;

        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);

            int d;

            if (c >= '0' && c <= '9') {
                d = c - '0';
            } else if (c >= 'a' && c <= 'f') {
                d = c - 'a' + 10;
            } else if (c >= 'A' && c <= 'F') {
                d = c - 'A' + 10;
            } else {
                d = 0;
            }

            v = v * 16 + d;
        }

        return v;
    }

    private void doLd(String args) {
        Vector a = splitArgs(args);

        if (a.size() < 2) return;

        String pos = ((String) a.elementAt(0))
                .trim().toLowerCase();

        if (pos.length() == 0) return;

        char c = pos.charAt(0);

        if (c != 'l' && c != 'c' && c != 'r') return;

        String path = evalStr((String) a.elementAt(1));

        if (path.length() > 0) {
            markFile(path);
            host.sprite(path, c);
        }
    }

    private void doCl(String args) {
        Vector a = splitArgs(args);

        if (a.size() == 0) return;

        String pos = ((String) a.elementAt(0))
                .trim().toLowerCase();

        if (pos.length() == 0) return;

        char c = pos.charAt(0);

        if (c == 'l' || c == 'c'
                || c == 'r' || c == 'a') {
            host.clearSprite(c);
        }
    }

    private void doLsp(String args) {
        Vector a = splitArgs(args);

        if (a.size() < 4) return;

        int id = evalNum((String) a.elementAt(0));

        String path = evalStr((String) a.elementAt(1));

        if (id < 0 || path.length() == 0) return;

        int x = evalNum((String) a.elementAt(2));
        int y = evalNum((String) a.elementAt(3));

        markFile(path);

        host.freeSprite(id, path, x, y);
    }

    private void playMusic(String args, boolean loop) {
        Vector a = splitArgs(args);

        if (a.size() == 0) return;

        String path = evalStr((String) a.elementAt(0));

        if (path.length() > 0) {
            host.bgm(path, loop);
        }
    }

    private void playSe(String args,
            boolean noChannel, boolean loop) {

        Vector a = splitArgs(args);

        int idx = noChannel ? 0 : 1;

        if (a.size() <= idx) return;

        String path = evalStr((String) a.elementAt(idx));

        if (path.length() > 0) {
            host.se(path, loop);
        }
    }

    static Vector splitArgs(String s) {
        Vector v = new Vector();

        StringBuffer sb = new StringBuffer();

        char quote = 0;
        int depth = 0;

        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);

            if (c == '"' || c == '`') {
                if (quote == 0) quote = c;
                else if (quote == c) quote = 0;

                sb.append(c);

            } else if (quote == 0 && c == '(') {
                depth++;
                sb.append(c);

            } else if (quote == 0 && c == ')') {
                if (depth > 0) depth--;

                sb.append(c);

            } else if (c == ',' && quote == 0 && depth == 0) {
                v.addElement(sb.toString().trim());
                sb.setLength(0);

            } else {
                sb.append(c);
            }
        }

        String last = sb.toString().trim();

        if (last.length() > 0 || v.size() > 0) {
            v.addElement(last);
        }

        return v;
    }

    static String cleanText(String s) {
        StringBuffer sb = new StringBuffer(s.length());

        int n = s.length();

        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);

            if (c == '!' && i + 2 < n) {
                char d = s.charAt(i + 1);
                char e = s.charAt(i + 2);

                if (d == 's' && e == 'd') {
                    i += 2;
                    continue;
                }

                if ((d == 's' || d == 'w' || d == 'd')
                        && digit(e)) {

                    i++;

                    while (i + 1 < n
                            && digit(s.charAt(i + 1))) {
                        i++;
                    }

                    continue;
                }
            }

            if (c == '#' && isHex6(s, i + 1)) {
                i += 6;
                continue;
            }

            sb.append(c);
        }

        return sb.toString();
    }

    private static boolean isHex6(String s, int from) {
        if (from + 6 > s.length()) return false;

        for (int i = from; i < from + 6; i++) {
            char c = s.charAt(i);

            if (!digit(c)
                    && !(c >= 'a' && c <= 'f')
                    && !(c >= 'A' && c <= 'F')) {
                return false;
            }
        }

        return true;
    }

    private static String normalPath(String path) {
        if (path == null) return "";

        path = path.trim().replace('\\', '/').toLowerCase();

        if (path.startsWith(":a;")
                || path.startsWith(":c;")) {
            path = path.substring(3);
        }

        return path;
    }

    private void markFile(String path) {
        if (!fileLogEnabled || bootMode) return;

        String key = normalPath(path);

        if (key.length() == 0) return;

        if (!fileLog.containsKey(key)) {
            fileLog.put(key, "1");
            logDirty = true;
        }
    }

    private void markLabel(String label) {
        if (!labelLogEnabled || bootMode) return;

        String key = normalLabel(label);

        if (key.length() == 0) return;

        if (!labelLog.containsKey(key)) {
            labelLog.put(key, "1");
            logDirty = true;
        }
    }

    private void readGlobals() {
        globalLoaded = true;

        RecordStore rs = null;
        RecordEnumeration re = null;

        try {
            rs = RecordStore.openRecordStore(
                    GLOBAL_STORE, false);

            if (rs.getNumRecords() == 0) return;

            re = rs.enumerateRecords(null, null, false);

            if (!re.hasNextElement()) return;

            int id = re.nextRecordId();

            int size = rs.getRecordSize(id);

            if (size <= 0 || size > 1048576) {
                throw new IOException("Invalid progress size");
            }

            byte[] data = rs.getRecord(id);

            DataInputStream d = new DataInputStream(
                    new ByteArrayInputStream(data));

            if (d.readInt() != GLOBAL_MAGIC) {
                throw new IOException("Bad progress format");
            }

            Hashtable gn = readNumbers(d);
            Hashtable gs = readStrings(d);
            Hashtable fl = readSet(d);
            Hashtable ll = readSet(d);

            globalNums = gn;
            globalStrs = gs;
            fileLog = fl;
            labelLog = ll;

            if (DEBUG) {
                host.log("[GLOBAL] Loaded: "
                        + globalNums.size() + " numbers, "
                        + globalStrs.size() + " strings, "
                        + fileLog.size() + " files");
            }

        } catch (RecordStoreNotFoundException e) {
            if (DEBUG) host.log("[GLOBAL] Fresh progress");

        } catch (Exception e) {
            globalReadFailed = true;

            host.log("[GLOBAL] Read failed: " + e);

        } finally {
            try {
                if (re != null) re.destroy();
            } catch (Exception ignored) {}

            try {
                if (rs != null) rs.closeRecordStore();
            } catch (Exception ignored) {}
        }
    }

    public void flushGlobals() {
        if (!globalLoaded || globalReadFailed) return;

        if (!globalDirty && !logDirty) return;

        RecordStore rs = null;
        RecordEnumeration re = null;

        try {
            ByteArrayOutputStream bo =
                    new ByteArrayOutputStream(1024);

            DataOutputStream d = new DataOutputStream(bo);

            d.writeInt(GLOBAL_MAGIC);

            writeNumbers(d, globalNums);
            writeStrings(d, globalStrs);

            writeSet(d, fileLog);
            writeSet(d, labelLog);

            d.flush();

            byte[] data = bo.toByteArray();

            if (data.length > 1048576) {
                throw new IOException("Progress too large");
            }

            rs = RecordStore.openRecordStore(
                    GLOBAL_STORE, true);

            if (rs.getNumRecords() == 0) {
                rs.addRecord(data, 0, data.length);
            } else {
                re = rs.enumerateRecords(null, null, false);

                int id = re.nextRecordId();

                rs.setRecord(id, data, 0, data.length);
            }

            globalDirty = false;
            logDirty = false;

        } catch (Exception e) {
            host.log("[GLOBAL] Save failed: " + e);

        } finally {
            try {
                if (re != null) re.destroy();
            } catch (Exception ignored) {}

            try {
                if (rs != null) rs.closeRecordStore();
            } catch (Exception ignored) {}
        }
    }

    private static void writeNumbers(
            DataOutputStream d, Hashtable table)
            throws IOException {

        d.writeInt(table.size());

        Enumeration e = table.keys();

        while (e.hasMoreElements()) {
            String k = (String) e.nextElement();

            d.writeUTF(k);

            d.writeInt(((Integer) table.get(k)).intValue());
        }
    }

    private static Hashtable readNumbers(DataInputStream d)
            throws IOException {

        int count = d.readInt();

        if (count < 0 || count > MAX_VARIABLES) {
            throw new IOException("Bad number count");
        }

        Hashtable table = new Hashtable();

        for (int i = 0; i < count; i++) {
            String k = d.readUTF();

            table.put(k, new Integer(d.readInt()));
        }

        return table;
    }

    private static void writeStrings(
            DataOutputStream d, Hashtable table)
            throws IOException {

        d.writeInt(table.size());

        Enumeration e = table.keys();

        while (e.hasMoreElements()) {
            String k = (String) e.nextElement();

            d.writeUTF(k);
            d.writeUTF((String) table.get(k));
        }
    }

    private static Hashtable readStrings(DataInputStream d)
            throws IOException {

        int count = d.readInt();

        if (count < 0 || count > MAX_VARIABLES) {
            throw new IOException("Bad string count");
        }

        Hashtable table = new Hashtable();

        for (int i = 0; i < count; i++) {
            String k = d.readUTF();

            table.put(k, d.readUTF());
        }

        return table;
    }

    private static void writeSet(
            DataOutputStream d, Hashtable table)
            throws IOException {

        d.writeInt(table.size());

        Enumeration e = table.keys();

        while (e.hasMoreElements()) {
            d.writeUTF((String) e.nextElement());
        }
    }

    private static Hashtable readSet(DataInputStream d)
            throws IOException {

        int count = d.readInt();

        if (count < 0 || count > MAX_VARIABLES) {
            throw new IOException("Bad log count");
        }

        Hashtable table = new Hashtable();

        for (int i = 0; i < count; i++) {
            table.put(d.readUTF(), "1");
        }

        return table;
    }

    private void resetState() {
        nums.clear();
        strs.clear();

        numAlias.clear();
        strConst.clear();
        userSubs.clear();

        globalEnabled = false;
        fileLogEnabled = false;
        labelLogEnabled = false;

        continueLabel = null;
        continuation = "";
        statementRest = "";

        callArgs = new Object[0];

        for (int i = 0; i < MAX_STACK; i++) {
            stRest[i] = null;
            stArgs[i] = null;
        }

        sp = 0;

        pendingEv = -1;
        evKind = EV_END;

        text = "";

        choiceText = null;
        choiceLabel = null;
        choiceGosub = false;

        curFile = -1;
        lines = new String[0];

        pc = 0;
    }

    private static void writeArgs(
            DataOutputStream d, Object[] args)
            throws IOException {

        int count = args == null ? 0 : args.length;

        d.writeInt(count);

        for (int i = 0; i < count; i++) {
            Object obj = args[i];

            if (obj instanceof Integer) {
                d.writeByte(1);
                d.writeInt(((Integer) obj).intValue());
            } else {
                d.writeByte(2);
                d.writeUTF(obj == null ? "" : obj.toString());
            }
        }
    }

    private static Object[] readArgs(DataInputStream d)
            throws IOException {

        int count = d.readInt();

        if (count < 0 || count > MAX_ARGS) {
            throw new IOException("Bad argument count");
        }

        Object[] values = new Object[count];

        for (int i = 0; i < count; i++) {
            int tag = d.readByte();

            if (tag == 1) {
                values[i] = new Integer(d.readInt());
            } else if (tag == 2) {
                values[i] = d.readUTF();
            } else {
                throw new IOException("Bad argument type");
            }
        }

        return values;
    }

    public byte[] saveState() throws IOException {
        return saveState(true);
    }

    public byte[] saveState(boolean flush) throws IOException {
        if (curFile < 0 || curFile >= files.length) {
            throw new IOException("No active scene");
        }

        if (flush) flushGlobals();

        ByteArrayOutputStream bo =
                new ByteArrayOutputStream(1024);

        DataOutputStream d = new DataOutputStream(bo);

        d.writeInt(SAVE_VERSION);

        d.writeUTF(files[curFile]);

        d.writeUTF(continueLabel == null
                ? "" : continueLabel);

        d.writeInt(pc);
        d.writeInt(sp);

        for (int i = 0; i < sp; i++) {
            d.writeUTF(files[stFile[i]]);
            d.writeInt(stPc[i]);

            d.writeUTF(stRest[i] == null ? "" : stRest[i]);

            writeArgs(d, stArgs[i]);
        }

        writeNumbers(d, nums);
        writeStrings(d, strs);

        boolean has = choiceLabel != null;

        d.writeBoolean(has);

        if (has) {
            d.writeBoolean(choiceGosub);
            d.writeInt(choiceLabel.length);

            for (int i = 0; i < choiceLabel.length; i++) {
                d.writeUTF(choiceText[i]);
                d.writeUTF(choiceLabel[i]);
            }
        }

        d.writeUTF(continuation);
        d.writeUTF(text == null ? "" : text);

        d.writeInt(pendingEv);

        writeArgs(d, callArgs);

        d.flush();

        return bo.toByteArray();
    }

    public boolean loadState(byte[] data) {
        if (data == null || data.length < 8) return false;

        try {
            DataInputStream d = new DataInputStream(
                    new ByteArrayInputStream(data));

            int version = d.readInt();

            if (version != 2 && version != SAVE_VERSION) {
                host.log("[LOAD] Unknown parser version: "
                        + version);

                return false;
            }

            int f = fileIndex(d.readUTF());

            String cont = d.readUTF();

            int newPc = d.readInt();

            if (f < 0 || newPc < 0) return false;

            String[] newLines = load(f);

            if (newPc > newLines.length) return false;

            int nsp = d.readInt();

            if (nsp < 0 || nsp > MAX_STACK) return false;

            int[] sf = new int[MAX_STACK];
            int[] spc = new int[MAX_STACK];

            String[] sr = new String[MAX_STACK];
            Object[][] sa = new Object[MAX_STACK][];

            for (int i = 0; i < nsp; i++) {
                sf[i] = fileIndex(d.readUTF());
                spc[i] = d.readInt();

                if (sf[i] < 0 || spc[i] < 0) return false;

                if (spc[i] > load(sf[i]).length) {
                    return false;
                }

                if (version >= 3) {
                    sr[i] = d.readUTF();
                    sa[i] = readArgs(d);
                } else {
                    sr[i] = "";
                    sa[i] = new Object[0];
                }
            }

            Hashtable nn = readNumbers(d);
            Hashtable ss = readStrings(d);

            String[] ct = null;
            String[] cl = null;

            boolean cg = false;

            if (d.readBoolean()) {
                cg = d.readBoolean();

                int count = d.readInt();

                if (count <= 0 || count > MAX_CHOICES) {
                    return false;
                }

                ct = new String[count];
                cl = new String[count];

                for (int i = 0; i < count; i++) {
                    ct[i] = d.readUTF();
                    cl[i] = d.readUTF();

                    if (cl[i].length() == 0) return false;
                }
            }

            String savedRest = "";
            String savedText = "";

            int savedEvent = -1;

            Object[] savedArgs = new Object[0];

            if (version >= 3) {
                savedRest = d.readUTF();
                savedText = d.readUTF();

                savedEvent = d.readInt();

                if (savedEvent < -1
                        || savedEvent > EV_BOOTED) {
                    return false;
                }

                savedArgs = readArgs(d);
            }

            if (version == 2 && globalEnabled) {
                migrateOldGlobals(nn, ss);
            }

            curFile = f;
            lines = newLines;
            pc = newPc;

            continueLabel = cont.length() == 0
                    ? null : cont;

            continuation = savedRest;
            statementRest = "";

            text = savedText;

            pendingEv = savedEvent;

            sp = nsp;

            stFile = sf;
            stPc = spc;

            stRest = sr;
            stArgs = sa;

            nums = nn;
            strs = ss;

            choiceText = ct;
            choiceLabel = cl;

            choiceGosub = cg;

            callArgs = savedArgs;

            if (DEBUG) {
                host.log("[LOAD] Parser version " + version
                        + " at " + where());

                printProgress();
            }

            return true;

        } catch (Exception e) {
            host.log("[LOAD] Parser state failed: " + e);
            return false;
        }
    }

    private void migrateOldGlobals(
            Hashtable oldNums, Hashtable oldStrs) {

        Vector keys = new Vector();

        Enumeration e = oldNums.keys();

        while (e.hasMoreElements()) {
            String k = (String) e.nextElement();

            if (isGlobal(k)) keys.addElement(k);
        }

        for (int i = 0; i < keys.size(); i++) {
            String k = (String) keys.elementAt(i);
            Object value = oldNums.remove(k);

            if (!globalNums.containsKey(k)) {
                globalNums.put(k, value);
                globalDirty = true;
            }
        }

        keys.removeAllElements();

        e = oldStrs.keys();

        while (e.hasMoreElements()) {
            String k = (String) e.nextElement();

            if (isGlobal(k)) keys.addElement(k);
        }

        for (int i = 0; i < keys.size(); i++) {
            String k = (String) keys.elementAt(i);
            Object value = oldStrs.remove(k);

            if (!globalStrs.containsKey(k)) {
                globalStrs.put(k, value);
                globalDirty = true;
            }
        }
    }

    private int fileIndex(String name) {
        int lo = 0;
        int hi = files.length - 1;

        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;

            int cmp = files[mid].compareTo(name);

            if (cmp == 0) return mid;

            if (cmp < 0) {
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }

        return -1;
    }
}