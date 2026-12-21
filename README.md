# FontPDF Editor

Android PDF editor that edits existing text **while keeping the existing
font**. Tap a line, change the text, save a new PDF — original file untouched.

## Architecture (v2.1.0 — Rust + C++, detection + iOS UI)

```
┌─────────────────────────────────────────────────────────────┐
│ Java shell (app/src/main/java)                              │
│ UI tabs Editor/Edits/Fonts/Help · SAF open/save ·           │
│ PdfRenderer preview · tap-to-edit panel · badges            │
├─────────────────────────────────────────────────────────────┤
│ C++ (app/src/main/cpp, NDK/CMake, C++17)                    │
│ jni_bridge.cpp  — JNI <-> Rust C ABI, safe UTF-8 conversion │
│ color_sample.cpp — original ink/background color detection        │
│                    analysis over the rendered page bitmap   │
├─────────────────────────────────────────────────────────────┤
│ Rust core (rust/fontpdf-core, lopdf + ttf-parser)           │
│ Content-stream interpretation · text/font extraction ·      │
│ ToUnicode/WinAnsi/Differences decoding · edit application · │
│ system-TTF embedding · sample PDF generation                │
└─────────────────────────────────────────────────────────────┘
```

Java has zero external dependencies. All PDF intelligence is Rust; the
C++ layer owns the JNI boundary and all bitmap color work.

## Font-preservation tiers

Every edit shows a badge for the tier actually used (decided by Rust):

1. **Exact font** — the original font resource already in the PDF is reused
   to draw the new text at the original baseline/size/color. New text is
   encoded through the font's reverse ToUnicode map (or WinAnsi for simple
   fonts). This is true same-font editing.
2. **Matched font** — the original font is a subset missing glyphs for the
   new characters. A matching system font (`/system/fonts`: Roboto,
   Noto Serif, Droid Sans Mono, Noto Sans Bengali, bold/italic variants,
   chosen by classifying the original font) is embedded as
   Type0/CIDFontType2 Identity-H with generated ToUnicode.
3. **Standard match** — PDF standard-14 Times/Helvetica/Courier fallback.

