package au.com.gildo.fm;

import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import java.io.File;
import java.io.IOException;
import java.util.UUID;

/** Publish a clip only after MediaRecorder has finished writing its MP4 index. */
final class VideoFile {
    private final Context context;
    private final Uri uri;
    private final File legacy;
    final ParcelFileDescriptor descriptor;
    final String name;

    VideoFile(Context context, VideoInput input, long session) throws IOException {
        this.context=context;
        name="FM-"+(input==VideoInput.HDMI?"HDMI":"Phone")+"-"+session+"-"+UUID.randomUUID().toString().substring(0,8)+".mp4";
        if(Build.VERSION.SDK_INT>=29) {
            legacy=null;
            ContentValues row=new ContentValues();
            row.put(MediaStore.Video.Media.DISPLAY_NAME,name);
            row.put(MediaStore.Video.Media.MIME_TYPE,"video/mp4");
            row.put(MediaStore.Video.Media.RELATIVE_PATH,"Movies/FM");
            row.put(MediaStore.Video.Media.IS_PENDING,1);
            uri=context.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,row);
            if(uri==null) throw new IOException("Could not create Movies/FM/"+name);
            try {
                descriptor=context.getContentResolver().openFileDescriptor(uri,"rw");
                if(descriptor==null) throw new IOException("Could not open "+name);
            } catch(IOException | RuntimeException e) {
                context.getContentResolver().delete(uri,null,null);
                throw e;
            }
        } else {
            uri=null;
            File dir=new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),"FM");
            if(!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Could not create Movies/FM");
            legacy=new File(dir,name);
            descriptor=ParcelFileDescriptor.open(legacy,ParcelFileDescriptor.MODE_CREATE|ParcelFileDescriptor.MODE_READ_WRITE);
        }
    }

    boolean hasVideoSample() {
        MediaExtractor extractor=new MediaExtractor();
        try {
            extractor.setDataSource(descriptor.getFileDescriptor());
            for(int track=0;track<extractor.getTrackCount();track++) {
                String mime=extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME);
                if(mime!=null && mime.startsWith("video/")) {
                    extractor.selectTrack(track);
                    return extractor.getSampleTime()>=0;
                }
            }
            return false;
        } catch(IOException | RuntimeException invalid) { return false; }
        finally { extractor.release(); }
    }

    void finish(boolean saved) throws IOException {
        try { descriptor.close(); }
        finally {
            if(uri!=null) {
                if(saved) {
                    ContentValues values=new ContentValues();
                    values.put(MediaStore.Video.Media.IS_PENDING,0);
                    if(context.getContentResolver().update(uri,values,null,null)!=1) throw new IOException("Could not publish "+name);
                } else context.getContentResolver().delete(uri,null,null);
            } else if(saved) MediaScannerConnection.scanFile(context,new String[]{legacy.toString()},new String[]{"video/mp4"},null);
            else if(legacy.exists() && !legacy.delete()) throw new IOException("Could not remove empty "+name);
        }
    }
}
