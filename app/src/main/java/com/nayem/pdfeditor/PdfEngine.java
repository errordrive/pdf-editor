package com.nayem.pdfeditor;

import android.content.Context;
import android.graphics.Color;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.cos.COSName;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream;
import com.tom_roush.pdfbox.pdmodel.PDResources;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException;
import com.tom_roush.pdfbox.pdmodel.font.PDFont;
import com.tom_roush.pdfbox.pdmodel.font.PDFontDescriptor;
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font;
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font;
import com.tom_roush.pdfbox.text.PDFTextStripper;
import com.tom_roush.pdfbox.text.TextPosition;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Core PDF logic: text-block extraction with font metadata, the three
 * font-preservation tiers, and applying edits on save.
 *
 * Coordinate notes (PDFBox TextPosition):
 *  - getXDirAdj()/getYDirAdj() are display coordinates, origin top-left,
 *    y measured down to the text baseline.
 *  - PDF user space origin is bottom-left, so baselineY = pageHeight - yDirAdj.
 * All TextBlock/Edit geometry below is stored in PDF points:
 *  x = left edge, baselineY = baseline from bottom, width/height in points.
 */
public final class PdfEngine {

    public static final int TIER_EXACT = 1;    // original embedded font object reused
    public static final int TIER_MATCHED = 2;  // system font file matched by class
    public static final int TIER_STANDARD = 3; // PDF standard-14 match

    public static final int KIND_SANS = 0;
    public static final int KIND_SERIF = 1;
    public static final int KIND_MONO = 2;
    public static final int KIND_BANGLA = 3;

    /** One tappable run/line of existing text. */
    public static final class TextBlock {
        public int page;              // 0-based
        public String text;
        public float x;               // left, PDF points
        public float baselineY;       // baseline from page bottom, PDF points
        public float width;
        public float height;
        public float fontSize;
        public String fontName;
        public PDFont font;           // font object from the extraction document
        public boolean bold;
        public boolean italic;
        public int kind;

        public float topFromTop(float pageHeight) {
            return pageHeight - baselineY - height * 0.85f;
        }
    }

    /** One queued change. Applied only when saving; original file untouched. */
    public static final class Edit {
        public static final int REPLACE = 0;
        public static final int DELETE = 1;
        public static final int ADD = 2;

        public int type;
        public int page;
        public String oldText = "";
        public String newText = "";
        public float x;
        public float baselineY;
        public float width;           // original block width (fit target)
        public float height;
        public float fontSize = 12f;
        public String fontName = "";
        public boolean bold;
        public boolean italic;
        public int kind = KIND_SANS;
        public int tier = TIER_MATCHED;
        public boolean fitWidth = true;
        public int textColor = Color.BLACK;
        public int bgColor = Color.WHITE;
        public boolean bgUniform = true;

        public String tierLabel() {
            if (tier == TIER_EXACT) return "Exact font";
            if (tier == TIER_MATCHED) return "Matched font";
            return "Standard match";
        }
    }

    public static final class FontInfo {
        public String name;
        public String type;
        public boolean embedded;
        public boolean subset;
        public int pages;
    }

    public static class EncryptedException extends IOException {
        public EncryptedException(String msg) { super(msg); }
    }

    private final byte[] bytes;
    private final PDDocument extractDoc;
    private final List<List<TextBlock>> blocksByPage = new ArrayList<>();
    private final List<float[]> pageSizes = new ArrayList<>(); // {w,h} points
    private final boolean encrypted;
    private int totalBlocks;

    private PdfEngine(byte[] bytes, PDDocument doc) throws IOException {
        this.bytes = bytes;
        this.extractDoc = doc;
        this.encrypted = doc.isEncrypted();
        int n = doc.getNumberOfPages();
        for (int i = 0; i < n; i++) {
            PDPage page = doc.getPage(i);
            PDRectangle box = page.getMediaBox();
            float w = box.getWidth();
            float h = box.getHeight();
            int rot = page.getRotation();
            if (rot == 90 || rot == 270) { float t = w; w = h; h = t; }
            pageSizes.add(new float[]{w, h});
            List<TextBlock> blocks = extractPage(doc, i, h);
            blocksByPage.add(blocks);
            totalBlocks += blocks.size();
        }
    }

