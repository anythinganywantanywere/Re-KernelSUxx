package xx.gusss.ksu.ui.component.miuix

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xx.gusss.ksu.BuildConfig
import xx.gusss.ksu.R
import xx.gusss.ksu.ui.component.dialog.LoadingDialogHandle
import xx.gusss.ksu.ui.util.LocalPageBackdrop
import xx.gusss.ksu.ui.util.getBugreportFile
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ArrowDown
import top.yukonga.miuix.kmp.icon.symbol.ArrowUp
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

@Composable
fun SendLogDialog(
    show: Boolean,
    onDismissRequest: () -> Unit,
    loadingDialog: LoadingDialogHandle,
) {
    val context = LocalContext.current
    val activity = context.findComponentActivity()
    val scope = rememberCoroutineScope()
    val logSavedText = stringResource(R.string.log_saved)
    val logSaveFailedText = stringResource(R.string.log_save_failed)
    val logCollectFailedText = stringResource(R.string.log_collect_failed)
    val sendLogText = stringResource(R.string.send_log)
    val exportBugreportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/gzip")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        // The dialog is dismissed as soon as the picker launches, so run on
        // the activity scope: a composition-scoped coroutine can be
        // cancelled (or crash the app on error) once this leaves composition.
        val lifecycleScope = activity?.lifecycleScope ?: scope
        lifecycleScope.launch {
            loadingDialog.show()
            val saved = try {
                withContext(Dispatchers.IO) {
                    // Collect first and only open the destination once a real
                    // archive exists, so a failed collection cannot leave a
                    // 0-byte file behind or throw on a missing archive.
                    val bugreport = getBugreportFile(context)
                    check(bugreport.isFile && bugreport.length() > 0) {
                        "Bugreport archive was not created"
                    }
                    val output = context.contentResolver.openOutputStream(uri)
                        ?: error("Could not open the selected destination")
                    output.use { sink ->
                        bugreport.inputStream().use { it.copyTo(sink) }
                    }
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            } finally {
                loadingDialog.hide()
            }
            Toast.makeText(
                context,
                if (saved) logSavedText else logSaveFailedText,
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    GlassDialog(
        backdrop = LocalPageBackdrop.current,
        show = show,
        onDismissRequest = onDismissRequest,
        insideMargin = DpSize(0.dp, 0.dp),
        content = {
            Text(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 24.dp, bottom = 12.dp),
                text = stringResource(R.string.send_log),
                fontSize = MiuixTheme.textStyles.title4.fontSize,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                color = colorScheme.onSurface
            )
            GlassCard(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                insideMargin = PaddingValues(0.dp),
            ) {
                ArrowPreference(
                    title = stringResource(id = R.string.save_log),
                    startAction = {
                        Icon(
                            MiuixIcons.Symbol.ArrowDown.toImageVector(),
                            contentDescription = null,
                            modifier = Modifier.padding(end = 4.dp),
                            tint = colorScheme.onSurface
                        )
                    },
                    onClick = {
                        val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH_mm")
                        val current = LocalDateTime.now().format(formatter)
                        exportBugreportLauncher.launch("KernelSU_bugreport_${current}.tar.gz")
                        onDismissRequest()
                    },
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
                )
                ArrowPreference(
                    title = stringResource(id = R.string.send_log),
                    startAction = {
                        Icon(
                            MiuixIcons.Symbol.ArrowUp.toImageVector(),
                            contentDescription = null,
                            modifier = Modifier.padding(end = 4.dp),
                            tint = colorScheme.onSurface
                        )
                    },
                    onClick = {
                        val lifecycleScope = activity?.lifecycleScope ?: scope
                        lifecycleScope.launch {
                            onDismissRequest()
                            try {
                                val bugreport = loadingDialog.withLoading {
                                    withContext(Dispatchers.IO) {
                                        getBugreportFile(context).also { file ->
                                            check(file.isFile && file.length() > 0) {
                                                "Bugreport archive was not created"
                                            }
                                        }
                                    }
                                }

                                val uri: Uri =
                                    FileProvider.getUriForFile(
                                        context,
                                        "${BuildConfig.APPLICATION_ID}.fileprovider",
                                        bugreport
                                    )

                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    setDataAndType(uri, "application/gzip")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }

                                context.startActivity(
                                    Intent.createChooser(
                                        shareIntent,
                                        sendLogText
                                    )
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                Toast.makeText(
                                    context,
                                    logCollectFailedText,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
                )
            }
            GlassDialogButton(
                onClick = {
                    onDismissRequest()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 24.dp)
                    .padding(horizontal = 24.dp)
            ) {
                Text(stringResource(id = android.R.string.cancel), style = MiuixTheme.textStyles.button)
            }
        }
    )
}

private tailrec fun Context.findComponentActivity(): ComponentActivity? {
    return when (this) {
        is ComponentActivity -> this
        is ContextWrapper -> baseContext.findComponentActivity()
        else -> null
    }
}
