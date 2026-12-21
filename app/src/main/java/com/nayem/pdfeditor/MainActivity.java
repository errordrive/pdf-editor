package com.nayem.pdfeditor;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * FontPDF Editor — edit existing PDF text while keeping the existing font.
 * Sections (own views, bottom tabs): Editor / Edits / Fonts / Help.
 */
public final class MainActivity extends Activity {

    private static final int REQ_OPEN = 1001;
    private static final int REQ_SAVE = 1002;

    private static final int BG = 0xFF0B0E14;
    private static final int CARD = 0xFF171C28;
    private static final int CARD2 = 0xFF1F2635;
    private static final int TEXT = 0xFFF2F4F8;
    private static final int MUTED = 0xFF9AA3B2;
    private static final int ACCENT = 0xFFF43F5E;
    private static final int TEAL = 0xFF2DD4BF;

    private PdfEngine engine;
    private PdfRenderer renderer;
    private ParcelFileDescriptor rendererFd;
    private String docName = "";
    private int currentPage = 0;
    private final List<PdfEngine.Edit> edits = new ArrayList<>();
    private boolean editMode = true;
    private boolean addMode = false;

    // Views
    private TextView fileLabel;
    private TextView pageLabel;
    private TextView banner;
    private PageView pageView;
    private View editorSection;
    private ScrollView editsSection;
    private ScrollView fontsSection;
    private ScrollView helpSection;
    private LinearLayout editsList;
    private LinearLayout fontsList;
    private Button[] tabButtons;
    private Button editToggleBtn;
    private Button addToggleBtn;
    private Button editsTabBtn;

    // Edit panel
    private LinearLayout panel;
    private TextView panelTitle;
    private TextView panelFontInfo;
    private TextView panelBadge;
    private TextView panelWarn;
    private EditText panelText;
    private TextView sizeLabel;
    private CheckBox fitCheck;
    private LinearLayout styleRow;
    private Button deleteBtn;

    // Panel state
    private PdfEngine.TextBlock pendingBlock;
    private boolean pendingAdd;
    private float pendingX;
    private float pendingBaselineY;
    private float panelSize = 12f;
    private int panelKind = PdfEngine.KIND_SANS;
    private boolean panelBold;
    private boolean panelItalic;
    private int panelColor = Color.BLACK;
    private boolean panelColorAuto = true;
    private int sampledTextColor = Color.BLACK;
    private int sampledBgColor = Color.WHITE;
    private boolean sampledBgUniform = true;

