package com.nayem.pdfeditor;

import android.graphics.Color;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Thin Java facade over the native engine.
 *  - Rust core does extraction + font-preserving edits (JSON over JNI).
 *  - C++ does bitmap color sampling (called from MainActivity).
 * This class only translates JSON <-> the UI's model objects.
 *
 * Geometry: PDF points, origin bottom-left. TextBlock.baselineY is the
 * baseline measured from the page bottom.
 */
public final class PdfEngine {

    public static final int TIER_EXACT = 1;    // original font resource reused (Rust)
    public static final int TIER_MATCHED = 2;  // matched system font embedded (Rust)
    public static final int TIER_STANDARD = 3; // PDF standard-14 match (Rust)

    public static final int KIND_SANS = 0;
    public static final int KIND_SERIF = 1;
    public static final int KIND_MONO = 2;
    public static final int KIND_BANGLA = 3;

    /** One tappable line of existing text (from Rust extraction). */
    public static final class TextBlock {
        public int page;
        public String text;
        public float x;
        public float baselineY;
        public float width;
        public float height;
        public float fontSize;
        public String fontName;
        public String resourceName = "";
        public boolean bold;
        public boolean italic;
        public boolean subset;
        public boolean embedded;
        public int kind;
        public int colorRgb;
        /** Operator locations JSON from Rust, for in-place editing. */
        public String locationsJson = "[]";
        public float rawFontSize;
        public float origTz = 100f;
        public boolean inForm;
        // v2.1 detection
        public String script = "";
        public String secondaryScript = "";
        public float scriptPercent;
        public String language = "";
        public String languageNative = "";
        public String languageConfidence = "";
        public String fontExactName = "";
        public String fontConfidenceKind = "";
        public String legacyLabel = "";
        public String coverageChars = "";
        public int glyphCount;

        public float topFromTop(float pageHeight) {
            return pageHeight - baselineY - height * 0.85f;
        }
    }

