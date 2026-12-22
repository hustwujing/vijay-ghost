package com.termux.app.mobile.runtime;

import com.termux.terminal.TerminalEmulator;
import java.util.Locale;

/** Inspect only the new session's visible prompt. No scrollback, clipboard, or command input. */
final class BastionPrompt {
    static boolean visible(TerminalEmulator terminal,String host){
        if(terminal==null||host==null||host.isEmpty())return false;
        int cursor=terminal.getCursorRow();
        String rows=terminal.getScreen().getSelectedText(0,Math.max(0,cursor-5),
            terminal.mColumns-1,cursor,true);
        return matches(rows,host);
    }

    static boolean matches(String text,String host){
        if(host.isEmpty()||host.length()>128)return false;
        String line=text.replace("\r","").replace("\n","").toLowerCase(Locale.ROOT).trim();
        int last=line.lastIndexOf("@"+host.toLowerCase(Locale.ROOT));
        if(last<1||!Character.isLetterOrDigit(line.charAt(last-1)))return false;
        int end=last+host.length()+1;
        if(end>=line.length())return false;
        if(line.charAt(end)=='.'){
            while(end<line.length()&&isHostPart(line.charAt(end)))end++;
        }
        if(end>=line.length()||": ]".indexOf(line.charAt(end))<0)return false;
        String tail=line.substring(end);
        return tail.length()<=200 && "#$%❯➜".indexOf(tail.charAt(tail.length()-1))>=0;
    }

    private static boolean isHostPart(char c){
        return Character.isLetterOrDigit(c)||c=='.'||c=='-'||c=='_';
    }
    private BastionPrompt(){}
}
