package com.nayem.pdfeditor;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Minimal provider that serves exactly one file — the edited PDF in
 * cacheDir/share/ — for the Share action. No AndroidX needed.
 */
public final class ShareProvider extends ContentProvider {

    public static final String AUTHORITY = "com.nayem.pdfeditor.share";
    public static final String FILE_NAME = "FontPDF-edited.pdf";

    public static File shareFile(android.content.Context ctx) {
        File dir = new File(ctx.getCacheDir(), "share");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, FILE_NAME);
    }

    public static Uri shareUri() {
        return Uri.parse("content://" + AUTHORITY + "/" + FILE_NAME);
    }

    private File file() {
        return shareFile(getContext());
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        MatrixCursor cursor = new MatrixCursor(
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        File f = file();
        cursor.addRow(new Object[]{FILE_NAME, f.exists() ? f.length() : 0L});
        return cursor;
    }

    @Override public String getType(Uri uri) { return "application/pdf"; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        File f = file();
        if (!f.exists()) throw new FileNotFoundException(FILE_NAME);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
}
