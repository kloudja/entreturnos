package pt.escala.offline

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.*
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import java.time.Instant

internal fun Context.hostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.takeIf { it !== this }?.hostActivity()
    else -> null
}

class MainActivity : ComponentActivity() {
    private var darkAppearance = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        applyAppearance(darkAppearance)
        setContent { ScheduleApp() }
    }

    internal fun applyAppearance(dark: Boolean) {
        darkAppearance = dark
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) window.decorView.post { applyAppearance(darkAppearance) }
    }
}
@Composable fun ScheduleApp(vm: ScheduleViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val appearance by vm.appearance.collectAsStateWithLifecycle()
    val lifecycle=LocalLifecycleOwner.current
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(lifecycle) { lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while(true) { now=Instant.now(); delay(30_000) } } }
    EscalaTheme(darkTheme = appearance.isDark(isSystemInDarkTheme())) {
        EscalaUi(state, vm::month, { a, b -> vm.names(a, b) }, { vm.demo(it) }, vm::refresh, { a, b -> vm.rates(a, b) }, vm::cancelRefresh,
            { id,p -> vm.place(id,p) }, { id,cents,from,inherit -> vm.price(id,cents,from,inherit) }, { s,e -> vm.editShift(s,e) },now,
            appearance = appearance, onAppearance = { vm.setAppearance(it) },
            onNameForSlot = vm::nameForSlot, onSaveWorkplace = { slot, draft -> vm.saveWorkplace(slot, draft) },
            onRemoveWorkplace = vm::removeWorkplace, loadPersonLabels = vm::personLabelsForSlot)
    }
}
