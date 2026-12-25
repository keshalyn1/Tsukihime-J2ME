package tsukihimemobile;

/** Where scene files come from (phone file system, or a PC folder in tests). */
public interface ScriptSource {
    /** Names of the scene files (sc_NNNN__label.txt). */
    String[] list();

    /** Raw bytes of one scene file, or null if it cannot be read. */
    byte[] read(String name);
}
