package tsukihimemobile;

import java.util.Vector;

/** Scene files from tsuki_res/scene on the phone / emulator file system. */
public class FileScriptSource implements ScriptSource {

    public String[] list() {
        String[] all = Res.list("scene");
        Vector v = new Vector();
        for (int i = 0; i < all.length; i++) {
            if (all[i].toLowerCase().endsWith(".txt")) v.addElement(all[i]);
        }
        String[] r = new String[v.size()];
        v.copyInto(r);
        return r;
    }

    public byte[] read(String name) {
        return Res.readAll("scene/" + name);
    }
}
