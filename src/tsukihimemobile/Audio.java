package tsukihimemobile;

import javax.microedition.io.file.FileConnection;
import javax.microedition.media.Manager;
import javax.microedition.media.Player;
import javax.microedition.media.control.VolumeControl;
import java.io.InputStream;

/** Background music + one sound effect through MMAPI. Every failure is swallowed: a game without sound still runs. */
public class Audio {

    private static final int VOLUME = 85;
    private static final int MAX_FAILURES = 4;

    private static class Slot {
        Player player;
        FileConnection conn;
        InputStream in;
        String name = "";

        void close() {
            if (player != null) {
                try { player.stop(); } catch (Throwable t) {}
                try { player.close(); } catch (Throwable t) {}
                player = null;
            }
            if (in != null) { try { in.close(); } catch (Throwable t) {} in = null; }
            if (conn != null) { try { conn.close(); } catch (Throwable t) {} conn = null; }
            name = "";
        }
    }

    private Slot bgm = new Slot();
    private Slot se = new Slot();
    private boolean enabled = true;
    private int failures = 0;

    public synchronized void setEnabled(boolean on) {
        enabled = on;
        if (on) failures = 0;
        else stopAll();
    }

    public synchronized boolean isEnabled() {
        return enabled;
    }

    public synchronized void playBgm(String rel, boolean loop) {
        play(bgm, rel, loop);
    }

    public synchronized void playSe(String rel, boolean loop) {
        play(se, rel, loop);
    }

    public synchronized void stopBgm() { bgm.close(); }

    public synchronized void stopSe() { se.close(); }

    public synchronized void stopAll() {
        bgm.close();
        se.close();
    }

    public synchronized String currentBgm() { return bgm.name; }

    private void play(Slot s, String rel, boolean loop) {
        if (!enabled || rel == null) return;
        if (rel.equals(s.name) && s.player != null) return;    // already playing this one
        s.close();
        try {
            s.conn = Res.openConn(rel);
            if (s.conn == null) return;
            s.in = s.conn.openInputStream();
            s.player = Manager.createPlayer(s.in, "audio/mpeg");
        } catch (Throwable t) {
            System.out.println("audio (stream) failed: " + rel + " " + t);
            s.close();
            try {
                s.player = Manager.createPlayer(Res.base + rel);
            } catch (Throwable t2) {
                System.out.println("audio (locator) failed: " + rel + " " + t2);
                failed();
                return;
            }
        }
        try {
            s.player.realize();
            s.player.setLoopCount(loop ? -1 : 1);
            try {
                VolumeControl vc = (VolumeControl) s.player.getControl("VolumeControl");
                if (vc != null) vc.setLevel(VOLUME);
            } catch (Throwable t) {}
            s.player.start();
            s.name = rel;
        } catch (Throwable t) {
            System.out.println("audio start failed: " + rel + " " + t);
            s.close();
            failed();
        }
    }

    private void failed() {
        failures++;
        if (failures >= MAX_FAILURES) {
            System.out.println("audio disabled after repeated failures");
            enabled = false;
        }
    }
}
