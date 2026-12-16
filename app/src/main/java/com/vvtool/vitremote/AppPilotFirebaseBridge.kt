package com.vvtool.vitremote

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.google.firebase.FirebaseApp
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import java.util.UUID

/**
 * Firebase-only transport for AppPilot's five features.
 * The original vitRemote local HTTPS/PIN server is not modified by this class.
 * This intentionally uses no Firebase Authentication; database rules must therefore
 * be configured with care (see admin/README.md).
 */
class AppPilotFirebaseBridge(
    private val context: Context,
    private val executeCommand: (String, String, (Boolean, String) -> Unit) -> Unit
) {
    companion object {
        const val DATABASE_URL = "https://waw24444-80291-default-rtdb.firebaseio.com/"
    }

    private val main = Handler(Looper.getMainLooper())
    private val databaseRoot: DatabaseReference by lazy { FirebaseDatabase.getInstance(DATABASE_URL).reference }
    private val root: DatabaseReference by lazy { databaseRoot.child("apppilot") }
    // Stable per Android device + app signing identity. A random ID generated on every
    // reinstall left stale duplicate OFFLINE records in the Admin device list.
    private val id: String by lazy {
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            ?.takeIf { it.isNotBlank() } ?: "android-id-unavailable"
        UUID.nameUUIDFromBytes((androidId + "|" + context.packageName).toByteArray(Charsets.UTF_8)).toString()
    }
    private val deviceRef by lazy { root.child("devices").child(id) }
    private val commandRef by lazy { root.child("commands").child(id) }
    private val resultRef by lazy { root.child("results").child(id) }

    private var started = false
    private var commandListener: ChildEventListener? = null
    private var targetListener: ValueEventListener? = null
    private var websiteListener: ValueEventListener? = null
    private var connectionListener: ValueEventListener? = null
    private var feature4Listener: ValueEventListener? = null
    private var featureFlagsListener: ValueEventListener? = null
    private var kioskListener: ValueEventListener? = null
    private var disclosureListener: ValueEventListener? = null
    private var feature1KeywordsListener: ValueEventListener? = null
    private var feature7Listener: ValueEventListener? = null
    private val heartbeat = object : Runnable {
        override fun run() {
            if (!started) return
            deviceRef.updateChildren(mapOf(
                "online" to true,
                "lastSeen" to ServerValue.TIMESTAMP,
                "accessibilityEnabled" to true,
                "appVersion" to (try { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "" } catch (_: Exception) { "" })
            ))
            main.postDelayed(this, 20_000)
        }
    }

    fun start() {
        if (started) return
        started = true
        try {
            FirebaseApp.initializeApp(context)
            publishDevice()
            listenTargets()
            listenWebsites()
            listenFeature4()
            listenFeatureFlags()
            listenKiosk()
            listenAccessibilityDisclosure()
            listenFeature1Keywords()
            listenFeature7Tasks()
            listenCommands()
            listenConnection()
            main.removeCallbacks(heartbeat)
            main.post(heartbeat)
        } catch (e: Exception) {
            started = false
            throw e
        }
    }

    fun setPhysicalBlockEnabled(enabled: Boolean) {
        if (started) deviceRef.child("feature4Enabled").setValue(enabled)
    }

    fun reportFeature7Status(taskId: String, status: String, message: String) {
        if (!started || taskId.isBlank()) return
        val record = mapOf("status" to status, "message" to message, "updatedAt" to ServerValue.TIMESTAMP)
        deviceRef.child("feature7/status").child(taskId).setValue(record)
        deviceRef.child("feature7/history").child(taskId).push().setValue(record)
    }

    fun reportPhysicalBlockStatus(status: String) {
        if (started) deviceRef.child("feature4Status").setValue(status)
    }

    fun reportFeature1KeywordProtection(status: String) {
        if (started) deviceRef.updateChildren(mapOf("feature1ProtectionStatus" to status, "feature1ProtectionUpdatedAt" to ServerValue.TIMESTAMP))
    }

    fun reportLauncherIconStatus(status: String) {
        if (started) deviceRef.updateChildren(mapOf("launcherIconStatus" to status, "launcherIconUpdatedAt" to ServerValue.TIMESTAMP))
    }

    fun reportKioskStatus(enabled: Boolean, status: String) {
        if (started) deviceRef.updateChildren(mapOf("kioskEnabled" to enabled, "kioskStatus" to status, "kioskUpdatedAt" to ServerValue.TIMESTAMP))
    }

    fun syncTargetsFromPhone() {
        if (!started) return
        deviceRef.child("targets").setValue(mapOf(
            "feature1" to AppPilotPrefs.detectionTarget(context),
            "feature2" to AppPilotPrefs.automationTarget(context),
            "feature3" to AppPilotPrefs.remoteTarget(context),
            "feature4" to AppPilotPrefs.physicalBlockTarget(context),
            "feature5" to AppPilotPrefs.formTarget(context),
            "kiosk" to AppPilotPrefs.kioskTarget(context),
            "feature6" to AppPilotPrefs.accessibilityTarget(context)
        ))
    }

    fun stop() {
        if (!started) return
        started = false
        main.removeCallbacks(heartbeat)
        commandListener?.let { commandRef.removeEventListener(it) }
        targetListener?.let { deviceRef.child("targets").removeEventListener(it) }
        websiteListener?.let { deviceRef.child("websites").removeEventListener(it) }
        feature4Listener?.let { deviceRef.child("feature4Enabled").removeEventListener(it) }
        featureFlagsListener?.let { deviceRef.removeEventListener(it) }
        kioskListener?.let { deviceRef.child("kioskEnabled").removeEventListener(it) }
        disclosureListener?.let { root.child("config/accessibilityDisclosure").removeEventListener(it) }
        feature1KeywordsListener?.let { deviceRef.child("feature1ProtectedKeywords").removeEventListener(it) }
        feature7Listener?.let { deviceRef.child("feature7/tasks").removeEventListener(it) }
        connectionListener?.let { databaseRoot.child(".info/connected").removeEventListener(it) }
        deviceRef.updateChildren(mapOf("online" to false, "lastSeen" to ServerValue.TIMESTAMP))
        commandListener = null
        targetListener = null
        websiteListener = null
        feature4Listener = null
        featureFlagsListener = null
        kioskListener = null
        disclosureListener = null
        feature1KeywordsListener = null
        feature7Listener = null
        connectionListener = null
    }

    private fun publishDevice() {
        val installed = queryInstalledApps()
        val targets = mapOf(
            "feature1" to AppPilotPrefs.detectionTarget(context),
            "feature2" to AppPilotPrefs.automationTarget(context),
            "feature3" to AppPilotPrefs.remoteTarget(context),
            "feature4" to AppPilotPrefs.physicalBlockTarget(context),
            "feature5" to AppPilotPrefs.formTarget(context),
            "kiosk" to AppPilotPrefs.kioskTarget(context),
            "feature6" to AppPilotPrefs.accessibilityTarget(context)
        )
        deviceRef.updateChildren(mapOf(
            "deviceId" to id,
            "hardwareId" to id,
            "deviceName" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "manufacturer" to Build.MANUFACTURER,
            "model" to Build.MODEL,
            "androidVersion" to Build.VERSION.RELEASE,
            "packageName" to context.packageName,
            "online" to true,
            "accessibilityEnabled" to true,
            "lastSeen" to ServerValue.TIMESTAMP
        ))
        deviceRef.child("targets").get().addOnSuccessListener { existing ->
            if (!existing.exists()) deviceRef.child("targets").setValue(targets)
            else {
                if (!existing.child("feature4").exists()) deviceRef.child("targets/feature4").setValue(targets["feature4"])
                if (!existing.child("feature5").exists()) deviceRef.child("targets/feature5").setValue(targets["feature5"])
                if (!existing.child("kiosk").exists()) deviceRef.child("targets/kiosk").setValue(targets["kiosk"])
            }
        }
        deviceRef.child("feature4Enabled").get().addOnSuccessListener { existing ->
            if (!existing.exists()) deviceRef.child("feature4Enabled").setValue(false)
        }
        val defaults = mapOf("feature1Enabled" to true, "feature2Enabled" to true, "feature3Enabled" to true, "feature5Enabled" to false)
        defaults.forEach { (key, value) -> deviceRef.child(key).get().addOnSuccessListener { if (!it.exists()) deviceRef.child(key).setValue(value) } }
        deviceRef.child("installedApps").setValue(installed)
        deviceRef.child("status").setValue("AppPilot connected — Accessibility enabled")
    }

    @Suppress("DEPRECATION")
    private fun queryInstalledApps(): List<Map<String, String>> {
        return context.packageManager.getInstalledApplications(0)
            .mapNotNull { info ->
                val pkg = info.packageName
                val label = try { info.loadLabel(context.packageManager).toString() } catch (_: Exception) { pkg }
                mapOf("packageName" to pkg, "label" to label)
            }
            .distinctBy { it["packageName"] }
            .sortedBy { it["label"]?.lowercase().orEmpty() }
    }

    private fun listenTargets() {
        targetListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                snapshot.child("feature1").getValue(String::class.java)?.let { AppPilotPrefs.setDetectionTarget(context, it) }
                snapshot.child("feature2").getValue(String::class.java)?.let { AppPilotPrefs.setAutomationTarget(context, it) }
                snapshot.child("feature3").getValue(String::class.java)?.let { AppPilotPrefs.setRemoteTarget(context, it) }
                snapshot.child("feature4").getValue(String::class.java)?.let { AppPilotPrefs.setPhysicalBlockTarget(context, it); RemoteService.instance?.refreshPhysicalBlock() }
                snapshot.child("feature5").getValue(String::class.java)?.let { AppPilotPrefs.setFormTarget(context, it) }
                snapshot.child("kiosk").getValue(String::class.java)?.let { AppPilotPrefs.setKioskTarget(context, it); RemoteService.instance?.refreshKioskTarget() }
                snapshot.child("feature6").getValue(String::class.java)?.let { AppPilotPrefs.setAccessibilityTarget(context, it) }
            }
            override fun onCancelled(error: DatabaseError) { setStatus("Target sync error: ${error.message}") }
        }
        deviceRef.child("targets").addValueEventListener(targetListener!!)
    }



    private fun listenWebsites() {
        websiteListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                for (entry in snapshot.children) {
                    val pkg = (entry.key ?: continue).replace(",", ".")
                    val url = entry.getValue(String::class.java)?.trim().orEmpty()
                    if (url.startsWith("https://") || url.startsWith("http://")) AppPilotPrefs.setWebsiteOverride(context, pkg, url)
                    else AppPilotPrefs.clearWebsiteOverride(context, pkg)
                }
            }
            override fun onCancelled(error: DatabaseError) { setStatus("Website sync error: ${error.message}") }
        }
        deviceRef.child("websites").addValueEventListener(websiteListener!!)
    }

    private fun listenFeatureFlags() {
        featureFlagsListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                AppPilotPrefs.setFeatureEnabled(context, 1, snapshot.child("feature1Enabled").getValue(Boolean::class.java) ?: true)
                AppPilotPrefs.setFeatureEnabled(context, 2, snapshot.child("feature2Enabled").getValue(Boolean::class.java) ?: true)
                AppPilotPrefs.setFeatureEnabled(context, 3, snapshot.child("feature3Enabled").getValue(Boolean::class.java) ?: true)
                AppPilotPrefs.setFeatureEnabled(context, 5, snapshot.child("feature5Enabled").getValue(Boolean::class.java) ?: false)
                AppPilotPrefs.setFeatureEnabled(context, 6, snapshot.child("feature6Enabled").getValue(Boolean::class.java) ?: false)
                val feature7On = snapshot.child("feature7Enabled").getValue(Boolean::class.java) ?: false
                AppPilotPrefs.setFeatureEnabled(context, 7, feature7On)
                if (!feature7On) RemoteService.instance?.refreshFeature7Tasks()
            }
            override fun onCancelled(error: DatabaseError) { setStatus("Feature switch sync error: ${error.message}") }
        }
        deviceRef.addValueEventListener(featureFlagsListener!!)
    }


    private fun listenAccessibilityDisclosure() {
        val disclosureRef = root.child("config/accessibilityDisclosure")
        disclosureListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val text = snapshot.getValue(String::class.java)?.trim().orEmpty()
                if (text.isNotBlank()) AppPilotPrefs.setAccessibilityDisclosure(context, text)
            }
            override fun onCancelled(error: DatabaseError) { setStatus("Accessibility disclosure sync error: ${error.message}") }
        }
        disclosureRef.addValueEventListener(disclosureListener!!)
    }

    private fun listenFeature1Keywords() {
        feature1KeywordsListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val values = snapshot.children.mapNotNull { it.getValue(String::class.java) }
                    .ifEmpty { snapshot.getValue(String::class.java)?.split(',', '\n') ?: emptyList() }
                AppPilotPrefs.setFeature1ProtectedKeywords(context, values)
            }
            override fun onCancelled(error: DatabaseError) { setStatus("Feature 1 keyword sync error: ${error.message}") }
        }
        deviceRef.child("feature1ProtectedKeywords").addValueEventListener(feature1KeywordsListener!!)
    }

    private fun listenFeature7Tasks() {
        feature7Listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val tasks = org.json.JSONArray()
                for (child in snapshot.children) {
                    val obj = org.json.JSONObject()
                    obj.put("id", child.key ?: "")
                    obj.put("name", child.child("name").getValue(String::class.java) ?: "Website task")
                    obj.put("packageName", child.child("packageName").getValue(String::class.java) ?: "")
                    obj.put("url", child.child("url").getValue(String::class.java) ?: "")
                    obj.put("mode", child.child("mode").getValue(String::class.java) ?: "app_active")
                    obj.put("phrases", child.child("phrases").getValue(String::class.java) ?: "")
                    obj.put("match", child.child("match").getValue(String::class.java) ?: "contains")
                    obj.put("caseSensitive", child.child("caseSensitive").getValue(Boolean::class.java) ?: false)
                    obj.put("delaySeconds", child.child("delaySeconds").getValue(Long::class.java) ?: 0L)
                    obj.put("closePhrases", child.child("closePhrases").getValue(String::class.java) ?: "")
                    obj.put("enabled", child.child("enabled").getValue(Boolean::class.java) ?: false)
                    tasks.put(obj)
                }
                AppPilotPrefs.setFeature7TasksJson(context, tasks.toString())
                RemoteService.instance?.refreshFeature7Tasks()
            }
            override fun onCancelled(error: DatabaseError) { setStatus("Feature 7 task sync error: ${error.message}") }
        }
        deviceRef.child("feature7/tasks").addValueEventListener(feature7Listener!!)
    }

    private fun listenKiosk() {
        kioskListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val desired = snapshot.getValue(Boolean::class.java) ?: false
                AppPilotPrefs.setKioskProtectionEnabled(context, desired)
                RemoteService.instance?.applyKioskMode(desired)
                if (RemoteService.instance == null) {
                    reportKioskStatus(desired, if (desired) "Kiosk saved; waiting for Accessibility Service to enforce selected app" else "Kiosk OFF")
                }
            }
            override fun onCancelled(error: DatabaseError) { setStatus("Kiosk switch sync error: ${error.message}") }
        }
        deviceRef.child("kioskEnabled").addValueEventListener(kioskListener!!)
    }

    private fun listenFeature4() {
        feature4Listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val enabled = snapshot.getValue(Boolean::class.java) == true
                if (enabled && AppPilotPrefs.physicalBlockRecoveryOverride(context)) return
                if (!enabled) AppPilotPrefs.clearPhysicalBlockRecoveryOverride(context)
                AppPilotPrefs.setPhysicalBlockEnabled(context, enabled)
                RemoteService.instance?.refreshPhysicalBlock()
            }
            override fun onCancelled(error: DatabaseError) { setStatus("Feature 4 control sync error: ${error.message}") }
        }
        deviceRef.child("feature4Enabled").addValueEventListener(feature4Listener!!)
    }

    private fun listenCommands() {
        commandListener = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) = receiveCommand(snapshot)
            override fun onChildChanged(snapshot: DataSnapshot, previousChildName: String?) = Unit
            override fun onChildRemoved(snapshot: DataSnapshot) = Unit
            override fun onChildMoved(snapshot: DataSnapshot, previousChildName: String?) = Unit
            override fun onCancelled(error: DatabaseError) { setStatus("Command listener error: ${error.message}") }
        }
        commandRef.addChildEventListener(commandListener!!)
    }

    private fun receiveCommand(snapshot: DataSnapshot) {
        val commandId = snapshot.key ?: return
        val command = snapshot.child("command").getValue(String::class.java)?.trim()?.uppercase().orEmpty()
        val argument = snapshot.child("argument").getValue(String::class.java).orEmpty()
        if (command !in setOf("OPEN", "OPEN_APP", "CLOSE", "FIND", "TAP", "SCROLL", "WAIT", "SCRAPE", "TYPE", "BACK", "HOME", "RECENTS", "NOTIFICATIONS", "QUICK_SETTINGS", "SWIPE", "LONG_PRESS", "REMOTE_BACK", "REMOTE_HOME", "REMOTE_RECENTS", "REMOTE_TAP", "REMOTE_LONG_PRESS", "REMOTE_SWIPE", "FORM_DETECT", "FORM_FILL", "A11Y_TREE", "A11Y_TAP", "A11Y_LONG_PRESS", "A11Y_SCROLL", "ICON_HIDE_REQUEST", "ICON_SHOW_REQUEST", "FEATURE7_CLOSE")) {
            finishCommand(commandId, false, "Unsupported command: $command")
            return
        }
        val created = snapshot.child("createdAt").getValue(Long::class.java) ?: 0L
        // Firebase child commands remain queued while this device is disconnected.
        // When the listener reconnects, Firebase delivers pending children.
        // A 24-hour expiry prevents very old actions from executing unexpectedly.
        if (created > 0 && System.currentTimeMillis() - created > 24 * 60 * 60 * 1000L) {
            finishCommand(commandId, false, "Command expired after 24 hours without device delivery")
            return
        }
        setStatus("Executing $command")
        main.post {
            executeCommand(command, argument) { ok, message ->
                finishCommand(commandId, ok, message)
            }
        }
    }

    private fun finishCommand(commandId: String, ok: Boolean, message: String) {
        resultRef.child(commandId).setValue(mapOf(
            "commandId" to commandId,
            "ok" to ok,
            "message" to message,
            "completedAt" to ServerValue.TIMESTAMP
        ))
        commandRef.child(commandId).removeValue()
        setStatus(if (ok) "Last command succeeded" else "Last command failed: $message")
    }

    private fun listenConnection() {
        connectionListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val connected = snapshot.getValue(Boolean::class.java) == true
                deviceRef.updateChildren(mapOf("online" to connected, "lastSeen" to ServerValue.TIMESTAMP))
            }
            override fun onCancelled(error: DatabaseError) { setStatus("Firebase connection error: ${error.message}") }
        }
        databaseRoot.child(".info/connected").addValueEventListener(connectionListener!!)
    }

    private fun setStatus(message: String) {
        deviceRef.updateChildren(mapOf("status" to message, "lastSeen" to ServerValue.TIMESTAMP))
    }
}
