package com.termux.app.mobile.runtime;

import com.termux.shared.termux.TermuxConstants;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Public health metadata only. Never decrypts credentials or changes a tunnel. */
public final class RelayHealthProbe {
    public enum State { CHECKING, OFFLINE, PARTIAL, HEALTHY, RUNTIME_UNAVAILABLE }
    public enum Session { PRESENT, MISSING, UNKNOWN }
    public static final class Snapshot {
        public final State state;
        public final Session session;
        public final int port;
        public final long checkedAt;
        public final String reason;
        public Snapshot(State state, int port) {
            this(state,port,state==State.RUNTIME_UNAVAILABLE?"runtime_missing":state==State.HEALTHY?"verified":"relay_unavailable");
        }
        public Snapshot(State state,int port,String reason) {
            this(state,port,reason,state==State.HEALTHY ? Session.PRESENT :
                state==State.OFFLINE ? Session.MISSING : Session.UNKNOWN);
        }
        private Snapshot(State state,int port,String reason,Session session) {
            this.session=session;
            this.state = state;
            this.port = port;
            this.reason = safeReason(reason);
            this.checkedAt = System.currentTimeMillis();
        }
        public String sessionLabel() {
            return session==Session.PRESENT ? "已建立" : session==Session.MISSING ? "未建立" : "待确认";
        }
    }

    public static Snapshot parse(String json) {
        try {
            JSONObject data = new JSONObject(json);
            int port = data.optInt("port", 0);
            if (port < 0 || port > 65535) return new Snapshot(State.PARTIAL, 0);
            String state = data.optString("state");
            if ("runtime_unavailable".equals(state)) return new Snapshot(State.RUNTIME_UNAVAILABLE, 0);
            if ("healthy".equals(state) && port > 0 && "verified".equals(data.optString("reason")))
                return new Snapshot(State.HEALTHY, port,"verified");
            if ("offline".equals(state)) return new Snapshot(State.OFFLINE,port,data.optString("reason"));
            Session session = "partial".equals(state) && Boolean.TRUE.equals(data.opt("master")) ?
                Session.PRESENT : Session.UNKNOWN;
            return new Snapshot(State.PARTIAL,port,data.optString("reason"),session);
        } catch (Exception invalid) { return new Snapshot(State.PARTIAL, 0); }
    }

    private static String safeReason(String reason) {
        if(reason==null)return "unknown";
        switch(reason){case "runtime_missing":case "verified":case "relay_unavailable":case "port_unavailable":case "forward_unavailable":case "verification_failed":case "timeout":case "listener_start_failed":return reason;default:return "unknown";}
    }

    public Snapshot check() {
        Process process = null;
        try {
            File command = new File(TermuxConstants.TERMUX_HOME_DIR, ".local/bin/relay-health");
            if (!RuntimeReadiness.isReady()) return new Snapshot(State.RUNTIME_UNAVAILABLE, 0);
            if(new File(TermuxConstants.TERMUX_HOME_DIR,".local/state/mobile-relay/listener-error").isFile())
                return new Snapshot(State.PARTIAL,0,"listener_start_failed");
            if (!command.isFile()) return new Snapshot(State.OFFLINE, 0);
            ProcessBuilder builder = new ProcessBuilder(command.getAbsolutePath()).redirectErrorStream(true);
            builder.environment().putAll(RuntimeProvisioner.termuxCommandEnvironment());
            process = builder.start();
            process.getOutputStream().close();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(11);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            InputStream input = process.getInputStream();
            byte[] buffer = new byte[1024];
            while (System.nanoTime() < deadline) {
                while (input.available() > 0) {
                    int read = input.read(buffer);
                    if (read < 0) break;
                    if (bytes.size() + read > 4096) return new Snapshot(State.PARTIAL, 0);
                    bytes.write(buffer, 0, read);
                }
                try {
                    if (process.exitValue() != 0) return new Snapshot(State.PARTIAL, 0);
                    // Drain the final bytes after exit as well.
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        if (bytes.size() + read > 4096) return new Snapshot(State.PARTIAL, 0);
                        bytes.write(buffer, 0, read);
                    }
                    return parse(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
                } catch (IllegalThreadStateException running) { Thread.sleep(80); }
            }
        } catch (Exception unavailable) {
            if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
        } finally { if (process != null) process.destroy(); }
        return new Snapshot(State.PARTIAL, 0);
    }
}
