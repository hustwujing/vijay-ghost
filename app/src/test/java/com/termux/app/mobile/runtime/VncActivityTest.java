package com.termux.app.mobile.runtime;

import org.junit.Test;
import org.junit.After;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.fakes.RoboWebMessagePort;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebView;
import android.webkit.WebMessage;
import android.widget.CheckBox;
import android.widget.EditText;

import com.termux.app.mobile.desktop.credential.*;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;
import static com.termux.app.mobile.desktop.credential.DesktopCredentialStatus.*;
import static org.robolectric.Shadows.shadowOf;
import java.io.File;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=android.app.Application.class)
public class VncActivityTest {
    @Test public void onlyApkAssetsAreServed() {
        assertEquals("vnc/index.html",VncActivity.assetPath("https://vnc.invalid/"));
        assertEquals("vnc/novnc/core/rfb.js",VncActivity.assetPath("https://vnc.invalid/novnc/core/rfb.js"));
        for(String url:new String[]{"https://vnc.invalid.evil/a.js","https://vnc.invalid/../bad.js",
            "https://vnc.invalid/%2e%2e/a.js","file:///a.js","https://vnc.invalid/foo.json","https://example.org/"})
            assertNull(VncActivity.assetPath(url));
    }

    @Test public void tunnelIsBoundToTargetLoopbackWithoutServerExecution() {
        ProcessBuilder builder=VncActivity.command(new File("/tmp/machine.conf"));
        List<String> args=builder.command();
        assertEquals("127.0.0.1:5900",args.get(args.indexOf("-W")+1));
        assertEquals("target",args.get(args.size()-1));
        assertTrue(args.contains("StrictHostKeyChecking=yes"));
        assertTrue(args.contains("BatchMode=yes"));
        assertFalse(builder.redirectErrorStream());
    }

    @Test public void diagnosticsDistinguishSshAndScreenSharing() {
        assertEquals("POLICY",VncActivity.classify("open failed: administratively prohibited"));
        assertEquals("SERVICE",VncActivity.classify("connect failed: Connection refused"));
        assertEquals("KEY",VncActivity.classify("Permission denied (publickey)"));
        assertEquals("HOST",VncActivity.classify("Host key verification failed."));
        assertNull(VncActivity.classify("unrecognized diagnostic"));
    }

    private static final ConnectionShortcut MACHINE = new ConnectionShortcut("office","Office","host","tester");
    private static final DesktopCredentialScope ARD = DesktopCredentialScope.from(
        MACHINE, DesktopCredentialType.MAC_LOGIN, DesktopCredentialScope.MacAuth.ARD);
    private static final DesktopCredentialScope VNC = DesktopCredentialScope.from(
        MACHINE, DesktopCredentialType.MAC_LOGIN, DesktopCredentialScope.MacAuth.VNC);

    private ActivityController<VncActivity> owner;
    private CredentialFixture fixture;
    private RoboWebMessagePort[] ports;

    private void open() {
        Context context = RuntimeEnvironment.getApplication();
        new ConnectionShortcutRepository(context).save(MACHINE);
        owner = Robolectric.buildActivity(VncActivity.class,
            new Intent(context,VncActivity.class).putExtra("shortcut",MACHINE.getId())).setup();
        VncActivity activity = owner.get();
        fixture = new CredentialFixture(activity);
        ReflectionHelpers.setField(activity, "credentials", fixture.controller);
        WebView view = ReflectionHelpers.getField(activity, "viewer");
        view.getWebViewClient().onPageFinished(view, VncActivity.ORIGIN);
        ports = shadowOf(view).getCreatedPorts().get(0);
        ReflectionHelpers.setField(activity, "started", true);
    }

    @After public void close() {
        if (owner != null) owner.close();
    }

    private void send(String message) {
        ports[0].getWebMessageCallback().onMessage(ports[0], new WebMessage(message));
    }

