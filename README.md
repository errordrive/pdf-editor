# FontPDF Editor (Android)

Edit existing PDF text **while keeping the existing font**. Pure Java,
programmatic UI, one external dependency: PdfBox-Android
(`com.tom-roush:pdfbox-android:2.0.27.0`). Package `com.nayem.pdfeditor`,
minSdk 26, target/compileSdk 34.

## How it works

1. Open a PDF (SAF) or tap **Sample PDF** to generate a demo file in-app.
2. Pages render with `PdfRenderer` (fit-width, pinch zoom, pan, double-tap reset).
3. Existing text is extracted with a `PDFTextStripper` subclass capturing each
   run's text, font object/name, size, position and width. Runs on the same
   line merge into tappable blocks, highlighted in Edit mode.
4. Tap a block → bottom panel (preview stays visible) shows the detected font
   name, class (serif/sans/mono/Bangla), bold/italic, size, and a live badge
   for which font tier the edit will use. Change text/size/color, toggle
   *Fit original width*, Apply / Delete / Cancel.
5. **Save As** writes a brand-new PDF via SAF (original never overwritten);
   **Share** sends the edited PDF through a hand-rolled content provider.
6. Sections are separate views: **Editor / Edits / Fonts / Help**.
   The Fonts section is a font inspector (name, type, embedded, subset, pages).

## Font-preservation tiers

Every edit is badged in the UI with the tier actually used:

1. **Exact font** — the original embedded `PDFont` object from the same
   document is reused to draw the new text at the original position, size and
   detected color. Glyph coverage is tested first (`font.encode` +
   `getStringWidth` in try/catch).
2. **Matched font** — most real-world PDFs embed *subset* fonts containing
   only the glyphs already used, so new characters often have no glyph.
   The app then loads the closest system font file from `/system/fonts`
   (Roboto / Noto Serif / Droid Sans Mono / Noto Sans Bengali, bold/italic
   variants) via `PDType0Font.load`, chosen by classifying the original
   font name and detecting Bangla script in the text.
3. **Standard match** — final fallback: PDF standard-14
   Times/Helvetica/Courier with bold/italic variants (Latin only).

On save, the document is reloaded fresh, blocks are re-extracted to obtain
live font objects, the original block is covered with a rectangle filled
with the background color sampled (median of border pixels) from the
rendered page, and the new text is drawn on the original baseline with
optional horizontal scaling to fit the original width. Text color is
auto-detected from the ink pixels inside the block (presets can override).

## Honest limits (v1)

- **Scanned/image PDFs** have no extractable text: no edit blocks appear
  (clear banner shown), but Add-text overlay still works. No OCR in v1.
- **Password-protected PDFs** cannot be opened; remove the password first.
- **Complex backgrounds** (photo/gradient behind text): the cover rectangle
  may be visible. The edit panel warns when the sampled background is
  non-uniform.
- **Subset fonts**: exact reuse only works when every new character already
  exists in the subset; otherwise the Matched tier is used and badged.
- **Bangla shaping**: PDFBox does no complex-script shaping, so conjuncts
  (juktakkhor) may render imperfectly. Save and re-open to verify.
- Rotated pages and multi-column layouts: extraction uses display
  coordinates; very complex layouts may merge/split blocks imperfectly.

## Build

GitHub Actions only (manual `workflow_dispatch`): SDK 34 via sdkmanager,
Gradle 8.9, JDK 17, `assembleDebug`, APK published as a Release asset
(`FontPDF-Editor-v1.0.0.apk`) because artifact storage quota is full.
