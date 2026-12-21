package com.nayem.pdfeditor;

/**
 * Java side of the native stack:
 *  - Rust core (rust/fontpdf-core): all PDF extraction/editing, JSON in/out.
 *  - C++ (app/src/main/cpp): JNI bridge + bitmap color analysis.
 * Java itself is only the Android shell (UI, SAF, PdfRenderer).
 */
public final class NativeBridge {

    static {
        System.loadLibrary("fontpdf");
    }

    private NativeBridge() { }

    /** Rust: extract pages/blocks/fonts as JSON. */
    public static native String nativeExtract(String pdfPath);

    /** Rust: apply edits JSON, write output PDF, return JSON with tiers used. */
    public static native String nativeApply(String inPath, String outPath, String editsJson);

    /** Rust: generate the sample PDF at outPath, return JSON {ok,error}. */
    public static native String nativeMakeSample(String outPath);

    /** Rust core version string, shown in Help. */
    public static native String nativeVersion();

    /**
     * C++ color analysis over ARGB pixels.
     * Returns {bgArgb, textArgb, bgUniform ? 1 : 0, bgSpread}.
     */
    public static native int[] nativeSampleColors(int[] pixels, int width, int height,
                                                  int x0, int y0, int x1, int y1);
}