    private View prompt() {
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        assertTrue((dialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0);
        return dialog.getWindow().getDecorView();
    }

    private void submit() {
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    }

    @Test public void insecurePhoneCanConnectOnceWithoutTouchingRecoveryRecord() {
        open();
        fixture.seed(ARD);
        android.content.SharedPreferences prefs = owner.get().getSharedPreferences("desktop_credentials",0);
        for (String name : prefs.getAll().keySet()) {
            if (prefs.getString(name,"").startsWith(ARD.id())) prefs.edit().putString(name,"broken").commit();
        }
        assertEquals(RECOVERY_REQUIRED,fixture.vault.status(ARD));
        shadowOf(owner.get().getSystemService(android.app.KeyguardManager.class)).setIsDeviceSecure(false);
        send("credential-request:ARD");
        View form = prompt();
        assertFalse(form.findViewWithTag("desktop_save").isEnabled());
        ((EditText)form.findViewWithTag("desktop_password")).setText("once");
        submit();
        assertNull(fixture.confirmation);
        send("credential-accepted");
        assertEquals(RECOVERY_REQUIRED,fixture.vault.status(ARD));
    }

    @Test public void insecurePhoneWithSavedMacCredentialStillSupportsOneTimeUse() {
        open();
        fixture.seed(ARD);
        shadowOf(owner.get().getSystemService(android.app.KeyguardManager.class)).setIsDeviceSecure(false);
        send("credential-request:ARD");
        View form = prompt();
        CheckBox save = form.findViewWithTag("desktop_save");
        assertFalse(save.isEnabled());
        assertFalse(save.isChecked());
        assertFalse(shadowOf(ShadowAlertDialog.getLatestAlertDialog()).getMessage().toString().contains("新密码"));
        ((EditText)form.findViewWithTag("desktop_password")).setText("once");
        submit();
        assertNull(fixture.confirmation);
        assertEquals(1,ports[1].getReceivedMessages().size());
        send("credential-rejected");
        assertEquals(VALID,fixture.vault.status(ARD));
    }

    @Test public void explicitUpdatePromptsEvenForValidAndRejectDoesNotStaleOriginal() {
        open();
        fixture.seed(ARD);
        owner.get().getIntent().putExtra("updateCredential",true).putExtra("credentialAuth","ARD");
        send("credential-request:ARD");
        View form = prompt();
        assertTrue(((CheckBox)form.findViewWithTag("desktop_save")).isChecked());
        ((EditText)form.findViewWithTag("desktop_password")).setText("new");
        submit();
        fixture.confirm();
        send("credential-rejected");
        assertEquals(VALID,fixture.vault.status(ARD));
    }

    @Test public void authSwitchDuringUpdateIsOneTimeOnly() {
        open();
        fixture.seed(ARD);
        owner.get().getIntent().putExtra("updateCredential",true).putExtra("credentialAuth","ARD");
        send("credential-request:VNC");
        View form = prompt();
        assertFalse(form.findViewWithTag("desktop_save").isEnabled());
        ((EditText)form.findViewWithTag("desktop_password")).setText("new");
        submit();
        send("credential-accepted");
        assertEquals(VALID,fixture.vault.status(ARD));
        assertEquals(MISSING,fixture.vault.status(VNC));
    }

    @Test public void savedArdRequiresPhoneConfirmationBeforeTheOnlyPortTransfer() {
        open();
        fixture.seed(ARD);
        send("credential-request:ARD");
        assertTrue(ports[1].getReceivedMessages().isEmpty());
        fixture.confirm();
        assertEquals(1, ports[1].getReceivedMessages().size());
        assertTrue(ports[1].getReceivedMessages().get(0).startsWith("credential:ARD:tester\n"));
        send("credential-request:VNC");
        assertEquals(1, ports[1].getReceivedMessages().size());
        send("credential-rejected");
        assertEquals(NEEDS_UPDATE, fixture.vault.status(ARD));
        assertEquals(MISSING, fixture.vault.status(VNC));
        send("credential-accepted");
        assertEquals(NEEDS_UPDATE, fixture.vault.status(ARD));
    }

    @Test public void immediateServerCloseWaitsForTheFinalQueuedSecurityResult() {
        open();
        fixture.seed(VNC);
        send("credential-request:VNC");
        fixture.confirm();
        java.util.concurrent.Semaphore window = ReflectionHelpers.getField(owner.get(), "window");
        window.acquireUninterruptibly();
        ReflectionHelpers.callInstanceMethod(owner.get(), "error",
            ReflectionHelpers.ClassParameter.from(String.class, "CLOSED"));
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(VALID, fixture.vault.status(VNC));
        // The WebView runs independently. Its last chunk may be decoded after SSH EOF.
        send("credential-rejected");
        send("ack");
        assertEquals(NEEDS_UPDATE, fixture.vault.status(VNC));
        assertTrue((boolean)ReflectionHelpers.getField(owner.get(), "closed"));
    }

    @Test public void disconnectDoesNotStaleAnIndependentPassword() {
        open();
        fixture.seed(VNC);
        send("credential-request:VNC");
        fixture.confirm();
        assertTrue(ports[1].getReceivedMessages().get(0).startsWith("credential:VNC:"));
        send("stop");
        send("credential-rejected");
        assertEquals(VALID, fixture.vault.status(VNC));
    }

    @Test public void anotherMacAccountCanOnlyConnectOnceAndNeverUpdatesTheConfiguredAccount() {
        open();
        fixture.seed(ARD);
        fixture.vault.markRejected(ARD);
        send("credential-request:ARD");
        View form = prompt();
        EditText user = form.findViewWithTag("desktop_user");
        EditText password = form.findViewWithTag("desktop_password");
        CheckBox save = form.findViewWithTag("desktop_save");
        assertTrue("tester".contentEquals(user.getText()));
        assertTrue(save.isChecked());
        assertFalse(password.isSaveEnabled());
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO,password.getImportantForAutofill());
        user.setText("other");
        assertFalse(save.isEnabled());
        assertFalse(save.isChecked());
        password.setText("sample");
        submit();
        assertEquals(0,password.length());
        assertNull(fixture.confirmation);
        assertTrue(ports[1].getReceivedMessages().get(0).startsWith("credential:ARD:other\n"));
        send("credential-accepted");
        assertEquals(NEEDS_UPDATE, fixture.vault.status(ARD));
    }

