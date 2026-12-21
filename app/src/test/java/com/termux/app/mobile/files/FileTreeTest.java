package com.termux.app.mobile.files;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.util.*;
import java.util.stream.Collectors;

public class FileTreeTest {
    static SftpClient.Entry entry(String name) throws IOException {
        boolean dir = name.endsWith("/");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(5);
        out.writeLong(1258240);
        out.writeInt(dir ? 0040000 : 0100000);
        return new SftpClient.Entry(dir ? name.substring(0,name.length()-1) : name,
                new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
    }

    private final FileTree tree = new FileTree();
    private List<String> visible() {
        return tree.rows().stream().map(r -> r.path).collect(Collectors.toList());
    }

    @Test public void expandSiblingsSelectSameNameAndCollapse() throws Exception {
        tree.loaded("",Arrays.asList(entry("z.txt"),entry("B/"),entry(".git/"),entry("a/")));
        assertEquals(Arrays.asList("a/","B/","z.txt"),visible());
        tree.toggle("a/");
        tree.loaded("a/",Arrays.asList(entry("same.pdf"),entry("sub/")));
        tree.toggle("a/sub/");
        tree.loaded("a/sub/",Arrays.asList(entry("same.pdf")));
        tree.toggle("a/sub/same.pdf");
        tree.toggle("B/");
        tree.loaded("B/",Arrays.asList(entry("same.pdf")));
        tree.toggle("B/same.pdf");
        assertEquals(Arrays.asList("a/","a/sub/","a/sub/same.pdf","a/same.pdf","B/","B/same.pdf","z.txt"),visible());
        tree.toggle("a/");
        assertEquals("B/",tree.folder);
        assertEquals(Arrays.asList("a/","B/","B/same.pdf","z.txt"),visible());
        assertEquals(Arrays.asList("a/sub/same.pdf","B/same.pdf"),new ArrayList<>(tree.selected));
        assertEquals("a/sub/",FileTree.parent("a/sub/same.pdf"));
        assertEquals("same.pdf",FileTree.leaf("B/same.pdf"));
        tree.loaded("",Arrays.asList(entry("B/")));
        assertEquals(Collections.singleton("B/same.pdf"),tree.selected);
    }

    @Test public void permissionGuidanceIsScopedAndClearsOnRetry() throws Exception {
        tree.loaded("",Arrays.asList(entry("Downloads/"),entry("Vijay-Transfer/")));
        tree.toggle("Downloads/");
        tree.denied("Downloads/");
        assertTrue(tree.permissionDenied("Downloads/"));
        assertTrue(tree.rows().get(1).note.contains("权限"));
        assertTrue(tree.hasTransferFolder());
        assertTrue(FileTree.protectedFolder("Downloads/child/"));
        assertFalse(FileTree.protectedFolder("backup/Downloads/"));
        assertFalse(FileTree.protectedFolder("Downloads-old/"));
        tree.loading("Downloads/");
        assertFalse(tree.permissionDenied("Downloads/"));
        tree.failed("Downloads/","网络断开");
        assertFalse(tree.permissionDenied("Downloads/"));
        tree.loaded("",Arrays.asList(entry("Vijay-Transfer")));
        assertFalse(tree.hasTransferFolder());
    }

    @Test public void emptyRetryHiddenAndDeletion() throws Exception {
        tree.loaded("",Arrays.asList(entry(".file"),entry("docs/")));
        tree.showHidden=true;
        assertTrue(visible().contains(".file"));
        tree.toggle("docs/");
        tree.failed("docs/","拒绝访问");
        assertEquals("拒绝访问",tree.rows().get(1).note);
        tree.loaded("docs/",Collections.emptyList());
        assertEquals("空文件夹",tree.rows().get(1).note);
        tree.loaded("",Collections.emptyList());
        assertEquals("",tree.folder);
        assertFalse(tree.expanded.contains("docs/"));
    }
}
