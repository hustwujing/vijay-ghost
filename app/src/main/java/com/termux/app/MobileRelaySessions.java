package com.termux.app;

import com.termux.terminal.TerminalSession;
import java.util.Map;
import java.util.WeakHashMap;

/** Process-local identities; sessions cannot survive the owning app process. */
final class MobileRelaySessions {
    private static final Map<TerminalSession,String> identities=new WeakHashMap<>();
    private MobileRelaySessions(){}
    static synchronized void remember(TerminalSession session,String identity){
        if(identity!=null&&!identity.isEmpty())identities.put(session,identity);
    }
    static synchronized TerminalSession find(Iterable<TerminalSession> sessions,String identity){
        if(identity==null||identity.isEmpty())return null;
        for(TerminalSession session:sessions)
            if(session.isRunning()&&identity.equals(identities.get(session)))return session;
        return null;
    }
}
