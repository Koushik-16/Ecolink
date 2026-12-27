package com.example.ecolink.apps

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.net.toUri
import com.example.ecolink.R
import com.example.ecolink.core.AppInfo
import com.example.ecolink.core.AppList
import com.example.ecolink.core.AppsRequest
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.OpenApp
import com.example.ecolink.link.Feature
import com.example.ecolink.link.Front
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.Offer
import com.example.ecolink.link.backgroundScope
import com.example.ecolink.notifications.SmallImages
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.Collator
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Lists and opens the apps of this device for others, usually to mirror them, and opens links. */
@Singleton
class AppCenter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val front: Front,
    private val offer: Offer,
    private val images: SmallImages,
) : Feature {
    private val scope = backgroundScope(Dispatchers.IO.limitedParallelism(1), "AppCenter")
    private val packages = context.packageManager

    private val _others = MutableStateFlow(emptyMap<String, List<AppInfo>>())

    /** Apps of connected devices, by device id. */
    val others = _others.asStateFlow()

    override val abilities = setOf("links", "apps")

    override fun onEvent(event: NodeEvent) {
        when (event) {
            is NodeEvent.SessionDown -> _others.update { it - event.deviceId }
            is NodeEvent.PeerRemoved -> _others.update { it - event.deviceId }
            is NodeEvent.Message -> when (val message = event.message) {
                is FeatureMessage.AppsRequest -> scope.launch {
                    link.send(event.deviceId, FeatureMessage.AppList(AppList(ownApps())))
                }
                is FeatureMessage.AppList -> _others.update { all ->
                    all + (event.deviceId to message.v1.apps.distinctBy { it.id })
                }
                is FeatureMessage.OpenApp -> openHere(event.deviceId, message.v1.id)
                is FeatureMessage.OpenLink -> openLinkHere(event.deviceId, message.v1)
                else -> Unit
            }
            else -> Unit
        }
    }

    override fun onGone(deviceId: String, gone: Set<String>) {
        if ("apps" in gone) _others.update { it - deviceId }
    }

    // ---- Other devices ----

    /** Asks for the apps of another device; they appear in [others]. */
    fun load(deviceId: String) {
        if (deviceId !in others.value) link.send(deviceId, FeatureMessage.AppsRequest(AppsRequest(ICON_SIZE)))
    }

    fun open(deviceId: String, appId: String) = link.send(deviceId, FeatureMessage.OpenApp(OpenApp(appId)))

    fun openLink(deviceId: String, url: String) = link.send(deviceId, FeatureMessage.OpenLink(url))

    // ---- This device ----

    private fun ownApps(): List<AppInfo> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packages.queryIntentActivities(launcher, 0)
            .distinctBy { it.activityInfo.packageName }
            .filter { it.activityInfo.packageName != context.packageName }
            .map {
                val id = it.activityInfo.packageName
                val name = it.activityInfo.applicationInfo.loadLabel(packages).toString()
                AppInfo(id, name, images.appIcon(id))
            }
            .sortedWith(compareBy(Collator.getInstance()) { it.name })
    }

    private fun openHere(deviceId: String, id: String) {
        // Only apps the user could start from the home screen.
        val intent = packages.getLaunchIntentForPackage(id) ?: return
        if (front.isAllowed || front.canOpen) return start(intent)
        // Android would silently ignore it now, so the user opens it with one tap.
        val name = intent.component?.packageName.orEmpty().let { packages.getApplicationInfo(it, 0).loadLabel(packages) }
        offer.show(id, context.getString(R.string.apps_open_title, name, nameOf(deviceId)), context.getString(R.string.apps_open_text), intent)
    }

    private fun openLinkHere(deviceId: String, text: String) {
        val url = text.toUri()
        if (url.scheme?.lowercase() !in setOf("http", "https") || url.host.isNullOrEmpty()) return
        val view = Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE)
        if (front.canOpen) start(view) else offer.show(text, context.getString(R.string.links_title, nameOf(deviceId)), text, view)
    }

    private fun start(intent: Intent) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "Nothing opens this", e)
        } catch (e: SecurityException) {
            Log.w(TAG, "The app does not let others open it", e)
        }
    }

    private fun nameOf(deviceId: String) =
        link.state.value.devices.find { it.peer.deviceId == deviceId }?.label.orEmpty()

    private companion object {
        const val TAG = "AppCenter"
        val ICON_SIZE = 96u
    }
}
