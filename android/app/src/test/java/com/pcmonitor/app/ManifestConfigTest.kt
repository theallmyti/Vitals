package com.pcmonitor.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Plain HTTP is for debug builds only (a local backend on http://127.0.0.1:3210). Release builds
 * must be HTTPS-only, so the manifest takes the value from a build-type placeholder.
 * (Unit tests run with the app module as the working directory.)
 */
class ManifestConfigTest {

    @Test
    fun `manifest takes cleartext from the build type`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:usesCleartextTraffic=\"\${usesCleartextTraffic}\""))
    }

    @Test
    fun `predictive back is on`() {
        // Opt-in on SDK 35, the default from 36: the system back gesture shows where it goes.
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:enableOnBackInvokedCallback=\"true\""))
    }

    @Test
    fun `default is off and only debug turns it on`() {
        val gradle = File("build.gradle.kts").readText()
        val default = gradle.substringBefore("buildTypes {")
        val debug = gradle.substringAfter("debug {").substringBefore("}")
        assertTrue(default.contains("manifestPlaceholders[\"usesCleartextTraffic\"] = \"false\""))
        assertTrue(debug.contains("manifestPlaceholders[\"usesCleartextTraffic\"] = \"true\""))
        assertTrue(!gradle.substringAfter("release {").substringBefore("}").contains("\"true\""))
    }
}
