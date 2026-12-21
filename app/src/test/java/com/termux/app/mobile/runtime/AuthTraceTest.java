package com.termux.app.mobile.runtime;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.nio.file.Files;
public class AuthTraceTest {
    @Test public void verificationStagesAreIsolatedAndFinalResultWins() throws Exception {
        File file=tmp.newFile();
        AuthTrace manual=new AuthTrace(file);
        manual.record("started");
        manual.record("otp_submitted");
        manual.record("authenticated");
        AuthTrace background=new AuthTrace(file);
        background.record("started");
        background.record("password_rejected");
        Assert.assertFalse(manual.progress().contains("password_rejected"));
        Assert.assertFalse(manual.progress().contains("authenticated"));
        Assert.assertTrue(manual.progress().contains("otp_submitted"));
        Assert.assertFalse(manual.finished(false).contains("authenticated"));
        Assert.assertTrue(manual.finished(true).contains("authenticated"));
        Assert.assertTrue(new AuthTrace(file).finished(true).contains("authenticated"));
        Assert.assertFalse(new AuthTrace(file).progress().contains("otp_submitted"));
    }
    @Rule public TemporaryFolder tmp=new TemporaryFolder();
    @Test public void onlyFixedStagesCanEnterDiagnosticFile() throws Exception {
        File file=tmp.newFile();AuthTrace trace=new AuthTrace(file);
        trace.record("started");trace.record("password_prompt");trace.record("secret-value");trace.record("auth_rejected");
        String stored=new String(Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.UTF_8);
        Assert.assertFalse(stored.contains("secret-value"));Assert.assertTrue(stored.contains("password_prompt"));
        Assert.assertTrue(AuthTrace.read(file).contains("认证未通过"));
    }
}