    public static void init(Context ctx) {
        PDFBoxResourceLoader.init(ctx.getApplicationContext());
    }

    public static PdfEngine open(byte[] bytes) throws IOException {
        PDDocument doc;
        try {
            doc = PDDocument.load(bytes);
        } catch (InvalidPasswordException e) {
            throw new EncryptedException("This PDF is password-protected. "
                    + "Remove the password first, then open it here.");
        }
        return new PdfEngine(bytes, doc);
    }

    public int pageCount() { return pageSizes.size(); }
    public float pageWidth(int p) { return pageSizes.get(p)[0]; }
    public float pageHeight(int p) { return pageSizes.get(p)[1]; }
    public List<TextBlock> blocks(int p) { return blocksByPage.get(p); }
    public int totalBlocks() { return totalBlocks; }
    public boolean isEncrypted() { return encrypted; }
    public byte[] bytes() { return bytes; }

    public void close() {
        try { extractDoc.close(); } catch (IOException ignored) { }
    }

    // ------------------------------------------------------------------
    // Extraction
    // ------------------------------------------------------------------

    private static final class RunCollector extends PDFTextStripper {
        final List<TextBlock> runs = new ArrayList<>();
        private final int pageIndex;
        private final float pageHeight;

        RunCollector(int pageIndex, float pageHeight) throws IOException {
            this.pageIndex = pageIndex;
            this.pageHeight = pageHeight;
            setSortByPosition(true);
        }

        @Override
        protected void writeString(String text, List<TextPosition> positions) {
            if (text == null || positions == null || positions.isEmpty()) return;
            String trimmed = text.trim();
            if (trimmed.isEmpty()) return;
            TextPosition first = positions.get(0);
            TextPosition last = positions.get(positions.size() - 1);

            TextBlock b = new TextBlock();
            b.page = pageIndex;
            b.text = text;
            b.x = first.getXDirAdj();
            b.baselineY = pageHeight - first.getYDirAdj();
            float endX = last.getXDirAdj() + last.getWidthDirAdj();
            b.width = Math.max(1f, endX - b.x);
            float size = first.getFontSizeInPt();
            float yScale = Math.abs(first.getYScale());
            if (size <= 0 || (yScale > 0 && (size / yScale < 0.4f || size / yScale > 2.5f))) {
                size = yScale > 0 ? yScale : 12f;
            }
            b.fontSize = size;
            float h = first.getHeightDir();
            b.height = h > 0 ? h : size;
            b.font = first.getFont();
            b.fontName = b.font != null && b.font.getName() != null
                    ? b.font.getName() : "Unknown";
            b.bold = isBoldName(b.fontName);
            b.italic = isItalicName(b.fontName);
            b.kind = classify(b.fontName, text);
            runs.add(b);
        }
    }

    private static List<TextBlock> extractPage(PDDocument doc, int pageIndex,
                                               float pageHeight) throws IOException {
        RunCollector stripper = new RunCollector(pageIndex, pageHeight);
        stripper.setStartPage(pageIndex + 1); // stripper pages are 1-based
        stripper.setEndPage(pageIndex + 1);
        stripper.getText(doc);
        return mergeRuns(stripper.runs);
    }

