package fr.shadoow.cmrec.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import fr.shadoow.cmrec.R
import androidx.compose.ui.res.stringResource
import fr.shadoow.cmrec.Prefs

private data class Vendor(val name: String, val steps: Int, val intents: List<Intent>)

/** Réglage propre au fabricant qui empêche le système de tuer les applis en arrière-plan. */
private fun vendor(): Vendor? {
    val m = Build.MANUFACTURER.lowercase()
    fun cn(p: String, c: String) = Intent().setComponent(ComponentName(p, c))
    return when {
        m in setOf("xiaomi", "redmi", "poco") -> Vendor("Xiaomi", R.string.vendor_xiaomi,
            listOf(cn("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")))
        m == "samsung" -> Vendor("Samsung", R.string.vendor_samsung,
            listOf(cn("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")))
        m in setOf("huawei", "honor") -> Vendor("Huawei / Honor", R.string.vendor_huawei,
            listOf(cn("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")))
        m in setOf("oppo", "realme", "oneplus") -> Vendor("Oppo / Realme / OnePlus", R.string.vendor_oppo,
            listOf(cn("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")))
        m in setOf("vivo", "iqoo") -> Vendor("Vivo", R.string.vendor_vivo,
            listOf(cn("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")))
        else -> null
    }
}

private enum class St { OK, KO, UNKNOWN }

@Composable
fun ChecksScreen(act: MainActivity) = Page(act, stringResource(R.string.checks)) { ChecksList(act) {} }

/** Autorisations et batterie. onMic signale si le micro est autorisé. */
@SuppressLint("BatteryLife")
@Composable
fun ChecksList(act: MainActivity, onMic: (Boolean) -> Unit) {
    val prefs = remember { Prefs(act) }
    var tick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }

    fun granted(p: String) = ContextCompat.checkSelfPermission(act, p) == PackageManager.PERMISSION_GRANTED
    val mic = remember(tick) { granted(Manifest.permission.RECORD_AUDIO) }
    val notif = remember(tick) { Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS) }
    val battery = remember(tick) {
        act.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(act.packageName)
    }
    val bgRestricted = remember(tick) { act.getSystemService(ActivityManager::class.java).isBackgroundRestricted }
    var vendorDone by remember { mutableStateOf(prefs.vendorDone) }
    LaunchedEffect(mic) { onMic(mic) }
    val v = remember { vendor() }

    fun appDetails() = act.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${act.packageName}")))

    Info(stringResource(R.string.checks_intro))
            Check(stringResource(R.string.chk_mic), if (mic) St.OK else St.KO, null,
                if (!mic) (stringResource(R.string.allow) to { perm.launch(permissionsNeeded()) }) else null)
            Check(stringResource(R.string.chk_notif), if (notif) St.OK else St.KO,
                stringResource(R.string.chk_notif_d),
                if (!notif) (stringResource(R.string.allow) to { perm.launch(permissionsNeeded()) }) else null)
            Check(stringResource(R.string.chk_battery), if (battery) St.OK else St.KO,
                stringResource(R.string.chk_battery_d),
                if (!battery) (stringResource(R.string.disable) to {
                    act.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${act.packageName}")))
                }) else null)
            Check(stringResource(R.string.chk_bg), if (!bgRestricted) St.OK else St.KO,
                stringResource(R.string.chk_bg_d),
                if (bgRestricted) (stringResource(R.string.open) to { appDetails() }) else null)
            if (v != null) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusIcon(if (vendorDone) St.OK else St.UNKNOWN)
                            Spacer(Modifier.width(10.dp))
                            Text(stringResource(R.string.vendor_title, v.name), fontWeight = FontWeight.Bold)
                        }
                        Text(stringResource(v.steps) + " " + stringResource(R.string.vendor_note),
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(onClick = {
                                val ok = v.intents.any { i ->
                                    runCatching { act.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
                                }
                                if (!ok) appDetails()
                            }) { Text(stringResource(R.string.open_settings)) }
                            Spacer(Modifier.weight(1f))
                            Checkbox(vendorDone, { vendorDone = it; prefs.vendorDone = it })
                            Text(stringResource(R.string.done_it))
                        }
                    }
                }
            }
}

@Composable
private fun StatusIcon(s: St) = when (s) {
    St.OK -> Icon(Icons.Filled.CheckCircle, stringResource(R.string.ok), tint = Color(0xFF2E7D32), modifier = Modifier.size(28.dp))
    St.KO -> Icon(Icons.Filled.Error, stringResource(R.string.to_fix), tint = Color(0xFFC62828), modifier = Modifier.size(28.dp))
    St.UNKNOWN -> Icon(Icons.Filled.HelpOutline, stringResource(R.string.to_check), tint = Color(0xFFF9A825), modifier = Modifier.size(28.dp))
}

@Composable
private fun Check(title: String, st: St, detail: String?, action: Pair<String, () -> Unit>?) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusIcon(st)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold)
                detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            action?.let { (label, f) -> OutlinedButton(onClick = f) { Text(label) } }
        }
    }
}
