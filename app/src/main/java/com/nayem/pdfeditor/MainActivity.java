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
import android.os.Handler;
import android.os.Looper;
import android.content.res.Configuration;
import android.view.HapticFeedbackConstants;
import android.view.animation.OvershootInterpolator;
import android.os.ParcelFileDescriptor;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.Switch;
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

    // iOS-style design tokens (original implementation, system sans).
    // Light/dark follow the system appearance; set in onCreate.
    private boolean darkTheme = true;
    private int BG = 0xFF000000;
    private int CARD = 0xFF1C1C1E;
    private int CARD2 = 0xFF2C2C2E;
    private int TEXT = 0xFFFFFFFF;
    private int MUTED = 0xFF98989F;
    private int ACCENT = 0xFF0A84FF;   // iOS system blue (dark)
    private int TEAL = 0xFF30D158;     // iOS system green (dark)
    private int SURFACE = 0xFF1C1C1E;
    private int BORDER = 0x33FFFFFF;   // hairline separator
    private int GLASS = 0xD92C2C2E;    // translucent frosted surface
    private static final float RADIUS_BTN = 999f;
    private static final float RADIUS_CARD = 20f;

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
    // WYSIWYG preview: render the real edited PDF (Rust apply output),
    // never overlay text on the original bitmap.
    private File originalFile;
    private final Handler previewHandler = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService previewExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private int previewGeneration = 0;
    private final java.util.List<Button> swatchButtons = new ArrayList<>();

    // Edit panel
    private LinearLayout panel;
    private TextView panelTitle;
    private TextView panelFontInfo;
    private TextView panelLangChip;
    private TextView panelCoverage;
    private TextView panelBadge;
    private TextView panelWarn;
    private EditText panelText;
    private TextView sizeLabel;
    private Switch fitCheck;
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
        int night = getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        darkTheme = night != Configuration.UI_MODE_NIGHT_NO;
        if (!darkTheme) {
            BG = 0xFFF2F2F7; CARD = 0xFFFFFFFF; CARD2 = 0xFFF2F2F7;
            TEXT = 0xFF000000; MUTED = 0xFF6C6C70;
            ACCENT = 0xFF007AFF; TEAL = 0xFF248A3D;
            SURFACE = 0xFFFFFFFF; BORDER = 0x33000000; GLASS = 0xD9FFFFFF;
        }
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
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

    /** Frosted glass surface: translucent fill + hairline border.
     *  Simulated cheaply (no real-time blur) for smoothness. */
    private GradientDrawable glass(float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(GLASS);
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(Math.max(1, dp(1)), BORDER);
        return g;
    }

    private RippleDrawable ripple(GradientDrawable bg) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), bg, null);
    }

    private void pressFeedback(View v) {
        v.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    view.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start();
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
        b.setTextColor(accent ? Color.WHITE : ACCENT);
        b.setBackground(ripple(accent
                ? rounded(ACCENT, RADIUS_BTN)
                : roundedStroke(darkTheme ? 0x2E0A84FF : 0x1A007AFF, RADIUS_BTN, 0)));
        b.setPadding(dp(16), dp(8), dp(16), dp(8));
        b.setMinHeight(dp(46));
        b.setElevation(0);
        b.setStateListAnimator(null);
        if (iconRes != 0) {
            b.setCompoundDrawables(icon(iconRes, accent ? Color.WHITE : ACCENT, 19),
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
        b.setImageDrawable(icon(iconRes, accent ? Color.WHITE : ACCENT, 21));
        b.setContentDescription(desc);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(accent ? ACCENT : GLASS);
        if (!accent) bg.setStroke(Math.max(1, dp(1)), BORDER);
        b.setBackground(ripple(bg));
        b.setMinimumWidth(dp(42));
        b.setMinimumHeight(dp(42));
        b.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(42), dp(42));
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
        // iOS layout: slim translucent top bar, page gets maximum space,
        // floating glass tab bar + tool pill, sheet overlays everything.
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(column);

        // Slim top bar: small mark + doc title + circular glass actions
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), dp(10), dp(12), dp(6));
        ImageView mark = new ImageView(this);
        mark.setImageDrawable(icon(R.drawable.ic_logo, Color.WHITE, 20));
        mark.setBackground(rounded(ACCENT, 11));
        mark.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams markLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        markLp.setMargins(0, 0, dp(10), 0);
        mark.setLayoutParams(markLp);
        header.addView(mark);
        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView appTitle = label("FontPDF Editor", 17, TEXT, true);
        titleCol.addView(appTitle);
        fileLabel = label("Existing font rekhe in-place edit", 12, MUTED, false);
        fileLabel.setSingleLine(true);
        fileLabel.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        titleCol.addView(fileLabel);
        header.addView(titleCol);
        ImageButton openBtn = iconButton(R.drawable.ic_folder, "Open PDF", false);
        openBtn.setOnClickListener(v -> pickPdf());
        ImageButton saveBtn = iconButton(R.drawable.ic_save, "Save As", false);
        saveBtn.setOnClickListener(v -> startSave());
        ImageButton shareBtn = iconButton(R.drawable.ic_share, "Share", false);
        shareBtn.setOnClickListener(v -> shareEdited());
        header.addView(openBtn);
        header.addView(saveBtn);
        header.addView(shareBtn);
        column.addView(header);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setIndeterminate(true);
        progressBar.setVisibility(View.GONE);
        progressBar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));
        column.addView(progressBar);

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
        column.addView(content);

        // Floating glass bottom tab bar (iOS style)
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setBackground(glass(28));
        tabs.setElevation(dp(12));
        tabs.setPadding(dp(6), dp(6), dp(6), dp(6));
        FrameLayout.LayoutParams tabsLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabsLp.gravity = Gravity.BOTTOM;
        tabsLp.setMargins(dp(16), 0, dp(16), dp(14));
        tabs.setLayoutParams(tabsLp);
        String[] names = {"Editor", "Edits", "Fonts", "Help"};
        int[] tabIcons = {R.drawable.ic_editor, R.drawable.ic_list,
                R.drawable.ic_fonts, R.drawable.ic_help};
        tabButtons = new Button[4];
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button b = new Button(this);
            b.setText(names[i]);
            b.setTextSize(11);
            b.setAllCaps(false);
            b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            b.setCompoundDrawables(null, icon(tabIcons[i], MUTED, 22), null, null);
            b.setCompoundDrawablePadding(dp(2));
            b.setPadding(dp(4), dp(7), dp(4), dp(7));
            b.setMinHeight(dp(52));
            b.setStateListAnimator(null);
            b.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            b.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                showSection(idx);
            });
            pressFeedback(b);
            tabButtons[i] = b;
            tabs.addView(b);
        }
        editsTabBtn = tabButtons[1];
        root.addView(tabs);

        // Edit sheet overlays tab bar (iOS sheet behaviour)
        panel = buildEditPanel();
        panel.setVisibility(View.GONE);
        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        panelLp.gravity = Gravity.BOTTOM;
        panel.setLayoutParams(panelLp);
        root.addView(panel);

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
            tabButtons[i].setBackground(ripple(rounded(
                    active ? (darkTheme ? 0x2E0A84FF : 0x1A007AFF) : 0x00000000, 22)));
            tabButtons[i].setTextColor(active ? ACCENT : MUTED);
            tabButtons[i].setCompoundDrawables(null,
                    icon(tabIcons[i], active ? ACCENT : MUTED, 22), null, null);
            tabButtons[i].setCompoundDrawablePadding(dp(2));
        }
        View[] sections = {editorSection, editsSection, fontsSection, helpSection};
        sections[idx].setAlpha(0f);
        sections[idx].setTranslationY(dp(8));
        sections[idx].animate().alpha(1f).translationY(0f).setDuration(220)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .start();
        if (idx == 1) refreshEditsSection();
        if (idx == 2) refreshFontsSection();
    }

    private View buildEditorSection() {
        FrameLayout stage = new FrameLayout(this);
        pageView = new PageView(this);
        pageView.setDarkTheme(darkTheme);
        pageView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pageView.setTapListener((pdfX, pdfYFromTop) -> onPageTap(pdfX, pdfYFromTop));
        pageView.setPageSwipeListener(dir -> goPage(currentPage + dir));
        stage.addView(pageView);

        banner = label("", 12.5f, darkTheme ? 0xFFFF9F0A : 0xFFB25000, false);
        banner.setPadding(dp(14), dp(9), dp(14), dp(9));
        banner.setBackground(glass(16));
        banner.setVisibility(View.GONE);
        FrameLayout.LayoutParams bannerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bannerLp.gravity = Gravity.TOP;
        bannerLp.setMargins(dp(14), dp(8), dp(14), 0);
        banner.setLayoutParams(bannerLp);
        stage.addView(banner);

        welcomeCard = buildWelcomeCard();
        stage.addView(welcomeCard);

        // Floating glass tool pill above the tab bar
        LinearLayout toolPill = new LinearLayout(this);
        toolPill.setOrientation(LinearLayout.HORIZONTAL);
        toolPill.setGravity(Gravity.CENTER_VERTICAL);
        toolPill.setBackground(glass(999));
        toolPill.setElevation(dp(10));
        toolPill.setPadding(dp(6), dp(5), dp(6), dp(5));
        FrameLayout.LayoutParams toolLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        toolLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        toolLp.setMargins(dp(10), 0, dp(10), dp(92));
        toolPill.setLayoutParams(toolLp);

        Button prev = toolIconBtn(R.drawable.ic_chev_left, "Previous page");
        prev.setOnClickListener(v -> goPage(currentPage - 1));
        pageLabel = label("– / –", 13, TEXT, true);
        pageLabel.setPadding(dp(4), 0, dp(4), 0);
        Button next = toolIconBtn(R.drawable.ic_chev_right, "Next page");
        next.setOnClickListener(v -> goPage(currentPage + 1));
        toolPill.addView(prev);
        toolPill.addView(pageLabel);
        toolPill.addView(next);
        toolPill.addView(divider());

        // Segmented control: Edit | Add text
        LinearLayout segmented = new LinearLayout(this);
        segmented.setOrientation(LinearLayout.HORIZONTAL);
        segmented.setBackground(rounded(darkTheme ? 0xFF3A3A3C : 0xFFE3E3E8, 999));
        segmented.setPadding(dp(3), dp(3), dp(3), dp(3));
        editToggleBtn = segmentBtn("Edit", R.drawable.ic_pencil);
        editToggleBtn.setOnClickListener(v -> {
            editMode = true;
            addMode = false;
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            syncModeButtons();
        });
        addToggleBtn = segmentBtn("Add", R.drawable.ic_text_add);
        addToggleBtn.setOnClickListener(v -> {
            addMode = true;
            editMode = false;
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            syncModeButtons();
        });
        segmented.addView(editToggleBtn);
        segmented.addView(addToggleBtn);
        toolPill.addView(segmented);
        toolPill.addView(divider());

        Button undo = toolIconBtn(R.drawable.ic_undo, "Undo");
        undo.setOnClickListener(v -> undoLast());
        Button zoomFit = toolIconBtn(R.drawable.ic_zoom_fit, "Zoom fit");
        zoomFit.setOnClickListener(v -> pageView.zoomFit());
        toolPill.addView(undo);
        toolPill.addView(zoomFit);
        stage.addView(toolPill);

        syncModeButtons();
        return stage;
    }

    private Button toolIconBtn(int iconRes, String desc) {
        Button b = new Button(this);
        b.setContentDescription(desc);
        b.setBackground(ripple(rounded(0x00000000, 999)));
        b.setCompoundDrawables(icon(iconRes, ACCENT, 20), null, null, null);
        b.setPadding(dp(9), dp(9), dp(9), dp(9));
        b.setMinWidth(dp(42));
        b.setMinHeight(dp(42));
        b.setStateListAnimator(null);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
        pressFeedback(b);
        return b;
    }

    private Button segmentBtn(String text, int iconRes) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setCompoundDrawables(icon(iconRes, TEXT, 16), null, null, null);
        b.setCompoundDrawablePadding(dp(5));
        b.setPadding(dp(13), dp(6), dp(13), dp(6));
        b.setMinHeight(dp(38));
        b.setStateListAnimator(null);
        pressFeedback(b);
        return b;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(BORDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Math.max(1, dp(1)), dp(24));
        lp.setMargins(dp(5), 0, dp(5), 0);
        v.setLayoutParams(lp);
        return v;
    }

    private View buildWelcomeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(glass(28));
        card.setElevation(dp(6));
        card.setPadding(dp(24), dp(26), dp(24), dp(22));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER;
        lp.setMargins(dp(28), dp(20), dp(28), dp(20));
        card.setLayoutParams(lp);
        ImageView mark = new ImageView(this);
        mark.setImageDrawable(icon(R.drawable.ic_logo, Color.WHITE, 34));
        mark.setBackground(rounded(ACCENT, 20));
        mark.setPadding(dp(13), dp(13), dp(13), dp(13));
        mark.setLayoutParams(new LinearLayout.LayoutParams(dp(64), dp(64)));
        card.addView(mark);
        TextView title = label("FontPDF Editor", 28, TEXT, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(14), 0, dp(4));
        card.addView(title);
        TextView sub = label("Existing font rekhe, background box chara\n"
                + "in-place PDF text edit korun. Bangla, English, Hindi,\n"
                + "Arabic shoho shob language-er exact font detect hobe.", 14, MUTED, false);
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
        TextView hint = label("Rust engine · C++ color analysis · iOS-style UI", 11.5f, MUTED, false);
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
        if (editToggleBtn == null || addToggleBtn == null) return;
        styleSegment(editToggleBtn, editMode, R.drawable.ic_pencil);
        styleSegment(addToggleBtn, addMode, R.drawable.ic_text_add);
        if (pageView != null) pageView.setShowBlocks(editMode);
    }

    private void styleSegment(Button b, boolean active, int iconRes) {
        b.setBackground(ripple(rounded(
                active ? (darkTheme ? 0xFF636366 : 0xFFFFFFFF) : 0x00000000, 999)));
        b.setTextColor(active ? TEXT : MUTED);
        b.setCompoundDrawables(icon(iconRes, active ? TEXT : MUTED, 16), null, null, null);
        b.setCompoundDrawablePadding(dp(5));
        if (active) {
            b.setScaleX(0.96f);
            b.setScaleY(0.96f);
            b.animate().scaleX(1f).scaleY(1f).setDuration(240)
                    .setInterpolator(new OvershootInterpolator(1.6f)).start();
        }
    }

    private LinearLayout buildEditPanel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(darkTheme ? 0xF21C1C1E : 0xF2FFFFFF);
        sheetBg.setCornerRadii(new float[]{dp(28), dp(28), dp(28), dp(28), 0, 0, 0, 0});
        sheetBg.setStroke(Math.max(1, dp(1)), BORDER);
        p.setBackground(sheetBg);
        p.setElevation(dp(16));
        p.setPadding(dp(20), dp(8), dp(20), dp(30));
        View handle = new View(this);
        handle.setBackground(rounded(darkTheme ? 0xFF48484A : 0xFFC7C7CC, 3));
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(44), dp(5));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.setMargins(0, dp(2), 0, dp(10));
        handle.setLayoutParams(handleLp);
        p.addView(handle);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        panelTitle = label("Edit text", 17, TEXT, true);
        panelTitle.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        panelBadge = label("", 11.5f, Color.WHITE, true);
        panelBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        titleRow.addView(panelTitle);
        titleRow.addView(panelBadge);
        p.addView(titleRow);

        panelLangChip = label("", 12.5f, ACCENT, true);
        panelLangChip.setPadding(dp(10), dp(4), dp(10), dp(4));
        panelLangChip.setBackground(rounded(darkTheme ? 0x2E0A84FF : 0x1A007AFF, 999));
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipLp.setMargins(0, dp(8), 0, dp(2));
        panelLangChip.setLayoutParams(chipLp);
        p.addView(panelLangChip);

        panelFontInfo = label("", 13, MUTED, false);
        panelFontInfo.setPadding(0, dp(4), 0, 0);
        p.addView(panelFontInfo);

        panelCoverage = label("", 12.5f, MUTED, false);
        panelCoverage.setPadding(0, dp(3), 0, 0);
        p.addView(panelCoverage);

        panelWarn = label("", 12.5f, darkTheme ? 0xFFFF9F0A : 0xFFB25000, false);
        panelWarn.setVisibility(View.GONE);
        p.addView(panelWarn);

        panelText = new EditText(this);
        panelText.setTextColor(TEXT);
        panelText.setHintTextColor(MUTED);
        panelText.setHint("New text likhun");
        panelText.setTextSize(17);
        panelText.setBackground(rounded(CARD2, 14));
        panelText.setPadding(dp(14), dp(12), dp(14), dp(12));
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
            boldBtn.setBackground(rounded(panelBold ? ACCENT : CARD2, 999));
            boldBtn.setTextColor(panelBold ? Color.WHITE : ACCENT);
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
        fitCheck = new Switch(this);
        fitCheck.setText("Fit width");
        fitCheck.setTextColor(TEXT);
        fitCheck.setTextSize(13);
        fitCheck.setChecked(true);
        fitCheck.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        fitCheck.setTrackTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{TEAL, darkTheme ? 0xFF48484A : 0xFFE3E3E8}));
        fitCheck.setPadding(dp(10), 0, 0, 0);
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
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(c);
            circle.setStroke(Math.max(1, dp(1)), BORDER);
            sw.setBackground(circle);
            sw.setTag(c);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(32), dp(32));
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            sw.setLayoutParams(lp);
            sw.setOnClickListener(v -> {
                panelColorAuto = false;
                panelColor = c;
                for (Button other : swatchButtons) {
                    GradientDrawable d = new GradientDrawable();
                    d.setShape(GradientDrawable.OVAL);
                    d.setColor((Integer) other.getTag());
                    d.setStroke(dp(other == sw ? 3 : 1),
                            other == sw ? ACCENT : BORDER);
                    other.setBackground(d);
                }
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            });
            pressFeedback(sw);
            swatchButtons.add(sw);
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
        deleteBtn.setTextColor(darkTheme ? 0xFFFF453A : 0xFFFF3B30);
        deleteBtn.setBackground(ripple(rounded(
                darkTheme ? 0x2EFF453A : 0x1AFF3B30, 999)));
        deleteBtn.setCompoundDrawables(icon(R.drawable.ic_trash,
                darkTheme ? 0xFFFF453A : 0xFFFF3B30, 19), null, null, null);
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
        col.setPadding(dp(20), dp(14), dp(20), dp(120));
        col.addView(label(isEdits ? "Edits" : "Fonts", 32, TEXT, true));
        col.addView(label(isEdits
                ? "Prottek edit ekhane thakbe. Preview-te real edited PDF-i dekhabe — Save korle notun PDF toiri hobe, original file bodlabe na."
                : "Font detection report — exact font name, language, script, coverage. Card-e tap korle detail khulbe.",
                13, MUTED, false));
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
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(14), dp(20), dp(120));
        col.addView(label("Help", 32, TEXT, true));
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
                + "Font detection (v2.1)\n\n"
                + "• Exact name — PDF-er vitore font-er ashol naam (BaseFont) theke. "
                + "Subset tag (ABCDEF+) baad diye family + style (Bold/Italic/weight) alada kore dekhay.\n"
                + "• Alias — ArialMT er moto naam ke canonical Arial hishebe chine.\n"
                + "• Likely match (fingerprint) — font-er naam lukano/generic hole metric "
                + "fingerprint diye shobcheye kachakachi font guess kore, confidence % shoho. "
                + "Eta exact na, tai alada badge-e dekhay.\n"
                + "• Language detection — Bangla, English, Hindi, Arabic/Urdu, Tamil shoho "
                + "30+ script chine. Chhoto text-e confidence kom thakbe, seta honest vabe dekhay.\n"
                + "• Bijoy legacy — SutonnyMJ/Bijoy font-er text Unicode na, tai garbled dekhaleo "
                + "app bole dibe eta Bangla (Bijoy legacy encoding).\n"
                + "• Coverage — font-e koyta character ache; edit panel-e live warning ashbe "
                + "jodi typed character subset-e na thake (tokhon Matched font use hobe).\n\n"
                + "Preview ekhon WYSIWYG: Apply korlei real edited PDF render hoy, "
                + "tai purono + notun lekha overlap hobe na — Save-e ja paben preview-teo tai.\n\n"
                + "Honest limits (v2.1)\n\n"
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
                + "Engine stack (v2.1.0)\n\n"
                + "• Rust core — PDF extraction, all-language exact font detection, "
                + "font-preserving in-place edit engine.\n"
                + "• C++ — JNI bridge ar page bitmap theke background/text color analysis.\n"
                + "• Java shell — shudhu UI, file picker ar page preview.\n"
                + "Native version: " + nativeVersion() + "\n",
                14.5f, TEXT, false);
        t.setPadding(0, dp(10), 0, 0);
        t.setLineSpacing(dp(4), 1f);
        col.addView(t);
        sv.addView(col);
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
                    previewGeneration++;
                    originalFile = cache;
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
        renderCurrentPage(false);
    }

    /** preserveTransform: WYSIWYG preview swap — keep zoom/pan, crossfade. */
    private void renderCurrentPage(boolean preserveTransform) {
        if (engine == null || renderer == null) {
            pageLabel.setText("– / –");
            return;
        }
        pageLabel.setText((currentPage + 1) + " / " + engine.pageCount());
        final int page = currentPage;
        Bitmap cached = pageCache.get(page);
        if (cached != null) {
            if (preserveTransform) {
                pageView.swapBitmap(cached, editsForPage(page));
            } else {
                pageView.setPage(cached, engine.pageWidth(page), engine.pageHeight(page),
                        engine.blocks(page), editsForPage(page));
            }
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
                if (preserveTransform) {
                    pageView.swapBitmap(result, editsForPage(page));
                } else {
                    pageView.setPage(result, pw, ph, engine.blocks(page), editsForPage(page));
                }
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
            panelLangChip.setVisibility(View.GONE);
            panelCoverage.setText("");
            panelFontInfo.setText("Style select korun, text likhe Apply korun. "
                    + "Language onujayi matched system font auto bosbe.");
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
        String langChip = (b.languageNative == null || b.languageNative.isEmpty()
                ? "" : b.languageNative + " · ")
                + (b.language == null || b.language.isEmpty() ? "Language?" : b.language)
                + (b.script == null || b.script.isEmpty() ? "" : " · " + b.script + " script")
                + (b.secondaryScript == null || b.secondaryScript.isEmpty()
                        ? "" : " + " + b.secondaryScript)
                + ("low".equals(b.languageConfidence) ? " (confidence kom)" : "");
        panelLangChip.setText(langChip);
        panelLangChip.setVisibility(View.VISIBLE);
        String exactName = b.fontExactName == null || b.fontExactName.isEmpty()
                ? prettyFontName(b.fontName) : b.fontExactName;
        String confLabel;
        switch (b.fontConfidenceKind == null ? "" : b.fontConfidenceKind) {
            case "exact-name": confLabel = "Exact name"; break;
            case "alias": confLabel = "Alias match"; break;
            case "fingerprint": confLabel = "Likely match (fingerprint)"; break;
            default: confLabel = "Name unknown"; break;
        }
        panelFontInfo.setText("Font: " + exactName
                + (b.bold ? " Bold" : "") + (b.italic ? " Italic" : "")
                + "  •  " + confLabel
                + "  •  " + trimNum(b.fontSize) + " pt"
                + (b.subset ? "  •  subset" : "  •  full")
                + (b.legacyLabel == null || b.legacyLabel.isEmpty()
                        ? "" : "\n" + b.legacyLabel));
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
        if (tier == PdfEngine.TIER_EXACT) { labelText = "Exact font"; color = TEAL; }
        else if (tier == PdfEngine.TIER_MATCHED) { labelText = "Matched font"; color = 0xFFFF9F0A; }
        else { labelText = "Standard match"; color = 0xFF8E8E93; }
        // Live coverage feedback while typing.
        if (pendingBlock != null && panelCoverage != null) {
            String missing = PdfEngine.missingChars(pendingBlock, text);
            if (pendingBlock.glyphCount > 0) {
                panelCoverage.setText("Ei font-e " + pendingBlock.glyphCount
                        + "-ta character ache"
                        + (missing.isEmpty()
                                ? " · shob typed character ache — Exact hobe"
                                : " · \u201C" + missing + "\u201D nai — Matched font use hobe"));
                panelCoverage.setTextColor(missing.isEmpty() ? MUTED
                        : (darkTheme ? 0xFFFF9F0A : 0xFFB25000));
            } else {
                panelCoverage.setText("");
            }
        }
        panelBadge.setText(labelText);
        panelBadge.setBackground(rounded(color, 999));
        panelBadge.setCompoundDrawables(icon(
                tier == PdfEngine.TIER_EXACT ? R.drawable.ic_check : R.drawable.ic_swap,
                Color.WHITE, 14), null, null, null);
        panelBadge.setCompoundDrawablePadding(dp(4));
    }

    private void showPanel() {
        panel.setVisibility(View.VISIBLE);
        panel.setTranslationY(dp(60));
        panel.setAlpha(0f);
        panel.animate().translationY(0f).alpha(1f).setDuration(340)
                .setInterpolator(new OvershootInterpolator(0.85f))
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
        if (pendingBlock != null) e.script = pendingBlock.script;
        edits.add(e);
        afterEditsChanged();
        hidePanel();
        pageView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
        toast("Edit applied (" + e.tierLabel() + ") — preview-te real result dekhun");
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
        toast("Text deleted — preview-te real result dekhun");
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
        // Outline only until the WYSIWYG preview lands — typed/edited
        // text is NEVER drawn over the original glyphs (overlap fix).
        pageView.setEdits(editsForPage(currentPage));
        editsTabBtn.setText(edits.isEmpty() ? "Edits" : "Edits (" + edits.size() + ")");
        refreshEditsSection();
        schedulePreviewRegen();
    }

    /**
     * True WYSIWYG preview: run Rust apply on the original with the
     * current edits, render pages from THAT preview PDF. The preview
     * shows exactly what Save will produce — only new text, no old
     * text, no box, no overlap. Debounced, background thread, zoom/pan
     * preserved, bitmap crossfaded. On failure: keep original bitmap
     * with outlines + a small warning (never garbled overlay).
     */
    private void schedulePreviewRegen() {
        if (engine == null || originalFile == null) return;
        final int generation = ++previewGeneration;
        final java.util.List<PdfEngine.Edit> snapshot = new ArrayList<>(edits);
        final PdfEngine eng = engine;
        previewHandler.removeCallbacksAndMessages(null);
        previewHandler.postDelayed(() -> previewExecutor.execute(() -> {
            try {
                File target;
                if (snapshot.isEmpty()) {
                    target = originalFile;
                } else {
                    target = new File(getCacheDir(), "preview.pdf");
                    try (OutputStream os = new FileOutputStream(target)) {
                        eng.saveWithEdits(snapshot, os);
                    }
                }
                ParcelFileDescriptor fd = ParcelFileDescriptor.open(
                        target, ParcelFileDescriptor.MODE_READ_ONLY);
                PdfRenderer newRenderer = new PdfRenderer(fd);
                runOnUiThread(() -> {
                    if (generation != previewGeneration || engine != eng) {
                        try { newRenderer.close(); fd.close(); } catch (Exception ignored) { }
                        return;
                    }
                    synchronized (MainActivity.this) {
                        if (renderer != null) renderer.close();
                        if (rendererFd != null) {
                            try { rendererFd.close(); } catch (Exception ignored) { }
                        }
                        renderer = newRenderer;
                        rendererFd = fd;
                    }
                    pageCache.clear();
                    banner.setVisibility(View.GONE);
                    renderCurrentPage(true);
                    refreshEditsSection();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (generation != previewGeneration) return;
                    showBanner("Preview update hoyni (" + e.getMessage()
                            + ") — outline dekhacche, Save-e result thik thakbe.");
                });
            }
        }), 200);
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
            card.setBackground(rounded(CARD, 20));
            card.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 0, dp(10));
            card.setLayoutParams(lp);

            String title;
            if (e.type == PdfEngine.Edit.ADD) title = "Page " + (e.page + 1) + " • Added text";
            else if (e.type == PdfEngine.Edit.DELETE) title = "Page " + (e.page + 1) + " • Deleted";
            else title = "Page " + (e.page + 1) + " • Edited";
            TextView cardTitle = label(title + "   [" + e.tierLabel() + "]", 13, ACCENT, true);
            cardTitle.setCompoundDrawables(icon(
                    e.tier == PdfEngine.TIER_EXACT ? R.drawable.ic_check : R.drawable.ic_swap,
                    ACCENT, 16), null, null, null);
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
                    + " • in-place, WYSIWYG preview",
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

    private TextView chip(String text, int color) {
        TextView t = label(text, 12.5f, color, true);
        t.setPadding(dp(11), dp(5), dp(11), dp(5));
        t.setBackground(rounded(darkTheme ? 0x2E0A84FF : 0x1A007AFF, 999));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(7), dp(7));
        t.setLayoutParams(lp);
        return t;
    }

    private static String joinList(java.util.List<String> items, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String item : items) {
            if (sb.length() > 0) sb.append(sep);
            sb.append(item);
        }
        return sb.toString();
    }

    private void refreshFontsSection() {
        if (fontsList == null) return;
        fontsList.removeAllViews();
        if (engine == null) {
            fontsList.addView(label("Age ekta PDF khulun — font detection report ekhane ashbe.",
                    14, MUTED, false));
            return;
        }
        // Summary header: document languages + font count
        LinearLayout summary = new LinearLayout(this);
        summary.setOrientation(LinearLayout.VERTICAL);
        summary.setBackground(rounded(CARD, 20));
        summary.setPadding(dp(16), dp(14), dp(16), dp(10));
        LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sumLp.setMargins(0, 0, 0, dp(14));
        summary.setLayoutParams(sumLp);
        summary.addView(label("Document languages", 15, TEXT, true));
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        for (PdfEngine.LangShare share : engine.languages()) {
            chipRow.addView(chip(share.nativeName + " " + share.language
                    + "  " + Math.round(share.percent) + "%", ACCENT));
        }
        if (engine.languages().isEmpty()) {
            chipRow.addView(chip("Kono text language detect hoyni", MUTED));
        }
        chipScroll.addView(chipRow);
        summary.addView(chipScroll);
        summary.addView(label(engine.listFonts().size() + " font detect hoyeche"
                + "  •  " + engine.totalBlocks() + " text block"
                + "  •  " + engine.pageCount() + " page", 12.5f, MUTED, false));
        fontsList.addView(summary);

        List<PdfEngine.FontInfo> fonts = engine.listFonts();
        if (fonts.isEmpty()) {
            fontsList.addView(label("Kono font pawa jayni — scanned/image PDF hote pare. "
                    + "OCR chara detection shombhob na.", 14, MUTED, false));
            return;
        }
        for (PdfEngine.FontInfo f : fonts) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(rounded(CARD, 20));
            card.setPadding(dp(16), dp(13), dp(16), dp(13));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 0, dp(10));
            card.setLayoutParams(lp);

            LinearLayout titleRow = new LinearLayout(this);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView fontTitle = label(f.exactName, 17, TEXT, true);
            fontTitle.setCompoundDrawables(icon(R.drawable.ic_fonts, ACCENT, 19), null, null, null);
            fontTitle.setCompoundDrawablePadding(dp(8));
            fontTitle.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            titleRow.addView(fontTitle);
            ImageView chevron = new ImageView(this);
            chevron.setImageDrawable(icon(R.drawable.ic_chev_right, MUTED, 18));
            titleRow.addView(chevron);
            card.addView(titleRow);

            // Confidence badge: exact vs fingerprint, never conflated.
            String badgeText;
            int badgeColor;
            switch (f.confidenceKind) {
                case "exact-name":
                    badgeText = "Exact name"; badgeColor = TEAL; break;
                case "alias":
                    badgeText = "Alias match"; badgeColor = ACCENT; break;
                case "fingerprint":
                    badgeText = "Likely match (fingerprint) " + f.confidencePercent + "%";
                    badgeColor = 0xFFFF9F0A; break;
                default:
                    badgeText = "Name unknown"; badgeColor = MUTED; break;
            }
            TextView badge = chip(badgeText, badgeColor);
            LinearLayout badgeRow = new LinearLayout(this);
            badgeRow.addView(badge);
            if (!f.legacyLabel.isEmpty()) {
                badgeRow.addView(chip(f.legacyLabel, 0xFFFF9F0A));
            }
            card.addView(badgeRow);

            card.addView(label(f.style + "  •  weight " + f.weight
                    + "  •  " + f.category
                    + "  •  " + joinList(f.scripts, ", ")
                    + "  •  " + joinList(f.languages, ", "), 13, MUTED, false));
            card.addView(label((f.embedded ? f.embeddedKind : "Not embedded")
                    + (f.subset ? "  •  Subset" : "  •  Full")
                    + "  •  " + f.encoding
                    + "  •  " + f.glyphCount + " character"
                    + "  •  page " + f.usedOnPages.toString().replaceAll("[\\[\\]]", ""),
                    12.5f, MUTED, false));
            if (!f.coverageSample.isEmpty()) {
                TextView sample = label(f.coverageSample, 15, TEXT, false);
                sample.setPadding(0, dp(6), 0, 0);
                card.addView(sample);
            }

            // Tap card -> detail expansion (raw BaseFont + metrics)
            LinearLayout detail = new LinearLayout(this);
            detail.setOrientation(LinearLayout.VERTICAL);
            detail.setVisibility(View.GONE);
            View sep = new View(this);
            sep.setBackgroundColor(BORDER);
            LinearLayout.LayoutParams sepLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
            sepLp.setMargins(0, dp(10), 0, dp(10));
            sep.setLayoutParams(sepLp);
            detail.addView(sep);
            detail.addView(label("Raw BaseFont: " + f.name, 12.5f, MUTED, false));
            detail.addView(label("Family: " + f.family + "  •  Type: " + f.type
                    + "  •  ToUnicode: " + (f.toUnicode ? "ache" : "nai"), 12.5f, MUTED, false));
            detail.addView(label("Coverage scripts: " + joinList(f.coverageScripts, ", "),
                    12.5f, MUTED, false));
            detail.addView(label(f.metrics, 11.5f, MUTED, false));
            card.addView(detail);
            card.setOnClickListener(v -> {
                boolean show = detail.getVisibility() != View.VISIBLE;
                detail.setVisibility(show ? View.VISIBLE : View.GONE);
                chevron.animate().rotation(show ? 90f : 0f).setDuration(200).start();
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            });
            pressFeedback(card);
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
