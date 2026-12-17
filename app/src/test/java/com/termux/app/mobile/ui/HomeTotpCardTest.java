package com.termux.app.mobile.ui;
import android.content.*;
import android.view.View;
import android.widget.*;
import com.termux.app.mobile.totp.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import java.nio.charset.StandardCharsets;
@RunWith(RobolectricTestRunner.class) @Config(sdk=28)
public class HomeTotpCardTest {
    @Test public void connectsThenUpdatesAndCopiesFreshCodeAcrossRollover(){
        Context context=new android.view.ContextThemeWrapper(RuntimeEnvironment.getApplication(),com.termux.R.style.Theme_MobileRelay);
        Source source=new Source();long[] now={59999};HomeTotpCard card=new HomeTotpCard(context,source,()->now[0]);
        card.start();Assert.assertEquals(View.GONE,card.getVisibility());
        source.connected=true;card.refresh();Assert.assertEquals(View.VISIBLE,card.getVisibility());
        Assert.assertEquals("9428 7082",((TextView)card.findViewWithTag("totp_digits")).getText().toString());
        now[0]=60000;card.findViewWithTag("copy_totp_code").performClick();
        ClipboardManager clipboard=(ClipboardManager)context.getSystemService(Context.CLIPBOARD_SERVICE);
        Assert.assertEquals("37359152",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
        Assert.assertTrue(clipboard.getPrimaryClipDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
        card.stop();Assert.assertEquals("",((TextView)card.findViewWithTag("totp_digits")).getText().toString());
        now[0]=90000;card.start();Assert.assertFalse(((TextView)card.findViewWithTag("totp_digits")).getText().toString().isEmpty());card.stop();
    }
    @Test public void switchingAccountCannotShowPreviousAccountsCode(){
        Context context=new android.view.ContextThemeWrapper(RuntimeEnvironment.getApplication(),com.termux.R.style.Theme_MobileRelay);
        Source source=new Source();source.connected=true;HomeTotpCard card=new HomeTotpCard(context,source,()->59999L);card.start();
        source.account="other";card.refresh();
        Assert.assertEquals(View.GONE,card.getVisibility());Assert.assertEquals("",((TextView)card.findViewWithTag("totp_digits")).getText().toString());card.stop();
    }
    @Test public void largeFontStillShowsAllEightDigitsOnNarrowScreen(){
        Context context=new android.view.ContextThemeWrapper(RuntimeEnvironment.getApplication(),com.termux.R.style.Theme_MobileRelay);
        context.getResources().getDisplayMetrics().scaledDensity=context.getResources().getDisplayMetrics().density*2;
        Source source=new Source();source.connected=true;
        HomeTotpCard card=new HomeTotpCard(context,source,()->59999L);card.start();
        int width=RelayUi.dp(context,272);card.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        card.layout(0,0,width,card.getMeasuredHeight());
        TextView text=card.findViewWithTag("totp_digits");
        Assert.assertTrue(text.getPaint().measureText(text.getText().toString())<=text.getWidth()+1);
        Assert.assertEquals("9428 7082",text.getText().toString());card.stop();
    }
    static final class Source implements HomeTotpCard.Source {
        boolean connected;String account="synthetic";
        public String account(){return account;}public boolean ready(){return true;}public boolean connected(String candidate){return connected&&candidate.equals("synthetic");}
        public TotpConfiguration load(String account){return new TotpConfiguration("test","12345678901234567890".getBytes(StandardCharsets.US_ASCII),8,30,"HmacSHA1");}
    }
}
