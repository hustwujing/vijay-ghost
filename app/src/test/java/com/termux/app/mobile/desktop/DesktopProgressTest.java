package com.termux.app.mobile.desktop;

import com.termux.app.mobile.runtime.DesktopStatusProtocol;
import android.app.Activity;
import android.view.ViewGroup;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
public class DesktopProgressTest {
    @Test public void connectionAlwaysShowsSixRowsInOrder() {
        try (ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup()) {
            DesktopProgress progress = new DesktopProgress(controller.get(), false, action -> {});
            assertEquals(List.of("连接 Mac", "验证密码与设备", "唤醒桌面", "启动屏幕采集", "建立媒体网络", "接收第一帧"),
                rowLabels(progress));
        }
    }

    @Test public void missingAccessibilityOffersViewOnlyAndNamesTheRequiredPermission() {
        try (ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup()) {
            DesktopProgress progress = new DesktopProgress(controller.get(), true, action -> {});
            progress.failure(controller.get(), DesktopStatusProtocol.Failure.ACCESSIBILITY_PERMISSION_REVOKED);
            ViewGroup column = (ViewGroup) progress.getChildAt(0);
            TextView detail = (TextView) column.getChildAt(3);
            assertTrue(detail.getText().toString().contains("辅助功能"));
            ViewGroup actions = (ViewGroup) column.getChildAt(5);
            assertEquals("改为仅查看", ((TextView) actions.getChildAt(1)).getText().toString());
        }
    }

    @Test public void criticalPowerDuringSharingExplainsLowBatteryAndOverheating() {
        try (ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup()) {
            DesktopProgress progress = new DesktopProgress(controller.get(), false, action -> {});
            progress.advance(DesktopProgress.Step.LIVE);
            progress.failure(controller.get(), DesktopStatusProtocol.Failure.BATTERY_CRITICAL);
            ViewGroup column = (ViewGroup) progress.getChildAt(0);
            String advice = ((TextView) column.getChildAt(3)).getText().toString();
            assertTrue(advice.contains("电量过低"));
            assertTrue(advice.contains("过热"));
            assertTrue(advice.contains("降温"));
        }
    }

    @Test public void firstFrameCompletesTheLastRow() {
        try (ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup()) {
            DesktopProgress progress = new DesktopProgress(controller.get(), false, action -> {});
            progress.showStage(DesktopStatusProtocol.Stage.MEDIA_CONNECTING);
            progress.advance(DesktopProgress.Step.FRAME);
            ViewGroup column = (ViewGroup) progress.getChildAt(0);
            TextView title = (TextView) column.getChildAt(1);
            assertEquals("正在连接   6 / 6", title.getText().toString());
            progress.advance(DesktopProgress.Step.LIVE);
            assertEquals("连接成功", title.getText().toString());
            ViewGroup rows = (ViewGroup) column.getChildAt(2);
            ViewGroup firstFrame = (ViewGroup) rows.getChildAt(5);
            assertTrue("✓".contentEquals(((TextView) firstFrame.getChildAt(0)).getText()));
        }
    }

    private static List<String> rowLabels(DesktopProgress progress) {
        ViewGroup column = (ViewGroup) progress.getChildAt(0);
        ViewGroup rows = (ViewGroup) column.getChildAt(2);
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < rows.getChildCount(); i++) {
            ViewGroup row = (ViewGroup) rows.getChildAt(i);
            labels.add(((TextView) row.getChildAt(1)).getText().toString());
        }
        return labels;
    }
}
