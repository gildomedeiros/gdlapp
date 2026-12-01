package au.com.gildo.s26videotest;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import java.io.IOException;
import java.io.OutputStream;
import java.util.UUID;

final class DownloadLog {
    static final String DIRECTORY = Environment.DIRECTORY_DOWNLOADS + "/S26 Video Test/logs";
    private final ContentResolver resolver;
    private final String filename = "S26-Video-" + UUID.randomUUID().toString().substring(0, 8) + ".jsonl";
    private Uri published;

    DownloadLog(Context context) {
        resolver = context.getContentResolver();
    }

    void append(byte[] line) throws IOException {
        if (published != null) {
            write(published, "wa", line);
            return;
        }
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, DIRECTORY + "/");
        values.put(MediaStore.MediaColumns.MIME_TYPE, "application/x-ndjson");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri pending = resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
        if (pending == null) throw new IOException("Could not create Downloads log");
        try {
            write(pending, "wt", line);
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(pending, ready, null, null) != 1)
                throw new IOException("Could not publish Downloads log");
            published = pending;
        } catch (IOException | RuntimeException failure) {
            try {
                resolver.delete(pending, null, null);
            } catch (RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private void write(Uri uri, String mode, byte[] line) throws IOException {
        try (OutputStream output = resolver.openOutputStream(uri, mode)) {
            if (output == null) throw new IOException("Could not open Downloads log");
            output.write(line);
        }
    }
}
