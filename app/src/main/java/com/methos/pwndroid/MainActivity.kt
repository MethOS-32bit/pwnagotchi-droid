package com.methos.pwndroid

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.Factory
import com.methos.pwndroid.ui.FaceScreen
import com.methos.pwndroid.ui.PwnViewModel

class MainActivity : ComponentActivity() {

    private lateinit var vm: PwnViewModel

    // Runtime BLE permissions (API 31+). USB-OTG needs none of these.
    private val blePerms =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private val requestPerms =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { /* connect is user-driven */ }

    // SD-card folder picker -> hand the tree Uri to the loot indexer.
    private val pickTree =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                vm.indexLoot(uri)
            }
        }

    // "Save As" document picker -> write the console log to the chosen file.
    private val saveLog =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) vm.exportConsole(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val factory = object : Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                PwnViewModel(applicationContext) as T
        }
        vm = ViewModelProvider(this, factory)[PwnViewModel::class.java]

        setContent {
            FaceScreen(
                vm = vm,
                onEnsureBlePerms = { requestPerms.launch(blePerms) },
                onPickLoot = { pickTree.launch(null) },
                onExportLog = { saveLog.launch("pwnagotchi-log-${System.currentTimeMillis()}.txt") },
            )
        }
    }
}
