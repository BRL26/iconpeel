package dev.brl.iconpeel;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Exported, read-only source of the injected icon masks.
 *   call("index")   -> Bundle{version:int, entries:String[] "pkg=crc32"}
 *   call("version") -> Bundle{version:int}
 *   openInputStream(content://dev.brl.iconpeel.masks/<pkg>) -> 144x144 PNG mask
 */
public class MasksProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context c = getContext();
        if (c == null) return null;
        if ("index".equals(method)) return MaskStore.indexBundle(c);
        if ("version".equals(method)) {
            Bundle b = new Bundle();
            b.putInt("version", MaskStore.version(c));
            return b;
        }
        return null;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Context c = getContext();
        if (c == null) throw new FileNotFoundException("no context");
        String pkg = uri.getLastPathSegment();
        if (pkg == null || pkg.isEmpty() || pkg.length() > 200) {
            throw new FileNotFoundException(uri.toString());
        }
        for (int i = 0; i < pkg.length(); i++) {
            char ch = pkg.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '.' || ch == '_';
            if (!ok) throw new FileNotFoundException(uri.toString());
        }
        File f = new File(MaskStore.masksDir(c), pkg + ".png");
        if (!f.isFile()) throw new FileNotFoundException(uri.toString());
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return "image/png";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
