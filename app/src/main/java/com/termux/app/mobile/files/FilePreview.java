package com.termux.app.mobile.files;

import com.termux.app.mobile.ui.RelaySheet;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.view.*;
import android.widget.*;
import androidx.core.content.FileProvider;
import com.termux.R;
import com.termux.app.mobile.ui.RelayUi;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.*;

final class FilePreview {
    private static final ExecutorService IO=Executors.newFixedThreadPool(2);
    private static final int TEXT=256*1024, MEDIA=32*1024*1024;
    interface Source { SftpClient open() throws IOException; }
    static boolean image(String name){return name.toLowerCase(Locale.ROOT).matches(".*[.](png|jpe?g|webp|gif|bmp|heic)");}
    static boolean pdf(String name){return name.toLowerCase(Locale.ROOT).endsWith(".pdf");}
    static void share(Activity host,File file){
        Uri uri=FileProvider.getUriForFile(host,host.getPackageName()+".received",file);
        String mime=host.getContentResolver().getType(uri);
        Intent send=new Intent(Intent.ACTION_SEND).setType(mime==null?"application/octet-stream":mime)
            .putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri(file.getName(),uri));
        try{host.startActivity(Intent.createChooser(send,"分享文件"));}
        catch(ActivityNotFoundException e){Toast.makeText(host,"未找到可接收文件的应用",Toast.LENGTH_SHORT).show();}
    }

    private final Activity host;
    private final String name;
    private final TextView status;
    private final ImageView picture;
    private final LinearLayout navigation;
    private final AlertDialog dialog;
    private final Button back,next;
    private volatile boolean closed;
    private volatile SftpClient reading;
    private File cache;
    private int page;

    FilePreview(Activity host,String name){
        this.host=host;this.name=name;
        LinearLayout body=RelayUi.column(host);
        status=RelayUi.text(host,"正在读取…",14,R.color.mr_secondary,false);
        body.addView(status);
        picture=new ImageView(host);picture.setAdjustViewBounds(true);body.addView(picture,-1,-2);
        back=RelayUi.button(host,"上一页",false);next=RelayUi.button(host,"下一页",false);
        navigation=RelayUi.actionRow(host,back,next);
        navigation.setVisibility(View.GONE);
        if(pdf(name)){
            back.setEnabled(false);next.setEnabled(false);
            back.setOnClickListener(v->showPage(page-1));next.setOnClickListener(v->showPage(page+1));
            body.addView(navigation);
        }
        dialog=new RelaySheet(host).setTitle(name).setView(RelayUi.formScroll(host,body))
            .setNegativeButton("关闭",null).create();
        dialog.setOnDismissListener(d->{
            closed=true;SftpClient client=reading;if(client!=null)client.close();
            if(cache!=null)cache.delete();
        });
        RelayUi.sheet(dialog);
    }
    void open(String remote,Source source){
        IO.execute(()->{
            try(SftpClient s=source.open()){
                reading=s;
                if(closed)return;
                s.check(remote);SftpClient.Entry entry=s.stat(remote);
                int max=pdf(name)||image(name)?MEDIA:TEXT;
                if(!entry.file()||entry.size<0)throw new IOException();
                if(entry.size>max&&max==MEDIA){
                    fail("文件超过 32 MiB，无法直接预览。请先下载，再用其他应用打开。");
                    return;
                }
                byte[] handle=s.open(remote,false);
                File tmp=File.createTempFile("preview-", ".tmp",host.getCacheDir());
                cache=tmp;
                try(OutputStream out=new FileOutputStream(tmp)){
                    for(long at=0;at<Math.min(entry.size,max);){
                        if(closed)throw new InterruptedIOException();
                        byte[] data=s.read(handle,at,(int)Math.min(32768,Math.min(entry.size,max)-at));
                        out.write(data);at+=data.length;
                    }
                }
                s.closeHandle(handle);
                if(!closed)display(tmp,entry.size>max);
            }catch(Exception e){fail();}
            finally{reading=null;if(closed&&cache!=null)cache.delete();}
        });
    }
    private void display(File file,boolean limited)throws Exception{
        if(pdf(name)){showPage(0);return;}
        if(image(name)){
            BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
            BitmapFactory.decodeFile(file.getPath(),o);
            if(o.outWidth<=0||o.outHeight<=0)throw new IOException();
            o.inJustDecodeBounds=false;o.inSampleSize=1;
            while(Math.max(o.outWidth,o.outHeight)/o.inSampleSize>2048)o.inSampleSize*=2;
            Bitmap b=BitmapFactory.decodeFile(file.getPath(),o);
            if(b==null)throw new IOException();
            showImage(b,0,1);return;
        }
        byte[] data=new byte[(int)Math.min(TEXT,file.length())];
        try(DataInputStream in=new DataInputStream(new FileInputStream(file))){in.readFully(data);}
        for(byte b:data)if(b==0)throw new IOException();
        String text=new String(data,StandardCharsets.UTF_8);
        host.runOnUiThread(()->{
            if(closed)return;
            status.setTypeface(Typeface.MONOSPACE);status.setTextIsSelectable(true);
            status.setText((limited?"仅显示前 256 KiB\n\n":"")+(text.isEmpty()?"空文件":text));
        });
    }
    private void showPage(int index){
        host.runOnUiThread(()->{back.setEnabled(false);next.setEnabled(false);});
        IO.execute(()->{
            if(closed)return;
            try(PdfRenderer renderer=new PdfRenderer(ParcelFileDescriptor.open(cache,ParcelFileDescriptor.MODE_READ_ONLY));
                    PdfRenderer.Page item=renderer.openPage(index)){
                float ratio=1800f/Math.max(item.getWidth(),item.getHeight());
                Bitmap b=Bitmap.createBitmap(Math.max(1,(int)(ratio*item.getWidth())),Math.max(1,(int)(ratio*item.getHeight())),Bitmap.Config.ARGB_8888);
                b.eraseColor(Color.WHITE);item.render(b,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                showImage(b,index,renderer.getPageCount());
            }catch(Exception e){fail();}
        });
    }
    private void showImage(Bitmap image,int index,int total){
        host.runOnUiThread(()->{
            if(closed)return;
            page=index;picture.setImageBitmap(image);
            navigation.setVisibility(total>1?View.VISIBLE:View.GONE);
            status.setText(pdf(name)?(index+1)+" / "+total:"");
            back.setEnabled(index>0);next.setEnabled(index+1<total);
        });
    }
    private void fail(){
        fail("无法预览，请检查文件格式、访问权限或连接。");
    }
    private void fail(String message){
        host.runOnUiThread(()->{
            if(closed)return;
            picture.setImageDrawable(null);
            navigation.setVisibility(View.GONE);
            status.setText(message);
        });
    }
}
