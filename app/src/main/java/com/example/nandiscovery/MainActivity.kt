package com.example.nandiscovery

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareSession
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.nandiscovery.ui.theme.NanDiscoveryTheme

class MainActivity : ComponentActivity() {

    // Core Wi-Fi Aware objects
    private lateinit var wifiAwareManager: WifiAwareManager
    private var awareSession: WifiAwareSession? = null
    private var publishSession: PublishDiscoverySession? = null
    private var subscribeSession: SubscribeDiscoverySession? = null

    // Model for discovered publishers
    data class PublisherInfo(
        val peerHandle: PeerHandle,
        val name: String
    )

    // State list so Compose will recompose when we update it
    private val discoveredPublishers = mutableStateListOf<PublisherInfo>()

    private val SERVICE_NAME = "com.example.nan_service"

    // Runtime permission launcher
    private val requestNanPermissionsLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) {
            // We don't auto-retry publish/subscribe here.
            // User can tap the button again after granting.
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val supportsWifiAware =
            packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)

        if (!supportsWifiAware) {
            // Show a message and disable NAN buttons
            Log.e("MainActivity", "Wi-Fi Aware not supported on this device")
            // e.g. setContent { "Device does not support Wi-Fi Aware" UI }
            return
        }

        wifiAwareManager =
            getSystemService(Context.WIFI_AWARE_SERVICE) as WifiAwareManager

        enableEdgeToEdge()
        setContent {
            NanDiscoveryTheme {
                var statusText by remember { mutableStateOf("Idle") }
                var isAwareAvailable by remember {
                    mutableStateOf(wifiAwareManager.isAvailable)
                }

                // Keep availability updated when the activity first loads
                LaunchedEffect(Unit) {
                    isAwareAvailable = wifiAwareManager.isAvailable
                }

                Scaffold(
                    modifier = Modifier.fillMaxSize()
                ) { innerPadding ->
                    MainScreen(
                        status = statusText,
                        isAwareAvailable = isAwareAvailable,
                        publishers = discoveredPublishers.map { it.name },
                        onEnableNan = {
                            enableNan { msg, available ->
                                statusText = msg
                                isAwareAvailable = available
                            }
                        },
                        onStartPublish = {
                            startPublish { msg ->
                                statusText = msg
                            }
                        },
                        onStartSubscribe = {
                            startSubscribe { msg ->
                                statusText = msg
                            }
                        },
                        onPublisherSelected = { index ->
                            val p = discoveredPublishers.getOrNull(index)
                            if (p != null) {
                                statusText = "Selected publisher: ${p.name}"
                                // Later: use p.peerHandle to send messages / connect
                            }
                        },
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        publishSession?.close()
        subscribeSession?.close()
        awareSession?.close()
    }

    // ------------------- Permission helpers -------------------

    private fun hasNanPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Android 13+
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.NEARBY_WIFI_DEVICES
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            // Android 12 and below
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun nanPermissionsForSdk(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    // ------------------- Wi-Fi Aware logic -------------------

    private fun enableNan(onStatus: (String, Boolean) -> Unit) {
        val supportsAware = packageManager.hasSystemFeature(
            PackageManager.FEATURE_WIFI_AWARE
        )

        if (!supportsAware) {
            onStatus("Device does NOT support Wi-Fi Aware (NAN).", false)
            return
        }

        if (!hasNanPermissions()) {
            onStatus("Requesting permissions for Wi-Fi Aware...", wifiAwareManager.isAvailable)
            requestNanPermissionsLauncher.launch(nanPermissionsForSdk())
            return
        }

        if (!wifiAwareManager.isAvailable) {
            onStatus("Wi-Fi Aware not available. Turn ON Wi-Fi + Location.", false)
            return
        }

        try {
            wifiAwareManager.attach(object : AttachCallback() {
                override fun onAttached(session: WifiAwareSession) {
                    awareSession = session
                    onStatus("Wi-Fi Aware attached. Ready to publish/subscribe.", true)
                }

                override fun onAttachFailed() {
                    onStatus("Failed to attach to Wi-Fi Aware.", wifiAwareManager.isAvailable)
                }
            }, null)
        } catch (se: SecurityException) {
            onStatus("SecurityException: missing permission for Wi-Fi Aware.", wifiAwareManager.isAvailable)
        }
    }

    private fun startPublish(onStatus: (String) -> Unit) {
        if (!hasNanPermissions()) {
            onStatus("Requesting permissions for Wi-Fi Aware...")
            requestNanPermissionsLauncher.launch(nanPermissionsForSdk())
            return
        }

        val session = awareSession
        if (session == null) {
            onStatus("Attach to Wi-Fi Aware first (Enable NAN).")
            return
        }

        val config = PublishConfig.Builder()
            .setServiceName(SERVICE_NAME)
            .setServiceSpecificInfo("Publisher1".toByteArray())
            .build()

        try {
            session.publish(config, object : DiscoverySessionCallback() {
                override fun onPublishStarted(session: PublishDiscoverySession) {
                    publishSession = session
                    onStatus("Publishing service: $SERVICE_NAME")
                }

                override fun onSessionTerminated() {
                    publishSession = null
                    onStatus("Publish session terminated.")
                }

                override fun onMessageReceived(peerHandle: PeerHandle, message: ByteArray) {
                    // Later: handle messages from subscriber here
                }
            }, null)
        } catch (se: SecurityException) {
            onStatus("SecurityException: missing permission when publishing.")
        }
    }

    private fun startSubscribe(onStatus: (String) -> Unit) {
        if (!hasNanPermissions()) {
            onStatus("Requesting permissions for Wi-Fi Aware...")
            requestNanPermissionsLauncher.launch(nanPermissionsForSdk())
            return
        }

        val session = awareSession
        if (session == null) {
            onStatus("Attach to Wi-Fi Aware first (Enable NAN).")
            return
        }

        discoveredPublishers.clear()

        val config = SubscribeConfig.Builder()
            .setServiceName(SERVICE_NAME)
            .build()

        try {
            session.subscribe(config, object : DiscoverySessionCallback() {
                override fun onSubscribeStarted(session: SubscribeDiscoverySession) {
                    subscribeSession = session
                    onStatus("Subscribing to service: $SERVICE_NAME")
                }

                override fun onSessionTerminated() {
                    subscribeSession = null
                    onStatus("Subscribe session terminated.")
                }

                override fun onServiceDiscovered(
                    peerHandle: PeerHandle,
                    serviceSpecificInfo: ByteArray,
                    matchFilter: List<ByteArray>
                ) {
                    val name = if (serviceSpecificInfo.isNotEmpty())
                        String(serviceSpecificInfo)
                    else
                        "Unknown publisher"

                    discoveredPublishers.add(PublisherInfo(peerHandle, name))
                    onStatus("Discovered publisher: $name")
                }

                override fun onMessageReceived(peerHandle: PeerHandle, message: ByteArray) {
                    // Later: handle messages from publisher here
                }
            }, null)
        } catch (se: SecurityException) {
            onStatus("SecurityException: missing permission when subscribing.")
        }
    }
}

// ------------------- UI Composables -------------------

@Composable
fun MainScreen(
    status: String,
    isAwareAvailable: Boolean,
    publishers: List<String>,
    onEnableNan: () -> Unit,
    onStartPublish: () -> Unit,
    onStartSubscribe: () -> Unit,
    onPublisherSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .padding(16.dp)
            .fillMaxSize()
    ) {
        Text(
            text = "Wi-Fi Aware available: $isAwareAvailable",
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            text = "Status: $status",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp, bottom = 16.dp)
        )

        Row(modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = onEnableNan,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 4.dp)
            ) {
                Text("Enable NAN")
            }
            Button(
                onClick = onStartPublish,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
            ) {
                Text("Start Publish")
            }
            Button(
                onClick = onStartSubscribe,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 4.dp)
            ) {
                Text("Start Subscribe")
            }
        }

        Text(
            text = "Discovered publishers:",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 24.dp, bottom = 8.dp)
        )

        LazyColumn {
            itemsIndexed(publishers) { index, name ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPublisherSelected(index) }
                        .padding(vertical = 8.dp)
                ) {
                    Text(text = "• $name")
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
fun MainScreenPreview() {
    NanDiscoveryTheme {
        MainScreen(
            status = "Idle",
            isAwareAvailable = true,
            publishers = listOf("Publisher1", "Publisher2"),
            onEnableNan = {},
            onStartPublish = {},
            onStartSubscribe = {},
            onPublisherSelected = {}
        )
    }
}