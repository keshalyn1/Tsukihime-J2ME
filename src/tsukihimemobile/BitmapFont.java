package tsukihimemobile;

import javax.microedition.lcdui.Graphics;
import javax.microedition.lcdui.Image;
import javax.microedition.lcdui.game.Sprite;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/** BMFont (text .fnt + png atlas) renderer. */
public class BitmapFont {

    private static final int N = 1300;

    private Image fontImage;
    private short[] charX = new short[N];
    private short[] charY = new short[N];
    private byte[] charW = new byte[N];
    private byte[] charH = new byte[N];
    private byte[] charXOffset = new byte[N];
    private byte[] charYOffset = new byte[N];
    private byte[] charXAdvance = new byte[N];
    private int lineHeight = 12;

    public BitmapFont() {
        try {
            InputStream isImg = getClass().getResourceAsStream("/tsukihimemobile/tsuki_font.png");
            if (isImg != null) {
                fontImage = makeTransparent(Image.createImage(isImg));
                isImg.close();
            } else {
                System.out.println("font png not found in jar");
            }
            InputStream isFnt = getClass().getResourceAsStream("/tsukihimemobile/tsuki_font.fnt");
            if (isFnt != null) {
                parseFontFile(isFnt);
                isFnt.close();
            } else {
                System.out.println("font fnt not found in jar");
            }
        } catch (Exception e) {
            System.out.println("font init error: " + e);
        }
    }

    /**
     * The atlas is an opaque greyscale picture (white glyphs on black). Turn the grey level into alpha,
     * so letters can be drawn over any picture without black boxes. Atlases that already have
     * transparency are left alone.
     */
    private static Image makeTransparent(Image img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int[] px = new int[w * h];
        img.getRGB(px, 0, w, 0, 0, w, h);
        for (int i = 0; i < px.length; i++) {
            if ((px[i] >>> 24) != 0xFF) return img;
        }
        for (int i = 0; i < px.length; i++) {
            int g = px[i] & 0xFF;
            px[i] = (g << 24) | 0x00FFFFFF;
        }
        return Image.createRGBImage(px, w, h, true);
    }

    private void parseFontFile(InputStream is) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] chunk = new byte[1024];
        int n;
        while ((n = is.read(chunk, 0, chunk.length)) > 0) bo.write(chunk, 0, n);
        byte[] data = bo.toByteArray();

        StringBuffer sb = new StringBuffer();
        for (int i = 0; i <= data.length; i++) {
            int ch = (i < data.length) ? (data[i] & 0xFF) : '\n';
            if (ch == '\n') {
                String line = sb.toString().trim();
                sb.setLength(0);
                if (line.startsWith("char id=")) {
                    int id = Integer.parseInt(getFntValue(line, "id="));
                    if (id >= 0 && id < N) {
                        charX[id] = Short.parseShort(getFntValue(line, "x="));
                        charY[id] = Short.parseShort(getFntValue(line, "y="));
                        charW[id] = Byte.parseByte(getFntValue(line, "width="));
                        charH[id] = Byte.parseByte(getFntValue(line, "height="));
                        charXOffset[id] = Byte.parseByte(getFntValue(line, "xoffset="));
                        charYOffset[id] = Byte.parseByte(getFntValue(line, "yoffset="));
                        charXAdvance[id] = Byte.parseByte(getFntValue(line, "xadvance="));
                    }
                } else if (line.startsWith("common lineHeight=")) {
                    lineHeight = Integer.parseInt(getFntValue(line, "lineHeight="));
                }
            } else if (ch != '\r') {
                sb.append((char) ch);
            }
        }
    }

    private String getFntValue(String line, String key) {
        int start = line.indexOf(key);
        if (start == -1) return "0";
        start += key.length();
        int end = line.indexOf(' ', start);
        if (end == -1) end = line.length();
        return line.substring(start, end).trim();
    }

    /**
     * Replace characters the font does not have (long dash, ellipsis, quotes ...) by look-alikes,
     * anything else unknown becomes '?'.
     */
    public String normalize(String s) {
        if (s == null) return "";
        StringBuffer sb = new StringBuffer(s.length() + 8);
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\u2014': case '\u2013': case '\u2212': case '\u2015':
                    sb.append('-');
                    break;
                case '\u2026':
                    sb.append("...");
                    break;
                case '\u201C': case '\u201D': case '\u201E': case '\u00AB': case '\u00BB':
                    sb.append('"');
                    break;
                case '\u2018': case '\u2019': case '\u201A':
                    sb.append('\'');
                    break;
                case '\u00A0':
                    sb.append(' ');
                    break;
                case '\u2116':
                    sb.append("No");
                    break;
                case '\u2022':
                    sb.append('*');
                    break;
                case '\u00AD':
                    break;
                case '\n':
                    sb.append('\n');
                    break;
                default:
                    if (c < N && (charXAdvance[c] != 0 || c == ' ')) sb.append(c);
                    else if (c == '\t') sb.append(' ');
                    else sb.append('?');
            }
        }
        return sb.toString();
    }

    public int getCharWidth(char ch) {
        int id = (int) ch;
        if (id < 0 || id >= N) id = 63;
        return charXAdvance[id];
    }

    public int getStringWidth(String text) {
        if (text == null) return 0;
        int width = 0;
        int len = text.length();
        for (int i = 0; i < len; i++) width += getCharWidth(text.charAt(i));
        return width;
    }

    public int getLineHeight() {
        return lineHeight;
    }

    public void drawString(Graphics g, String text, int x, int y) {
        if (fontImage == null || text == null) return;
        int currentX = x;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            int id = (int) text.charAt(i);
            if (id < 0 || id >= N) id = 63;
            int w = charW[id];
            int h = charH[id];
            if (w > 0 && h > 0) {
                g.drawRegion(fontImage, charX[id], charY[id], w, h, Sprite.TRANS_NONE,
                        currentX + charXOffset[id], y + charYOffset[id], Graphics.TOP | Graphics.LEFT);
            }
            currentX += charXAdvance[id];
        }
    }
}
