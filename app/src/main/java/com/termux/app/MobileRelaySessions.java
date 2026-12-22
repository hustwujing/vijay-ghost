package com.termux.app;

import com.termux.terminal.TerminalSession;
import java.util.Map;
import java.util.WeakHashMap;

/** Process-local identities; sessions cannot survive the owning app process. */
public final class MobileRelaySessions {
    private static final Map<TerminalSession,String> identities=new WeakHashMap<>();
    private MobileRelaySessions(){}
    public static synchronized boolean running(String identity){
        for(Map.Entry<TerminalSession,String> row:identities.entrySet()){
            TerminalSession session=row.getKey();
            if(session!=null&&session.isRunning()&&row.getValue().equals(identity))return true;
        }
        return false;
    }
    public static synchronized String machine(TerminalSession session){
        String id=identities.get(session);
        if(id==null)return "";
        String[] parts=id.split("[|]",-1);
        return parts.length==5?parts[1]:"";
    }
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