    /** Merge runs that sit on the same line into one tappable block. */
    private static List<TextBlock> mergeRuns(List<TextBlock> runs) {
        Collections.sort(runs, new Comparator<TextBlock>() {
            @Override public int compare(TextBlock a, TextBlock b) {
                int c = Float.compare(b.baselineY, a.baselineY); // top line first
                if (Math.abs(a.baselineY - b.baselineY) > 2f) return c;
                return Float.compare(a.x, b.x);
            }
        });
        List<TextBlock> out = new ArrayList<>();
        for (TextBlock r : runs) {
            TextBlock cur = out.isEmpty() ? null : out.get(out.size() - 1);
            boolean merge = false;
            if (cur != null) {
                float gap = r.x - (cur.x + cur.width);
                merge = Math.abs(r.baselineY - cur.baselineY) <= Math.max(2f, cur.fontSize * 0.35f)
                        && Math.abs(r.fontSize - cur.fontSize) <= 0.6f
                        && safeEq(r.fontName, cur.fontName)
                        && gap >= -cur.fontSize * 0.5f
                        && gap <= cur.fontSize * 1.4f;
                if (merge) {
                    boolean needSpace = gap > cur.fontSize * 0.22f
                            && !cur.text.endsWith(" ") && !r.text.startsWith(" ");
                    cur.text = cur.text + (needSpace ? " " : "") + r.text;
                    cur.width = (r.x + r.width) - cur.x;
                    cur.height = Math.max(cur.height, r.height);
                }
            }
            if (!merge) {
                TextBlock copy = new TextBlock();
                copy.page = r.page; copy.text = r.text; copy.x = r.x;
                copy.baselineY = r.baselineY; copy.width = r.width;
                copy.height = r.height; copy.fontSize = r.fontSize;
                copy.fontName = r.fontName; copy.font = r.font;
                copy.bold = r.bold; copy.italic = r.italic; copy.kind = r.kind;
                out.add(copy);
            }
        }
        // Trim block text edges for display/editing.
        for (TextBlock b : out) b.text = b.text.trim();
        return out;
    }

    private static boolean safeEq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    // ------------------------------------------------------------------
    // Font classification + tiers
    // ------------------------------------------------------------------

    public static boolean isBoldName(String name) {
        String n = name.toLowerCase(Locale.US);
        return n.contains("bold") || n.contains("black") || n.contains("heavy")
                || n.contains("semibold") || n.contains("demi");
    }

    public static boolean isItalicName(String name) {
        String n = name.toLowerCase(Locale.US);
        return n.contains("italic") || n.contains("oblique");
    }

