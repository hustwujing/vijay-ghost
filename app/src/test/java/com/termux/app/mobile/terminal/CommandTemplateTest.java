package com.termux.app.mobile.terminal;
import org.junit.Test;
import java.util.regex.Matcher;
import static org.junit.Assert.*;

public class CommandTemplateTest {
    @Test public void onlyBoundedNamedSlotsAreExpanded(){
        Matcher slots=TerminalProductivity.PARAM.matcher("git log -- {{文件}} {{branch_name}} {{bad key}}");
        assertTrue(slots.find());assertEquals("文件",slots.group(1));
        assertTrue(slots.find());assertEquals("branch_name",slots.group(1));
        assertFalse(slots.find());
    }
}
