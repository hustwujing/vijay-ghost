package com.termux.app.mobile.files;

import com.termux.app.mobile.ui.RelaySheet;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.widget.*;
import com.termux.app.mobile.ui.RelayUi;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import static android.provider.DocumentsContract.*;

/** One folder walk holds one transfer lease. Each file uses the normal verified transfer path. */
final class FolderTransfer {
    private static final ExecutorService FOLDERS=Executors.newSingleThreadExecutor();
    private final ContentResolver resolver;
    private final TransferQueue queue;
    private final Activity host;
    private final Uri root;
    private final int policy;
    private final Set<String> visited=new HashSet<>();
    private volatile boolean cancelled;
    private volatile TransferQueue.Job current;
    private int copied,skipped,entries;
    private long last;
    private AlertDialog dialog;
    private TransferService.Lease lease;

    FolderTransfer(Activity host,TransferQueue queue,Uri tree,int policy){
        this.host=host;this.queue=queue;this.policy=policy;
        resolver=host.getContentResolver();root=tree;
    }
    void start(boolean upload,String path,FilePreview.Source source,Runnable refresh){
        try{lease=TransferService.begin(host,"文件夹传输");}
        catch(RuntimeException e){Toast.makeText(host,"无法启动传输",Toast.LENGTH_SHORT).show();return;}
        dialog=new RelaySheet(host).progress().setTitle(upload?"上传文件夹":"下载文件夹").setMessage("正在检查目录…")
            .setNegativeButton("停止",(d,w)->{cancelled=true;if(current!=null)current.stopped=true;}).setCancelable(false).create();
        RelayUi.sheet(dialog);
        FOLDERS.execute(()->{
            boolean ok=false;
            try(SftpClient s=source.open()){
                Uri chosen=buildDocumentUriUsingTree(root,getTreeDocumentId(root));
                if(upload){
                    String name;
                    try(Cursor cursor=resolver.query(chosen,new String[]{Document.COLUMN_DISPLAY_NAME},null,null,null)){
                        if(cursor==null||!cursor.moveToFirst())throw new IOException();
                        name=cursor.getString(0);
                    }
                    SftpClient.leaf(name);
                    push(s,chosen,path+name,0);
                }else{
                    String folder=path.substring(0,path.length()-1);
                    pull(s,folder,directory(chosen,FileTree.leaf(folder)),0);
                }
                ok=true;
            }catch(Exception ignored){ /* Avoid displaying provider paths or SSH output. */ }
            finally{
                boolean done=ok;
                host.runOnUiThread(()->{
                    lease.close();
                    if(host.isDestroyed()||host.isFinishing())return;
                    dialog.dismiss();
                    String result=cancelled?"已停止":done?"传输完成":"传输未完成，请检查权限、空间和同名文件";
                    Toast.makeText(host,result+" · 成功 "+copied+" 项 · 跳过 "+skipped+" 项",Toast.LENGTH_LONG).show();
                    refresh.run();
                });
            }
        });
    }
    private void check(int depth)throws IOException{
        if(cancelled)throw new InterruptedIOException();
        if(depth>64||++entries>20000)throw new IOException("Folder limit");
    }
    private void report(String name,long bytes,long total){
        long now=android.os.SystemClock.elapsedRealtime();
        if(bytes!=total&&now-last<300)return;
        last=now;
        int percent=TransferMeter.percent(bytes,total);
        String title="已完成 "+copied+" 项 · "+Math.max(0,percent)+"%";
        host.runOnUiThread(()->{
            lease.progress(percent,title,false);
            if(!host.isDestroyed()&&dialog.isShowing())dialog.setMessage(title+"\n"+name);
        });
    }
    private static final class Child {
        String name;Uri uri;boolean directory;
    }
    private Map<String,Child> children(Uri folder)throws IOException{
        Map<String,Child> items=new LinkedHashMap<>();
        Uri uri=buildChildDocumentsUriUsingTree(root,getDocumentId(folder));
        try(Cursor c=resolver.query(uri,new String[]{Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE},null,null,null)){
            if(c==null)throw new IOException();
            while(c.moveToNext()){
                Child entry=new Child();entry.name=c.getString(1);SftpClient.leaf(entry.name);
                entry.uri=buildDocumentUriUsingTree(root,c.getString(0));
                entry.directory=Document.MIME_TYPE_DIR.equals(c.getString(2));
                if(items.size()>=20000||items.put(entry.name,entry)!=null)throw new IOException();
            }
        }
        return items;
    }
    private Uri create(Uri parent,String mime,String name)throws IOException{
        SftpClient.leaf(name);
        Uri created=createDocument(resolver,parent,mime,name);
        if(created==null)throw new IOException();
        return created;
    }
    private Uri directory(Uri parent,String name)throws IOException{
        Child found=children(parent).get(name);
        if(found==null)return create(parent,Document.MIME_TYPE_DIR,name);
        if(!found.directory)throw new IOException();
        return found.uri;
    }
    private void push(SftpClient s,Uri folder,String dest,int depth)throws Exception{
        check(depth);
        if(!visited.add(getDocumentId(folder)))throw new IOException();
        s.ensureDirectory(dest);
        for(Child child:children(folder).values()){
            check(depth);
            String path=dest+"/"+child.name;
            if(child.directory){push(s,child.uri,path,depth+1);continue;}
            if(policy==1&&s.exists(path)){skipped++;continue;}
            TransferQueue.Job j=queue.createJob(dest+"/",null,child.uri,true);
            current=j;
            try{
                if(cancelled)throw new InterruptedIOException();
                j.data.put("collision",policy);
                queue.run(j,s,(n,total)->report(child.name,n,total));
                if(j.data.optBoolean("skipped"))skipped++;else copied++;
                queue.discard(j);
            }catch(Exception failed){
                j.stopped=false;
                try{queue.cleanup(j,s);}catch(Exception unavailable){j.transientCopy=false;queue.save(j);}
                throw failed;
            }finally{current=null;}
        }
    }
    private void pull(SftpClient s,String path,Uri folder,int depth)throws Exception{
        check(depth);
        Map<String,Child> existing=children(folder);
        for(SftpClient.Entry e:s.list(path)){
            check(depth);
            String name=e.name,remote=path+"/"+name;
            if(e.dir()){pull(s,remote,directory(folder,name),depth+1);continue;}
            if(!e.file())continue;
            Child old=existing.get(name);
            if(old!=null&&policy==1){skipped++;continue;}
            if(old!=null&&old.directory&&policy==2)throw new IOException();
            String target=name;
            for(int i=1;policy==0&&existing.containsKey(target);i++)target=TransferQueue.alternate(name,i);
            TransferQueue.Job j=queue.createJob(path+"/",name,null,true);
            current=j;
            try{
                if(cancelled)throw new InterruptedIOException();
                queue.run(j,s,(n,total)->report(name,n,total));
                publish(folder,queue.result(j),target,policy==2?old:null);
                existing.put(target,new Child());copied++;
            }finally{current=null;queue.discard(j);}
        }
    }
    private void publish(Uri folder,File file,String target,Child old)throws Exception{
        String tag=UUID.randomUUID().toString();
        Uri staged=create(folder,"application/octet-stream",old==null?target:"vg-"+tag+".tmp");
        boolean published=false;
        try{
            try(InputStream in=new FileInputStream(file);OutputStream out=resolver.openOutputStream(staged,"w")){
                if(out==null)throw new IOException();
                byte[] buffer=new byte[32768];int n;
                while((n=in.read(buffer))!=-1){
                    if(cancelled)throw new InterruptedIOException();
                    out.write(buffer,0,n);
                }
            }
            if(old!=null){
                Uri backup=renameDocument(resolver,old.uri,"vg-"+tag+".bak");
                if(backup==null)throw new IOException();
                try{
                    if(renameDocument(resolver,staged,target)==null)throw new IOException();
                    published=true;
                }finally{if(!published)renameDocument(resolver,backup,target);}
                deleteDocument(resolver,backup);
            }
            published=true;
        }finally{if(!published)deleteDocument(resolver,staged);}
    }
}
