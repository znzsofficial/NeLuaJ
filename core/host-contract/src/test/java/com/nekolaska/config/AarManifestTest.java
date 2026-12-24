package com.nekolaska.config;

import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class AarManifestTest {
    private static final String START = "<manifest package='demo.lib' xmlns:a='http://schemas.android.com/apk/res/android'>";
    private static final String CAMERA = "<uses-permission a:name='android.permission.CAMERA'/>";
    private static final String ACTIVITY = "<activity a:name='.Page' a:exported='false'/>";

    private static byte[] xml(String body) {
        return (START + body + "</manifest>").getBytes(UTF_8);
    }

    private static byte[] aar(String body) throws IOException {
        return archive("AndroidManifest.xml", xml(body));
    }

    private static byte[] archive(String name, byte[] content) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(content);
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    @Test public void maximumSdkRequirementAndPermissionUnionNeverChangeTheProject() throws IOException {
        var inputs = Map.of("libs/a.aar", aar("<uses-sdk a:minSdkVersion='30'/>" + CAMERA),
                "libs/b.aar", aar("<uses-sdk a:minSdkVersion='23'/>" + CAMERA
                        + "<uses-permission a:name='android.permission.INTERNET'/>"));
        var result = ProjectLibraries.read(inputs, () -> false).manifest();
        var granted = Set.of("android.permission.CAMERA");
        assertEquals(30, result.minSdk());
        assertEquals(Set.of("android.permission.CAMERA", "android.permission.INTERNET"), result.permissions());
        assertThrows(IOException.class, () -> result.check(29, granted));
        assertThrows(IOException.class, () -> result.check(30, Set.of()));
        result.check(30, granted);
        assertThrows(UnsupportedOperationException.class, () -> result.permissions().clear());
    }

    @Test public void resolvesPrivateComponentsInTheLibraryPackageAndChecksInventory() throws IOException {
        String body = "<application>" + ACTIVITY + "<service a:name='Jobs' a:exported='false'/>"
                + "<receiver a:name='vendor.events.Listener$Nested' a:exported='false'/></application>";
        var model = AarManifest.parse(xml(body));
        assertEquals(List.of(new AarManifest.Component("activity", "demo.lib.Page"),
                new AarManifest.Component("service", "demo.lib.Jobs"),
                new AarManifest.Component("receiver", "vendor.events.Listener$Nested")), model.components());
        model.verifyClasses(Map.of(
                "demo.lib.Page", new AarManifest.ClassInfo("demo.lib.Base", 1, true),
                "demo.lib.Base", new AarManifest.ClassInfo("android.app.Activity", 0x400, false),
                "demo.lib.Jobs", new AarManifest.ClassInfo("android.app.Service", 1, true),
                "vendor.events.Listener$Nested", new AarManifest.ClassInfo("android.content.BroadcastReceiver", 1, true)));
        assertThrows(UnsupportedOperationException.class, () -> model.components().clear());
        var one = aar(body);
        var missing = assertThrows(IOException.class, () -> ProjectLibraries.read(Map.of("libs/a.aar", one), () -> false));
        assertTrue(missing.getMessage().contains("demo.lib.Page"));
        var inputs = Map.of("libs/a.aar", one, "libs/b.aar", aar("<application>" + ACTIVITY + "</application>"));
        assertTrue(assertThrows(IOException.class, () -> ProjectLibraries.read(inputs, () -> false))
                .getMessage().contains("冲突"));
    }

    @Test public void libraryTargetDoesNotOverrideTheApplicationTarget() throws IOException {
        var manifest = AarManifest.parse(xml("<uses-sdk a:minSdkVersion='26' a:targetSdkVersion='36'/>"));
        assertEquals(26, manifest.minSdk());
        manifest.check(26, java.util.Set.of());
    }

    @Test public void olderReleaseMetadataAndExplicitDefaultsAreNotAdditionalRequirements() throws IOException {
        String xml = START.replace(">", " a:versionName='1.0' a:versionCode='42'>") +
                "<uses-sdk a:targetSdkVersion='30'/><application>" + ACTIVITY.replace("/>", " a:enabled='true'/>") +
                "</application></manifest>";
        var parsed = AarManifest.parse(xml.getBytes(UTF_8));
        assertEquals(1, parsed.minSdk());
        assertEquals(List.of(new AarManifest.Component("activity", "demo.lib.Page")), parsed.components());
        assertThrows(IOException.class, () -> AarManifest.parse(xml.replace("'true'", "'false'").getBytes(UTF_8)));
    }

    // Minimal JVM class with a constructor invoking super(). Neither Android SDK nor class loading is involved.
    private static byte[] page(String parent, int access, int constructor) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeInt(0xcafebabe); out.writeInt(52);
        out.writeShort(10);
        out.writeByte(1); out.writeUTF("demo/lib/Page");
        out.writeByte(7); out.writeShort(1);
        out.writeByte(1); out.writeUTF(parent);
        out.writeByte(7); out.writeShort(3);
        out.writeByte(1); out.writeUTF("<init>");
        out.writeByte(1); out.writeUTF("()V");
        out.writeByte(1); out.writeUTF("Code");
        out.writeByte(12); out.writeShort(5); out.writeShort(6);
        out.writeByte(10); out.writeShort(4); out.writeShort(8);
        out.writeShort(access); out.writeShort(2); out.writeShort(4);
        out.writeInt(0); out.writeShort(1);
        out.writeShort(constructor); out.writeShort(5); out.writeShort(6); out.writeShort(1);
        out.writeShort(7); out.writeInt(17);
        out.writeShort(1); out.writeShort(1); out.writeInt(5);
        out.write(new byte[]{42, (byte) 183, 0, 9, (byte) 177});
        out.writeInt(0); out.writeShort(0);
        return archive("demo/lib/Page.class", bytes.toByteArray());
    }

    @Test public void componentShapeIsCheckedAgainstActualClassBytesAcrossArchives() throws IOException {
        String parent = "android/app/Activity";
        var library = aar("<application>" + ACTIVITY + "</application>");
        ProjectLibraries.read(Map.of("libs/ui.aar", library, "libs/page.jar", page(parent, 33, 1)), () -> false);
        for (byte[] invalid : List.of(page(parent, 32, 1), page(parent, 0x421, 1), page(parent, 33, 2),
                page(parent, 33, 9), page("android/app/Service", 33, 1), page("demo/lib/Page", 33, 1),
                page("missing/Parent", 33, 1))) {
            var error = assertThrows(IOException.class, () -> ProjectLibraries.read(
                    Map.of("libs/ui.aar", library, "libs/page.jar", invalid), () -> false));
            assertTrue(error.getMessage(), error.getMessage().contains("demo.lib.Page"));
        }
    }

    @Test public void rejectsUnsupportedSemanticsSpoofedAttributesAndExpansion() {
        for (String body : List.of(
                "<application a:name='.App'/>", "<application/><application/>",
                "<uses-sdk a:minSdkVersion='26'/><uses-sdk a:minSdkVersion='27'/>",
                "<uses-sdk a:minSdkVersion='26' a:targetSdkVersion='preview'/>",
                "<uses-permission a:name='android.permission.CAMERA' a:maxSdkVersion='29'/>",
                "<uses-permission a:name='&#36;{applicationId}.CAMERA'/>",
                "<uses-permission xmlns:a='urn:spoof' a:name='android.permission.CAMERA'/>",
                "<application/><uses-permission a:name='android.permission.CAMERA'>" + ACTIVITY + "</uses-permission>",
                "<?directive proceed?>", "<unknown/>"))
            assertThrows(body, IOException.class, () -> AarManifest.parse(xml(body)));
        for (String component : List.of(ACTIVITY.replace("false", "true"), ACTIVITY.replace("a:exported='false'", ""),
                ACTIVITY.replace("activity", "provider"), ACTIVITY.replace(".Page", "com.nekolaska.Host"),
                ACTIVITY.replace(".Page", "&#36;{applicationId}.Page"), ACTIVITY.replace(".Page", "@string/page"),
                ACTIVITY.replace("/>", " a:process=':other'/>"), ACTIVITY.replace("/>", "><intent-filter/></activity>")))
            assertThrows(component, IOException.class, () -> AarManifest.parse(xml("<application>" + component + "</application>")));
        assertThrows(IOException.class, () -> AarManifest.parse(new byte[65537]));
        assertThrows(IOException.class, () -> AarManifest.parse("<!DOCTYPE manifest><manifest/>".getBytes(UTF_8)));
        assertThrows(IOException.class, () -> AarManifest.parse(new byte[]{(byte) 0xff}));
    }
}
