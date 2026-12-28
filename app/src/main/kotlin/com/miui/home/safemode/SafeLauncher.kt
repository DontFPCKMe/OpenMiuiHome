package com.miui.home.safemode

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.miui.home.R
import com.miui.home.home
import com.miui.home.model.Catalog
import com.miui.home.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

class SafeLauncher : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            HomeTheme(false) {
                val catalog by produceState(Catalog(emptyList())) {
                    value = withContext(Dispatchers.IO) { home.apps.scan() }
                }
                Column(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.background).systemBarsPadding()) {
                    Row(Modifier.fillMaxWidth().padding(15.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(stringResource(R.string.settings), { startActivity(Intent(Settings.ACTION_SETTINGS)) })
                        TextButton(stringResource(R.string.default_launcher), { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) })
                    }
                    LazyVerticalGrid(GridCells.Adaptive(84.dp)) {
                        items(catalog.entries, key = { it.key.key }) { app ->
                            Column(Modifier.fillMaxWidth().pressScale {
                                runCatching { home.apps.start(app.item(), app, null, null) }
                                    .onFailure { home.toast(R.string.not_available) }
                            }.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                AppIcon(app, 52.dp)
                                IconLabel(app.title, resources.displayMetrics.density * 12)
                            }
                        }
                    }
                }
            }
        }
    }
}
