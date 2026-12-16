package com.termux.app.mobile.runtime;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.nio.file.Files;
public class AuthTraceTest {
    @Rule public TemporaryFolder tmp=new TemporaryFolder();
    @Test public void onlyFixedStagesCanEnterDiagnosticFile() throws Exception {
        File file=tmp.newFile();AuthTrace trace=new AuthTrace(file);
        trace.record("started");trace.record("password_prompt");trace.record("secret-value");trace.record("auth_rejected");
        String stored=new String(Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.UTF_8);
        Assert.assertFalse(stored.contains("secret-value"));Assert.assertTrue(stored.contains("password_prompt"));
        Assert.assertTrue(AuthTrace.read(file).contains("认证未通过"));
    }
}