**In-place editing, no background box:** extraction records the exact
content-stream operator (Tj/TJ/'/") each text block came from. Applying an
edit rewrites that operator's string in the original stream — the old
glyphs simply never render. No cover/background rect is ever painted, so
the background (color, photo, gradient) stays 100% untouched, exactly
as-is. Size/color/fit-width (Tz) changes insert state ops before the
operator and restore the original state after it. Text inside Form
XObjects is edited inside the form stream. If a block has no recorded
operator location, the edit is refused rather than painted over.
Delete empties the operators. Add-text appends a fresh content stream
(nothing to cover). CI tests prove no-cover: after an edit over a colored
background rect, the rect operators are byte-identical, old text is gone,
and no new rect-fill operators exist.

## All-language exact font detection (v2.1, Rust `detect.rs`)

- **Script classifier** (Unicode ranges): Bengali, Devanagari, Latin,
  Arabic, Tamil, Telugu, Kannada, Malayalam, Gujarati, Gurmukhi, Odia,
  Sinhala, Thai, Lao, Khmer, Myanmar, Hebrew, Greek, Cyrillic, Armenian,
  Georgian, Ethiopic, Hangul, Hiragana, Katakana, Han, Tibetan,
  Mongolian, Syriac, Thaana — mixed blocks report primary + secondary
  script with percentages.
- **Language guesser** with stopword/character heuristics and honest
  high/medium/low confidence: Bengali vs Assamese, Hindi vs Marathi vs
  Nepali vs Sanskrit, Arabic vs Urdu vs Persian, 12 Latin languages,
  Russian vs Ukrainian vs Bulgarian, Chinese vs Japanese vs Korean, and
  one language per remaining script. Short text never claims high
  confidence.
- **Exact font identification**: BaseFont parsing (subset tag stripped,
  family/style/weight split, BoldMT/PS suffix cleanup), a known-font
  database (Kalpurush, SutonnyMJ, Hind Siliguri, Mangal, Kruti Dev,
  Amiri, Jameel Noori Nastaleeq, Arial, Times New Roman, Roboto, …) plus
  `NotoSans<Script>` / `NotoSerif<Script>` / `Tiro<Script>` pattern
  rules for every script. FontDescriptor metrics (Flags, BBox,
  ItalicAngle, Ascent/Descent/CapHeight/XHeight/StemV), encoding,
  embedded kind (TrueType/OpenType-CFF/Type1/none), subset vs full,
  glyph coverage count + coverage scripts are reported per font.
- **Fingerprint fallback**: when the font name is generic/obfuscated
  (F1, Custom, hex), a metric profile (avg/probe widths, cap/x-height,
  StemV, serif flag) is matched against ~16 reference fonts and shown
  as **"Likely match (fingerprint) NN%"** — never presented as exact.
  Exact-name, alias, fingerprint and unknown are distinct badges.
- **Legacy encodings**: SutonnyMJ/Bijoy text is flagged
  "Bangla (Bijoy legacy encoding)" (likewise Kruti Dev Hindi legacy),
  so garbled-looking text is explained instead of mis-detected.
- **Per-script matched fonts**: Rust scans `/system/fonts` and picks the
  right family per script (Hindi → Noto Sans Devanagari, Arabic → Noto
  Naskh, Tamil → Noto Sans Tamil, …) with weight/style preference.
  Non-Latin text with no usable system font is refused with a clear
  message instead of being garbled.
- Edit panel shows a language chip (e.g. "বাংলা · Bengali"), exact font
  name + confidence kind, glyph coverage count, and a live warning
  while typing if a character is missing from the subset.

## WYSIWYG preview (overlap fix)

After Apply/Delete/Undo/Add, the app runs the Rust apply on the
original with the current edits and renders pages from that preview
PDF — the preview is exactly what Save will produce. Edited text is
never drawn over the original glyphs (the v2.0 overlap bug), and while
typing only the selection outline/chip shows. Preview regeneration is
debounced on a background thread; zoom/pan stay put and bitmaps
crossfade (~120ms). On failure the original bitmap + outlines remain
with a warning — never a garbled overlay.

## UI (iOS style)

Original iOS/Liquid-Glass-inspired design (no Apple assets): translucent
frosted floating tab bar and tool pill (simulated glass, no real-time
blur), slim top bar so the page gets maximum space, segmented
Edit/Add control, iOS sheet with grabber, inset grouped cards with
hairlines and chevrons (Fonts detection report, Edits, Help), large
titles, system-blue accent, pill buttons, circular color swatches with
ring, iOS switch/stepper, light + dark following system appearance.
Motion: spring sheet/tab/selection animations, press scale 0.96,
rubber-band pan, page swipe with velocity at fit zoom, fling inertia,
animated double-tap zoom, light haptics. Smoothness: bitmap cache
(current ±1, background render), gesture transforms only during
pinch/pan, no allocations in onDraw, native work off the UI thread.

## Features

- Open PDF (SAF or VIEW intent), fit-width preview, pinch zoom/pan,
  double-tap zoom, page navigation + swipe
- Edit mode highlights text blocks; tap a line to edit with detected
  language, exact font, coverage, live tier badge, size stepper,
  auto/preset color, fit-width switch, delete text
- Add text anywhere (matched font chosen by the text's script);
  Edits tab (old → new, tier, remove single, undo); Fonts tab =
  detection report (document languages summary, per-font cards, tap
  for raw BaseFont + metrics); Help tab
- Save As new PDF, Share edited PDF
- In-app sample PDF with multilingual detection lines (Bangla, Hindi,
  Arabic, Tamil when device fonts exist) + embedded-font Exact →
  Matched fallback line

## Honest limits

- Scanned/image PDFs have no extractable text: no edit blocks (banner
  shown), Add-text overlay still works. No OCR.
- Password-protected PDFs cannot be opened.
- Longer replacement text does not reflow other text (same as real PDF
  editors); Fit-width scales it into the original width via Tz.
- A Form XObject shared by several pages: editing its text changes every
  instance of that form.
- Bangla/Indic/Arabic conjunct shaping is not perfect (no complex text
  layout); check the saved file.
- Language detection on very short text is a guess (confidence shown);
  fingerprint font matches are likely matches, not exact names.
- Scanned PDFs get no detection at all without OCR.
- Matched-tier edits embed the full system font file, so the output PDF
  grows. Rotated pages and text inside some Form XObjects are best-effort.

## Build

GitHub Actions only (manual `workflow_dispatch`): host `cargo test` for the
Rust core, cargo release builds for `aarch64-linux-android` +
`armv7-linux-androideabi` with NDK clang linkers, then Gradle/CMake links
the Rust static lib into `libfontpdf.so` (arm64-v8a + armeabi-v7a) and
publishes the APK as a GitHub Release asset.

- Package: `com.nayem.pdfeditor`, minSdk 26, targetSdk 34
- v1.0.0 was Java + PdfBox-Android; v2.0.0 removes PdfBox entirely;
  v2.1.0 adds all-language exact font detection, WYSIWYG preview and
  the iOS-style UI.