    @Test public void independentPasswordIsValidatedAndOnlySavedAfterAcceptance() {
        open();
        fixture.seed(ARD);
        send("credential-request:VNC");
        View form = prompt();
        assertNull(form.findViewWithTag("desktop_user"));
        EditText password = form.findViewWithTag("desktop_password");
        CheckBox save = form.findViewWithTag("desktop_save");
        assertFalse(save.isChecked());
        save.setChecked(true);
        password.setText("123456789");
        submit();
        assertNotNull(password.getError());
        password.setText("sample");
        submit();
        fixture.confirm();
        assertEquals(MISSING, fixture.vault.status(VNC));
        assertEquals(VALID, fixture.vault.status(ARD));
        send("credential-accepted");
        assertEquals(VALID, fixture.vault.status(VNC));
        assertEquals(MISSING, fixture.vault.status(ARD));
    }

    private void enterManual() {
        send("credential-request:ARD");
        View form = prompt();
        ((CheckBox)form.findViewWithTag("desktop_save")).setChecked(true);
        ((EditText)form.findViewWithTag("desktop_password")).setText("sample");
        submit();
    }

    @Test public void backgroundRevokesManualLeaseAndLateAcceptanceCannotReplace() {
        open();
        fixture.seed(ARD);
        fixture.vault.markRejected(ARD);
        enterManual();
        fixture.confirm();
        DesktopCredentialLease lease = ReflectionHelpers.getField(owner.get(), "password");
        char[] owned = ReflectionHelpers.getField(lease, "password");
        owner.pause();
        assertTrue(java.util.Arrays.equals(owned, new char[owned.length]));
        assertThrows(IllegalStateException.class, lease::copy);
        owner.resume();
        send("credential-accepted");
        assertEquals(NEEDS_UPDATE, fixture.vault.status(ARD));
    }

