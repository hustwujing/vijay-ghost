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

    interface CredentialReady {
        void ready(DesktopCredentialLease lease, String username, DesktopCredentialController.Failure failure);
    }

    interface Listener {
        void onEvent(long generation, Event event, Failure failure);
        default void onViewerReady(long generation) {}
        default void onDetails(long generation) {}
        void requestCredential(long generation, String attempt, MacAuth auth, CredentialReady callback);
        boolean credentialResult(long generation, DesktopCredentialLease lease, boolean accepted);
    }

    View view();
    default boolean hasDetailsAction() { return false; }
    void start(Listener listener);
    void setInputEnabled(boolean enabled);
    void clearInputState();
    /** Stop media and signaling now. Retain only a rendered cover until close(). */
    default void freezeFrame(Consumer<Boolean> result) { result.accept(false); }
    @Override void close();

    /** The VNC error page can still offer diagnostics after all session resources are closed. */
    default void detach() {}
}
