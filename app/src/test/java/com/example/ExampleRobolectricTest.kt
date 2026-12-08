package com.example

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.example.actions.DeviceAction
import com.example.actions.DeviceActionHandler
import com.example.actions.MyAiAccessibilityService
import com.example.firebase.AppCheckStatus
import com.example.firebase.configureAppCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("MY AI", appName)
  }

  @Test
  fun `firebase google sign-in and app check resources are wired cleanly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val webClientIdRes = context.resources.getIdentifier(
      "default_web_client_id",
      "string",
      context.packageName
    )
    assertTrue("default_web_client_id must be generated from google-services.json", webClientIdRes != 0)
    assertTrue(context.getString(webClientIdRes).endsWith(".apps.googleusercontent.com"))

    assertTrue(context.getString(R.string.firestore_database_id).isNotBlank())
    assertTrue(context.getString(R.string.recaptcha_site_key).isNotBlank())

    configureAppCheck(context, null)
    assertTrue(AppCheckStatus.isInitialized)
  }

  @Test
  fun `manifest declares required permissions and accessibility service`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val pkgInfo = context.packageManager.getPackageInfo(
      context.packageName,
      PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES
    )
    val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
    assertTrue(requested.contains(Manifest.permission.INTERNET))
    assertTrue(requested.contains(Manifest.permission.RECORD_AUDIO))
    assertTrue(requested.contains(Manifest.permission.CAMERA))

    val serviceNames = pkgInfo.services?.map { it.name }.orEmpty()
    assertTrue(serviceNames.contains(MyAiAccessibilityService::class.java.name))

    val status = DeviceActionHandler.getPermissionStatus(context)
    assertFalse(status.accessibilityEnabled)
    val proposal = DeviceActionHandler.buildProposal(context, DeviceAction.ReadScreenContent)
    assertTrue(proposal.requiresAccessibility)
    assertFalse(proposal.isAvailable)
    assertNotNull(ComponentName(context, MyAiAccessibilityService::class.java))
  }

  @Test
  fun `about section strings and developer portrait drawable are bundled`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals("Abdullah Cheema", context.getString(R.string.creator_name))
    assertEquals("03054337813", context.getString(R.string.creator_whatsapp))
    assertEquals(
      "This is my first AI assistant. Hope you like it!",
      context.getString(R.string.creator_bio_message)
    )
    assertNotNull(context.resources.getDrawable(R.drawable.img_creator_abdullah, context.theme))
  }
}
