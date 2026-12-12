package dev.expensetracker.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** Null while asking; true/false = whether a nearby phone was reached. */
    private val phoneReached = MutableStateFlow<Boolean?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SnapshotStore.load(this)
        setContent { WearApp(phoneReached, onRetry = ::askPhone) }
    }

    override fun onResume() {
        super.onResume()
        askPhone()
    }

    /** Every time the app opens, ask a nearby phone for fresh data. */
    private fun askPhone() {
        phoneReached.value = null
        lifecycleScope.launch { phoneReached.value = SnapshotStore.requestFresh(this@MainActivity) }
    }
}
