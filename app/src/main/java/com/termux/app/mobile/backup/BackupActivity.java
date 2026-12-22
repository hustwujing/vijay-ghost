package com.termux.app.mobile.backup;

import com.termux.app.mobile.ui.RelaySheet;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.termux.R;
import com.termux.app.mobile.ui.RelayUi;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Explicit encrypted SAF export/import. Never exports device private keys or history. */
public final class BackupActivity extends AppCompatActivity {
    private static final int EXPORT=81, IMPORT=82;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private EditText password;
    private CheckBox includePassword,includeTotp;
    private TextView status;
    private Button exportButton,importButton;
    private byte[] pendingExport;
    private char[] pendingPassword;
    private BackupPayload pendingImport;
    private BackupRepository repository;
    private volatile boolean destroyed;
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved); RelayUi.prepare(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        repository=new BackupRepository(this);
        LinearLayout page=RelayUi.column(this);
        page.setBackgroundColor(RelayUi.color(this,R.color.mr_background));
        page.addView(RelayUi.pageHeader(this,"备份与迁移",this::finish));
        RelayUi.space(page,16);
        LinearLayout card=RelayUi.card(this);
        card.addView(RelayUi.text(this,"加密保存配置",18,R.color.mr_text,true)); RelayUi.space(card,12);
        card.addView(RelayUi.text(this,"备份机器分组、账号、常用命令、手势和桌面布局。导入时合并机器，相同标识的卡片会更新。设备 SSH 私钥、运行环境、历史和日志不包含在内。",14,R.color.mr_secondary,false));
        password=RelayUi.field(this,"至少 10 个字符的备份口令","");
        password.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false); password.setFreezesText(false);
        password.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        if(Build.VERSION.SDK_INT>=26) password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        RelayUi.label(card,"备份口令（丢失后无法恢复）",password);
        RelayUi.space(card,8);
        includePassword=new CheckBox(this); includePassword.setText("包含已保存的 AD 密码（可选）"); RelayUi.checkbox(includePassword); card.addView(includePassword);
        includeTotp=new CheckBox(this); includeTotp.setText("包含 TOTP 配置（可选）"); RelayUi.checkbox(includeTotp); card.addView(includeTotp);
        RelayUi.space(card,16); exportButton=RelayUi.button(this,"导出加密备份",true); card.addView(exportButton);
        RelayUi.space(card,12); importButton=RelayUi.button(this,"导入加密备份",false); card.addView(importButton);
        RelayUi.space(card,16); status=RelayUi.text(this,"所有备份内容均加密。请选择个人可信的保存位置。",14,R.color.mr_secondary,false); card.addView(status);
        page.addView(card); setContentView(RelayUi.scroll(this,page));
        exportButton.setOnClickListener(v->beginExport()); importButton.setOnClickListener(v->beginImport());
    }
    private char[] takePassword() {
        int length=password.length();
        if(length<10 || length>1024){status.setText("请输入 10–1024 个字符的备份口令。");return null;}
        char[] value=new char[length]; password.getText().getChars(0,length,value,0);password.setText("");return value;
    }
    private void busy(boolean value,String message){exportButton.setEnabled(!value);importButton.setEnabled(!value);status.setText(message);}
    private void beginExport() {
        char[] pass=takePassword();if(pass==null)return;
        boolean ad=includePassword.isChecked(),totp=includeTotp.isChecked(); busy(true,"正在加密…");
        worker.execute(()->{
            try {
                byte[] encrypted=repository.exportEncrypted(ad,totp,pass);
                runOnUiThread(()->{
                    if(destroyed){Arrays.fill(encrypted,(byte)0);return;}
                    pendingExport=encrypted;
                    Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,"mobile-relay.mrb");
                    try{startActivityForResult(intent,EXPORT);}catch(RuntimeException e){clearPending();busy(false,"无法打开文件选择器。");}
                });
            }catch(Exception e){failure();}finally{Arrays.fill(pass,'\0');}
        });
    }
    private void beginImport() {
        char[] pass=takePassword();if(pass==null)return;
        pendingPassword=pass;busy(true,"请选择加密备份文件…");
        try{startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),IMPORT);}
        catch(RuntimeException e){clearPending();busy(false,"无法打开文件选择器。");}
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request!=EXPORT && request!=IMPORT)return;
        if(result!=RESULT_OK || data==null || data.getData()==null){clearPending();busy(false,"操作已取消。");return;}
        Uri uri=data.getData();
        byte[] encrypted=pendingExport;pendingExport=null;
        char[] pass=pendingPassword;pendingPassword=null;
        if((request==EXPORT && encrypted==null)||(request==IMPORT && pass==null)){busy(false,"页面已重建，请重新开始。");return;}
        busy(true,request==EXPORT?"正在保存…":"正在解密并校验…");
        worker.execute(()->{
            try {
                if(request==EXPORT){
                    try(OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                        if(out==null)throw new java.io.IOException();out.write(encrypted);out.flush();
                    }
                    runOnUiThread(()->{if(!destroyed)busy(false,"加密备份已保存。");});
                }else{
                    byte[] bytes=readBounded(uri);
                    BackupPayload payload;
                    try{payload=repository.decrypt(bytes,pass);}finally{Arrays.fill(bytes,(byte)0);}
                    runOnUiThread(()->{if(!destroyed)confirmRestore(payload);});
                }
            }catch(Exception e){failure();}finally{if(pass!=null)Arrays.fill(pass,'\0');if(encrypted!=null)Arrays.fill(encrypted,(byte)0);}
        });
    }
    private byte[] readBounded(Uri uri) throws Exception {
        try(InputStream input=getContentResolver().openInputStream(uri);ByteArrayOutputStream out=new ByteArrayOutputStream()){
            if(input==null)throw new java.io.IOException();byte[] block=new byte[8192];int read,total=0;
            while((read=input.read(block))!=-1){total+=read;if(total>BackupCipher.MAX_FILE_BYTES)throw new java.io.IOException();out.write(block,0,read);}
            return out.toByteArray();
        }
    }
    private void confirmRestore(BackupPayload payload) {
        pendingImport=payload;
        String summary="机器卡片："+payload.machineCount()+" 张\n终端偏好：包含\nAD 密码："+(payload.hasPassword()?"包含":"未包含")+
            "\nTOTP 配置："+(payload.hasTotp()?"包含":"未包含")+"\n\n导入的动态口令会替换原配置。AD 密码仅在 Relay 登录验证成功后保存。缺少动态口令时请先完成绑定，再更新密码。切换账号会断开原账号的 Relay 连接。";
        AlertDialog dialog=new RelaySheet(this).setTitle("确认导入配置").setMessage(summary)
            .setNegativeButton("取消",(d,w)->{pendingImport=null;busy(false,"操作已取消。");})
            .setPositiveButton("确认导入",(d,w)->{
                BackupPayload confirmed=pendingImport;pendingImport=null;busy(true,"正在导入…");
                worker.execute(()->{try{repository.restore(confirmed,true);runOnUiThread(()->{if(!destroyed){setResult(RESULT_OK);busy(false,"导入完成。返回首页以检查运行环境并重新连接。");}});}catch(Exception e){failure();}});
            }).create();
        dialog.setOnCancelListener(d->{pendingImport=null;busy(false,"操作已取消。");});RelayUi.sheet(dialog);
    }
    private void failure(){runOnUiThread(()->{if(!destroyed){clearPending();busy(false,"操作未完成：请检查口令、备份文件或存储权限。导入写入期间失败时，可再次导入重试。");}});}
    private void clearPending(){if(pendingPassword!=null)Arrays.fill(pendingPassword,'\0');pendingPassword=null;if(pendingExport!=null)Arrays.fill(pendingExport,(byte)0);pendingExport=null;pendingImport=null;}
    @Override protected void onDestroy(){destroyed=true;clearPending();if(password!=null)password.setText("");worker.shutdown();super.onDestroy();}
}
