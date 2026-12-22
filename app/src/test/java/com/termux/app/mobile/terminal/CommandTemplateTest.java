package com.termux.app.mobile.terminal;
import org.junit.Test;
import java.util.regex.Matcher;
import static org.junit.Assert.*;

public class CommandTemplateTest {
    @Test public void onlyBoundedNamedSlotsAreExpanded(){
        Matcher slots=TerminalProductivity.parameters("git log -- {{文件}} {{branch_name}} {{bad key}}");
        assertTrue(slots.find());assertEquals("文件",slots.group(1));
        assertTrue(slots.find());assertEquals("branch_name",slots.group(1));
        assertFalse(slots.find());
        assertFalse(TerminalProductivity.parameters("{{unterminated}").find());
        assertFalse(TerminalProductivity.parameters("{{x } }").find());
        assertFalse(TerminalProductivity.parameters("{{}}").find());
        assertTrue(TerminalProductivity.parameters("{{a.b_2-3}}").matches());
    }
}
