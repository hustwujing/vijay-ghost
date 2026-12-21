package com.termux.app.mobile.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.*;
import com.termux.R;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.runtime.RelayMaintenance;
import com.termux.app.mobile.runtime.RelayTunnelService;
import com.termux.app.mobile.totp.*;
import java.util.function.LongSupplier;

/** Foreground-only TOTP display. Never persists generated codes or puts them in view saved state. */
public final class HomeTotpCard extends LinearLayout {
    interface Source {
        String account();boolean ready();boolean connected(String account);TotpConfiguration load(String account);
    }
    private final Source source;
    private final LongSupplier clock;
    private final SharedPreferences seen;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final TextView digits,timer;
    private final ProgressBar progress;
    private final Button copy;
    private boolean active;
    private String loadedAccount="";
    private TotpConfiguration configuration;
    private final Runnable tick=new Runnable(){public void run(){if(active){refresh();handler.postDelayed(this,1000-clock.getAsLong()%1000);}}};

    public HomeTotpCard(Context c){this(c,new Source(){
        public String account(){return new OnboardingStateRepository(c).load().getAccount();}
        public boolean ready(){return new OnboardingStateRepository(c).isComplete();}
        public boolean connected(String account){return RelayTunnelService.isConnectedFor(account);}
        public TotpConfiguration load(String account){return new AndroidKeystoreTotpSecretStore(c).get(account);}
    },System::currentTimeMillis);}

    HomeTotpCard(Context c,Source source,LongSupplier clock){
        super(c);this.source=source;this.clock=clock;seen=c.getSharedPreferences("home_totp_connection",Context.MODE_PRIVATE);
        setTag("home_totp_card");setOrientation(VERTICAL);int pad=RelayUi.cardInset(c);setPadding(pad,pad,pad,pad);
        setBackground(RelayUi.surface(c,R.color.mr_surface,18,true));setVisibility(GONE);setSaveEnabled(false);
        LinearLayout.LayoutParams outer=new LinearLayout.LayoutParams(-1,-2);outer.bottomMargin=RelayUi.dp(c,12);setLayoutParams(outer);
        LinearLayout heading=RelayUi.row(c);heading.addView(RelayUi.text(c,"动态口令",13,R.color.mr_secondary,true),new LinearLayout.LayoutParams(0,-2,1));
        timer=RelayUi.text(c,"",13,R.color.mr_blue,true);timer.setTag("totp_remaining");timer.setSaveEnabled(false);heading.addView(timer);
        copy=RelayUi.button(c,"复制",false);copy.setTag("copy_totp_code");copy.setContentDescription("复制当前动态口令");copy.setMaxLines(1);copy.setPadding(RelayUi.dp(c,8),0,RelayUi.dp(c,8),0);
        addView(heading);
        RelayUi.space(this,4);
        LinearLayout codeRow=RelayUi.row(c);digits=RelayUi.text(c,"",28,R.color.mr_text,true);digits.setTag("totp_digits");digits.setTypeface(Typeface.MONOSPACE);digits.setSingleLine(true);digits.setSaveEnabled(false);digits.setFreezesText(false);if(android.os.Build.VERSION.SDK_INT>=26)digits.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        codeRow.addView(digits,new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams copyParams=new LinearLayout.LayoutParams(RelayUi.dp(c,72),RelayUi.dp(c,48));
        copyParams.setMarginStart(RelayUi.dp(c,10));
        codeRow.addView(copy,copyParams);
        digits.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->fitDigits());addView(codeRow);RelayUi.space(this,12);
        progress=new ProgressBar(c,null,android.R.attr.progressBarStyleHorizontal);progress.setProgressBackgroundTintList(ColorStateList.valueOf(RelayUi.color(c,R.color.mr_border)));addView(progress,new LinearLayout.LayoutParams(-1,RelayUi.dp(c,3)));
        copy.setOnClickListener(v->copyCurrent());
    }
    public void start(){if(active)return;active=true;tick.run();}
    public void stop(){active=false;handler.removeCallbacks(tick);clear();}
    private void clear(){configuration=null;loadedAccount="";digits.setText("");timer.setText("");copy.setEnabled(false);setVisibility(GONE);}
    void refresh(){
        if(!active)return;
        String account=source.account();
        if(!source.ready()||account==null||account.isEmpty()){clear();return;}
        if(!account.equals(loadedAccount)){clear();loadedAccount=account;}
        if(source.connected(account)&&!seen.getBoolean("connected:"+account,false))seen.edit().putBoolean("connected:"+account,true).apply();
        if(!seen.getBoolean("connected:"+account,false)){clear();return;}
        try{
            if(configuration==null)configuration=source.load(account);
            if(configuration==null){clear();return;}
            TotpDisplay value=TotpDisplay.at(configuration,clock.getAsLong());
            int split=value.code.length()/2;
            digits.setText(value.code.substring(0,split)+" "+value.code.substring(split));
            fitDigits();timer.setText(value.remainingSeconds+" 秒");timer.setContentDescription(value.remainingSeconds+" 秒后自动更新");
            int color=RelayUi.color(getContext(),value.remainingSeconds<=5?R.color.mr_orange:R.color.mr_blue);
            timer.setTextColor(color);progress.setProgressTintList(ColorStateList.valueOf(color));progress.setMax(value.periodSeconds);progress.setProgress(value.remainingSeconds);
            copy.setEnabled(true);setVisibility(VISIBLE);
        }catch(RuntimeException unavailable){clear();}
    }
    private void fitDigits(){
        float available=digits.getWidth()-digits.getPaddingLeft()-digits.getPaddingRight();
        if(available<=0||digits.length()==0)return;
        float unscaled=digits.getPaint().measureText(digits.getText().toString())/digits.getTextScaleX();
        float scale=Math.min(1f,available/Math.max(1f,unscaled));
        if(Math.abs(digits.getTextScaleX()-scale)>.005f)digits.setTextScaleX(scale);
    }
    private void copyCurrent(){
        refresh();if(!active||configuration==null||getVisibility()!=VISIBLE){Toast.makeText(getContext(),"口令暂不可用，请检查账号配置",Toast.LENGTH_SHORT).show();return;}
        try{TotpDisplay value=TotpDisplay.at(configuration,clock.getAsLong());SensitiveClipboard.copy(getContext(),value.code,"vijay ghost · 动态口令",value.remainingMillis);Toast.makeText(getContext(),"已复制当前动态口令",Toast.LENGTH_SHORT).show();}
        catch(RuntimeException unavailable){Toast.makeText(getContext(),"复制失败，请重试",Toast.LENGTH_SHORT).show();}
    }
    @Override protected void onDetachedFromWindow(){stop();super.onDetachedFromWindow();}
}
