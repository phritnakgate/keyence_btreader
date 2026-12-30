package org.bkkz.keyence_btreader.utils

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore

val Context.settingsDataStore by preferencesDataStore(
    name = "app_settings",
)
