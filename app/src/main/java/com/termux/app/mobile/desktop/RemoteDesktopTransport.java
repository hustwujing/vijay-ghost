package com.termux.app.mobile.desktop;

import android.view.View;

import com.termux.app.mobile.desktop.credential.DesktopCredentialController;
import com.termux.app.mobile.desktop.credential.DesktopCredentialLease;
import com.termux.app.mobile.desktop.credential.DesktopCredentialScope.MacAuth;
import com.termux.app.mobile.runtime.DesktopStatusProtocol.Failure;

import java.util.function.Consumer;

/** One UI-thread transport generation. No protocol strings or remote messages cross this boundary. */
interface RemoteDesktopTransport extends AutoCloseable {
    enum Event { CONNECTING, AUTH_REQUIRED, AUTHENTICATED, DESKTOP_READY, FIRST_FRAME, LIVE, FAILED, CLOSED }

    /** Local tunnel problems are separate from Mac credential and device-proof failures. */
    enum LocalFailure {
        HOST_KEY_REJECTED("主机密钥未验证或已变化，请先在终端核实 Mac 主机身份。"),
        SSH_KEY_REJECTED("Mac 未接受手机登录密钥，请先在终端登录并完成公钥授权。"),
        SSH_POLICY("SSH 服务拒绝本次转发，请联系管理员确认转发策略。"),
        RELAY("手机 Relay 暂未连接，请回到首页检查通道状态。"),
        SSH_UNAVAILABLE("SSH 连接未建立，请检查 Mac 电源、远程登录和网络。"),
        VNC_SERVICE("无法访问屏幕共享，请在 Mac 的「系统设置 → 通用 → 共享」中开启屏幕共享。"),
        CLOSED("连接已断开，请检查网络和 Mac 共享状态后重试。");

        final String advice;
        LocalFailure(String advice) { this.advice = advice; }
    }

    interface CredentialReady {
        void ready(DesktopCredentialLease lease, String username, DesktopCredentialController.Failure failure);
    }

    interface Listener {
        default com.termux.app.mobile.desktop.log.DesktopSessionLog diagnostics() { return null; }
        void onEvent(long generation, Event event, Failure failure);
        void onLocalFailure(long generation, LocalFailure failure);
        default void onPreparationStep(long generation, DesktopProgress.Step step) {}
        default void onViewerReady(long generation) {}
        default void recoveredFrame(long token) {}
        default void connectivity(long token, boolean connected) {}
        default void onClipboard(long generation, String value) {}
        default void onDetails(long generation) {}
        void requestCredential(long generation, String attempt, MacAuth auth, CredentialReady callback);
        boolean credentialResult(long generation, DesktopCredentialLease lease, boolean accepted);
    }

    View view();
    default boolean hasDetailsAction() { return false; }
    void start(Listener listener);
    default void clipboard(String value) {}
    /** UI thread only. False once any authentication response could be in flight. */
    default boolean beforeAuthenticationProof() { return false; }
    default void prioritizeHandshake(boolean active) {}
    /** Retain only the authenticated screen sharing connection after input has drained. */
    default boolean holdLogin() { return false; }
    default boolean holdingLogin() { return false; }
    void setInputEnabled(boolean enabled);
    default void restoreKeyboard() {}
    void clearInputState();
    /** Called after disabling native input. Null means the old page could not quiesce. */
    default void clearForHandoff(Consumer<DesktopViewport> viewport) { viewport.accept(null); }
    /** Prepare the page while native dispatch is disabled. Null retains current page geometry. */
    default void resumeForHandoff(DesktopViewport viewport, Consumer<Boolean> ready) { ready.accept(false); }
    /** Stop media and signaling now. Retain only a rendered cover until close(). */
    default void freezeFrame(Consumer<Boolean> result) { result.accept(false); }
    @Override void close();

    /** The VNC error page can still offer diagnostics after all session resources are closed. */
    default void detach() {}
}
