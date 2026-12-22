package com.termux.app.mobile.files;

import com.termux.app.mobile.ui.RelaySheet;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;

import androidx.core.content.FileProvider;
import com.termux.R;
import com.termux.app.mobile.ui.RelayUi;

import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.files.TransferQueue.Job;
import com.termux.app.mobile.shortcut.*;

import java.io.*;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;

public final class RemoteFilesActivity extends Activity {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static final ExecutorService DOWNLOAD_REMOVAL = Executors.newSingleThreadExecutor();
    private static final ExecutorService UPLOAD_CLEANUP = Executors.newSingleThreadExecutor();
    // Local copy operations can outlive the screen that requested them. The
    // replacement screen follows the same Job until its operation completes.
    private static final Map<String,LocalOperation> localOperations=new ConcurrentHashMap<>();
    private static final class LocalOperation {
        final Job job;
        final boolean delete;
        final CompletableFuture<Boolean> finished=new CompletableFuture<>();
        LocalOperation(Job job,boolean delete){this.job=job;this.delete=delete;}
    }
    private static final ExecutorService DOWNLOADS = Executors.newFixedThreadPool(2);
    private static final ExecutorService UPLOADS = Executors.newSingleThreadExecutor();
    private static final ExecutorService EXPORTS = Executors.newFixedThreadPool(2);
    // Bound the number of open SFTP handles. Apply backpressure to the producer
    // if both verification slots are occupied, never queue unbounded live clients.
    private static final ExecutorService VERIFY = new ThreadPoolExecutor(0,2,30,TimeUnit.SECONDS,
            new SynchronousQueue<>(),new ThreadPoolExecutor.CallerRunsPolicy());
    private static final Map<String,Transfer> live = new ConcurrentHashMap<>();
    private static final ExecutorService BROWSE = Executors.newSingleThreadExecutor();
    private volatile SftpClient browsing;
    private ConnectionShortcut machine;
    private String identity;
    private TransferQueue queue;
    private LinearLayout jobs;
    private FileBrowserView browser;
    private final FileTree tree = new FileTree();
    private String uploadFolder,folderPath;
    private int uploadPolicy;
    private String retryId, exportId;
    private volatile boolean foreground;
    private volatile SftpClient current;
    private final Map<String, Job> tasks = new LinkedHashMap<>();
    private final Map<Job, Transfer> running = new HashMap<>();
    private volatile int generation;

    private TextView text(LinearLayout parent, String label) {
        TextView t=RelayUi.text(this,label,14,R.color.mr_text,false);
        t.setPadding(0,RelayUi.dp(this,6),0,RelayUi.dp(this,8));
        parent.addView(t);
        return t;
    }

    public interface SearchResult {void add(ConnectionShortcut machine,String id,String name);}
    public static void searchTasks(Activity host,List<ConnectionShortcut> machines,SearchResult results){
        Context app=host.getApplicationContext();
        String account=new OnboardingStateRepository(app).load().getAccount();
        Map<String,ConnectionShortcut> byOwner=new HashMap<>();
        for(ConnectionShortcut m:machines)if(m.getType()==ConnectionShortcut.Type.SSH)
            byOwner.put(m.getId()+"\0"+m.endpoint()+"\0"+m.getUser()+"\0"+account,m);
        if(byOwner.isEmpty()||!new File(app.getNoBackupFilesDir(),"transfers").isDirectory())return;
        WORK.execute(()->{
            try{
                TransferQueue q=new TransferQueue(app,"");
                List<Job> jobs=q.indexed();
                host.runOnUiThread(()->{
                    if(host.isFinishing()||host.isDestroyed()||!account.equals(new OnboardingStateRepository(app).load().getAccount()))return;
                    for(Job job:jobs){
                        ConnectionShortcut m=byOwner.get(job.value("owner"));
                        if(m!=null&&!q.expired(job))results.add(m,job.value("id"),job.data.optString("published",job.value("name")));
                    }
                });
            }catch(Exception unavailable){ /* Search never changes or repairs queue records. */ }
        });
    }