    private final int[] colorPresets = {
            Color.BLACK, 0xFF374151, Color.WHITE, 0xFFD61C4E,
            0xFF1D4ED8, 0xFF047857, 0xFFB45309
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PdfEngine.init(this);
        buildUi();
        Intent intent = getIntent();
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction())
                && intent.getData() != null) {
            openUri(intent.getData());
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction())
                && intent.getData() != null) {
            openUri(intent.getData());
        }
    }

    @Override
    protected void onDestroy() {
        closeDoc();
        super.onDestroy();
    }

    // ------------------------------------------------------------------
    // UI construction
    // ------------------------------------------------------------------

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private Button pill(String label, boolean accent) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTextColor(accent ? Color.WHITE : TEXT);
        b.setBackground(rounded(accent ? ACCENT : CARD2, 10));
        b.setPadding(dp(12), dp(6), dp(12), dp(6));
        b.setMinHeight(dp(38));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        b.setLayoutParams(lp);
        return b;
    }

    private TextView label(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(16), dp(14), dp(16), dp(4));
        header.addView(label("FontPDF Editor", 21, TEXT, true));
        fileLabel = label("Existing font rekhe PDF text edit korun", 12.5f, MUTED, false);
        header.addView(fileLabel);
        root.addView(header);

        // Top actions
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(dp(10), dp(2), dp(10), dp(2));
        Button openBtn = pill("Open PDF", true);
        openBtn.setOnClickListener(v -> pickPdf());
        Button sampleBtn = pill("Sample PDF", false);
        sampleBtn.setOnClickListener(v -> createSample());
        Button saveBtn = pill("Save As", false);
        saveBtn.setOnClickListener(v -> startSave());
        Button shareBtn = pill("Share", false);
        shareBtn.setOnClickListener(v -> shareEdited());
        actions.addView(openBtn);
        actions.addView(sampleBtn);
        actions.addView(saveBtn);
        actions.addView(shareBtn);
        root.addView(actions);

        // Content sections
        FrameLayout content = new FrameLayout(this);
        content.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        editorSection = buildEditorSection();
        editsSection = buildListSection(true);
        fontsSection = buildListSection(false);
        helpSection = buildHelpSection();
        content.addView(editorSection);
        content.addView(editsSection);
        content.addView(fontsSection);
        content.addView(helpSection);
        root.addView(content);

        // Bottom tabs — each section its own view
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setBackgroundColor(CARD);
        tabs.setPadding(dp(6), dp(6), dp(6), dp(10));
        String[] names = {"Editor", "Edits", "Fonts", "Help"};
        tabButtons = new Button[4];
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button b = pill(names[i], false);
            b.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            b.setOnClickListener(v -> showSection(idx));
            tabButtons[i] = b;
            tabs.addView(b);
        }
        editsTabBtn = tabButtons[1];
        root.addView(tabs);

        setContentView(root);
        showSection(0);
        refreshFontsSection();
        refreshEditsSection();
    }

    private void showSection(int idx) {
        editorSection.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
        editsSection.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
        fontsSection.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
        helpSection.setVisibility(idx == 3 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < tabButtons.length; i++) {
            tabButtons[i].setBackground(rounded(i == idx ? ACCENT : CARD2, 10));
            tabButtons[i].setTextColor(i == idx ? Color.WHITE : TEXT);
        }
        if (idx == 1) refreshEditsSection();
        if (idx == 2) refreshFontsSection();
    }

    private View buildEditorSection() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        // Page toolbar
        HorizontalScrollView hscroll = new HorizontalScrollView(this);
        hscroll.setHorizontalScrollBarEnabled(false);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10), dp(2), dp(10), dp(2));
        Button prev = pill("‹ Prev", false);
        prev.setOnClickListener(v -> goPage(currentPage - 1));
        pageLabel = label("Page – / –", 13, TEXT, true);
        pageLabel.setPadding(dp(8), 0, dp(8), 0);
        Button next = pill("Next ›", false);
        next.setOnClickListener(v -> goPage(currentPage + 1));
        editToggleBtn = pill("Edit mode: ON", false);
        editToggleBtn.setOnClickListener(v -> {
            editMode = !editMode;
            if (editMode) addMode = false;
            syncModeButtons();
        });
        addToggleBtn = pill("Add text: OFF", false);
        addToggleBtn.setOnClickListener(v -> {
            addMode = !addMode;
            if (addMode) editMode = false;
            syncModeButtons();
        });
        Button undo = pill("Undo", false);
        undo.setOnClickListener(v -> undoLast());
        bar.addView(prev);
        bar.addView(pageLabel);
        bar.addView(next);
        bar.addView(editToggleBtn);
        bar.addView(addToggleBtn);
        bar.addView(undo);
        hscroll.addView(bar);
        col.addView(hscroll);

        banner = label("", 12.5f, 0xFFFFC46B, false);
        banner.setPadding(dp(16), dp(6), dp(16), dp(6));
        banner.setBackgroundColor(0xFF2A2113);
        banner.setVisibility(View.GONE);
        col.addView(banner);

        pageView = new PageView(this);
        pageView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        pageView.setTapListener((pdfX, pdfYFromTop) -> onPageTap(pdfX, pdfYFromTop));
        col.addView(pageView);

        panel = buildEditPanel();
        panel.setVisibility(View.GONE);
        col.addView(panel);
        syncModeButtons();
        return col;
    }

    private void syncModeButtons() {
        editToggleBtn.setText("Edit mode: " + (editMode ? "ON" : "OFF"));
        editToggleBtn.setBackground(rounded(editMode ? TEAL : CARD2, 10));
        editToggleBtn.setTextColor(editMode ? 0xFF06231F : TEXT);
        addToggleBtn.setText("Add text: " + (addMode ? "ON" : "OFF"));
        addToggleBtn.setBackground(rounded(addMode ? TEAL : CARD2, 10));
        addToggleBtn.setTextColor(addMode ? 0xFF06231F : TEXT);
        if (pageView != null) pageView.setShowBlocks(editMode);
    }

    private LinearLayout buildEditPanel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setBackgroundColor(CARD);
        p.setPadding(dp(14), dp(10), dp(14), dp(12));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        panelTitle = label("Edit text", 15, TEXT, true);
        panelTitle.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        panelBadge = label("", 11.5f, Color.WHITE, true);
        panelBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        titleRow.addView(panelTitle);
        titleRow.addView(panelBadge);
        p.addView(titleRow);

        panelFontInfo = label("", 12, MUTED, false);
        p.addView(panelFontInfo);

        panelWarn = label("", 12, 0xFFFFC46B, false);
        panelWarn.setVisibility(View.GONE);
        p.addView(panelWarn);

        panelText = new EditText(this);
        panelText.setTextColor(TEXT);
        panelText.setHintTextColor(MUTED);
        panelText.setHint("New text likhun");
        panelText.setTextSize(16);
        panelText.setBackground(rounded(CARD2, 10));
        panelText.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etLp.setMargins(0, dp(8), 0, dp(4));
        panelText.setLayoutParams(etLp);
        panelText.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) { updateBadge(); }
        });
        p.addView(panelText);

        // Style row (add-text mode only)
        styleRow = new LinearLayout(this);
        styleRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] styles = {"Sans", "Serif", "Mono", "Bangla"};
        int[] kinds = {PdfEngine.KIND_SANS, PdfEngine.KIND_SERIF,
                PdfEngine.KIND_MONO, PdfEngine.KIND_BANGLA};
        for (int i = 0; i < styles.length; i++) {
            final int kind = kinds[i];
            Button b = pill(styles[i], false);
            b.setOnClickListener(v -> {
                panelKind = kind;
                updateBadge();
                toast("Font style: " + PdfEngine.kindLabel(kind));
            });
            styleRow.addView(b);
        }
        Button boldBtn = pill("Bold", false);
        boldBtn.setOnClickListener(v -> {
            panelBold = !panelBold;
            boldBtn.setBackground(rounded(panelBold ? TEAL : CARD2, 10));
            boldBtn.setTextColor(panelBold ? 0xFF06231F : TEXT);
            updateBadge();
        });
        styleRow.addView(boldBtn);
        p.addView(styleRow);

        // Size + fit + colors
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        Button sizeMinus = pill("A−", false);
        sizeMinus.setOnClickListener(v -> changeSize(-1f));
        sizeLabel = label("12 pt", 13, TEXT, true);
        sizeLabel.setPadding(dp(6), 0, dp(6), 0);
        Button sizePlus = pill("A+", false);
        sizePlus.setOnClickListener(v -> changeSize(1f));
        fitCheck = new CheckBox(this);
        fitCheck.setText("Fit original width");
        fitCheck.setTextColor(TEXT);
        fitCheck.setTextSize(12.5f);
        fitCheck.setChecked(true);
        controls.addView(sizeMinus);
        controls.addView(sizeLabel);
        controls.addView(sizePlus);
        controls.addView(fitCheck);
        p.addView(controls);

        LinearLayout colors = new LinearLayout(this);
        colors.setOrientation(LinearLayout.HORIZONTAL);
        colors.setGravity(Gravity.CENTER_VERTICAL);
        colors.addView(label("Color: ", 12.5f, MUTED, false));
        Button autoBtn = pill("Auto", false);
        autoBtn.setOnClickListener(v -> {
            panelColorAuto = true;
            toast("Color: auto-detected from original text");
        });
        colors.addView(autoBtn);
        for (final int c : colorPresets) {
            Button sw = new Button(this);
            sw.setBackground(rounded(c, 8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(34), dp(34));
            lp.setMargins(dp(3), dp(3), dp(3), dp(3));
            sw.setLayoutParams(lp);
            sw.setOnClickListener(v -> {
                panelColorAuto = false;
                panelColor = c;
                toast("Color selected");
            });
            colors.addView(sw);
        }
        p.addView(colors);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Button apply = pill("Apply", true);
        apply.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f));
        apply.setOnClickListener(v -> applyPanel());
        deleteBtn = pill("Delete text", false);
        deleteBtn.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        deleteBtn.setOnClickListener(v -> deletePanel());
        Button cancel = pill("Cancel", false);
        cancel.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cancel.setOnClickListener(v -> hidePanel());
        buttons.addView(apply);
        buttons.addView(deleteBtn);
        buttons.addView(cancel);
        p.addView(buttons);
        return p;
    }

    private ScrollView buildListSection(boolean isEdits) {
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(12), dp(16), dp(24));
        col.addView(label(isEdits ? "Edits" : "Document fonts", 19, TEXT, true));
        col.addView(label(isEdits
                ? "Prottek edit ekhane thakbe. Save korle notun PDF toiri hobe — original file bodlabe na."
                : "Ei PDF-e je font gulo ache. Subset font-e notun letter nao thakte pare — tokhon Matched font use hobe.",
                12.5f, MUTED, false));
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(10), 0, 0);
        col.addView(list);
        sv.addView(col);
        if (isEdits) editsList = list; else fontsList = list;
        return sv;
    }

    private ScrollView buildHelpSection() {
        ScrollView sv = new ScrollView(this);
        TextView t = label(
                "Kivabe kaj kore\n\n"
                + "1. Open PDF ba Sample PDF diye shuru korun.\n"
                + "2. Edit mode ON thakle text block gulo highlight hobe. Ekta line-e tap korun.\n"
                + "3. Niche panel-e font name, size ar badge dekhabe. Text bodle Apply korun.\n"
                + "4. Save As diye notun PDF save korun, ba Share korun. Original file kokhono bodlay na.\n\n"
                + "Font badge mane ki?\n\n"
                + "• Exact font — PDF-er vitore thaka original font tai reuse hoyeche. "
                + "Eta ashol same-font edit.\n"
                + "• Matched font — original font subset chilo, notun letter gulo tate nai. "
                + "Tai phone-er system font theke shobcheye kachakachi font (serif/sans/mono/Bangla, bold/italic shoho) use hoyeche.\n"
                + "• Standard match — system font pawa jayni, PDF-er standard Times/Helvetica/Courier use hoyeche.\n\n"
                + "Add text mode-e page-er jekono jaygay tap kore notun text bosano jay. "
                + "Pinch kore zoom, double-tap-e zoom reset.\n\n"
                + "Honest limits (v1)\n\n"
                + "• Scanned/photo PDF-e extractable text thake na, tai edit mode-e block ashbe na. "
                + "Add text overlay tokhono kaj korbe. OCR v1-e nai.\n"
                + "• Password-protected PDF khula jabe na.\n"
                + "• Text-er pichone photo/gradient thakle purono text dhaka deyar box ta halka dekhate pare — "
                + "panel-e warning ashbe.\n"
                + "• Bangla juktakkhor shaping PDF engine-e perfect nao hote pare; save kore khule check korun.\n"
                + "• Edit save korar age preview-te dekhabe; final result Save As kore khule verify korun.\n",
                14, TEXT, false);
        t.setPadding(dp(16), dp(14), dp(16), dp(24));
        t.setLineSpacing(dp(3), 1f);
        sv.addView(t);
        return sv;
    }

    // ------------------------------------------------------------------
    // Document open / render
    // ------------------------------------------------------------------

    private void pickPdf() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/pdf");
        startActivityForResult(i, REQ_OPEN);
    }

    private void createSample() {
        toast("Sample PDF toiri hocche…");
        new Thread(() -> {
            try {
                byte[] bytes = PdfEngine.makeSamplePdf();
                runOnUiThread(() -> openBytes(bytes, "Sample.pdf"));
            } catch (Exception e) {
                runOnUiThread(() -> toast("Sample failed: " + e.getMessage()));
            }
        }).start();
    }

    private void openUri(Uri uri) {
        toast("PDF khulchi…");
        new Thread(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IllegalStateException("File read kora jayni");
                byte[] bytes = PdfEngine.readAll(in);
                String name = queryDisplayName(uri);
                runOnUiThread(() -> openBytes(bytes, name));
            } catch (Exception e) {
                runOnUiThread(() -> toast("Open failed: " + e.getMessage()));
            }
        }).start();
    }

    private String queryDisplayName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.isEmpty()) return n;
            }
        } catch (Exception ignored) { }
        return "document.pdf";
    }

    private void openBytes(byte[] bytes, String name) {
        toast("Text + font scan hocche…");
        new Thread(() -> {
            try {
                PdfEngine eng = PdfEngine.open(bytes);
                File cache = new File(getCacheDir(), "current.pdf");
                try (OutputStream os = new FileOutputStream(cache)) {
                    os.write(bytes);
                }
                runOnUiThread(() -> {
                    closeDoc();
                    engine = eng;
                    docName = name;
                    currentPage = 0;
                    edits.clear();
                    try {
                        rendererFd = ParcelFileDescriptor.open(cache,
                                ParcelFileDescriptor.MODE_READ_ONLY);
                        renderer = new PdfRenderer(rendererFd);
                    } catch (Exception e) {
                        toast("Render failed: " + e.getMessage());
                    }
                    fileLabel.setText(name + "  •  " + eng.pageCount() + " page"
                            + (eng.pageCount() == 1 ? "" : "s")
                            + "  •  " + eng.totalBlocks() + " text block");
                    if (eng.totalBlocks() == 0) {
                        showBanner("Ei PDF-e extractable text nai — scanned/image PDF mone hocche. "
                                + "Edit mode-e block ashbe na, kintu Add text overlay kaj korbe.");
                    } else if (eng.isEncrypted()) {
                        showBanner("PDF-ti encrypted (empty password-e khuleche). "
                                + "Save korte problem hole age password remove korun.");
                    } else {
                        banner.setVisibility(View.GONE);
                    }
                    hidePanel();
                    renderCurrentPage();
                    refreshEditsSection();
                    refreshFontsSection();
                    showSection(0);
                    toast("Ready — ekta highlighted line-e tap korun");
                });
            } catch (PdfEngine.EncryptedException e) {
                runOnUiThread(() -> {
                    showBanner(e.getMessage());
                    toast(e.getMessage());
                });
            } catch (Exception e) {
                runOnUiThread(() -> toast("PDF khula jayni: " + e.getMessage()));
            }
        }).start();
    }

    private void showBanner(String msg) {
        banner.setText(msg);
        banner.setVisibility(View.VISIBLE);
    }

    private void closeDoc() {
        if (renderer != null) { renderer.close(); renderer = null; }
        if (rendererFd != null) {
            try { rendererFd.close(); } catch (Exception ignored) { }
            rendererFd = null;
        }
        if (engine != null) { engine.close(); engine = null; }
    }

    private void goPage(int p) {
        if (engine == null) return;
        int clamped = Math.max(0, Math.min(engine.pageCount() - 1, p));
        if (clamped == currentPage && pageView.bitmap() != null) return;
        currentPage = clamped;
        hidePanel();
        renderCurrentPage();
    }

    private void renderCurrentPage() {
        if (engine == null || renderer == null) {
            pageLabel.setText("Page – / –");
            return;
        }
        pageLabel.setText("Page " + (currentPage + 1) + " / " + engine.pageCount());
        final int page = currentPage;
        final float pw = engine.pageWidth(page);
        final float ph = engine.pageHeight(page);
        new Thread(() -> {
            Bitmap bmp = null;
            synchronized (MainActivity.this) {
                if (renderer == null || page >= renderer.getPageCount()) return;
                int targetW = Math.min(1800, Math.max(900,
                        (int) (getResources().getDisplayMetrics().widthPixels * 1.6f)));
                int targetH = (int) (targetW * ph / pw);
                if (targetH > 2600) {
                    targetH = 2600;
                    targetW = (int) (targetH * pw / ph);
                }
                bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
                bmp.eraseColor(Color.WHITE);
                PdfRenderer.Page rp = renderer.openPage(page);
                try {
                    rp.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                } finally {
                    rp.close();
                }
            }
            final Bitmap result = bmp;
            runOnUiThread(() -> {
                if (engine == null || page != currentPage) return;
                pageView.setPage(result, pw, ph, engine.blocks(page), editsForPage(page));
                syncModeButtons();
            });
        }).start();
    }

    private List<PdfEngine.Edit> editsForPage(int page) {
        List<PdfEngine.Edit> out = new ArrayList<>();
        for (PdfEngine.Edit e : edits) if (e.page == page) out.add(e);
        return out;
    }

    // ------------------------------------------------------------------
    // Tap + edit panel
    // ------------------------------------------------------------------

    private void onPageTap(float pdfX, float pdfYFromTop) {
        if (engine == null) {
            toast("Age ekta PDF khulun ba Sample PDF banan");
            return;
        }
        if (addMode) {
            pendingAdd = true;
            pendingBlock = null;
            pendingX = pdfX;
            pendingBaselineY = engine.pageHeight(currentPage) - pdfYFromTop;
            panelSize = 14f;
            panelKind = PdfEngine.KIND_SANS;
            panelBold = false;
            panelItalic = false;
            panelColorAuto = false;
            panelColor = Color.BLACK;
            panelTitle.setText("Add text — page " + (currentPage + 1));
            panelFontInfo.setText("Style select korun, text likhe Apply korun");
            panelText.setText("");
            styleRow.setVisibility(View.VISIBLE);
            deleteBtn.setVisibility(View.GONE);
            fitCheck.setVisibility(View.GONE);
            panelWarn.setVisibility(View.GONE);
            syncSizeLabel();
            updateBadge();
            panel.setVisibility(View.VISIBLE);
            panelText.requestFocus();
            return;
        }
        if (!editMode) return;

        PdfEngine.TextBlock hit = null;
        float pageH = engine.pageHeight(currentPage);
        for (PdfEngine.TextBlock b : engine.blocks(currentPage)) {
            float top = b.topFromTop(pageH);
            float padX = 6f;
            float padY = Math.max(4f, b.height * 0.35f);
            if (pdfX >= b.x - padX && pdfX <= b.x + b.width + padX
                    && pdfYFromTop >= top - padY
                    && pdfYFromTop <= top + b.height * 1.15f + padY) {
                hit = b;
                break;
            }
        }
        if (hit == null) {
            toast(engine.blocks(currentPage).isEmpty()
                    ? "Ei page-e text block nai (scanned?)"
                    : "Text block-er upor tap korun");
            return;
        }
        openPanelForBlock(hit);
    }

    private void openPanelForBlock(PdfEngine.TextBlock b) {
        pendingAdd = false;
        pendingBlock = b;
        panelSize = b.fontSize;
        panelKind = b.kind;
        panelBold = b.bold;
        panelItalic = b.italic;
        panelColorAuto = true;
        sampleColors(b);
        panelColor = sampledTextColor;

        // If this block already has an edit, prefill with the edited text.
        String prefill = b.text;
        for (PdfEngine.Edit e : edits) {
            if (e.page == b.page && e.type == PdfEngine.Edit.REPLACE
                    && Math.abs(e.x - b.x) < 1f
                    && Math.abs(e.baselineY - b.baselineY) < 1f) {
                prefill = e.newText;
                panelSize = e.fontSize;
            }
        }

        panelTitle.setText("Edit text — page " + (b.page + 1));
        panelFontInfo.setText("Font: " + prettyFontName(b.fontName)
                + "  •  " + PdfEngine.kindLabel(b.kind)
                + (b.bold ? " Bold" : "") + (b.italic ? " Italic" : "")
                + "  •  " + trimNum(b.fontSize) + " pt"
                + (PdfEngine.isSubsetName(b.fontName) ? "  •  subset" : ""));
        if (!sampledBgUniform) {
            panelWarn.setText("Warning: text-er pichoner background uniform na "
                    + "(photo/gradient). Purono text dhaka box halka dekhate pare.");
            panelWarn.setVisibility(View.VISIBLE);
        } else {
            panelWarn.setVisibility(View.GONE);
        }
        panelText.setText(prefill);
        panelText.setSelection(panelText.getText().length());
        styleRow.setVisibility(View.GONE);
        deleteBtn.setVisibility(View.VISIBLE);
        fitCheck.setVisibility(View.VISIBLE);
        fitCheck.setChecked(true);
        syncSizeLabel();
        updateBadge();
        pageView.setSelected(b);
        panel.setVisibility(View.VISIBLE);
        panelText.requestFocus();
    }

    private static String prettyFontName(String name) {
        if (name == null) return "Unknown";
        if (PdfEngine.isSubsetName(name)) return name.substring(7);
        return name;
    }

    private static String trimNum(float v) {
        return v == Math.round(v)
                ? String.valueOf(Math.round(v))
                : String.format(Locale.US, "%.1f", v);
    }

    private void changeSize(float delta) {
        panelSize = Math.max(6f, Math.min(96f, panelSize + delta));
        syncSizeLabel();
    }

    private void syncSizeLabel() {
        sizeLabel.setText(trimNum(panelSize) + " pt");
    }

    private void updateBadge() {
        String text = panelText.getText().toString();
        int kind = PdfEngine.hasBangla(text) && !pendingAdd
                ? PdfEngine.KIND_BANGLA : panelKind;
        int tier = PdfEngine.previewTier(
                pendingBlock != null ? pendingBlock.font : null,
                text, kind, panelBold, panelItalic);
        String labelText;
        int color;
        if (tier == PdfEngine.TIER_EXACT) { labelText = "Exact font"; color = 0xFF047857; }
        else if (tier == PdfEngine.TIER_MATCHED) { labelText = "Matched font"; color = 0xFFB45309; }
        else { labelText = "Standard match"; color = 0xFF6B7280; }
        panelBadge.setText(labelText);
        panelBadge.setBackground(rounded(color, 8));
    }

    private void hidePanel() {
        panel.setVisibility(View.GONE);
        pendingBlock = null;
        pendingAdd = false;
        if (pageView != null) pageView.setSelected(null);
    }

    private void applyPanel() {
        String newText = panelText.getText().toString().trim();
        if (newText.isEmpty()) {
            toast("Text khali — kichu likhun ba Delete text use korun");
            return;
        }
        PdfEngine.Edit e = new PdfEngine.Edit();
        e.page = currentPage;
        e.newText = newText;
        e.fontSize = panelSize;
        e.bold = panelBold;
        e.italic = panelItalic;
        e.kind = PdfEngine.hasBangla(newText) && panelKind != PdfEngine.KIND_BANGLA
                && pendingAdd ? PdfEngine.KIND_BANGLA : panelKind;
        if (PdfEngine.hasBangla(newText) && !pendingAdd) e.kind = PdfEngine.KIND_BANGLA;
        e.textColor = panelColorAuto ? sampledTextColor : panelColor;
        e.fitWidth = fitCheck.isChecked();

        if (pendingAdd) {
            e.type = PdfEngine.Edit.ADD;
            e.x = pendingX;
            e.baselineY = pendingBaselineY;
            e.width = newText.length() * panelSize * 0.55f;
            e.height = panelSize;
            e.fontName = "Added text";
            e.bgColor = Color.WHITE;
            e.tier = PdfEngine.previewTier(null, newText, e.kind, e.bold, e.italic);
        } else if (pendingBlock != null) {
            PdfEngine.TextBlock b = pendingBlock;
            removeEditForBlock(b);
            e.type = PdfEngine.Edit.REPLACE;
            e.oldText = b.text;
            e.x = b.x;
            e.baselineY = b.baselineY;
            e.width = b.width;
            e.height = b.height;
            e.fontName = b.fontName;
            e.bgColor = sampledBgColor;
            e.bgUniform = sampledBgUniform;
            e.tier = PdfEngine.previewTier(b.font, newText, e.kind, e.bold, e.italic);
        } else {
            return;
        }
        edits.add(e);
        afterEditsChanged();
        hidePanel();
        toast("Edit added (" + e.tierLabel() + ") — Save As kore final PDF banan");
    }

    private void deletePanel() {
        if (pendingBlock == null) return;
        PdfEngine.TextBlock b = pendingBlock;
        removeEditForBlock(b);
        PdfEngine.Edit e = new PdfEngine.Edit();
        e.type = PdfEngine.Edit.DELETE;
        e.page = b.page;
        e.oldText = b.text;
        e.x = b.x;
        e.baselineY = b.baselineY;
        e.width = b.width;
        e.height = b.height;
        e.fontSize = b.fontSize;
        e.fontName = b.fontName;
        e.kind = b.kind;
        e.bold = b.bold;
        e.italic = b.italic;
        e.bgColor = sampledBgColor;
        e.bgUniform = sampledBgUniform;
        e.tier = PdfEngine.TIER_EXACT;
        edits.add(e);
        afterEditsChanged();
        hidePanel();
        toast("Text delete queued — Save As korun");
    }

    private void removeEditForBlock(PdfEngine.TextBlock b) {
        for (int i = edits.size() - 1; i >= 0; i--) {
            PdfEngine.Edit e = edits.get(i);
            if (e.page == b.page && e.type != PdfEngine.Edit.ADD
                    && Math.abs(e.x - b.x) < 1f
                    && Math.abs(e.baselineY - b.baselineY) < 1f) {
                edits.remove(i);
            }
        }
    }

    private void undoLast() {
        if (edits.isEmpty()) {
            toast("Undo korar moto edit nai");
            return;
        }
        edits.remove(edits.size() - 1);
        afterEditsChanged();
        toast("Last edit undo hoyeche");
    }

    private void afterEditsChanged() {
        pageView.setEdits(editsForPage(currentPage));
        editsTabBtn.setText(edits.isEmpty() ? "Edits" : "Edits (" + edits.size() + ")");
        refreshEditsSection();
    }

    // ------------------------------------------------------------------
    // Color sampling from the rendered page bitmap
    // ------------------------------------------------------------------

    private void sampleColors(PdfEngine.TextBlock b) {
        sampledBgColor = Color.WHITE;
        sampledTextColor = Color.BLACK;
        sampledBgUniform = true;
        Bitmap bmp = pageView.bitmap();
        if (bmp == null || engine == null) return;
        float sx = bmp.getWidth() / engine.pageWidth(currentPage);
        float sy = bmp.getHeight() / engine.pageHeight(currentPage);
        float topPts = b.topFromTop(engine.pageHeight(currentPage));
        int x0 = clamp((int) (b.x * sx), 0, bmp.getWidth() - 1);
        int x1 = clamp((int) ((b.x + b.width) * sx), 0, bmp.getWidth() - 1);
        int y0 = clamp((int) (topPts * sy), 0, bmp.getHeight() - 1);
        int y1 = clamp((int) ((topPts + b.height * 1.15f) * sy), 0, bmp.getHeight() - 1);
        if (x1 <= x0 || y1 <= y0) return;

        // Background: median of border pixels just outside the box.
        List<Integer> border = new ArrayList<>();
        int m = Math.max(2, (int) (3 * sx));
        for (int x = Math.max(0, x0 - m); x <= Math.min(bmp.getWidth() - 1, x1 + m); x += 2) {
            if (y0 - m >= 0) border.add(bmp.getPixel(x, y0 - m));
            if (y1 + m < bmp.getHeight()) border.add(bmp.getPixel(x, y1 + m));
        }
        for (int y = y0; y <= y1; y += 2) {
            if (x0 - m >= 0) border.add(bmp.getPixel(x0 - m, y));
            if (x1 + m < bmp.getWidth()) border.add(bmp.getPixel(x1 + m, y));
        }
        if (!border.isEmpty()) {
            sampledBgColor = medianColor(border);
            int spread = 0;
            for (int c : border) spread = Math.max(spread, colorDist(c, sampledBgColor));
            sampledBgUniform = spread < 90;
        }

        // Text color: median of pixels far from background inside the box.
        List<Integer> ink = new ArrayList<>();
        for (int y = y0; y <= y1; y += 1) {
            for (int x = x0; x <= x1; x += 1) {
                int c = bmp.getPixel(x, y);
                if (colorDist(c, sampledBgColor) > 110) ink.add(c);
            }
        }
        if (!ink.isEmpty()) sampledTextColor = medianColor(ink);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int colorDist(int a, int b) {
        int dr = Color.red(a) - Color.red(b);
        int dg = Color.green(a) - Color.green(b);
        int db = Color.blue(a) - Color.blue(b);
        return (int) Math.sqrt(dr * dr + dg * dg + db * db);
    }

    private static int medianColor(List<Integer> colors) {
        int n = colors.size();
        int[] r = new int[n], g = new int[n], bl = new int[n];
        for (int i = 0; i < n; i++) {
            r[i] = Color.red(colors.get(i));
            g[i] = Color.green(colors.get(i));
            bl[i] = Color.blue(colors.get(i));
        }
        Arrays.sort(r); Arrays.sort(g); Arrays.sort(bl);
        return Color.rgb(r[n / 2], g[n / 2], bl[n / 2]);
    }

    // ------------------------------------------------------------------
    // Edits + Fonts sections
    // ------------------------------------------------------------------

    private void refreshEditsSection() {
        if (editsList == null) return;
        editsList.removeAllViews();
        if (edits.isEmpty()) {
            editsList.addView(label("Ekhono kono edit nai.\nEditor tab-e giye ekta text block-e tap korun.",
                    13.5f, MUTED, false));
            return;
        }
        for (int i = 0; i < edits.size(); i++) {
            final PdfEngine.Edit e = edits.get(i);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(rounded(CARD, 12));
            card.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 0, dp(10));
            card.setLayoutParams(lp);

            String title;
            if (e.type == PdfEngine.Edit.ADD) title = "Page " + (e.page + 1) + " • Added text";
            else if (e.type == PdfEngine.Edit.DELETE) title = "Page " + (e.page + 1) + " • Deleted";
            else title = "Page " + (e.page + 1) + " • Edited";
            card.addView(label(title + "   [" + e.tierLabel() + "]", 13, TEAL, true));
            if (!e.oldText.isEmpty()) {
                card.addView(label("Old: " + e.oldText, 13.5f, MUTED, false));
            }
            if (e.type != PdfEngine.Edit.DELETE) {
                card.addView(label("New: " + e.newText, 14.5f, TEXT, false));
            }
            card.addView(label("Font: " + prettyFontName(e.fontName)
                    + " • " + trimNum(e.fontSize) + " pt"
                    + (e.bgUniform ? "" : " • background non-uniform"),
                    12, MUTED, false));
            Button remove = pill("Remove this edit", false);
            remove.setOnClickListener(v -> {
                edits.remove(e);
                afterEditsChanged();
            });
            card.addView(remove);
            editsList.addView(card);
        }
        Button save = pill("Save As new PDF", true);
        save.setOnClickListener(v -> startSave());
        editsList.addView(save);
    }

    private void refreshFontsSection() {
        if (fontsList == null) return;
        fontsList.removeAllViews();
        if (engine == null) {
            fontsList.addView(label("Age ekta PDF khulun — font list ekhane ashbe.",
                    13.5f, MUTED, false));
            return;
        }
        List<PdfEngine.FontInfo> fonts = engine.listFonts();
        if (fonts.isEmpty()) {
            fontsList.addView(label("Kono font pawa jayni — scanned/image PDF hote pare.",
                    13.5f, MUTED, false));
            return;
        }
        for (PdfEngine.FontInfo f : fonts) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(rounded(CARD, 12));
            card.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 0, dp(10));
            card.setLayoutParams(lp);
            card.addView(label(prettyFontName(f.name), 15, TEXT, true));
            card.addView(label("Type: " + f.type
                    + "  •  " + (f.embedded ? "Embedded" : "Not embedded")
                    + (f.subset ? "  •  Subset (notun letter nao thakte pare)" : "  •  Full")
                    + "  •  " + f.pages + " page-e ache",
                    12.5f, MUTED, false));
            fontsList.addView(card);
        }
    }

    // ------------------------------------------------------------------
    // Save / Share
    // ------------------------------------------------------------------

    private void startSave() {
        if (engine == null) {
            toast("Age ekta PDF khulun ba Sample PDF banan");
            return;
        }
        if (edits.isEmpty()) toast("Edit nai — tobuo copy save korte parben");
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/pdf");
        String base = docName.replaceAll("(?i)\\.pdf$", "");
        i.putExtra(Intent.EXTRA_TITLE, base + "-edited.pdf");
        startActivityForResult(i, REQ_SAVE);
    }

    private void shareEdited() {
        if (engine == null) {
            toast("Age ekta PDF khulun ba Sample PDF banan");
            return;
        }
        toast("Share-er jonno PDF toiri hocche…");
        final List<PdfEngine.Edit> snapshot = new ArrayList<>(edits);
        final PdfEngine eng = engine;
        new Thread(() -> {
            try {
                File out = ShareProvider.shareFile(this);
                try (OutputStream os = new FileOutputStream(out)) {
                    eng.saveWithEdits(snapshot, os);
                }
                runOnUiThread(() -> {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("application/pdf");
                    send.putExtra(Intent.EXTRA_STREAM, ShareProvider.shareUri());
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(send, "Edited PDF share korun"));
                    afterEditsChanged();
                });
            } catch (Exception e) {
                runOnUiThread(() -> toast("Share failed: " + e.getMessage()));
            }
        }).start();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == REQ_OPEN) {
            openUri(uri);
        } else if (requestCode == REQ_SAVE) {
            if (engine == null) return;
            toast("Save hocche…");
            final List<PdfEngine.Edit> snapshot = new ArrayList<>(edits);
            final PdfEngine eng = engine;
            new Thread(() -> {
                try (OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                    if (os == null) throw new IllegalStateException("Output file khula jayni");
                    eng.saveWithEdits(snapshot, os);
                    int exact = 0, matched = 0;
                    for (PdfEngine.Edit e : snapshot) {
                        if (e.tier == PdfEngine.TIER_EXACT) exact++; else matched++;
                    }
                    final String msg = "Saved! " + snapshot.size() + " edit — "
                            + exact + " Exact font, " + matched + " Matched/Standard. "
                            + "File-ti khule check korun.";
                    runOnUiThread(() -> {
                        toast(msg);
                        afterEditsChanged();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> toast("Save failed: " + e.getMessage()));
                }
            }).start();
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }
}
