package tsukihimemobile;

import javax.microedition.io.Connection;
import javax.microedition.io.Connector;
import javax.microedition.io.file.FileConnection;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.Hashtable;
import java.util.Vector;

/** Access to the tsuki_res folder (FileConnection) and a one-time index of what is inside it. */
public class Res {

    /** Folder searched first for pictures, in this order, when a name is not found in the folder the script names. */
    private static final String[] PREFERRED = {
        "bg", "event", "tachi", "title", "word", "option", "gameopt",
        "gamestart", "gallery", "endinglist", "endlist", "icon", "tracks", "samples"
    };

    private static class Folder {
        String name;            // real name on disk
        Hashtable files = new Hashtable();   // lower-case base name -> real file name
    }

    public static String base = null;       // e.g. file:///root/e/tsuki_res/
    private static Hashtable folders = new Hashtable();   // lower-case folder -> Folder
    private static Vector order = new Vector();           // lower-case folder names, search order

    private Res() {}

    // ------------------------------------------------------------------ setup

    /** Returns false when the tsuki_res folder could not be found. */
    public static boolean init() {
        base = findBase();
        if (base == null) return false;
        folders.clear();
        order.removeAllElements();

        String[] root = list("");
        Vector found = new Vector();
        for (int i = 0; i < root.length; i++) {
            String n = root[i];
            if (n.endsWith("/")) {
                String f = n.substring(0, n.length() - 1);
                if (!f.toLowerCase().equals("scene")) found.addElement(f);
            }
        }
        for (int i = 0; i < PREFERRED.length; i++) {
            for (int j = 0; j < found.size(); j++) {
                String f = (String) found.elementAt(j);
                if (f.toLowerCase().equals(PREFERRED[i])) { indexFolder(f); break; }
            }
        }
        for (int j = 0; j < found.size(); j++) {
            String f = (String) found.elementAt(j);
            if (!folders.containsKey(f.toLowerCase())) indexFolder(f);
        }
        System.out.println("resources indexed: " + folders.size() + " folders");
        return true;
    }

    private static void indexFolder(String name) {
        Folder fo = new Folder();
        fo.name = name;
        String[] names = list(name);
        for (int i = 0; i < names.length; i++) {
            String n = names[i];
            if (n.endsWith("/")) continue;
            String lower = n.toLowerCase();
            String key = baseName(lower);
            boolean png = lower.endsWith(".png");
            if (!fo.files.containsKey(key) || png) fo.files.put(key, n);
        }
        String lf = name.toLowerCase();
        folders.put(lf, fo);
        order.addElement(lf);
        System.out.println("  " + name + ": " + fo.files.size() + " files");
    }

    private static String findBase() {
        String[] roots = {
            System.getProperty("fileconn.dir.memorycard"),
            System.getProperty("fileconn.dir.extcard"),
            System.getProperty("fileconn.dir.card"),
            "file:///localhost/other/",
            "file:///card/other/",
            "file:///extcard/other/",
            "file:///E:/",
            "file:///root/e/"
        };
        for (int i = 0; i < roots.length; i++) {
            if (roots[i] == null) continue;
            String url = roots[i];
            if (!url.endsWith("/")) url += "/";
            url += "tsuki_res/";
            Connection c = null;
            try {
                c = Connector.open(url, Connector.READ);
                if (c instanceof FileConnection && ((FileConnection) c).exists()) {
                    System.out.println("resource path: " + url);
                    return url;
                }
            } catch (Exception e) {
            } finally {
                try { if (c != null) c.close(); } catch (Exception e) {}
            }
        }
        System.out.println("tsuki_res not found, tried " + roots.length + " roots");
        return null;
    }

    // ------------------------------------------------------------ file access

    /** Entries of a sub folder ("" = tsuki_res itself). Folders end with '/'. */
    public static String[] list(String folder) {
        Connection c = null;
        try {
            String url = base + (folder.length() > 0 ? folder + "/" : "");
            c = Connector.open(url, Connector.READ);
            if (!(c instanceof FileConnection)) return new String[0];
            Enumeration e = ((FileConnection) c).list();
            Vector v = new Vector();
            while (e.hasMoreElements()) v.addElement(e.nextElement());
            String[] r = new String[v.size()];
            v.copyInto(r);
            return r;
        } catch (Exception ex) {
            System.out.println("list failed: " + folder + " " + ex);
            return new String[0];
        } finally {
            try { if (c != null) c.close(); } catch (Exception e) {}
        }
    }

    /** Whole file as bytes, or null. */
    public static byte[] readAll(String rel) {
        if (rel == null || base == null) return null;
        FileConnection fc = null;
        InputStream is = null;
        try {
            fc = (FileConnection) Connector.open(base + rel, Connector.READ);
            if (!fc.exists() || fc.isDirectory()) return null;
            is = fc.openInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = is.read(chunk, 0, chunk.length)) > 0) bo.write(chunk, 0, n);
            return bo.toByteArray();
        } catch (Exception e) {
            System.out.println("read failed: " + rel + " " + e);
            return null;
        } finally {
            try { if (is != null) is.close(); } catch (Exception e) {}
            try { if (fc != null) fc.close(); } catch (Exception e) {}
        }
    }

    /** Open (and keep open) a file for streaming, e.g. music. Caller closes it. */
    public static FileConnection openConn(String rel) {
        if (rel == null || base == null) return null;
        try {
            FileConnection fc = (FileConnection) Connector.open(base + rel, Connector.READ);
            if (fc.exists() && !fc.isDirectory()) return fc;
            fc.close();
        } catch (Exception e) {
            System.out.println("open failed: " + rel + " " + e);
        }
        return null;
    }

    // ------------------------------------------------------------ name lookup

    /** "bg\\ark01.jpg" -> "ark01" */
    private static String baseName(String path) {
        String p = path.replace('\\', '/');
        int s = p.lastIndexOf('/');
        if (s >= 0) p = p.substring(s + 1);
        int d = p.lastIndexOf('.');
        if (d > 0) p = p.substring(0, d);
        return p.toLowerCase().trim();
    }

    /** Drop NScripter's ":a;" style prefix. */
    public static String stripPrefix(String p) {
        p = p.trim();
        if (p.length() >= 3 && p.charAt(0) == ':' && p.charAt(2) == ';') return p.substring(3);
        return p;
    }

    /** Folder written in the script path (last directory component), lower case, or null. */
    private static String folderOf(String path) {
        String p = path.replace('\\', '/');
        int s = p.lastIndexOf('/');
        if (s <= 0) return null;
        String dir = p.substring(0, s);
        int s2 = dir.lastIndexOf('/');
        if (s2 >= 0) dir = dir.substring(s2 + 1);
        return dir.toLowerCase().trim();
    }

    /** Path relative to tsuki_res of a picture/sound named in a script, or null. */
    public static String find(String scriptPath, String hintFolder) {
        String p = stripPrefix(scriptPath);
        String name = baseName(p);
        String pathFolder = folderOf(p);
        String hint = hintFolder == null ? null : hintFolder.toLowerCase();

        String r = lookup(hint, name);
        if (r == null) r = lookup(pathFolder, name);
        if (r != null) return r;
        for (int i = 0; i < order.size(); i++) {
            r = lookup((String) order.elementAt(i), name);
            if (r != null) return r;
        }
        return null;
    }

    private static String lookup(String folder, String name) {
        if (folder == null) return null;
        Folder fo = (Folder) folders.get(folder);
        if (fo == null) return null;
        String f = (String) fo.files.get(name);
        if (f == null) return null;
        return fo.name + "/" + f;
    }
}
