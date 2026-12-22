package com.termux.app.mobile.files;

import com.termux.app.mobile.ui.RelaySheet;

import android.app.Activity;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import com.termux.R;
import com.termux.app.mobile.ui.ChoiceSheet;
import java.util.function.Consumer;
import com.termux.app.mobile.ui.RelayUi;
import static com.termux.app.mobile.ui.RelayUi.*;

final class FileBrowserView extends LinearLayout {
    final LinearLayout jobs;
    final ListView list;
    private final FileTree tree;
    private final FileTreeAdapter adapter;
    private final LinearLayout crumbs, actions;
    private final HorizontalScrollView path;
    private final ScrollView transfers;
    private final TextView taskButton, upload, download;
    private final Activity host;
    private final Consumer<String> load;
    private int taskCount;

    FileBrowserView(Activity host, String machine, FileTree tree, Consumer<String> load,
                    Runnable pick, Runnable downloadFiles) {
        super(host);
        this.host=host;
        this.tree=tree;
        this.load=load;
        setOrientation(VERTICAL);
        setBackgroundColor(color(host,R.color.mr_background));
        LinearLayout bar=row(host);
        bar.setPadding(inset(host),px(10),inset(host),0);
        View back=iconButton(host,"back","返回");
        back.setOnClickListener(v -> host.onBackPressed());
        bar.addView(back);
        LinearLayout caption=column(host);
        caption.setPadding(px(10),0,px(4),0);
        caption.addView(text(host,"文件",20,R.color.mr_text,true));
        TextView device=text(host,machine,13,R.color.mr_secondary,false);
        device.setMaxLines(1);
        device.setEllipsize(TextUtils.TruncateAt.END);
        caption.addView(device);
        bar.addView(caption,new LayoutParams(0,-2,1));
        taskButton=action("传输",false);
        taskButton.setMaxLines(1);
        taskButton.setOnClickListener(v -> showTransfers(!inTransfers()));
        bar.addView(taskButton);
        View more=iconButton(host,"more","文件选项");
        more.setOnClickListener(v -> options());
        LayoutParams menu=new LayoutParams(px(48),px(48));
        menu.setMarginStart(px(6));
        bar.addView(more,menu);
        addView(bar,-1,-2);

        path=new HorizontalScrollView(host);
        path.setHorizontalScrollBarEnabled(false);
        crumbs=row(host);
        crumbs.setPadding(inset(host)-px(10),0,inset(host)-px(10),0);
        path.addView(crumbs);
        addView(path,-1,-2);

        list=new ListView(host);
        list.setBackground(surface(host,R.color.mr_surface,16,true));
        list.setClipToOutline(true);
        list.setDivider(new ColorDrawable(color(host,R.color.mr_border)));
        list.setDividerHeight(1);
        list.setDrawSelectorOnTop(true);
        android.graphics.drawable.StateListDrawable selector = new android.graphics.drawable.StateListDrawable();
        selector.addState(new int[]{android.R.attr.state_pressed},new ColorDrawable(0x182563eb));
        selector.addState(new int[0],new ColorDrawable(0));
        list.setSelector(selector);
        adapter=new FileTreeAdapter(tree);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent,v,pos,id) -> {
            FileTree.Row r=adapter.getItem(pos);
            if (r.entry == null) {
                if (tree.permissionDenied(r.path)) explainAccess(r.path, () -> load.accept(r.path));
                else if (tree.error(r.path)) load.accept(r.path);
                return;
            }
            if(tree.toggle(r.path)) load.accept(r.path);
            else refresh();
            if(r.entry.dir() && tree.expanded.contains(r.path) && v.getBottom()+px(52)>list.getHeight())
                list.setSelectionFromTop(pos,0);
        });
        list.setOnItemLongClickListener((parent,v,pos,id) -> {
            FileTree.Row r=adapter.getItem(pos);
            if(r.entry==null)return false;
            if(host instanceof RemoteFilesActivity){
                ((RemoteFilesActivity)host).fileActions(r.path,r.entry.dir());return true;
            }
            if(r.entry.dir() && tree.expanded.contains(r.path)) jump(r.path);
            else Toast.makeText(host,"~/"+r.path,Toast.LENGTH_LONG).show();
            return true;
        });
        LayoutParams fill=new LayoutParams(-1,0,1);
        fill.setMargins(inset(host),0,inset(host),0);
        addView(list,fill);
        jobs=column(host);
        transfers=scroll(host,jobs);
        addView(transfers,new LayoutParams(-1,0,1));
        actions=row(host);
        actions.setPadding(inset(host),px(10),inset(host),px(10));
        upload=action("上传",false);
        upload.setOnClickListener(v -> pick.run());
        download=action("下载",true);
        download.setOnClickListener(v -> downloadFiles.run());
        LayoutParams left=new LayoutParams(0,-2,1);
        left.setMarginEnd(px(10));
        actions.addView(upload,left);
        actions.addView(download,new LayoutParams(0,-2,1));
        addView(actions,-1,-2);
        showTransfers(false);
        refresh();
    }

    private int px(int n) { return dp(host,n); }

    private TextView action(String label, boolean primary) {
        TextView t=text(host,label,15,primary?R.color.mr_surface:R.color.mr_blue,true);
        t.setPadding(px(12),px(8),px(12),px(8));
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(px(48));
        t.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x302563eb),
            surface(host,primary?R.color.mr_blue:R.color.mr_surface,14,false),null));
        t.setFocusable(true);
        return t;
    }

    void explainAccess(String folder, Runnable retry) {
        boolean macFolder = FileTree.protectedFolder(folder);
        boolean alternate = tree.hasTransferFolder() && !folder.startsWith(FileTree.TRANSFER);
        String reason = macFolder
            ? "远端拒绝了文件访问。如果是 Mac，下载、桌面和文稿可能受隐私设置保护。"
            : "远端拒绝了文件访问。请核对 SSH 登录账号及所在目录的读写权限。";
        String help = alternate
            ? "只需互传文件？可改用主目录下的 Vijay-Transfer。"
            : "可在主目录选择其他可读写文件夹。";
        if (macFolder) {
            help += "\n\n在 Mac 菜单栏点 Vijay Ghost → 检查文件访问，可准备传输文件夹或打开共享设置。"
                + "如需访问原目录，检查「共享 → 远程登录 ⓘ」。完全磁盘访问会扩大权限，请先核对登录账号。";
        }
        LinearLayout body = column(host);

        body.addView(text(host,reason,15,R.color.mr_text,false));
        space(body,10);
        body.addView(text(host,help,14,R.color.mr_secondary,false));
        android.app.AlertDialog dialog = new RelaySheet(host).setTitle("文件访问受限")
            .setView(formScroll(host,body)).create();
        if (!folder.isEmpty()) {
            space(body,18);
            TextView change = action(alternate ? "改用传输目录" : "返回主目录",true);
            change.setTag("file_access_alternate");
            body.addView(change,-1,-2);
            change.setOnClickListener(v -> {
                dialog.dismiss();
                showTransfers(false);
                if (alternate && tree.hasTransferFolder()) {
                    tree.expanded.add(FileTree.TRANSFER);
                    jump(FileTree.TRANSFER);
                    load.accept(FileTree.TRANSFER);
                } else {
                    jump("");
                    load.accept("");
                }
            });
        }
        space(body,8);
        TextView again = action("重试原操作",folder.isEmpty());
        again.setTag("file_access_retry");
        again.setOnClickListener(v -> { dialog.dismiss(); retry.run(); });
        body.addView(again,-1,-2);
        TextView cancel = action("取消",false);
        cancel.setTextColor(color(host,R.color.mr_secondary));
        cancel.setOnClickListener(v -> dialog.dismiss());
        body.addView(cancel,-1,-2);
        RelayUi.sheet(dialog);
    }

    void selectionSheet(){
        String[] files=tree.selected.toArray(new String[0]);
        java.util.Set<String> chosen=new java.util.LinkedHashSet<>(tree.selected);
        LinearLayout header=ChoiceSheet.heading(host,"已选文件",null);
        LinearLayout controls=row(host);
        TextView count=text(host,"",14,R.color.mr_secondary,false);
        TextView all=action("清空选择",false);
        controls.addView(count,new LayoutParams(0,-2,1));
        controls.addView(all,-2,-2);
        space(header,12);header.addView(controls);
        BaseAdapter adapter=new BaseAdapter(){
            public int getCount(){return files.length;}
            public Object getItem(int i){return files[i];}
            public long getItemId(int i){return i;}
            public View getView(int i,View v,ViewGroup parent){
                String path=files[i];
                LinearLayout line=ChoiceSheet.item(host,FileTree.leaf(path),"~/"+FileTree.parent(path),false);
                CheckBox check=new CheckBox(host);
                check.setButtonTintList(android.content.res.ColorStateList.valueOf(color(host,
                        chosen.contains(path)?R.color.mr_blue:R.color.mr_secondary)));
                check.setChecked(chosen.contains(path));check.setClickable(false);check.setFocusable(false);
                line.addView(check,dp(host,44),dp(host,48));
                line.setContentDescription((check.isChecked()?"已选择，":"未选择，")+path);
                return line;
            }
        };
        Runnable refreshCount=()->{
            count.setText("已选 "+chosen.size()+" / "+files.length);
            all.setText(chosen.size()==files.length?"清空选择":"全部选择");
            adapter.notifyDataSetChanged();
        };
        all.setOnClickListener(v->{
            if(chosen.size()==files.length)chosen.clear();
            else java.util.Collections.addAll(chosen,files);
            refreshCount.run();
        });
        android.app.AlertDialog dialog=new RelaySheet(host).setCustomTitle(header)
            .setAdapter(adapter,null).setNegativeButton("取消",null)
            .setPositiveButton("完成",(d,w)->{tree.selected.retainAll(chosen);refresh();}).create();
        sheet(dialog);
        dialog.getListView().setOnItemClickListener((list,v,i,id)->{
            if(!chosen.add(files[i]))chosen.remove(files[i]);
            refreshCount.run();
        });
        refreshCount.run();
    }

    private void options() {
        java.util.LinkedHashMap<String,Runnable> choices=new java.util.LinkedHashMap<>();
        if(host instanceof RemoteFilesActivity){
            RemoteFilesActivity files=(RemoteFilesActivity)host;
            choices.put("上传文件夹",()->files.pickFolder(true,tree.folder));
            if(!tree.folder.isEmpty())choices.put("下载当前文件夹",()->files.pickFolder(false,tree.folder));
        }
        choices.put("刷新当前目录",()->{showTransfers(false);load.accept(tree.folder);});
        choices.put("全部收起",()->{tree.collapse("");showTransfers(false);jump("");});
        choices.put(tree.showHidden?"隐藏点开头的文件":"显示隐藏文件",()->{
            tree.showHidden=!tree.showHidden;
            if(!tree.showHidden){
                for(String dir:new java.util.ArrayList<>(tree.expanded))
                    if(FileTree.leaf(dir).startsWith(".")) tree.collapse(dir);
                tree.selected.removeIf(p -> p.startsWith(".") || p.contains("/."));
            }
            showTransfers(false);refresh();
        });
        if(!tree.selected.isEmpty()){
            choices.put("查看已选文件 · "+tree.selected.size(),this::selectionSheet);
            choices.put("取消全部选择",()->{tree.selected.clear();refresh();});
        }
        String[] names=choices.keySet().toArray(new String[0]);
        new RelaySheet(host).subtitle("~/"+tree.folder).setTitle("文件操作")
            .setItems(names,(d,i)->choices.get(names[i]).run()).setNegativeButton("取消",null).show();
    }

    boolean inTransfers() { return transfers.getVisibility()==VISIBLE; }
    void showTransfers(boolean show) {
        transfers.setVisibility(show?VISIBLE:GONE);
        list.setVisibility(show?GONE:VISIBLE);
        actions.setVisibility(show?GONE:VISIBLE);
        path.setVisibility(show?GONE:VISIBLE);
        setCount(taskCount);
    }
    void setCount(int count) {
        taskCount=count;
        taskButton.setText(inTransfers()?"文件树":count==0?"传输":"传输 "+count);
    }

    void jump(String folder) {
        tree.folder=folder;
        refresh();
        if(folder.isEmpty()){list.setSelection(0);return;}
        for(int i=0;i<adapter.getCount();i++) {
            if(adapter.getItem(i).path.equals(folder)){list.setSelection(i);return;}
        }
    }

    private void crumb(String label,String folder) {
        TextView v=text(host,label,14,tree.folder.equals(folder)?R.color.mr_text:R.color.mr_blue,true);
        v.setPadding(px(10),0,px(10),0);
        v.setGravity(Gravity.CENTER);
        v.setMaxLines(1);
        v.setOnClickListener(ignored -> jump(folder));
        crumbs.addView(v,new LayoutParams(-2,px(48)));
    }

    void refresh() {
        adapter.reload();
        if(!tree.folder.equals(crumbs.getTag())) {
            crumbs.setTag(tree.folder);
            crumbs.removeAllViews();
            crumb("主目录","");
            String dir="";
            for(String name:tree.folder.split("/")) {
                if(name.isEmpty())continue;
                dir+=name+"/";
                crumbs.addView(text(host,"›",18,R.color.mr_secondary,false));
                crumb(name,dir);
            }
            path.post(() -> path.fullScroll(FOCUS_RIGHT));
        }
        boolean ready=tree.ready(tree.folder);
        upload.setEnabled(ready);
        upload.setAlpha(ready?1f:.5f);
        upload.setContentDescription("上传到 ~/"+tree.folder);
        download.setText(tree.selected.isEmpty()?"下载":"下载 "+tree.selected.size());
        download.setEnabled(!tree.selected.isEmpty());
        download.setAlpha(download.isEnabled()?1f:.45f);
    }
}
