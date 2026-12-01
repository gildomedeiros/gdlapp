package au.com.gildo.fm;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import static android.provider.DocumentsContract.Document.*;
import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Read-only access to the single tree selected for this replay. */
final class ReplayFolder {
    private record Dir(String id,String path) {}
    static List<SessionArchive.Entry> files(ContentResolver resolver,Uri tree,BooleanSupplier active,GoTo.Trace log) throws IOException {
        ArrayDeque<Dir> pending=new ArrayDeque<>();
        pending.add(new Dir(DocumentsContract.getTreeDocumentId(tree),""));
        Set<String> seen=new HashSet<>();
        List<SessionArchive.Entry> files=new ArrayList<>();
        while(!pending.isEmpty()) {
            if(!active.getAsBoolean()) throw new InterruptedIOException("Replay stopped");
            Dir dir=pending.remove();
            if(!seen.add(dir.id)) continue;
            Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,dir.id);
            try(Cursor c=resolver.query(children,new String[]{COLUMN_DOCUMENT_ID,COLUMN_DISPLAY_NAME,COLUMN_MIME_TYPE},null,null,null)) {
                if(c==null) throw new IOException("Could not list "+dir.path);
                while(c.moveToNext()) {
                    String id=c.getString(0),name=c.getString(1),path=dir.path.isEmpty()?name:dir.path+"/"+name;
                    if(MIME_TYPE_DIR.equals(c.getString(2))) pending.add(new Dir(id,path));
                    else {
                        Uri document=DocumentsContract.buildDocumentUriUsingTree(tree,id);
                        files.add(new SessionArchive.Entry(path,()->resolver.openInputStream(document)));
                    }
                }
            } catch(IOException|RuntimeException e) {
                if(dir.path.isEmpty()) throw new IOException("Could not read the selected folder",e);
                log.event("replay_folder_skipped","folder",dir.path,"reason",e.toString());
            }
        }
        files.sort(Comparator.comparing(SessionArchive.Entry::path));
        return files;
    }
}
