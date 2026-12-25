package tsukihimemobile;

/** Callbacks the script interpreter uses to change what is on screen / what is playing. */
public interface ScriptHost {
    /** Show an image as background. path is exactly as written in the script. hint = preferred folder or null. */
    void background(String path, String hint);

    /** Fill the background with a solid colour (bg black / bg white / bg #rrggbb). */
    void backgroundColor(int rgb);

    /** Show a sprite. pos is 'l', 'c' or 'r'. path may start with ":a;" (alpha mask in right half). */
    void sprite(String path, char pos);

    /** Remove a sprite: 'l', 'c', 'r', or 'a' for all of them. */
    void clearSprite(char pos);

    /** lsp: a free-standing sprite. x, y are in the original 640x480 coordinates (top-left corner). */
    void freeSprite(int id, String path, int x, int y);

    /** csp: remove one free sprite, or all of them when id is -1. */
    void clearFreeSprite(int id);

    void bgm(String path, boolean loop);
    void bgmStop();
    void se(String path, boolean loop);
    void seStop();

    /** Empty the text window. */
    void clearText();

    /** Pause (milliseconds). The host may shorten it. */
    void sleep(int ms);

    void log(String msg);
}
