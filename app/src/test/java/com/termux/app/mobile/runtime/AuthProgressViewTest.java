package com.termux.app.mobile.runtime;
import com.termux.app.mobile.ui.AuthProgressView;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import java.util.Arrays;
@RunWith(RobolectricTestRunner.class) @Config(sdk=28)
public class AuthProgressViewTest {
    @Test public void lastNodeDoesNotAnnounceSuccessUntilConfirmed(){
        AuthProgressView view=new AuthProgressView(RuntimeEnvironment.getApplication());
        view.setStages(Arrays.asList("otp_submitted"),true);
        Assert.assertTrue(view.getContentDescription().toString().contains("等待验证结果"));
        view.setStages(Arrays.asList("otp_submitted"),false);
        Assert.assertTrue(view.getContentDescription().toString().contains("验证未通过"));
        view.setStages(Arrays.asList("otp_submitted","authenticated"),false);
        Assert.assertTrue(view.getContentDescription().toString().contains("认证成功已完成"));
    }
    @Test public void onlyObservedStepsAreMarkedComplete(){
        AuthProgressView view=new AuthProgressView(RuntimeEnvironment.getApplication());
        view.setStages(Arrays.asList("started","password_prompt","password_submitted","auth_rejected"),false);
        String description=view.getContentDescription().toString();
        Assert.assertTrue(description.contains("提交密码已完成"));
        Assert.assertTrue(description.contains("收到动态口令提示未完成"));
        Assert.assertTrue(description.contains("验证未通过"));
    }
    @Test public void publicKeySuccessDoesNotInventPasswordChallenges(){
        AuthProgressView view=new AuthProgressView(RuntimeEnvironment.getApplication());view.setStages(Arrays.asList("started","authenticated"),false);
        Assert.assertTrue(view.getContentDescription().toString().contains("认证成功已完成"));
        Assert.assertTrue(view.getContentDescription().toString().contains("提交密码未完成"));
    }
}