    public static boolean hasBangla(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u0980' && c <= '\u09FF') return true;
        }
        return false;
    }

    public static int classify(String fontName, String text) {
        if (hasBangla(text)) return KIND_BANGLA;
        String n = fontName == null ? "" : fontName.toLowerCase(Locale.US);
        if (n.contains("bengali") || n.contains("bangla") || n.contains("kalpurush")
                || n.contains("sutonny") || n.contains("solaiman")
                || n.contains("hindsiliguri") || n.contains("hind siliguri")) {
            return KIND_BANGLA;
        }
        if (n.contains("courier") || n.contains("mono") || n.contains("consolas")
                || n.contains("menlo")) {
            return KIND_MONO;
        }
        if (n.contains("times") || n.contains("serif") || n.contains("georgia")
                || n.contains("garamond") || n.contains("book") || n.contains("roman")
                || n.contains("cambria") || n.contains("palatino")) {
            return KIND_SERIF;
        }
        return KIND_SANS;
    }

    public static String kindLabel(int kind) {
        switch (kind) {
            case KIND_SERIF: return "Serif";
            case KIND_MONO: return "Mono";
            case KIND_BANGLA: return "Bangla";
            default: return "Sans";
        }
    }

    /** True if the font can encode every character (subset fonts often cannot). */
    public static boolean fontCovers(PDFont font, String text) {
        if (font == null || text == null || text.isEmpty()) return false;
        try {
            font.encode(text);
            float w = font.getStringWidth(text);
            return w > 0;
        } catch (Exception e) {
            return false;
        }
    }

    /** Candidate system font files per class, first existing wins. */
    private static String[] systemCandidates(int kind, boolean bold, boolean italic) {
        switch (kind) {
            case KIND_BANGLA:
                return bold
                        ? new String[]{"/system/fonts/NotoSansBengali-Bold.ttf",
                                       "/system/fonts/NotoSansBengali-Regular.ttf",
                                       "/system/fonts/NotoSerifBengali-Bold.ttf",
                                       "/system/fonts/NotoSerifBengali-Regular.ttf"}
                        : new String[]{"/system/fonts/NotoSansBengali-Regular.ttf",
                                       "/system/fonts/NotoSerifBengali-Regular.ttf",
                                       "/system/fonts/NotoSansBengaliUI-Regular.ttf"};
            case KIND_SERIF:
                if (bold && italic) return new String[]{"/system/fonts/NotoSerif-BoldItalic.ttf",
                        "/system/fonts/NotoSerif-Bold.ttf", "/system/fonts/NotoSerif-Regular.ttf"};
                if (bold) return new String[]{"/system/fonts/NotoSerif-Bold.ttf",
                        "/system/fonts/NotoSerif-Regular.ttf"};
                if (italic) return new String[]{"/system/fonts/NotoSerif-Italic.ttf",
                        "/system/fonts/NotoSerif-Regular.ttf"};
                return new String[]{"/system/fonts/NotoSerif-Regular.ttf"};
            case KIND_MONO:
                return new String[]{"/system/fonts/DroidSansMono.ttf",
                        "/system/fonts/RobotoMono-Regular.ttf",
                        "/system/fonts/CutiveMono.ttf",
                        "/system/fonts/Roboto-Regular.ttf"};
            default: // sans
                if (bold && italic) return new String[]{"/system/fonts/Roboto-BoldItalic.ttf",
                        "/system/fonts/Roboto-Bold.ttf", "/system/fonts/Roboto-Regular.ttf"};
                if (bold) return new String[]{"/system/fonts/Roboto-Bold.ttf",
                        "/system/fonts/Roboto-Regular.ttf",
                        "/system/fonts/NotoSans-Bold.ttf"};
                if (italic) return new String[]{"/system/fonts/Roboto-Italic.ttf",
                        "/system/fonts/Roboto-Regular.ttf"};
                return new String[]{"/system/fonts/Roboto-Regular.ttf",
                        "/system/fonts/NotoSans-Regular.ttf",
                        "/system/fonts/DroidSans.ttf"};
        }
    }

    public static File systemFontFile(int kind, boolean bold, boolean italic) {
        for (String path : systemCandidates(kind, bold, italic)) {
            File f = new File(path);
            if (f.exists() && f.canRead()) return f;
        }
        return null;
    }

    /**
     * Which tier an edit will use, without loading anything heavy.
     * exactFont may be null (add-text mode).
     */
    public static int previewTier(PDFont exactFont, String newText,
                                  int kind, boolean bold, boolean italic) {
        if (exactFont != null && fontCovers(exactFont, newText)) return TIER_EXACT;
        if (systemFontFile(kind, bold, italic) != null) return TIER_MATCHED;
        return TIER_STANDARD;
    }

    private static PDFont standardFont(int kind, boolean bold, boolean italic) {
        if (kind == KIND_SERIF) {
            if (bold && italic) return PDType1Font.TIMES_BOLD_ITALIC;
            if (bold) return PDType1Font.TIMES_BOLD;
            if (italic) return PDType1Font.TIMES_ITALIC;
            return PDType1Font.TIMES_ROMAN;
        }
        if (kind == KIND_MONO) {
            if (bold && italic) return PDType1Font.COURIER_BOLD_OBLIQUE;
            if (bold) return PDType1Font.COURIER_BOLD;
            if (italic) return PDType1Font.COURIER_OBLIQUE;
            return PDType1Font.COURIER;
        }
        if (bold && italic) return PDType1Font.HELVETICA_BOLD_OBLIQUE;
        if (bold) return PDType1Font.HELVETICA_BOLD;
        if (italic) return PDType1Font.HELVETICA_OBLIQUE;
        return PDType1Font.HELVETICA;
    }

    /** Resolve the actual font to draw with, walking the tiers. Returns tier via out[0]. */
    private static PDFont resolveFont(PDDocument doc, PDFont exactFont, Edit e,
                                      Map<String, PDFont> systemCache, int[] tierOut)
            throws IOException {
        if (exactFont != null && fontCovers(exactFont, e.newText)) {
            tierOut[0] = TIER_EXACT;
            return exactFont;
        }
        File f = systemFontFile(e.kind, e.bold, e.italic);
        if (f != null) {
            String key = f.getAbsolutePath();
            PDFont loaded = systemCache.get(key);
            if (loaded == null) {
                try {
                    loaded = PDType0Font.load(doc, f);
                    systemCache.put(key, loaded);
                } catch (Exception ex) {
                    loaded = null;
                }
            }
            if (loaded != null && fontCovers(loaded, e.newText)) {
                tierOut[0] = TIER_MATCHED;
                return loaded;
            }
        }
        PDFont std = standardFont(e.kind, e.bold, e.italic);
        tierOut[0] = TIER_STANDARD;
        return std;
    }

    // ------------------------------------------------------------------
    // Font inspector
    // ------------------------------------------------------------------

    public List<FontInfo> listFonts() {
        Map<String, FontInfo> map = new LinkedHashMap<>();
        for (int i = 0; i < extractDoc.getNumberOfPages(); i++) {
            PDPage page = extractDoc.getPage(i);
            PDResources res = page.getResources();
            if (res == null) continue;
            try {
                for (COSName name : res.getFontNames()) {
                    PDFont font = res.getFont(name);
                    if (font == null) continue;
                    String fname = font.getName() != null ? font.getName() : name.getName();
                    FontInfo info = map.get(fname);
                    if (info == null) {
                        info = new FontInfo();
                        info.name = fname;
                        info.type = font.getType() != null ? font.getType() : "Font";
                        info.subset = isSubsetName(fname);
                        PDFontDescriptor fd = font.getFontDescriptor();
                        info.embedded = fd != null && (fd.getFontFile() != null
                                || fd.getFontFile2() != null || fd.getFontFile3() != null);
                        map.put(fname, info);
                    }
                    info.pages++;
                }
            } catch (IOException ignored) {
                // A broken resource dict on one page should not kill the list.
            }
        }
        return new ArrayList<>(map.values());
    }

    public static boolean isSubsetName(String name) {
        if (name == null || name.length() < 8 || name.charAt(6) != '+') return false;
        for (int i = 0; i < 6; i++) {
            char c = name.charAt(i);
            if (c < 'A' || c > 'Z') return false;
        }
        return true;
    }

    // ------------------------------------------------------------------
    // Save: reload fresh, re-extract to get live font objects, apply edits
    // ------------------------------------------------------------------

    public void saveWithEdits(List<Edit> edits, OutputStream out) throws IOException {
        PDDocument doc = PDDocument.load(bytes);
        try {
            Map<Integer, List<Edit>> byPage = new HashMap<>();
            for (Edit e : edits) {
                List<Edit> list = byPage.get(e.page);
                if (list == null) { list = new ArrayList<>(); byPage.put(e.page, list); }
                list.add(e);
            }
            Map<String, PDFont> systemCache = new HashMap<>();

            for (Map.Entry<Integer, List<Edit>> entry : byPage.entrySet()) {
                int pageIndex = entry.getKey();
                PDPage page = doc.getPage(pageIndex);
                float pageHeight = pageSizes.get(pageIndex)[1];
                List<TextBlock> freshBlocks = extractPage(doc, pageIndex, pageHeight);

                PDPageContentStream cs = new PDPageContentStream(doc, page,
                        PDPageContentStream.AppendMode.APPEND, true, true);
                try {
                    for (Edit e : entry.getValue()) {
                        applyEdit(doc, cs, e, freshBlocks, systemCache);
                    }
                } finally {
                    cs.close();
                }
            }
            doc.save(out);
        } finally {
            doc.close();
        }
    }

    private void applyEdit(PDDocument doc, PDPageContentStream cs, Edit e,
                           List<TextBlock> freshBlocks,
                           Map<String, PDFont> systemCache) throws IOException {
        if (e.type == Edit.REPLACE || e.type == Edit.DELETE) {
            // Cover the original block with the sampled background color.
            float pad = 1.5f;
            float coverY = e.baselineY - e.fontSize * 0.28f;
            float coverH = e.fontSize * 1.32f;
            cs.setNonStrokingColor(Color.red(e.bgColor) / 255f,
                    Color.green(e.bgColor) / 255f, Color.blue(e.bgColor) / 255f);
            cs.addRect(e.x - pad, coverY, e.width + pad * 2, coverH);
            cs.fill();
            if (e.type == Edit.DELETE) return;
        }
        if (e.newText == null || e.newText.isEmpty()) return;

        PDFont exact = null;
        if (e.type == Edit.REPLACE) {
            TextBlock match = matchBlock(freshBlocks, e);
            if (match != null) exact = match.font;
        }
        int[] tier = new int[1];
        PDFont font = resolveFont(doc, exact, e, systemCache, tier);
        e.tier = tier[0];

        float size = e.fontSize;
        float scaling = 100f;
        if (e.fitWidth && e.type == Edit.REPLACE && e.width > 0) {
            try {
                float natural = font.getStringWidth(e.newText) / 1000f * size;
                if (natural > 0) {
                    scaling = (e.width / natural) * 100f;
                    // Keep it sane: extreme scaling looks broken; clamp.
                    scaling = Math.max(45f, Math.min(180f, scaling));
                }
            } catch (Exception ignored) { }
        }

        cs.setNonStrokingColor(Color.red(e.textColor) / 255f,
                Color.green(e.textColor) / 255f, Color.blue(e.textColor) / 255f);
        cs.beginText();
        cs.setFont(font, size);
        if (scaling != 100f) cs.setHorizontalScaling(scaling);
        cs.newLineAtOffset(e.x, e.baselineY);
        try {
            cs.showText(e.newText);
        } catch (IllegalArgumentException badGlyph) {
            // Last-resort: standard font, Latin-safe subset of the text.
            cs.endText();
            PDFont std = standardFont(e.kind, e.bold, e.italic);
            e.tier = TIER_STANDARD;
            cs.beginText();
            cs.setFont(std, size);
            cs.newLineAtOffset(e.x, e.baselineY);
            cs.showText(latinSafe(e.newText));
        }
        cs.endText();
    }

    private static TextBlock matchBlock(List<TextBlock> blocks, Edit e) {
        TextBlock best = null;
        float bestScore = Float.MAX_VALUE;
        for (TextBlock b : blocks) {
            float dx = b.x - e.x;
            float dy = b.baselineY - e.baselineY;
            float score = dx * dx + dy * dy;
            if (b.text.equals(e.oldText)) score -= 1000f;
            if (score < bestScore) { bestScore = score; best = b; }
        }
        // Only trust a reasonably close match.
        return bestScore < 2500f ? best : null;
    }

    private static String latinSafe(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(c < 256 ? c : '?');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // Sample PDF for instant testing
    // ------------------------------------------------------------------

    public static byte[] makeSamplePdf() throws IOException {
        PDDocument doc = new PDDocument();
        try {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            float w = PDRectangle.A4.getWidth();
            float y = PDRectangle.A4.getHeight() - 70;

            PDPageContentStream cs = new PDPageContentStream(doc, page);
            try {
                y = line(cs, PDType1Font.HELVETICA_BOLD, 24, 56, y,
                        "FontPDF Editor - Sample");
                y -= 8;
                y = line(cs, PDType1Font.HELVETICA, 12, 56, y,
                        "Tap any line in Edit mode and change the text.");
                y = line(cs, PDType1Font.HELVETICA, 12, 56, y,
                        "The editor reuses the original font when it can.");
                y -= 14;
                y = line(cs, PDType1Font.TIMES_ROMAN, 15, 56, y,
                        "Serif line: The quick brown fox jumps over 12345.");
                y = line(cs, PDType1Font.TIMES_BOLD_ITALIC, 15, 56, y,
                        "Serif bold italic: edit me, font stays Times.");
                y = line(cs, PDType1Font.HELVETICA_BOLD, 14, 56, y,
                        "Sans bold heading: Invoice No. 1024");
                y = line(cs, PDType1Font.COURIER, 13, 56, y,
                        "Mono line: code_font_stays_mono = true;");
                y = line(cs, PDType1Font.HELVETICA, 12, 56, y,
                        "Name: Nayem Hossain    Date: 21 Dec 2026");
                y = line(cs, PDType1Font.HELVETICA, 12, 56, y,
                        "Amount due: 1500 taka only.");
                y -= 14;

                // Embedded (subset) system font line: demonstrates the
                // Exact -> Matched fallback when new glyphs are missing.
                File roboto = systemFontFile(KIND_SANS, false, false);
                if (roboto != null) {
                    try {
                        PDType0Font embedded = PDType0Font.load(doc, roboto);
                        y = line(cs, embedded, 14, 56, y,
                                "Embedded subset font line: try adding ZQXJK.");
                    } catch (Exception ignored) { }
                }
                File bangla = systemFontFile(KIND_BANGLA, false, false);
                if (bangla != null) {
                    try {
                        PDType0Font bf = PDType0Font.load(doc, bangla);
                        y = line(cs, bf, 16, 56, y,
                                "\u0986\u09AE\u09BE\u09B0 \u09A8\u09BE\u09AE \u09A8\u09BE\u09DF\u09C7\u09AE");
                    } catch (Exception ignored) { }
                }
                y -= 10;
                y = line(cs, PDType1Font.HELVETICA_OBLIQUE, 11, 56, y,
                        "Badge guide: Exact font = original font reused.");
                y = line(cs, PDType1Font.HELVETICA_OBLIQUE, 11, 56, y,
                        "Matched font = closest system font was used.");
                // Footer rule
                cs.setNonStrokingColor(0.96f, 0.25f, 0.37f);
                cs.addRect(56, 56, w - 112, 2);
                cs.fill();
            } finally {
                cs.close();
            }

            PDPage page2 = new PDPage(PDRectangle.A4);
            doc.addPage(page2);
            PDPageContentStream cs2 = new PDPageContentStream(doc, page2);
            try {
                float y2 = PDRectangle.A4.getHeight() - 70;
                y2 = line(cs2, PDType1Font.HELVETICA_BOLD, 18, 56, y2, "Page two");
                y2 = line(cs2, PDType1Font.TIMES_ROMAN, 13, 56, y2,
                        "Multi-page editing works page by page.");
                y2 = line(cs2, PDType1Font.HELVETICA, 12, 56, y2,
                        "Use Add Text mode to write anywhere on the page.");
            } finally {
                cs2.close();
            }

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            doc.save(bos);
            return bos.toByteArray();
        } finally {
            doc.close();
        }
    }

    private static float line(PDPageContentStream cs, PDFont font, float size,
                              float x, float y, String text) throws IOException {
        cs.setNonStrokingColor(0.08f, 0.09f, 0.12f);
        cs.beginText();
        cs.setFont(font, size);
        cs.newLineAtOffset(x, y);
        cs.showText(text);
        cs.endText();
        return y - size * 1.7f;
    }

    public static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }
}