    @Test public void systemCredentialActivityCanReturnToManualSaveBeforeSubmission() {
        open();
        fixture.legacy = true;
        enterManual();
        int code = shadowOf(owner.get()).getNextStartedActivityForResult().requestCode;
        owner.pause().stop();
        fixture.host.onActivityResult(code, android.app.Activity.RESULT_OK, null);
        assertTrue(ports[1].getReceivedMessages().isEmpty());
        owner.restart().start().resume();
        assertEquals(1, ports[1].getReceivedMessages().size());
        send("credential-accepted");
        assertEquals(VALID, fixture.vault.status(ARD));
    }

    @Test public void noUndoOrDialogReferencesAfterSubmitCancelDismissOrTransportStop() {
        for (String exit : new String[]{"submit","cancel","dismiss","stop","pause","finish"}) {
            open();
            send("credential-request:ARD");
            View form = prompt();
            DesktopCredentialPrompt prompt = ReflectionHelpers.getField(owner.get(), "prompt");
            EditText password = form.findViewWithTag("desktop_password");
            password.append("sample");
            android.text.Editable previous = password.getText();
            switch (exit) {
                case "submit": submit(); break;
                case "cancel": ShadowAlertDialog.getLatestAlertDialog().cancel(); break;
                case "dismiss": ShadowAlertDialog.getLatestAlertDialog().dismiss(); break;
                case "pause": owner.pause(); break;
                case "finish": owner.get().finish(); break;
                default: send("stop");
            }
            shadowOf(android.os.Looper.getMainLooper()).idle();
            assertTrue(previous != password.getText());
            password.onTextContextMenuItem(android.R.id.undo);
            assertEquals(0, password.length());
            for (String field : new String[]{"input","account","dialog"}) {
                assertTrue(ReflectionHelpers.getField(prompt, field) == null);
            }
            owner.close();
            owner = null;
        }
    }

    @Test public void cancelledUnlockPreservesRecordAndNeverSendsPassword() {
        open();
        fixture.seed(ARD);
        send("credential-request:ARD");
        fixture.cancel();
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(VALID, fixture.vault.status(ARD));
        assertEquals(1, ports[1].getReceivedMessages().size());
        assertTrue("error:CANCELLED".equals(ports[1].getReceivedMessages().get(0)));
    }

    @Test public void diagnosticsOnlyAllowKnownCodesAndNoCredentialsReachStorageOrLogs() {
        open();
        Context context = owner.get();
        android.content.ClipboardManager clipboard = context.getSystemService(android.content.ClipboardManager.class);
        send("credential-request:VNC");
        String marker = "SENTINEL";
        EditText password = prompt().findViewWithTag("desktop_password");
        password.setText(marker);
        submit();
        send("credential-rejected");
        send("stop");
        send("copy:VNC-4-" + marker);
        assertFalse(clipboard.hasPrimaryClip());
        send("copy:VNC-4-AUTH");
        assertTrue(clipboard.hasPrimaryClip());
        assertFalse(clipboard.getPrimaryClip().getItemAt(0).getText().toString().contains(marker));
        assertFalse(owner.get().getIntent().toUri(0).contains(marker));
        assertTrue(context.getSharedPreferences("desktop_credentials", Context.MODE_PRIVATE).getAll().isEmpty());
        assertFalse(org.robolectric.shadows.ShadowLog.getLogs().stream()
            .anyMatch(log -> log.msg != null && log.msg.contains(marker)));
        WebView view = ReflectionHelpers.getField(owner.get(), "viewer");
        assertFalse(view.getSettings().getDomStorageEnabled());
        assertFalse(view.isSaveEnabled());
        assertFalse(view.getUrl().contains(marker));
    }

    @Test public void teardownClearsInputAndRevokesThePort() {
        open();
        shadowOf(owner.get().getSystemService(android.app.KeyguardManager.class)).setIsDeviceSecure(false);
        send("credential-request:VNC");
        View form = prompt();
        CheckBox save = form.findViewWithTag("desktop_save");
        assertFalse(save.isEnabled());
        EditText password = form.findViewWithTag("desktop_password");
        password.setText("sample");
        owner.close();
        owner = null;
        assertEquals(0,password.length());
        assertTrue(ports[0].isClosed());
    }
}
