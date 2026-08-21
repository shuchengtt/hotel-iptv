package com.example.iptv.legacy;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.util.HashSet;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ManifestContractTest {
    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";

    @Test
    public void manifestUsesOnlyRequiredPermissionsAndExportsBootReceiver() throws Exception {
        File module = new File(System.getProperty("legacy.module.dir"));
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document document = factory.newDocumentBuilder().parse(
                new File(module, "src/main/AndroidManifest.xml"));

        Set<String> permissions = new HashSet<String>();
        NodeList permissionNodes = document.getElementsByTagName("uses-permission");
        for (int index = 0; index < permissionNodes.getLength(); index++) {
            permissions.add(((Element) permissionNodes.item(index))
                    .getAttributeNS(ANDROID_NS, "name"));
        }
        Set<String> expected = new HashSet<String>();
        expected.add("android.permission.INTERNET");
        expected.add("android.permission.ACCESS_NETWORK_STATE");
        expected.add("android.permission.RECEIVE_BOOT_COMPLETED");
        assertEquals(expected, permissions);

        NodeList receivers = document.getElementsByTagName("receiver");
        assertEquals(1, receivers.getLength());
        Element receiver = (Element) receivers.item(0);
        assertEquals(".boot.BootReceiver", receiver.getAttributeNS(ANDROID_NS, "name"));
        assertEquals("true", receiver.getAttributeNS(ANDROID_NS, "exported"));
        NodeList actions = receiver.getElementsByTagName("action");
        assertEquals(1, actions.getLength());
        assertEquals("android.intent.action.BOOT_COMPLETED",
                ((Element) actions.item(0)).getAttributeNS(ANDROID_NS, "name"));
        assertTrue(!permissions.contains("android.permission.READ_EXTERNAL_STORAGE"));
        assertTrue(!permissions.contains("android.permission.WRITE_EXTERNAL_STORAGE"));
    }
}