    private String owner() {
        return machine.getId()
                + "\0"
                + machine.endpoint()
                + "\0"
                + machine.getUser()
                + "\0"
                + new OnboardingStateRepository(this).load().getAccount();
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false);
        for (ConnectionShortcut m : new ConnectionShortcutRepository(this).list())
            if (m.getId().equals(getIntent().getStringExtra("shortcut"))
                    && m.getType() == ConnectionShortcut.Type.SSH) machine = m;
        if (machine == null) {
            finish();
            return;
        }
        identity =
                UpdateController.identity(
                        new OnboardingStateRepository(this).load().getAccount(), machine);
        if (saved != null) {
            filter=saved.getString("transferFilter","全部");
            tree.folder = saved.getString("folder", "");
            tree.showHidden = saved.getBoolean("hidden");
            ArrayList<String> open = saved.getStringArrayList("expanded");
            if (open != null) tree.expanded.addAll(open);
            ArrayList<String> checked = saved.getStringArrayList("selected");
            if (checked != null) tree.selected.addAll(checked);
            uploadFolder = saved.getString("uploadFolder");
            folderPath = saved.getString("folderPath");
            retryId = saved.getString("retry");
            exportId = saved.getString("export");
        }
        RelayUi.prepare(this);
        browser = new FileBrowserView(this,machine.getName(),tree,this::browse,
                () -> pick(null),this::downloadSelection);
        jobs = browser.jobs;
        setContentView(browser);
        if (saved != null) browser.showTransfers(saved.getBoolean("transfers"));
        render();
        WORK.execute(
                () -> {
                    try {
                        TransferQueue restoredQueue = new TransferQueue(getApplicationContext(), owner());
                        Map<String,Transfer> activeAtRead=new HashMap<>(live);
                        Map<String,LocalOperation> localAtRead=new HashMap<>(localOperations);
                        List<Job> restored = restoredQueue.restore();
                        // A process can exit after writing a block but before saving the checkpoint.
                        // Display the partial file length; only the worker may validate and resume it.
                        Map<Job,Long> partial = new HashMap<>();
                        for (Job j : restored) {
                            if (!j.upload() && !j.data.has("done") && j.data.has("size"))
                                partial.put(j,restoredQueue.part(j).length());
                        }
                        runOnUiThread(
                                () -> {
                                    if(isDestroyed()||isFinishing())return;
                                    queue = restoredQueue;
                                    transferred.putAll(partial);
                                    if (queue.partialRecovery) message("部分传输记录无法恢复，其余任务仍可继续");
                                    for (Job j : restored) {
                                        String jobId=j.value("id");
                                        LocalOperation local=localOperations.getOrDefault(jobId,localAtRead.get(jobId));
                                        if(local!=null){
                                            followLocal(local);
                                            continue;
                                        }
                                        Transfer active=live.get(jobId);
                                        if(active!=null && active.queue.owner.equals(queue.owner)){
                                            active.screen=new WeakReference<>(this);
                                            tasks.put(j.value("id"),active.job);
                                            running.put(active.job,active);
                                            status.put(active.job,"传输中");
                                            continue;
                                        }
                                        Transfer previous=activeAtRead.get(jobId);
                                        Job currentJob=previous==null?j:previous.job;
                                        tasks.put(jobId,currentJob);
                                        if(currentJob.data.optBoolean("failed")&&!currentJob.data.has("done")){
                                            failures.add(currentJob);
                                            status.put(currentJob,"传输失败，可重试");
                                        }
                                        if(queue.expired(currentJob))cancel(currentJob);
                                    }
                                    render();
                                    String target=getIntent().getStringExtra("transfer");
                                    if(target!=null){
                                        browser.showTransfers(true);
                                        View card=jobs.findViewWithTag("job_"+target);
                                        if(card!=null)card.post(()->card.requestRectangleOnScreen(new android.graphics.Rect(0,0,card.getWidth(),card.getHeight()),true));
                                        getIntent().removeExtra("transfer");
                                    }
                                    if (foreground) reloadTree();
                                });
                    } catch (Exception e) {
                        runOnUiThread(() -> {
                            tree.failed("",reason(e));
                            browser.refresh();
                        });
                    }
                });
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("transferFilter",filter);
        out.putString("folder", tree.folder);
        out.putString("uploadFolder", uploadFolder);
        out.putString("folderPath", folderPath);
        out.putBoolean("hidden",tree.showHidden);
        out.putBoolean("transfers",browser != null && browser.inTransfers());
        out.putStringArrayList("expanded",new ArrayList<>(tree.expanded));
        if (tree.selected.size() <= 200) out.putStringArrayList("selected",new ArrayList<>(tree.selected));
        out.putString("retry", retryId);
        out.putString("export", exportId);
    }

    @Override
    protected void onStart() {
        super.onStart();
        foreground = true;
        if (machine != null && queue != null) reloadTree();
    }

    @Override
    protected void onStop() {
        foreground = false;
        generation++;
        // Only browsing belongs to the foreground screen. Transfer connections are independent.
        SftpClient reader = browsing;
        if (reader != null) reader.close();
        SftpClient c = current;
        if (c != null) c.close();
        super.onStop();
    }

    @Override
    public void onBackPressed() {
        if (browser.inTransfers()) browser.showTransfers(false);
        else if (!tree.folder.isEmpty()) {
            String parent = FileTree.parent(tree.folder);
            tree.collapse(tree.folder);
            browser.jump(parent);
        } else super.onBackPressed();
    }

    private SftpClient connect() throws IOException {
        if (!foreground || queue == null || !queue.owner.equals(owner())) throw new IOException();
        SftpClient c = SftpClient.connect(getApplicationContext(), machine, identity);
        current = c;
        if (!foreground) {
            c.close();
            throw new InterruptedIOException();
        }
        return c;
    }

    private void reloadTree() {
        readDirectories(new ArrayList<>(tree.expanded));
    }

    private void browse(String path) {
        if (queue == null) { message("请重新打开文件页面"); return; }
        if (foreground && tree.expanded.contains(path)) readDirectories(Collections.singletonList(path));
    }

    private void readDirectories(List<String> paths) {
        int n = generation;
        for (String path : paths) tree.loading(path);
        browser.refresh();
        // Rehydrate expanded branches in one connection, independently of long transfers.
        BROWSE.execute(() -> {
            if (n != generation) return;
            int index = 0;
            try {
                if (!foreground || queue == null || !queue.owner.equals(owner())) throw new IOException();
                try (SftpClient c = SftpClient.connect(getApplicationContext(),machine,identity)) {
                    browsing = c;
                    for (; index < paths.size() && n == generation; index++) {
                        String path = paths.get(index);
                        try {
                            List<SftpClient.Entry> files = c.list(path.isEmpty() ? "." : path.substring(0,path.length()-1));
                            runOnUiThread(() -> {
                                if (n != generation) return;
                                tree.loaded(path,files);
                                browser.refresh();
                            });
                        } catch (SftpClient.Status e) {
                            directoryError(n,path,e);
                        }
                    }
                }
            } catch (Exception e) {
                for (; index < paths.size(); index++) directoryError(n,paths.get(index),e);
            } finally {
                browsing = null;
            }
        });
    }

    private void directoryError(int n,String path,Exception e) {
        runOnUiThread(() -> {
            if (n != generation) return;
            if (accessDenied(e)) tree.denied(path);
            else tree.failed(path,reason(e));
            browser.refresh();
        });
    }

    private void downloadSelection() {
        List<Transfer> batch = new ArrayList<>();
        for (String path : tree.selected) prepare(batch,null,path,null);
        if (!batch.isEmpty()) {
            filter="全部";
            submit(batch);
            tree.selected.clear();
            browser.refresh();
            browser.showTransfers(true);
        }
    }

    void fileActions(String path,boolean dir){
        if(queue==null)return;
        String[] labels=dir?new String[]{"进入文件夹","下载文件夹"}:new String[]{"预览","下载到应用内"};
        RelayUi.sheet(new RelaySheet(this).setTitle("~/"+path).setItems(labels,(dialog,i)->{
            if(dir){
                if(i==1)pickFolder(false,path);
                else {tree.expanded.add(path);browser.jump(path);browse(path);}
            }else if(i==0){
                new FilePreview(this,FileTree.leaf(path)).open(path,()->SftpClient.connect(getApplicationContext(),machine,identity));
            }else{
                List<Transfer> batch=new ArrayList<>();prepare(batch,null,path,null);
                if(!batch.isEmpty()){filter="全部";submit(batch);browser.showTransfers(true);}
            }
        }).setNegativeButton("取消",null).create());
    }
    void pickFolder(boolean upload,String path){
        if(queue==null||!queue.owner.equals(owner())||(!upload&&path.isEmpty()))return;
        folderPath=path;
        try{startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|(upload?0:Intent.FLAG_GRANT_WRITE_URI_PERMISSION)),upload?19:20);}
        catch(ActivityNotFoundException missing){message("系统不支持选择文件夹");}
    }
    private void conflicts(String title,java.util.function.IntConsumer selected){
        RelayUi.sheet(new RelaySheet(this).options(2,"保留原文件和新文件","只传输没有重名的文件","替换前需要再次确认").setTitle(title+" · 同名文件")
            .setItems(new String[]{"自动改名","跳过已有文件","覆盖同名文件…"},(d,i)->{
                if(i!=2){selected.accept(i);return;}
                RelayUi.sheet(new RelaySheet(this).destructive().setTitle("确认覆盖本次传输中的同名文件？")
                    .setMessage("传输完成后同名原件将被替换。无法安全替换时停止，不删除原件。")
                    .setNegativeButton("取消",null).setPositiveButton("确认覆盖",(x,y)->selected.accept(2)).create());
            }).setNegativeButton("取消",null).create());
    }
    private void pick(Job j) {
        if (j == null) uploadFolder = tree.folder;
        retryId = j == null ? null : j.value("id");
        Intent i =
                new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*")
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, j == null)
                        .addFlags(
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, 17);
        } catch (ActivityNotFoundException e) {
            message("系统文件选择器不可用");
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent intent) {
        super.onActivityResult(request, result, intent);
        if((request==19||request==20)&&result==RESULT_OK&&intent!=null&&intent.getData()!=null){
            String path=folderPath;folderPath=null;Uri uri=intent.getData();
            if(path==null||!"content".equals(uri.getScheme())||!android.provider.DocumentsContract.isTreeUri(uri))return;
            boolean upload=request==19;
            conflicts((upload?"上传至 ":"下载 ")+"~/"+path,policy->{
                if(queue==null||!queue.owner.equals(owner())){message("请重新打开文件页面");return;}
                new FolderTransfer(this,queue,uri,policy).start(upload,path,
                    ()->SftpClient.connect(getApplicationContext(),machine,identity),()->{if(foreground)reloadTree();});
            });
            return;
        }
        if (request == 18 && result == RESULT_OK && intent != null && intent.getData() != null) {
            String id = exportId;
            exportId = null;
            Runnable save = () -> {
                Job j = tasks.get(id);
                if (j != null) export(j, intent.getData());
            };
            // Claim the source before the user can delete it while WORK is busy.
            if (queue != null) save.run();
            else WORK.execute(() -> runOnUiThread(save));
            return;
        }
        if (request != 17 || result != RESULT_OK || intent == null) return;
        if (queue == null) {
            WORK.execute(
                    () ->
                            runOnUiThread(
                                    () -> {
                                        if (queue == null) message("无法恢复传输队列");
                                        else uploadSelection(intent);
                                    }));
        } else uploadSelection(intent);
    }

    private void uploadSelection(Intent intent) {
        if(retryId!=null){enqueueUploads(intent);return;}
        conflicts("上传至 ~/"+uploadFolder,policy->{uploadPolicy=policy;enqueueUploads(intent);});
    }

    private void enqueueUploads(Intent intent) {
        List<Transfer> batch = new ArrayList<>();
        ClipData clip = intent.getClipData();
        for (int i = 0; i < (clip == null ? 1 : clip.getItemCount()); i++) {
            Uri uri = clip == null ? intent.getData() : clip.getItemAt(i).getUri();
            if (uri == null || !"content".equals(uri.getScheme())) continue;
            if (retryId == null) prepare(batch, null, null, uri);
            else {
                String id = retryId;
                WORK.execute(
                        () ->
                                runOnUiThread(
                                        () -> {
                                            Job j = tasks.get(id);
                                            if (j != null && uri.toString().equals(j.value("uri")))
                                                WORK.execute(
                                                        () -> {
                                                            try {
                                                                queue.retain(j, uri);
                                                                runOnUiThread(() -> start(j));
                                                            } catch (Exception e) {
                                                                error(e);
                                                            }
                                                        });
                                            else message("请选择原文件，或重新上传");
                                        }));
                break;
            }
        }
        retryId = null;
        if (!batch.isEmpty()) {filter="全部";browser.showTransfers(true);}
        submit(batch);
    }

    private boolean beginLocal(Job job,boolean delete){
        String id=job.value("id");
        LocalOperation op=new LocalOperation(job,delete);
        if(localOperations.putIfAbsent(id,op)!=null)return false;
        TransferQueue.activeIds.add(id);
        (delete?removing:saving).add(job);
        return true;
    }
    private void endLocal(Job job,boolean success){
        String id=job.value("id");
        LocalOperation op=localOperations.remove(id);
        TransferQueue.activeIds.remove(id);
        saving.remove(job);
        removing.remove(job);
        if(op!=null)op.finished.complete(success);
    }
    private void followLocal(LocalOperation op){
        Job job=op.job;
        tasks.put(job.value("id"),job);
        (op.delete?removing:saving).add(job);
        op.finished.thenAccept(success->runOnUiThread(()->{
            removing.remove(job);saving.remove(job);
            if(op.delete&&success)tasks.remove(job.value("id"));
            if(!isDestroyed()&&!isFinishing())render();
        }));
    }

    private final Set<Job> saving = new HashSet<>();
    private final Set<Job> deniedJobs = new HashSet<>();
    private final Map<Job, String> status = new HashMap<>();
    private final Map<Job, TransferProgressView> meters = new HashMap<>();
    private final Map<Job, Long> transferred = new HashMap<>();
    private final Map<Job, Integer> verification = new HashMap<>();
    private final Map<Job, String> estimates = new HashMap<>();

    private void showProgress(Job j) {
        TransferProgressView meter = meters.get(j);
        if (meter == null) return;
        long total = j.data.optLong("size",-1);
        long bytes = Math.max(transferred.getOrDefault(j,0L), j.data.optLong("bytes",0));
        meter.show(status.getOrDefault(j,"已暂停"),bytes,total,
                estimates.getOrDefault(j,""), verification.getOrDefault(j,-1),failures.contains(j));
    }

    private final Set<Job> failures=new HashSet<>();
    private String filter="全部";
    private boolean batching;
    private String group(Job j){
        if(removing.contains(j))return "处理中";
        if(running.containsKey(j))return "传输中";
        if(j.data.has("done"))return "已完成";
        if(failures.contains(j)||j.data.optBoolean("cancelled")||queue.expired(j))return "失败";
        return "已暂停";
    }
    private List<Job> visibleJobs(){
        List<Job> visible=new ArrayList<>();
        for(Job j:tasks.values())if("全部".equals(filter)||filter.equals(group(j)))visible.add(j);
        return visible;
    }
    private void bulk(List<Job> items,int action){
        batching=true;
        List<Transfer> batch=new ArrayList<>();
        try{
            for(Job j:items){
                if(tasks.get(j.value("id"))!=j||saving.contains(j)||removing.contains(j))continue;
                String state=group(j);
                if(action==0 && running.containsKey(j))pause(j);
                if((action==1 && "已暂停".equals(state) || action==2 && failures.contains(j))
                        && !running.containsKey(j)&&!j.data.has("done")&&!queue.expired(j)&&!j.data.optBoolean("cancelled"))
                    prepare(batch,j,null,null);
                if(action==3 && j.data.has("done")&&!running.containsKey(j))cancel(j);
                if(action==4 && !j.data.has("done")&&!running.containsKey(j))cancel(j);
            }
        }finally{ batching=false;render(); }
        submit(batch);
    }
    private void batchActions(){
        List<Job> items=visibleJobs();
        items.removeIf(j->saving.contains(j)||removing.contains(j));
        String[] choices={"暂停传输","继续已暂停","重试失败任务","删除已完成的副本和记录","取消已暂停和失败任务"};
        int[] counts=new int[5];
        for(Job j:items){
            if(running.containsKey(j)){if(!j.stopped)counts[0]++;}
            else if(j.data.has("done"))counts[3]++;
            else {
                counts[4]++;
                if(!queue.expired(j)&&!j.data.optBoolean("cancelled"))counts[failures.contains(j)?2:1]++;
            }
        }
        List<Integer> actions=new ArrayList<>();
        List<String> labels=new ArrayList<>();
        for(int i=0;i<counts.length;i++)if(counts[i]>0){actions.add(i);labels.add(choices[i]+" · "+counts[i]);}
        if(actions.isEmpty()){message("当前筛选下没有可操作任务");return;}
        RelayUi.sheet(new RelaySheet(this).options(actions.indexOf(3)).setTitle("批量操作 · "+filter)
            .setItems(labels.toArray(new String[0]),(dialog,index)->{
                int action=actions.get(index);
                if(action<3){bulk(items,action);return;}
                if(action==4){
                    items.removeIf(j->j.data.has("done")||running.containsKey(j));
                    RelayUi.sheet(new RelaySheet(this).destructive().setTitle("取消 "+items.size()+" 项未完成任务？")
                        .setMessage("将删除这些任务的临时文件和续传进度，保留原件。此操作无法撤销。")
                        .setNegativeButton("返回",null).setPositiveButton("确认取消任务",(d,w)->bulk(items,4)).create());
                    return;
                }
                items.removeIf(j->!j.data.has("done")||running.containsKey(j));
                RelayUi.sheet(new RelaySheet(this).destructive().setTitle("删除 "+items.size()+" 条已完成记录？")
                    .setMessage("同时删除应用内下载副本。未另存的文件需重新下载。远端文件和手机另存的文件都会保留。")
                    .setNegativeButton("取消",null).setPositiveButton("确认删除",(d,w)->bulk(items,3)).create());
            }).create());
    }
    private void render() {
        if(batching)return;
        browser.setCount(tasks.size());
        jobs.removeAllViews();
        LinearLayout header=RelayUi.column(this);
        jobs.addView(header);
        List<Job> visible=visibleJobs();
        if(!tasks.isEmpty()){
            Button choose=RelayUi.button(this,filter+" · "+visible.size()+" ▾",false);
            choose.setTag("transfer_filter");
            choose.setOnClickListener(v->{
                String[] options={"全部","传输中","已暂停","失败","已完成"};
                RelayUi.sheet(new RelaySheet(this).subtitle("当前显示 · "+filter).setTitle("筛选任务")
                    .setItems(options,(d,i)->{filter=options[i];render();}).create());
            });
            Button batch=RelayUi.button(this,"批量操作",false);
            batch.setTag("transfer_batch");
            batch.setEnabled(!visible.isEmpty());
            batch.setOnClickListener(v->batchActions());
            header.addView(RelayUi.actionRow(this,choose,batch));
        }else if(queue!=null)filter="全部";
        RelayUi.space(header,10);
        header.addView(RelayUi.text(this,tasks.isEmpty()?"暂无传输任务":visible.isEmpty()?
                "没有符合条件的任务":"应用内副本保留 24 小时，另存后可长期保留。",13,R.color.mr_secondary,false));
        meters.clear();
        for (Job j : visible) {
            boolean done = j.data.has("done") && !running.containsKey(j);
            LinearLayout card = RelayUi.card(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1,-2);
            lp.topMargin=RelayUi.dp(this,12);
            card.setTag("job_"+j.value("id"));
            jobs.addView(card,lp);
            card.addView(RelayUi.text(this,(j.upload()?"上传  ":"下载  ")+
                    j.data.optString("published",j.value("name")),15,R.color.mr_text,true));
            RelayUi.space(card,5);
            card.addView(RelayUi.text(this,"~/"+j.value("folder"),13,R.color.mr_secondary,false));
            RelayUi.space(card,8);
            if (removing.contains(j)) {
                text(card, done ? "正在移除…" : "正在取消…");
                continue;
            }
            if (done) {
                card.addView(RelayUi.text(this,(j.data.optBoolean("skipped")?"已跳过同名文件 · ":"已完成 · ")+android.text.format.Formatter.formatShortFileSize(
                        this,j.data.optLong("size")),13,R.color.mr_green,true));
                RelayUi.space(card,12);
            } else {
                TransferProgressView meter = new TransferProgressView(this);
                card.addView(meter,-1,-2);
                meters.put(j,meter);
                showProgress(j);
            }
            if (deniedJobs.contains(j) && !done && !queue.expired(j) && !j.data.optBoolean("cancelled")) {
                TextView help = text(card,"查看文件权限说明 ›");
                help.setTextColor(RelayUi.color(this,R.color.mr_blue));
                help.setMinHeight(RelayUi.dp(this,48));
                help.setOnClickListener(v -> browser.explainAccess(j.value("folder"), () -> {
                    if (deniedJobs.contains(j) && !queue.expired(j) && !j.data.optBoolean("cancelled")) start(j);
                }));
            }
            if (done && !j.upload() && Build.VERSION.SDK_INT >= 29) {
                boolean busy = saving.contains(j);
                boolean saved = j.data.has("downloadUri");
                if (saved) text(card, "手机下载 / " + j.value("downloadName"))
                        .setTextColor(RelayUi.color(this, R.color.mr_green));
                Button folder = RelayUi.button(this, busy ? "正在保存…" :
                        saved ? "打开下载文件夹" : "保存并打开文件夹", true);
                folder.setEnabled(!busy);
                folder.setSingleLine(true);
                folder.setAutoSizeTextTypeUniformWithConfiguration(12, 16, 1,
                        android.util.TypedValue.COMPLEX_UNIT_SP);
                folder.setOnClickListener(v -> saveToDownloads(j));
                card.addView(folder);
                if (busy) continue;
                RelayUi.space(card, 8);
            }
            if (saving.contains(j)) {
                text(card, "正在保存…");
                continue;
            }
            TransferActions bar = new TransferActions(this);
            card.addView(bar);
            if (done) {
                if (!j.upload()) {
                    bar.addAction("打开 / 分享", () -> RelayUi.sheet(new RelaySheet(this)
                        .setTitle(j.value("name")).setItems(new String[]{"打开文件","分享文件"},(d,i)->{
                            if(i==0)confirm(j);else FilePreview.share(this,queue.result(j));
                        }).setNegativeButton("取消",null).create()));
                    bar.addAction("另存为", () -> saveAs(j));
                    bar.addAction("删除应用内副本", () -> {
                        if (removing.contains(j) || saving.contains(j)) return;
                        askDeleteCopy(this, j.value("name"), "~/"+j.value("folder")+"  ·  "+android.text.format.Formatter.formatFileSize(this,j.data.optLong("size")), j.data.has("downloadUri"), () -> {
                            if (tasks.get(j.value("id")) == j && !saving.contains(j)) cancel(j);
                        });
                    });
                } else {
                    bar.addAction("移除记录", () -> cancel(j));
                }
            } else if (running.containsKey(j)) {
                if (!j.stopped) bar.addAction("暂停", () -> pause(j));
                bar.addAction("取消", () -> cancel(j));
            } else {
                if (!queue.expired(j) && !j.data.optBoolean("cancelled")) {
                    bar.addAction("继续", () -> start(j));
                    if (j.upload()) bar.addAction("重选", () -> pick(j));
                }
                bar.addAction("取消", () -> cancel(j));
            }
        }
    }

    static void askDeleteCopy(Activity host, String name, boolean savedToDownloads, Runnable delete) {
        askDeleteCopy(host,name,"",savedToDownloads,delete);
    }

    static void askDeleteCopy(Activity host, String name, String source, boolean savedToDownloads, Runnable delete) {
        String keep = savedToDownloads
                ? "远端原件、手机「下载」中的文件和其他另存的副本都会保留。"
                : "远端原件和已另存的文件都会保留。如果没有另存，之后需要重新下载。";
        AlertDialog dialog = new RelaySheet(host).destructive()
                .setTitle("删除应用内副本？")
                .setMessage(android.text.BidiFormatter.getInstance().unicodeWrap(name)
                        + (source.isEmpty() ? "" : "\n"+android.text.BidiFormatter.getInstance().unicodeWrap(source))
                        + "\n\n只删除应用内副本和传输记录。\n" + keep)
                .setNegativeButton("取消", null)
                .setPositiveButton("确认删除", (d, which) -> delete.run())
                .create();
        RelayUi.sheet(dialog);
    }

    private final Set<Job> removing = new HashSet<>();

    private void pause(Job j) {
        Transfer t = running.get(j);
        if (t == null || removing.contains(j) || j.stopped) return;
        j.stopped = true;
        if (t.withdraw()) running.remove(j);
        status.put(j, running.containsKey(j) ? "正在暂停…" : "已暂停");
        estimates.remove(j);
        render();
    }

    private void cancel(Job j) {
        if (tasks.get(j.value("id")) != j || saving.contains(j) || !beginLocal(j,true)) return;
        boolean silent=batching;
        j.stopped = true;
        Transfer t = running.get(j);
        if (t != null && t.withdraw()) running.remove(j);
        // Completed copies and stopped downloads own only local files. An active
        // writer must still finish before its files can be removed.
        boolean idleDownload = !j.upload() && !running.containsKey(j);
        status.put(j, "正在取消…");
        render();
        Runnable remove=() -> {
                    try {
                        if (j.upload() && !j.data.has("done") && j.data.optBoolean("owned")) {
                            queue.cancelUpload(j);
                            j.stopped = false;
                            try (SftpClient s = connect()) {
                                queue.cleanup(j, s);
                            } finally {
                                queue.releaseUnused();
                            }
                        } else if (idleDownload) queue.discardIdleDownload(j);
                        else queue.discard(j);
                        runOnUiThread(
                                () -> {
                                    tasks.remove(j.value("id"));
                                    status.remove(j);
                                    transferred.remove(j);
                                    estimates.remove(j);
                                    verification.remove(j);
                                    deniedJobs.remove(j);
                                    failures.remove(j);
                                    endLocal(j,true);
                                    render();
                                    if (foreground && !j.upload() && !silent)
                                        message(j.data.has("done") ? "已删除应用内副本和传输记录" : "已取消下载");
                                });
                    } catch (Exception e) {
                        runOnUiThread(
                                () -> {
                                    endLocal(j,false);
                                    if (!j.upload()) {
                                        status.put(j, "取消失败，请重试");
                                        if (foreground) message("未能移除本地任务，请重试");
                                    } else {
                                        status.put(j, "无法确认远端临时文件归属，未删除。请核对 " + j.temp());
                                    }
                                    render();
                                });
                    }
                };
        ExecutorService executor=j.upload()&&!j.data.has("done") ? UPLOAD_CLEANUP : DOWNLOAD_REMOVAL;
        if(t!=null && running.containsKey(j))t.finished.thenRunAsync(remove,executor);
        else executor.execute(remove);
    }

    private void start(Job j) {
        if (tasks.get(j.value("id")) != j || removing.contains(j) || running.containsKey(j)) return;
        if (queue.expired(j)) {
            message("任务已过期，请重新选择文件");
            render();
            return;
        }
        List<Transfer> batch = new ArrayList<>();
        prepare(batch, j, null, null);
        if (!batch.isEmpty() && foreground) message("已加入续传队列");
        submit(batch);
    }

    private void prepare(List<Transfer> batch, Job job, String name, Uri uri) {
        if (queue == null || !queue.owner.equals(owner())) {
            message("连接已变更，请重新打开文件页面");
            return;
        }
        TransferService.Lease lease;
        try {
            lease = TransferService.begin(this, "正在传输文件");
        } catch (RuntimeException e) {
            message("无法启动后台传输，请返回文件页面重试");
            return;
        }
        Transfer attempt = new Transfer(this, lease, job, name, uri);
        if (job != null) {
            queued(job, attempt);
            long size = job.data.optLong("size",-1);
            if (size > 0) lease.progress(TransferMeter.percent(
                    Math.max(job.data.optLong("bytes",0),transferred.getOrDefault(job,0L)),size));
        }
        batch.add(attempt);
    }

    private static void submit(List<Transfer> batch) {
        if (batch.isEmpty()) return;
        WORK.execute(
                () -> {
                    // Persist the complete selection and SAF grants before starting network I/O.
                    for (Transfer t : batch) t.persist();
                    for (Transfer t : batch) if (t.job != null) {
                        if(t.claimed.get())continue;
                        String id=t.job.value("id");
                        if(live.putIfAbsent(id,t)!=null){
                            t.main.post(()->t.finish(t.job,new IOException()));
                            continue;
                        }
                        TransferQueue.activeIds.add(id);
                        if(t.claimed.get()){t.releaseJob(t.job);continue;}
                        (t.job.upload()?UPLOADS:DOWNLOADS).execute(()->t.run(t.job));
                    }
                });
    }

    private void queued(Job j, Transfer attempt) {
        tasks.put(j.value("id"), j);
        running.put(j,attempt);
        failures.remove(j);
        deniedJobs.remove(j);
        j.stopped = false;
        estimates.remove(j);
        verification.remove(j);
        status.put(j, j.data.has("size") ? "等待续传" : "排队中");
        render();
    }

    private static final class Transfer implements TransferQueue.Progress {
        private final Handler main = new Handler(Looper.getMainLooper());
        private volatile WeakReference<RemoteFilesActivity> screen;
        final CompletableFuture<Void> finished=new CompletableFuture<>();
        private void releaseJob(Job j){
            String id=j.value("id");
            if(live.remove(id,this)&&!localOperations.containsKey(id))TransferQueue.activeIds.remove(id);
            finished.complete(null);
        }
        private final TransferQueue queue;
        private final ConnectionShortcut machine;
        private final String identity;
        private final TransferService.Lease lease;
        private final String path, name;
        private final Uri uri;
        private final int collision;
        private Job job;
        private final boolean retrying;
        private long last;
        private String previousPhase;
        private TransferMeter sampler = new TransferMeter();

        Transfer(
                RemoteFilesActivity a, TransferService.Lease lease, Job job, String name, Uri uri) {
            // Capture the selected file's parent, independent of the active upload directory.
            path = name != null ? FileTree.parent(name) : a.uploadFolder;
            this.name = name == null ? null : FileTree.leaf(name);
            this.uri = uri;
            collision=a.uploadPolicy;
            this.job = job;
            retrying = job != null;
            screen = new WeakReference<>(a);
            queue = a.queue;
            machine = a.machine;
            identity = a.identity;
            this.lease = lease;
        }

        private RemoteFilesActivity activity() {
            RemoteFilesActivity a = screen.get();
            return a == null || a.isDestroyed() || a.isFinishing() ? null : a;
        }

        void persist() {
            if (job != null) return;
            try {
                job = queue.add(path, name, uri);
                if(uri!=null && collision!=0)job.data.put("collision",collision);
            } catch (Exception e) {
                main.post(
                        () -> {
                            lease.close();
                            RemoteFilesActivity a = activity();
                            if (a != null) a.error(e);
                        });
                return;
            }
            main.post(
                    () -> {
                        RemoteFilesActivity a = activity();
                        if (a != null) a.queued(job,this);
                    });
        }

        // Exactly one side may claim this attempt. A cancelled queued attempt
        // must not run later, even if the same job has already been resumed.
        private final java.util.concurrent.atomic.AtomicBoolean claimed =
                new java.util.concurrent.atomic.AtomicBoolean();

        boolean withdraw() {
            if (!claimed.compareAndSet(false,true)) return false;
            lease.close();
            releaseJob(job);
            return true;
        }

        void run(Job j) {
            if (!claimed.compareAndSet(false,true)) {releaseJob(j);return;}
            j.data.remove("failed");
            main.post(() -> {
                RemoteFilesActivity a = activity();
                if (a == null || a.running.get(j) != this || j.stopped) return;
                a.status.put(j, "正在连接…");
                a.showProgress(j);
            });
            try {
                queue.active(j);
                SftpClient client=SftpClient.connect(queue.context,machine,identity);
                try {
                    TransferQueue.Verification check=queue.transfer(j,client,this);
                    VERIFY.execute(()->{
                        try(SftpClient owned=client){
                            check.finish();
                            main.post(()->finish(j,null));
                        }catch(Exception e){ failed(j,e); }
                    });
                }catch(Exception e){client.close();throw e;}
            }catch(Exception e){failed(j,e);}
        }

        private void failed(Job j,Exception error){
            if(!j.stopped && !j.data.has("done")){
                try{j.data.put("failed",true);queue.save(j);}catch(Exception ignored){}
            }
            main.post(()->finish(j,error));
        }

        @Override public void resuming(long bytes, long total) {
            publish("检查断点", bytes, total, false, true);
        }

        @Override public void update(long bytes, long total) {
            publish(job.upload() ? "上传中" : "下载中", bytes, total, false, false);
        }

        @Override public void requestingDigest(long total) {
            publish("正在请求远端摘要…", total, total, false, true);
        }

        @Override public void verifying(long checked, long total) {
            publish("校验中", checked, total, true, false);
        }

        private void publish(String phase, long pos, long total, boolean checking, boolean resume) {
            long now = SystemClock.elapsedRealtime();
            boolean first = !phase.equals(previousPhase);
            if (!first && pos != total && now - last < 250) return;
            if (first) sampler = new TransferMeter();
            previousPhase = phase;
            last = now;
            long speed = sampler.sample(pos,now);
            boolean extraRead = !checking && (job.upload() || total < RemoteDigest.THRESHOLD);
            long eta = TransferMeter.seconds(pos,total,speed,extraRead);
            int percent = TransferMeter.percent(pos,total);
            long bytes = checking ? total : pos;
            main.post(() -> {
                String headline = checking ? "校验中 · " + percent + "%" : phase;
                String notice = eta > 0 && eta < 86400
                        ? headline + " · 预计还需 " + TransferMeter.duration(eta) : headline;
                lease.progress(percent,notice,checking);
                RemoteFilesActivity a = activity();
                if (a == null || a.running.get(job) != this || a.removing.contains(job)) return;
                a.transferred.put(job,bytes);
                a.status.put(job,job.stopped ? "正在暂停…" : headline);
                if (checking) a.verification.put(job,percent);
                String detail = resume ? "" : "正在估算剩余时间…";
                if (speed > 0) {
                    detail = android.text.format.Formatter.formatShortFileSize(a,speed) + "/秒";
                    if (eta > 0) detail += " · 预计还需 " + TransferMeter.duration(eta);
                }
                if (eta == 0 && !resume) detail = checking ? "正在完成…" : "正在准备校验…";
                a.estimates.put(job,job.stopped ? "" : detail);
                a.showProgress(job);
            });
        }

        private void finish(Job j, Exception error) {
            releaseJob(j);
            lease.close();
            RemoteFilesActivity a = activity();
            if (a == null || a.running.get(j) != this) return;
            a.running.remove(j);
            if (a.removing.contains(j)) return;
            if(error!=null&&!j.stopped)a.failures.add(j);
            else a.failures.remove(j);
            a.estimates.remove(j);
            a.verification.remove(j);
            if (error == null) a.transferred.remove(j);
            if (!j.stopped && accessDenied(error)) a.deniedJobs.add(j);
            if (error != null) {
                String result = j.stopped ? "已暂停" : a.reason(error);
                a.status.put(j, result);
                if (retrying && !j.stopped && a.foreground) a.message("续传失败，" + result);
            } else if (a.foreground) {
                if (j.upload()) a.browse(j.value("folder"));
                else a.message("已下载到应用内 · 文件 → 传输");
            }
            a.render();
        }
    }

    private static boolean accessDenied(Exception e) {
        return e instanceof SftpClient.Status && ((SftpClient.Status)e).code == 3;
    }

    private String reason(Exception e) {
        if (e instanceof TransferQueue.Changed) return "来源、时间或临时文件无法核验，请取消后重新开始";
        if (e instanceof SecurityException
                || e instanceof TransferQueue.MissingGrant
                || e instanceof FileNotFoundException) return "文件授权失效或文件不可用，请重选原文件";
        if (e instanceof SftpClient.Status) {
            switch (((SftpClient.Status) e).code) {
                case 2:
                    return "远端文件已不存在";
                case 3:
                    return "远端拒绝访问，请检查文件或目录权限";
                case 4:
                    return "远端操作失败，请检查空间和写权限";
                case 8:
                    return "服务器不支持此 SFTP 操作";
            }
        }
        if (e.getMessage() != null && e.getMessage().contains("ENOSPC")) return "手机可用空间不足";
        return "操作失败，请检查 Relay、主机信任、设备密钥和 SFTP 服务";
    }

    private void error(Exception e) {
        runOnUiThread(() -> message(reason(e)));
    }

    private void message(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    static Intent view(Uri uri, boolean apk) {
        Intent intent = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, apk ? "application/vnd.android.package-archive" : "*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        // Package replacement removes our activities. Don't leave the OEM installer
        // as the root of the task Android restores from our launcher icon.
        if (apk) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

    @android.annotation.TargetApi(29)
    private void saveToDownloads(Job j) {
        if (removing.contains(j) || !beginLocal(j,false)) return;
        render();
        EXPORTS.execute(() -> {
            try {
                ContentResolver resolver = getContentResolver();
                boolean existing = j.data.has("downloadUri");
                Uri uri = existing ? Uri.parse(j.value("downloadUri"))
                        : DownloadExport.save(resolver, queue.result(j), j.value("done"));
                String actual = DownloadExport.savedName(resolver, uri);
                if (existing && actual == null) {
                    j.data.remove("downloadUri");
                    j.data.remove("downloadName");
                } else {
                    j.data.put("downloadUri", uri.toString());
                    j.data.put("downloadName", actual == null ? j.value("name") : actual);
                }
                queue.save(j);
                runOnUiThread(() -> {
                    endLocal(j,true);
                    if (isDestroyed() || isFinishing()) return;
                    render();
                    if (!foreground) return;
                    if (existing && actual == null) {
                        message("下载目录中未找到原副本，请重新保存");
                        return;
                    }
                    if (!existing) message(actual == null ? "已保存到手机「下载」" : "已保存到下载 / " + actual);
                    if (!DownloadExport.open(this)) message("请在系统文件管理器中打开「下载」");
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    endLocal(j,false);
                    if (isDestroyed() || isFinishing()) return;
                    render();
                    if (foreground) message("无法保存到下载目录，请检查存储空间或使用「另存为」");
                });
            }
        });
    }

    private void saveAs(Job j) {
        exportId = j.value("id");
        Intent i =
                new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/octet-stream")
                        .putExtra(Intent.EXTRA_TITLE, j.value("name"));
        try {
            startActivityForResult(i, 18);
        } catch (ActivityNotFoundException e) {
            message("系统文件选择器不可用");
        }
    }

    private void export(Job j, Uri destination) {
        if (!"content".equals(destination.getScheme()) || removing.contains(j) || !beginLocal(j,false)) return;
        render();
        EXPORTS.execute(
                () -> {
                    try {
                        try (InputStream in = new FileInputStream(queue.result(j));
                                OutputStream out =
                                        getContentResolver().openOutputStream(destination, "w")) {
                            if (out == null) throw new IOException();
                            byte[] buffer = new byte[32768];
                            int n;
                            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                        }
                        runOnUiThread(() -> message("文件已保存"));
                    } catch (Exception e) {
                        error(e);
                    } finally {
                        runOnUiThread(() -> {
                            endLocal(j,true);
                            if (!isDestroyed() && !isFinishing()) render();
                        });
                    }
                });
    }

    private void confirm(Job j) {
        boolean apk = j.value("name").toLowerCase(Locale.ROOT).endsWith(".apk");
        new RelaySheet(this)
                .setTitle(apk ? "交给系统安装器？" : "打开文件？")
                .setMessage(
                        machine.getUser()
                                + "@"
                                + machine.endpoint()
                                + "\n~/"
                                + j.value("folder")
                                + j.value("name")
                                + "\n"
                                + j.value("size")
                                + " B\nSHA-256\n"
                                + j.value("done")
                                + (apk ? "\n签名不匹配时请保留旧版，不要卸载。" : ""))
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "打开",
                        (d, w) -> {
                            try {
                                Uri uri =
                                        FileProvider.getUriForFile(
                                                this,
                                                getPackageName() + ".received",
                                                queue.result(j));
                                startActivity(view(uri, apk));
                            } catch (RuntimeException e) {
                                message("系统无法打开此文件");
                            }
                        })
                .show();
    }
}
