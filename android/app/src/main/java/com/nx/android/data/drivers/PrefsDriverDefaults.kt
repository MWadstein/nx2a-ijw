package com.nx.android.data.drivers

import android.content.Context
import com.nx.android.data.PrefsStore
import com.nx.android.domain.drivers.DriverDefaults
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PrefsDriverDefaults @Inject constructor(
    @ApplicationContext context: Context,
) : DriverDefaults {
    private val prefs = PrefsStore(context)

    override fun driver(): String? = prefs.str(PrefsStore.DEFAULT_DRIVER).takeIf { it.isNotBlank() }

    override fun set(path: String?) { prefs.put(PrefsStore.DEFAULT_DRIVER, path.orEmpty()) }
}