    /** One queued change. Applied by Rust on save; original untouched. */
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
        public float width;
        public float height;
        public float fontSize = 12f;
        public String fontName = "";
        public String resourceName = "";
        public boolean bold;
        public boolean italic;
        public int kind = KIND_SANS;
        public int tier = TIER_MATCHED;
        public boolean fitWidth = true;
        public int textColor = Color.BLACK;
        public int bgColor = Color.WHITE;
        public boolean bgUniform = true;
        public String locationsJson = "[]";
        public float origFontSize;
        public float rawFontSize;
        public float origTz = 100f;
        public int origColor = Color.BLACK;
        public String script = "";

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
        // v2.1 exact font detection report
        public String exactName = "";
        public String family = "";
        public String style = "";
        public int weight = 400;
        public String category = "";
        public java.util.List<String> scripts = new ArrayList<>();
        public java.util.List<String> languages = new ArrayList<>();
        public String confidenceKind = "";
        public int confidencePercent;
        public String legacyLabel = "";
        public String encoding = "";
        public String embeddedKind = "";
        public boolean toUnicode;
        public int glyphCount;
        public java.util.List<String> coverageScripts = new ArrayList<>();
        public String coverageSample = "";
        public java.util.List<Integer> usedOnPages = new ArrayList<>();
        public String metrics = "";
    }

    public static final class LangShare {
        public String language = "";
        public String nativeName = "";
        public String script = "";
        public float percent;
        public int blocks;
    }

    public static class EncryptedException extends IOException {
        public EncryptedException(String msg) { super(msg); }
    }

    private final File pdfFile;
    private final List<List<TextBlock>> blocksByPage = new ArrayList<>();
    private final List<float[]> pageSizes = new ArrayList<>();
    private final List<FontInfo> fonts = new ArrayList<>();
    private final List<LangShare> languages = new ArrayList<>();
    private final boolean encrypted;
    private int totalBlocks;

    private PdfEngine(File pdfFile, JSONObject root) throws Exception {
        this.pdfFile = pdfFile;
        this.encrypted = root.optBoolean("encrypted", false);
        JSONArray pages = root.getJSONArray("pages");
        for (int i = 0; i < pages.length(); i++) {
            JSONObject page = pages.getJSONObject(i);
            pageSizes.add(new float[]{
                    (float) page.getDouble("width"),
                    (float) page.getDouble("height")});
            List<TextBlock> blocks = new ArrayList<>();
            JSONArray arr = page.optJSONArray("blocks");
            if (arr != null) {
                for (int j = 0; j < arr.length(); j++) {
                    JSONObject b = arr.getJSONObject(j);
                    TextBlock block = new TextBlock();
                    block.page = i;
                    block.text = b.optString("text", "");
                    block.x = (float) b.optDouble("x", 0);
                    block.baselineY = (float) b.optDouble("baselineY", 0);
                    block.width = (float) b.optDouble("width", 0);
                    block.height = (float) b.optDouble("height", 12);
                    block.fontSize = (float) b.optDouble("fontSize", 12);
                    block.fontName = b.optString("fontName", "Unknown");
                    block.resourceName = b.optString("resourceName", "");
                    block.bold = b.optBoolean("bold", false);
                    block.italic = b.optBoolean("italic", false);
                    block.subset = b.optBoolean("subset", false);
                    block.embedded = b.optBoolean("embedded", false);
                    block.kind = b.optInt("kind", KIND_SANS);
                    block.colorRgb = b.optInt("colorRgb", 0);
                    JSONArray locs = b.optJSONArray("locations");
                    block.locationsJson = locs != null ? locs.toString() : "[]";
                    block.rawFontSize = (float) b.optDouble("rawFontSize", block.fontSize);
                    block.origTz = (float) b.optDouble("origTz", 100);
                    block.inForm = b.optBoolean("inForm", false);
                    block.script = b.optString("script", "");
                    block.secondaryScript = b.optString("secondaryScript", "");
                    block.scriptPercent = (float) b.optDouble("scriptPercent", 0);
                    block.language = b.optString("language", "");
                    block.languageNative = b.optString("languageNative", "");
                    block.languageConfidence = b.optString("languageConfidence", "");
                    block.fontExactName = b.optString("fontExactName", "");
                    block.fontConfidenceKind = b.optString("fontConfidenceKind", "");
                    block.legacyLabel = b.optString("legacyLabel", "");
                    block.coverageChars = b.optString("coverageChars", "");
                    block.glyphCount = b.optInt("glyphCount", 0);
                    blocks.add(block);
                }
            }
            blocksByPage.add(blocks);
            totalBlocks += blocks.size();
        }
        JSONArray fontArr = root.optJSONArray("fonts");
        if (fontArr != null) {
            for (int i = 0; i < fontArr.length(); i++) {
                JSONObject f = fontArr.getJSONObject(i);
                FontInfo info = new FontInfo();
                info.name = f.optString("name", "Unknown");
                info.type = f.optString("subtype", "Font");
                info.embedded = f.optBoolean("embedded", false);
                info.subset = f.optBoolean("subset", false);
                info.pages = f.optInt("pages", 1);
                info.exactName = f.optString("exactName", info.name);
                info.family = f.optString("family", "");
                info.style = f.optString("style", "");
                info.weight = f.optInt("weight", 400);
                info.category = f.optString("category", "");
                info.scripts = stringList(f.optJSONArray("scripts"));
                info.languages = stringList(f.optJSONArray("languages"));
                info.confidenceKind = f.optString("confidenceKind", "");
                info.confidencePercent = f.optInt("confidencePercent", 0);
                info.legacyLabel = f.optString("legacyLabel", "");
                info.encoding = f.optString("encoding", "");
                info.embeddedKind = f.optString("embeddedKind", "");
                info.toUnicode = f.optBoolean("toUnicode", false);
                info.glyphCount = f.optInt("glyphCount", 0);
                info.coverageScripts = stringList(f.optJSONArray("coverageScripts"));
                info.coverageSample = f.optString("coverageSample", "");
                JSONArray used = f.optJSONArray("usedOnPages");
                if (used != null) {
                    for (int j = 0; j < used.length(); j++) info.usedOnPages.add(used.optInt(j));
                }
                info.metrics = f.optString("metrics", "");
                fonts.add(info);
            }
        }
        JSONArray langArr = root.optJSONArray("languages");
        if (langArr != null) {
            for (int i = 0; i < langArr.length(); i++) {
                JSONObject l = langArr.getJSONObject(i);
                LangShare share = new LangShare();
                share.language = l.optString("language", "");
                share.nativeName = l.optString("nativeName", "");
                share.script = l.optString("script", "");
                share.percent = (float) l.optDouble("percent", 0);
                share.blocks = l.optInt("blocks", 0);
                languages.add(share);
            }
        }
    }

    /** Open a PDF file already copied into app cache; Rust extracts it. */
    public static PdfEngine open(File pdfFile) throws IOException {
        String json = NativeBridge.nativeExtract(pdfFile.getAbsolutePath());
        try {
            JSONObject root = new JSONObject(json);
            if (!root.optBoolean("ok", false)) {
                String error = root.optString("error", "PDF khula jayni");
                if (root.optBoolean("encrypted", false)
                        || error.toLowerCase(Locale.US).contains("password")) {
                    throw new EncryptedException(error);
                }
                throw new IOException(error);
            }
            return new PdfEngine(pdfFile, root);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Rust extract result parse failed: " + e.getMessage());
        }
    }

    public int pageCount() { return pageSizes.size(); }
    public float pageWidth(int p) { return pageSizes.get(p)[0]; }
    public float pageHeight(int p) { return pageSizes.get(p)[1]; }
    public List<TextBlock> blocks(int p) { return blocksByPage.get(p); }
    public int totalBlocks() { return totalBlocks; }
    public boolean isEncrypted() { return encrypted; }
    public List<FontInfo> listFonts() { return fonts; }
    public List<LangShare> languages() { return languages; }

    private static java.util.List<String> stringList(JSONArray arr) {
        java.util.List<String> out = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) out.add(arr.optString(i, ""));
        }
        return out;
    }
    public void close() { /* native state is per-call; nothing to release */ }

    // ------------------------------------------------------------------
    // Classification helpers (UI preview only; Rust decides the real tier)
    // ------------------------------------------------------------------

    public static boolean hasBangla(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u0980' && c <= '\u09FF') return true;
        }
        return false;
    }

    public static String kindLabel(int kind) {
        switch (kind) {
            case KIND_SERIF: return "Serif";
            case KIND_MONO: return "Mono";
            case KIND_BANGLA: return "Bangla";
            default: return "Sans";
        }
    }

    public static boolean isSubsetName(String name) {
        if (name == null || name.length() < 8 || name.charAt(6) != '+') return false;
        for (int i = 0; i < 6; i++) {
            char c = name.charAt(i);
            if (c < 'A' || c > 'Z') return false;
        }
        return true;
    }

    private static String[] systemCandidates(int kind, boolean bold) {
        switch (kind) {
            case KIND_BANGLA:
                return bold
                        ? new String[]{"/system/fonts/NotoSansBengali-Bold.ttf",
                                       "/system/fonts/NotoSansBengali-Regular.ttf"}
                        : new String[]{"/system/fonts/NotoSansBengali-Regular.ttf",
                                       "/system/fonts/NotoSerifBengali-Regular.ttf"};
            case KIND_SERIF:
                return bold
                        ? new String[]{"/system/fonts/NotoSerif-Bold.ttf",
                                       "/system/fonts/NotoSerif-Regular.ttf"}
                        : new String[]{"/system/fonts/NotoSerif-Regular.ttf"};
            case KIND_MONO:
                return new String[]{"/system/fonts/DroidSansMono.ttf",
                        "/system/fonts/RobotoMono-Regular.ttf",
                        "/system/fonts/Roboto-Regular.ttf"};
            default:
                return bold
                        ? new String[]{"/system/fonts/Roboto-Bold.ttf",
                                       "/system/fonts/Roboto-Regular.ttf"}
                        : new String[]{"/system/fonts/Roboto-Regular.ttf",
                                       "/system/fonts/NotoSans-Regular.ttf"};
        }
    }

    public static boolean hasSystemFont(int kind, boolean bold) {
        for (String path : systemCandidates(kind, bold)) {
            if (new File(path).exists()) return true;
        }
        return false;
    }

    /**
     * Badge preview. Rust makes the final call on save (and the edit's tier
     * is updated from its result). Preview logic: exact is expected when the
     * original font is not an embedded subset, or every new character was
     * already present in the original line.
     */
    public static int previewTier(TextBlock block, String newText,
                                  int kind, boolean bold, boolean italic) {
        if (block != null && newText != null && !newText.isEmpty()) {
            // Coverage-aware: exact iff every typed char exists in the
            // original font's coverage (from Rust detection).
            if (block.coverageChars != null && !block.coverageChars.isEmpty()) {
                boolean allCovered = true;
                for (int i = 0; i < newText.length(); i++) {
                    char c = newText.charAt(i);
                    if (c != ' ' && block.coverageChars.indexOf(c) < 0) {
                        allCovered = false;
                        break;
                    }
                }
                if (allCovered) return TIER_EXACT;
                return TIER_MATCHED;
            }
            if (!block.subset || !block.embedded) {
                if (!hasBangla(newText) || block.kind == KIND_BANGLA || block.embedded) {
                    return TIER_EXACT;
                }
            } else {
                boolean allPresent = true;
                for (int i = 0; i < newText.length(); i++) {
                    char c = newText.charAt(i);
                    if (c != ' ' && block.text.indexOf(c) < 0) {
                        allPresent = false;
                        break;
                    }
                }
                if (allPresent) return TIER_EXACT;
            }
        }
        if (hasSystemFont(kind, bold)) return TIER_MATCHED;
        return TIER_STANDARD;
    }

    /** Characters in newText missing from the block font's coverage. */
    public static String missingChars(TextBlock block, String newText) {
        if (block == null || newText == null
                || block.coverageChars == null || block.coverageChars.isEmpty()) {
            return "";
        }
        StringBuilder missing = new StringBuilder();
        for (int i = 0; i < newText.length(); i++) {
            char c = newText.charAt(i);
            if (c != ' ' && block.coverageChars.indexOf(c) < 0
                    && missing.indexOf(String.valueOf(c)) < 0) {
                missing.append(c);
            }
        }
        return missing.toString();
    }

    // ------------------------------------------------------------------
    // Save via Rust
    // ------------------------------------------------------------------

    public void saveWithEdits(List<Edit> edits, OutputStream out) throws IOException {
        File tmp = File.createTempFile("fontpdf-out", ".pdf", pdfFile.getParentFile());
        try {
            JSONObject root = new JSONObject();
            JSONArray arr = new JSONArray();
            for (Edit e : edits) {
                JSONObject o = new JSONObject();
                o.put("type", e.type);
                o.put("page", e.page);
                o.put("oldText", e.oldText);
                o.put("newText", e.newText);
                o.put("x", e.x);
                o.put("baselineY", e.baselineY);
                o.put("width", e.width);
                o.put("height", e.height);
                o.put("fontSize", e.fontSize);
                o.put("fontName", e.fontName);
                o.put("resourceName", e.resourceName);
                o.put("kind", e.kind);
                o.put("bold", e.bold);
                o.put("italic", e.italic);
                o.put("fitWidth", e.fitWidth);
                o.put("textColor", e.textColor);
                o.put("bgColor", e.bgColor);
                o.put("locations", new JSONArray(e.locationsJson));
                o.put("origFontSize", e.origFontSize);
                o.put("rawFontSize", e.rawFontSize);
                o.put("origTz", e.origTz);
                o.put("origColor", e.origColor);
                o.put("script", e.script);
                arr.put(o);
            }
            root.put("edits", arr);
            String json = NativeBridge.nativeApply(
                    pdfFile.getAbsolutePath(), tmp.getAbsolutePath(), root.toString());
            JSONObject result = new JSONObject(json);
            if (!result.optBoolean("ok", false)) {
                throw new IOException(result.optString("error", "Rust apply failed"));
            }
            JSONArray tiers = result.optJSONArray("tiers");
            if (tiers != null) {
                for (int i = 0; i < Math.min(tiers.length(), edits.size()); i++) {
                    edits.get(i).tier = tiers.optInt(i, edits.get(i).tier);
                }
            }
            try (InputStream in = new FileInputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            out.flush();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Save failed: " + e.getMessage());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    /** Rust-generated sample PDF written to the given file. */
    public static void makeSamplePdf(File outFile) throws IOException {
        String json = NativeBridge.nativeMakeSample(outFile.getAbsolutePath());
        try {
            JSONObject result = new JSONObject(json);
            if (!result.optBoolean("ok", false)) {
                throw new IOException(result.optString("error", "Sample failed"));
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Sample result parse failed: " + e.getMessage());
        }
    }

    public static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }
}
