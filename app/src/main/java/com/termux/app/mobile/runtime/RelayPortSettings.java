package com.termux.app.mobile.runtime;

import android.content.Context;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;

/** A zero preference means dynamic. The live port is stored separately by phone-tunnel. */
public final class RelayPortSettings {
    public enum Result { SAVED, PAUSED, NOT_READY, OFFLINE, UNAVAILABLE, VERIFY_FAILED, ERROR }

    public static int parse(boolean fixed,String input) {
        if (!fixed) return 0;
        String value=input.trim();
        if (!value.matches("[1-9][0-9]{0,4}") || Integer.parseInt(value)>65535)
            throw new IllegalArgumentException("请输入 1 至 65535 的端口号");
        return Integer.parseInt(value);
    }

    public static Result apply(Context context,int requested) {
        synchronized (RelayConnectionLock.INSTANCE) {
            try {
                if (RelayTunnelService.isPaused(context)) return Result.PAUSED;
                OnboardingStateRepository repository=new OnboardingStateRepository(context);
                OnboardingState state=repository.load();
                if (!state.isComplete() || !RuntimeReadiness.isReady()) return Result.NOT_READY;
                RuntimeProvisioner runtime=new RuntimeProvisioner(context);
                runtime.provision();
                runtime.configureRelay(state.getAccount());
                if (!new RelayAuthenticator(context).isConnected()) return Result.OFFLINE;
                if (requested==state.getRelayPort()) {
                    RelayHealthProbe.Snapshot live=new RelayHealthProbe().check();
                    if(live.state==RelayHealthProbe.State.HEALTHY && (requested==0 || live.port==requested))
                        return Result.SAVED;
                }
                int code=runtime.applyPort(requested);
                if(code==69)return Result.OFFLINE;
                if(code==73)return Result.UNAVAILABLE;
                if(code==74)return Result.VERIFY_FAILED;
                if(code!=0)return Result.ERROR;
                runtime.configure(state.getAccount(),requested);
                repository.setRelayPort(requested);
                return Result.SAVED;
            } catch(RuntimeException failure) {return Result.ERROR;}
        }
    }
}
