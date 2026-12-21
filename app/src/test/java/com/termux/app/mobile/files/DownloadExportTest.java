package com.termux.app.mobile.files;

import android.content.*;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.DocumentsContract;
import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33,application=android.app.Application.class)
public class DownloadExportTest {
    @Rule public org.junit.rules.TemporaryFolder tmp=new org.junit.rules.TemporaryFolder();
    private final ContentResolver resolver=RuntimeEnvironment.getApplication().getContentResolver();
    private File source, saved;
    private int inserted, published, deleted;
    private String hash;

    @Before public void setup() throws Exception {
        source=tmp.newFile("text.txt");
        saved=tmp.newFile("saved.txt");
        Files.write(source.toPath(),"中文\nSaved 123".getBytes("UTF-8"));
        hash=TransferQueue.hex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(source.toPath())));
        ContentProvider provider=new ContentProvider(){
            public boolean onCreate(){return true;}
            public Uri insert(Uri collection,ContentValues values){
                assertEquals("Download/",values.getAsString(MediaStore.MediaColumns.RELATIVE_PATH));
                assertEquals(1,(int)values.getAsInteger(MediaStore.MediaColumns.IS_PENDING));
                return ContentUris.withAppendedId(collection,++inserted);
            }
            public ParcelFileDescriptor openFile(Uri uri,String mode) throws FileNotFoundException {
                return ParcelFileDescriptor.open(saved,ParcelFileDescriptor.MODE_READ_WRITE);
            }
            public int update(Uri uri,ContentValues values,String sel,String[] args){
                assertEquals(0,(int)values.getAsInteger(MediaStore.MediaColumns.IS_PENDING));
                published++;return 1;
            }
            public int delete(Uri uri,String sel,String[] args){deleted++;return 1;}
            public String getType(Uri uri){return null;}
            public Cursor query(Uri uri,String[] projection,String sel,String[] args,String sort){
                MatrixCursor rows=new MatrixCursor(projection);
                rows.addRow(new Object[]{"text (1).txt","Download/"});
                return rows;
            }
        };
        android.content.pm.ProviderInfo info=new android.content.pm.ProviderInfo();
        info.authority="media";
        provider.attachInfo(RuntimeEnvironment.getApplication(),info);
        ShadowContentResolver.registerProviderInternal("media",provider);
    }

    @Test public void onlyPublishesVerifiedCopy() throws Exception {
        Uri uri=DownloadExport.save(resolver,source,hash);
        assertArrayEquals(Files.readAllBytes(source.toPath()),Files.readAllBytes(saved.toPath()));
        assertEquals("text (1).txt",DownloadExport.savedName(resolver,uri));
        assertEquals(1,published);
        assertEquals(0,deleted);
    }
    @Test public void failedCopyCleansPendingEntry() throws Exception {
        try { DownloadExport.save(resolver,source,"wrong"); fail(); }
        catch(IOException expected) { }
        assertEquals(0,published);
        assertEquals(1,deleted);
    }
    @Test public void directoryIntentOnlyTargetsDownloads(){
        Intent intent=DownloadExport.directory();
        assertEquals(Intent.ACTION_VIEW,intent.getAction());
        assertEquals("primary:Download",DocumentsContract.getDocumentId(intent.getData()));
        assertEquals(DocumentsContract.Document.MIME_TYPE_DIR,intent.getType());
        assertEquals(0,intent.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
    }
}
