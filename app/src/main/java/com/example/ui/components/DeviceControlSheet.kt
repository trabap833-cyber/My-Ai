package com.example.ui.components

import android.accessibilityservice.AccessibilityService
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.actions.DeviceAction
import com.example.actions.DevicePermissionStatus
import com.example.actions.MediaCommand
import com.example.actions.ScrollDirection
import com.example.ui.theme.ElectricBlue
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.NeonCyan

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MobileDeviceControlSheet(
    permissionStatus: DevicePermissionStatus,
    onDismiss: () -> Unit,
    onRequestAction: (DeviceAction) -> Unit,
    onOpenAppPermissions: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit
) {
    var customAppQuery by remember { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag("mobile_device_control_sheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.PhoneAndroid,
                    contentDescription = null,
                    tint = NeonCyan,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Mobile Device Control",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Every device action asks your explicit confirmation first",
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )
                }
            }

            // Permission & Scope Status Card
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        1.dp,
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                        RoundedCornerShape(14.dp)
                    )
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Security,
                            contentDescription = null,
                            tint = ElectricBlue,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Active Permissions",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PermissionBadge("Microphone", permissionStatus.microphoneGranted)
                        PermissionBadge("Camera", permissionStatus.cameraGranted)
                        PermissionBadge("Contacts", permissionStatus.contactsGranted)
                        PermissionBadge("Accessibility", permissionStatus.accessibilityEnabled)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onOpenAppPermissions,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("manage_app_permissions_button")
                        ) {
                            Text("Manage / Revoke Permissions", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onOpenAccessibilitySettings,
                            modifier = Modifier.testTag("sheet_accessibility_settings_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AccessibilityNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Accessibility")
                        }
                    }
                }
            }

            // Open Installed App
            Text(
                text = "Launch Installed App",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = customAppQuery,
                    onValueChange = { customAppQuery = it },
                    placeholder = { Text("App name (e.g. YouTube, Chrome)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("device_control_app_input")
                )
                Button(
                    onClick = {
                        val query = customAppQuery.trim()
                        if (query.isNotEmpty()) {
                            onDismiss()
                            onRequestAction(DeviceAction.OpenApp(appQuery = query))
                        }
                    },
                    enabled = customAppQuery.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ElectricBlue,
                        contentColor = Color.White
                    ),
                    modifier = Modifier
                        .height(52.dp)
                        .testTag("device_control_launch_app_button")
                ) {
                    Text("Open")
                }
            }

            // System Settings & Camera
            Text(
                text = "Android Settings & Tools",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                ControlActionChip(Icons.Filled.Wifi, "Wi-Fi") {
                    onDismiss()
                    onRequestAction(DeviceAction.OpenSettings("Wi-Fi Settings", Settings.ACTION_WIFI_SETTINGS))
                }
                ControlActionChip(Icons.Filled.Bluetooth, "Bluetooth") {
                    onDismiss()
                    onRequestAction(DeviceAction.OpenSettings("Bluetooth Settings", Settings.ACTION_BLUETOOTH_SETTINGS))
                }
                ControlActionChip(Icons.Filled.Brightness6, "Display") {
                    onDismiss()
                    onRequestAction(DeviceAction.OpenSettings("Display Settings", Settings.ACTION_DISPLAY_SETTINGS))
                }
                ControlActionChip(Icons.AutoMirrored.Filled.VolumeUp, "Sound") {
                    onDismiss()
                    onRequestAction(DeviceAction.OpenSettings("Sound Settings", Settings.ACTION_SOUND_SETTINGS))
                }
                ControlActionChip(Icons.Filled.LocationOn, "Location") {
                    onDismiss()
                    onRequestAction(DeviceAction.OpenSettings("Location Settings", Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }
                ControlActionChip(Icons.Filled.BatteryChargingFull, "Battery") {
                    onDismiss()
                    onRequestAction(DeviceAction.OpenSettings("Battery Saver", Settings.ACTION_BATTERY_SAVER_SETTINGS))
                }
                ControlActionChip(Icons.Filled.CameraAlt, "Camera") {
                    onDismiss()
                    onRequestAction(DeviceAction.OpenCamera)
                }
                ControlActionChip(Icons.Filled.FlashlightOn, "Flashlight") {
                    onDismiss()
                    onRequestAction(DeviceAction.ToggleFlashlight(turnOn = null))
                }
                ControlActionChip(Icons.Filled.Settings, "All Settings") {
                    onDismiss()
                    onRequestAction(DeviceAction.OpenSettings("Android Settings", Settings.ACTION_SETTINGS))
                }
            }

            // Native Media & Volume Controls
            Text(
                text = "Media & Volume Controls",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                ControlActionChip(Icons.Filled.PlayArrow, "Play / Pause") {
                    onDismiss()
                    onRequestAction(DeviceAction.MediaControl(MediaCommand.PLAY_PAUSE))
                }
                ControlActionChip(Icons.Filled.SkipNext, "Next Track") {
                    onDismiss()
                    onRequestAction(DeviceAction.MediaControl(MediaCommand.NEXT))
                }
                ControlActionChip(Icons.Filled.SkipPrevious, "Previous") {
                    onDismiss()
                    onRequestAction(DeviceAction.MediaControl(MediaCommand.PREVIOUS))
                }
                ControlActionChip(Icons.AutoMirrored.Filled.VolumeUp, "Volume +") {
                    onDismiss()
                    onRequestAction(DeviceAction.MediaControl(MediaCommand.VOLUME_UP))
                }
                ControlActionChip(Icons.AutoMirrored.Filled.VolumeDown, "Volume -") {
                    onDismiss()
                    onRequestAction(DeviceAction.MediaControl(MediaCommand.VOLUME_DOWN))
                }
            }

            // Accessibility Controls (Clearly marked if Accessibility Service is required)
            Text(
                text = "Screen & Navigation Controls" + if (permissionStatus.accessibilityEnabled) " (Active)" else " (Requires Accessibility)",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                ControlActionChip(Icons.Filled.Visibility, "Read Screen") {
                    onDismiss()
                    onRequestAction(DeviceAction.ReadScreenContent)
                }
                ControlActionChip(Icons.Filled.Home, "Go Home") {
                    onDismiss()
                    onRequestAction(
                        DeviceAction.AccessibilityNavigation(
                            "Go to Android Home Screen",
                            AccessibilityService.GLOBAL_ACTION_HOME
                        )
                    )
                }
                ControlActionChip(Icons.AutoMirrored.Filled.ArrowBack, "Go Back") {
                    onDismiss()
                    onRequestAction(
                        DeviceAction.AccessibilityNavigation(
                            "Press Android Back Button",
                            AccessibilityService.GLOBAL_ACTION_BACK
                        )
                    )
                }
                ControlActionChip(Icons.Filled.Notifications, "Notifications") {
                    onDismiss()
                    onRequestAction(
                        DeviceAction.AccessibilityNavigation(
                            "Open Notifications Panel",
                            AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                        )
                    )
                }
                ControlActionChip(Icons.Filled.OpenInBrowser, "Scroll Down") {
                    onDismiss()
                    onRequestAction(DeviceAction.ScrollScreen(ScrollDirection.DOWN))
                }
            }

            Text(
                text = "Native Android Note: Standard Android OS prevents third-party apps from silently toggling Wi-Fi/Bluetooth radios or controlling external PCs without user action, so MY AI opens the official system settings screens and requires your confirmation before every control.",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            )

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun PermissionBadge(label: String, granted: Boolean) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (granted) {
            EmeraldSuccess.copy(alpha = 0.18f)
        } else {
            MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)
        }
    ) {
        Text(
            text = if (granted) "$label: Granted" else "$label: Off",
            style = MaterialTheme.typography.labelSmall.copy(
                color = if (granted) EmeraldSuccess else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold
            ),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun ControlActionChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .border(
                1.dp,
                MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                RoundedCornerShape(12.dp)
            )
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = NeonCyan,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}
