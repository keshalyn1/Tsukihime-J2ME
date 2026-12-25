package tsukihimemobile;

import javax.microedition.midlet.*;
import javax.microedition.lcdui.*;

public class Midlet extends MIDlet {

    private GameScreen gameScreen;

    public void startApp() {
        if (gameScreen == null) {
            gameScreen = new GameScreen(this);
            Display.getDisplay(this).setCurrent(gameScreen);
        }
    }

    public void pauseApp() {
    }

    public void destroyApp(boolean unconditional) {
        if (gameScreen != null) {
            gameScreen.stop();
            gameScreen = null;
        }
        notifyDestroyed();
    }

    /** Called by the game when the player picks "Exit". */
    public void quit() {
        destroyApp(true);
    }
}
