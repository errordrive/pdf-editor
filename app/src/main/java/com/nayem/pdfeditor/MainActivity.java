package com.nayem.pdfeditor;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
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
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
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
    // Design tokens (one product look): neutrals + single accent.
    private static final int SURFACE = 0xFF171C28;
    private static final int BORDER = 0xFF2A3247;
    private static final float RADIUS_BTN = 14f;
    private static final float RADIUS_CARD = 16f;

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
    private ProgressBar progressBar;
    private View welcomeCard;
    private final java.util.Map<Integer, Bitmap> pageCache = new java.util.HashMap<>();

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
        // Native stack: Rust PDF engine + C++ JNI/color (see NativeBridge).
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

    private GradientDrawable roundedStroke(int color, float radiusDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) g.setStroke(Math.max(1, dp(1)), strokeColor);
        return g;
    }

    private RippleDrawable ripple(GradientDrawable bg) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), bg, null);
    }

    private void pressFeedback(View v) {
        v.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start();
                    break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    view.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                    break;
            }
            return false;
        });
    }

    private Drawable icon(int res, int tint, int sizeDp) {
        Drawable d = getDrawable(res);
        if (d == null) return null;
        d = d.mutate();
        d.setTint(tint);
        int px = dp(sizeDp);
        d.setBounds(0, 0, px, px);
        return d;
    }

    /** Premium button: primary accent / secondary surface+hairline, ripple,
     *  press scale, 48dp touch target, medium type with letter spacing. */
    private Button pill(String label, boolean accent) {
        return pillIcon(label, 0, accent);
    }

    private Button pillIcon(String label, int iconRes, boolean accent) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(13.5f);
        b.setAllCaps(false);
        b.setLetterSpacing(0.02f);
        b.setTypeface(android.graphics.Typeface.create("sans-serif-medium",
                android.graphics.Typeface.NORMAL));
        b.setTextColor(accent ? Color.WHITE : TEXT);
        b.setBackground(ripple(roundedStroke(accent ? ACCENT : CARD2,
                RADIUS_BTN, accent ? 0 : BORDER)));
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        b.setMinHeight(dp(48));
        b.setElevation(accent ? dp(3) : dp(1));
        b.setStateListAnimator(null);
        if (iconRes != 0) {
            b.setCompoundDrawables(icon(iconRes, accent ? Color.WHITE : TEXT, 19),
                    null, null, null);
            b.setCompoundDrawablePadding(dp(7));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        b.setLayoutParams(lp);
        pressFeedback(b);
        return b;
    }

    private ImageButton iconButton(int iconRes, String desc, boolean accent) {
        ImageButton b = new ImageButton(this);
        b.setImageDrawable(icon(iconRes, accent ? Color.WHITE : TEXT, 22));
        b.setContentDescription(desc);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(accent ? ACCENT : CARD2);
        if (!accent) bg.setStroke(Math.max(1, dp(1)), BORDER);
        b.setBackground(ripple(bg));
        b.setMinimumWidth(dp(48));
        b.setMinimumHeight(dp(48));
        b.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(48), dp(48));
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        b.setLayoutParams(lp);
        pressFeedback(b);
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

        // Slim top app bar: mark + title/doc + save/share icon actions
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(12), dp(10), dp(2));
        ImageView mark = new ImageView(this);
        mark.setImageDrawable(icon(R.drawable.ic_logo, Color.WHITE, 24));
        mark.setBackground(rounded(ACCENT, 12));
        mark.setPadding(dp(9), dp(9), dp(9), dp(9));
        LinearLayout.LayoutParams markLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        markLp.setMargins(0, 0, dp(11), 0);
        mark.setLayoutParams(markLp);
        header.addView(mark);
        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titleCol.addView(label("FontPDF Editor", 19, TEXT, true));
        fileLabel = label("Existing font rekhe, in-place PDF text edit", 12, MUTED, false);
        titleCol.addView(fileLabel);
        header.addView(titleCol);
        ImageButton saveBtn = iconButton(R.drawable.ic_save, "Save As", false);
        saveBtn.setOnClickListener(v -> startSave());
        ImageButton shareBtn = iconButton(R.drawable.ic_share, "Share", false);
        shareBtn.setOnClickListener(v -> shareEdited());
        header.addView(saveBtn);
        header.addView(shareBtn);
        root.addView(header);

        // Slim loading indicator (native work runs off the UI thread)
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setIndeterminate(true);
        progressBar.setVisibility(View.GONE);
        progressBar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));
        root.addView(progressBar);

        // Open / Sample actions
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(dp(10), dp(4), dp(10), dp(2));
        Button openBtn = pillIcon("Open PDF", R.drawable.ic_folder, true);
        openBtn.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));
        openBtn.setOnClickListener(v -> pickPdf());
        Button sampleBtn = pillIcon("Sample PDF", R.drawable.ic_sample, false);
        sampleBtn.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sampleBtn.setOnClickListener(v -> createSample());
        actions.addView(openBtn);
        actions.addView(sampleBtn);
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
        int[] tabIcons = {R.drawable.ic_editor, R.drawable.ic_list,
                R.drawable.ic_fonts, R.drawable.ic_help};
        tabButtons = new Button[4];
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button b = pillIcon(names[i], tabIcons[i], false);
            b.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            b.setCompoundDrawables(null, icon(tabIcons[i], TEXT, 21), null, null);
            b.setCompoundDrawablePadding(dp(2));
            b.setPadding(dp(4), dp(7), dp(4), dp(7));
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
        int[] tabIcons = {R.drawable.ic_editor, R.drawable.ic_list,
                R.drawable.ic_fonts, R.drawable.ic_help};
        for (int i = 0; i < tabButtons.length; i++) {
            boolean active = i == idx;
            // Active tab: accent pill indicator + white icon/label.
            tabButtons[i].setBackground(ripple(roundedStroke(
                    active ? ACCENT : CARD, 16, 0)));
            tabButtons[i].setTextColor(active ? Color.WHITE : MUTED);
            tabButtons[i].setCompoundDrawables(null,
                    icon(tabIcons[i], active ? Color.WHITE : MUTED, 21), null, null);
            tabButtons[i].setCompoundDrawablePadding(dp(2));
        }
        View[] sections = {editorSection, editsSection, fontsSection, helpSection};
        sections[idx].setAlpha(0f);
        sections[idx].animate().alpha(1f).setDuration(180).start();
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
        Button prev = pillIcon("", R.drawable.ic_chev_left, false);
        prev.setOnClickListener(v -> goPage(currentPage - 1));
        pageLabel = label("Page – / –", 13, TEXT, true);
        pageLabel.setPadding(dp(8), 0, dp(8), 0);
        Button next = pillIcon("", R.drawable.ic_chev_right, false);
        next.setOnClickListener(v -> goPage(currentPage + 1));
        editToggleBtn = pillIcon("Edit", R.drawable.ic_pencil, false);
        editToggleBtn.setOnClickListener(v -> {
            editMode = !editMode;
            if (editMode) addMode = false;
            syncModeButtons();
        });
        addToggleBtn = pillIcon("Add text", R.drawable.ic_text_add, false);
        addToggleBtn.setOnClickListener(v -> {
            addMode = !addMode;
            if (addMode) editMode = false;
            syncModeButtons();
        });
        Button undo = pillIcon("", R.drawable.ic_undo, false);
        undo.setContentDescription("Undo");
        undo.setOnClickListener(v -> undoLast());
        Button zoomFit = pillIcon("", R.drawable.ic_zoom_fit, false);
        zoomFit.setContentDescription("Zoom fit");
        zoomFit.setOnClickListener(v -> pageView.zoomFit());
        bar.addView(prev);
        bar.addView(pageLabel);
        bar.addView(next);
        bar.addView(editToggleBtn);
        bar.addView(addToggleBtn);
        bar.addView(undo);
        bar.addView(zoomFit);
        hscroll.addView(bar);
        col.addView(hscroll);

        banner = label("", 12.5f, 0xFFFFC46B, false);
        banner.setPadding(dp(16), dp(6), dp(16), dp(6));
        banner.setBackgroundColor(0xFF2A2113);
        banner.setVisibility(View.GONE);
        col.addView(banner);

        FrameLayout stage = new FrameLayout(this);
        stage.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        pageView = new PageView(this);
        pageView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pageView.setTapListener((pdfX, pdfYFromTop) -> onPageTap(pdfX, pdfYFromTop));
        stage.addView(pageView);
        welcomeCard = buildWelcomeCard();
        stage.addView(welcomeCard);
        col.addView(stage);

        panel = buildEditPanel();
        panel.setVisibility(View.GONE);
        col.addView(panel);
        syncModeButtons();
        return col;
    }

    private View buildWelcomeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(roundedStroke(SURFACE, 20, BORDER));
        card.setElevation(dp(6));
        card.setPadding(dp(24), dp(26), dp(24), dp(22));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER;
        lp.setMargins(dp(28), dp(20), dp(28), dp(20));
        card.setLayoutParams(lp);
        ImageView mark = new ImageView(this);
        mark.setImageDrawable(icon(R.drawable.ic_logo, Color.WHITE, 34));
        mark.setBackground(rounded(ACCENT, 16));
        mark.setPadding(dp(13), dp(13), dp(13), dp(13));
        mark.setLayoutParams(new LinearLayout.LayoutParams(dp(64), dp(64)));
        card.addView(mark);
        TextView title = label("FontPDF Editor", 21, TEXT, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(14), 0, dp(4));
        card.addView(title);
        TextView sub = label("Existing font rekhe, background box chara\n"
                + "in-place PDF text edit korun.", 13.5f, MUTED, false);
        sub.setGravity(Gravity.CENTER);
        sub.setLineSpacing(dp(3), 1f);
        card.addView(sub);
        Button open = pillIcon("Open PDF", R.drawable.ic_folder, true);
        open.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        open.setOnClickListener(v -> pickPdf());
        card.addView(open);
        Button sample = pillIcon("Sample PDF diye try korun", R.drawable.ic_sample, false);
        sample.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sample.setOnClickListener(v -> createSample());
        card.addView(sample);
        TextView hint = label("Rust engine + C++ color analysis · Java shell", 11.5f, MUTED, false);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(10), 0, 0);
        card.addView(hint);
        return card;
    }

    private void setLoading(boolean loading) {
        if (progressBar != null) {
            progressBar.setVisibility(loading ? View.VISIBLE : View.GONE);
        }
    }

    private void syncModeButtons() {
        editToggleBtn.setBackground(ripple(roundedStroke(
                editMode ? TEAL : CARD2, RADIUS_BTN, editMode ? 0 : BORDER)));
        editToggleBtn.setTextColor(editMode ? 0xFF06231F : TEXT);
        editToggleBtn.setCompoundDrawables(
                icon(R.drawable.ic_pencil, editMode ? 0xFF06231F : TEXT, 19), null, null, null);
        addToggleBtn.setBackground(ripple(roundedStroke(
                addMode ? TEAL : CARD2, RADIUS_BTN, addMode ? 0 : BORDER)));
        addToggleBtn.setTextColor(addMode ? 0xFF06231F : TEXT);
        addToggleBtn.setCompoundDrawables(
                icon(R.drawable.ic_text_add, addMode ? 0xFF06231F : TEXT, 19), null, null, null);
        if (pageView != null) pageView.setShowBlocks(editMode);
    }

    private LinearLayout buildEditPanel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(SURFACE);
        sheetBg.setCornerRadii(new float[]{dp(22), dp(22), dp(22), dp(22), 0, 0, 0, 0});
        sheetBg.setStroke(Math.max(1, dp(1)), BORDER);
        p.setBackground(sheetBg);
        p.setElevation(dp(10));
        p.setPadding(dp(16), dp(8), dp(16), dp(14));
        View handle = new View(this);
        handle.setBackground(rounded(0xFF3A4358, 3));
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(44), dp(5));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.setMargins(0, dp(2), 0, dp(10));
        handle.setLayoutParams(handleLp);
        p.addView(handle);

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
        Button apply = pillIcon("Apply", R.drawable.ic_check, true);
        apply.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f));
        apply.setOnClickListener(v -> applyPanel());
        deleteBtn = pillIcon("Delete", R.drawable.ic_trash, false);
        deleteBtn.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        deleteBtn.setOnClickListener(v -> deletePanel());
        Button cancel = pillIcon("Cancel", R.drawable.ic_close, false);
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
                + "Honest limits (v2)\n\n"
                + "• Scanned/photo PDF-e extractable text thake na, tai edit mode-e block ashbe na. "
                + "Add text overlay tokhono kaj korbe. OCR v1-e nai.\n"
                + "• Password-protected PDF khula jabe na.\n"
                + "• Edit hoy in-place: original text operator tai rewrite hoy, pichone kono "
                + "background box boshe na. Photo/gradient/color background hুবহু thake.\n"
                + "• Lomba text dile pasher text shore jabe na (reflow nai) — Fit width ON thakle "
                + "scale hoye original jaygay-i bosbe.\n"
                + "• Bangla juktakkhor shaping PDF engine-e perfect nao hote pare; save kore khule check korun.\n"
                + "• Matched font use hole phone-er system font file-ti PDF-e embed hoy, "
                + "tai file size kichuta barte pare.\n"
                + "• Edit save korar age preview-te dekhabe; final result Save As kore khule verify korun.\n\n"
                + "Engine stack (v2.0.0)\n\n"
                + "• Rust core — PDF text/font extraction ar font-preserving edit engine.\n"
                + "• C++ — JNI bridge ar page bitmap theke background/text color analysis.\n"
                + "• Java shell — shudhu UI, file picker ar page preview.\n"
                + "Native version: " + nativeVersion() + "\n",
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
        setLoading(true);
        toast("Sample PDF toiri hocche…");
        new Thread(() -> {
            try {
                File sample = new File(getCacheDir(), "sample.pdf");
                PdfEngine.makeSamplePdf(sample);
                byte[] bytes;
                try (InputStream in = new java.io.FileInputStream(sample)) {
                    bytes = PdfEngine.readAll(in);
                }
                runOnUiThread(() -> openBytes(bytes, "Sample.pdf"));
            } catch (Exception e) {
                runOnUiThread(() -> {
                    setLoading(false);
                    toast("Sample failed: " + e.getMessage());
                });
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
        setLoading(true);
        toast("Rust engine diye text + font scan hocche…");
        new Thread(() -> {
            try {
                File cache = new File(getCacheDir(), "current.pdf");
                try (OutputStream os = new FileOutputStream(cache)) {
                    os.write(bytes);
                }
                PdfEngine eng = PdfEngine.open(cache);
                runOnUiThread(() -> {
                    setLoading(false);
                    if (welcomeCard != null) welcomeCard.setVisibility(View.GONE);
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
                    setLoading(false);
                    showBanner(e.getMessage());
                    toast(e.getMessage());
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    setLoading(false);
                    toast("PDF khula jayni: " + e.getMessage());
                });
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
        pageCache.clear();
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
        pageLabel.setText((currentPage + 1) + " / " + engine.pageCount());
        final int page = currentPage;
        Bitmap cached = pageCache.get(page);
        if (cached != null) {
            pageView.setPage(cached, engine.pageWidth(page), engine.pageHeight(page),
                    engine.blocks(page), editsForPage(page));
            syncModeButtons();
            prefetchNeighbors(page);
            return;
        }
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
                if (result != null) {
                    pageCache.put(page, result);
                    // Keep only current ±1 in memory.
                    pageCache.keySet().retainAll(java.util.Arrays.asList(
                            page - 1, page, page + 1));
                }
                if (engine == null || page != currentPage) return;
                pageView.setPage(result, pw, ph, engine.blocks(page), editsForPage(page));
                syncModeButtons();
                prefetchNeighbors(page);
            });
        }).start();
    }

    /** Render current ±1 pages into cache off the UI thread. */
    private void prefetchNeighbors(int page) {
        if (engine == null || renderer == null) return;
        for (int p : new int[]{page - 1, page + 1}) {
            if (p < 0 || p >= engine.pageCount() || pageCache.containsKey(p)) continue;
            final int target = p;
            final float pw = engine.pageWidth(p);
            final float ph = engine.pageHeight(p);
            new Thread(() -> {
                synchronized (MainActivity.this) {
                    if (renderer == null || target >= renderer.getPageCount()) return;
                    if (pageCache.containsKey(target)) return;
                    int targetW = Math.min(1800, Math.max(900,
                            (int) (getResources().getDisplayMetrics().widthPixels * 1.6f)));
                    int targetH = (int) (targetW * ph / pw);
                    if (targetH > 2600) {
                        targetH = 2600;
                        targetW = (int) (targetH * pw / ph);
                    }
                    Bitmap bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
                    bmp.eraseColor(Color.WHITE);
                    PdfRenderer.Page rp = renderer.openPage(target);
                    try {
                        rp.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    } finally {
                        rp.close();
                    }
                    runOnUiThread(() -> pageCache.put(target, bmp));
                }
            }).start();
        }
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
            showPanel();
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
        panelWarn.setText("In-place edit: original operator tai bodlabe, "
                + "pichone kono background box bosbe na — background jemon ache temon-i thakbe."
                + (b.inForm ? " (Text-ti Form XObject-er vitore; shekhanei edit hobe.)" : ""));
        panelWarn.setVisibility(View.VISIBLE);
        panelText.setText(prefill);
        panelText.setSelection(panelText.getText().length());
        styleRow.setVisibility(View.GONE);
        deleteBtn.setVisibility(View.VISIBLE);
        fitCheck.setVisibility(View.VISIBLE);
        fitCheck.setChecked(true);
        syncSizeLabel();
        updateBadge();
        pageView.setSelected(b);
        showPanel();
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
        int tier = PdfEngine.previewTier(pendingBlock, text, kind, panelBold, panelItalic);
        String labelText;
        int color;
        if (tier == PdfEngine.TIER_EXACT) { labelText = "Exact font"; color = 0xFF047857; }
        else if (tier == PdfEngine.TIER_MATCHED) { labelText = "Matched font"; color = 0xFFB45309; }
        else { labelText = "Standard match"; color = 0xFF6B7280; }
        panelBadge.setText(labelText);
        panelBadge.setBackground(rounded(color, 999));
        panelBadge.setCompoundDrawables(icon(
                tier == PdfEngine.TIER_EXACT ? R.drawable.ic_check : R.drawable.ic_swap,
                Color.WHITE, 14), null, null, null);
        panelBadge.setCompoundDrawablePadding(dp(4));
    }

    private void showPanel() {
        panel.setVisibility(View.VISIBLE);
        panel.setTranslationY(dp(36));
        panel.setAlpha(0f);
        panel.animate().translationY(0f).alpha(1f).setDuration(230)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .start();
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
            e.tier = PdfEngine.previewTier(b, newText, e.kind, e.bold, e.italic);
            e.resourceName = b.resourceName;
            e.locationsJson = b.locationsJson;
            e.origFontSize = b.fontSize;
            e.rawFontSize = b.rawFontSize;
            e.origTz = b.origTz;
            e.origColor = 0xFF000000 | b.colorRgb;
            if (panelColorAuto) e.textColor = e.origColor;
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
        e.resourceName = b.resourceName;
        e.kind = b.kind;
        e.bold = b.bold;
        e.italic = b.italic;
        e.bgColor = sampledBgColor;
        e.bgUniform = sampledBgUniform;
        e.locationsJson = b.locationsJson;
        e.origFontSize = b.fontSize;
        e.rawFontSize = b.rawFontSize;
        e.origTz = b.origTz;
        e.origColor = 0xFF000000 | b.colorRgb;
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

        // C++ color analysis (color_sample.cpp): detects original ink color
        // (and background, for info only — in-place edit never paints it).
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);
        int[] result = NativeBridge.nativeSampleColors(pixels, w, h, x0, y0, x1, y1);
        if (result != null && result.length == 4) {
            sampledBgColor = result[0];
            sampledTextColor = result[1];
            sampledBgUniform = result[2] != 0;
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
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
            TextView cardTitle = label(title + "   [" + e.tierLabel() + "]", 13, TEAL, true);
            cardTitle.setCompoundDrawables(icon(
                    e.tier == PdfEngine.TIER_EXACT ? R.drawable.ic_check : R.drawable.ic_swap,
                    TEAL, 16), null, null, null);
            cardTitle.setCompoundDrawablePadding(dp(6));
            card.addView(cardTitle);
            if (!e.oldText.isEmpty()) {
                card.addView(label("Old: " + e.oldText, 13.5f, MUTED, false));
            }
            if (e.type != PdfEngine.Edit.DELETE) {
                card.addView(label("New: " + e.newText, 14.5f, TEXT, false));
            }
            card.addView(label("Font: " + prettyFontName(e.fontName)
                    + " • " + trimNum(e.fontSize) + " pt"
                    + " • in-place, no background box",
                    12, MUTED, false));
            Button remove = pillIcon("Remove this edit", R.drawable.ic_trash, false);
            remove.setOnClickListener(v -> {
                edits.remove(e);
                afterEditsChanged();
            });
            card.addView(remove);
            editsList.addView(card);
        }
        Button save = pillIcon("Save As new PDF", R.drawable.ic_save, true);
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
            TextView fontTitle = label(prettyFontName(f.name), 15, TEXT, true);
            fontTitle.setCompoundDrawables(icon(R.drawable.ic_fonts, TEAL, 18), null, null, null);
            fontTitle.setCompoundDrawablePadding(dp(8));
            card.addView(fontTitle);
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
            setLoading(true);
            toast("Rust engine diye in-place save hocche…");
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
                        setLoading(false);
                        toast(msg);
                        afterEditsChanged();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        setLoading(false);
                        toast("Save failed: " + e.getMessage());
                    });
                }
            }).start();
        }
    }

    private static String nativeVersion() {
        try {
            return NativeBridge.nativeVersion();
        } catch (Throwable t) {
            return "unavailable";
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }
}
