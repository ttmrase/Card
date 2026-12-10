package androidx.activity.compose

import androidx.activity.result.contract.ResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

class Launcher<I> {
    fun launch(input: I) = Unit
}

@Composable
@Suppress("UNUSED_PARAMETER")
fun <I, O> rememberLauncherForActivityResult(
    contract: ResultContract<I, O>,
    onResult: (O) -> Unit
): Launcher<I> = remember { Launcher() }

@Composable
@Suppress("UNUSED_PARAMETER")
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) = Unit
