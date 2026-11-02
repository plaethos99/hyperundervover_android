package com.hearopilot.app.ui.screens

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.hearopilot.app.domain.usecase.summary.MeetingReportProgress
import com.hearopilot.app.presentation.sessiondetails.MeetingSummaryUi
import com.hearopilot.app.presentation.summary.SummaryJobState
import com.hearopilot.app.ui.R
import com.hearopilot.app.ui.icons.AppIcons
import java.io.File
import java.text.DateFormat
import java.util.Date

/**
 * Summary tab of the session screen: the end-of-meeting summary built around the brief's
 * agenda, with Markdown / HTML export (share sheet) and PDF (system print dialog).
 */
@Composable
fun MeetingSummaryTab(
    summary: MeetingSummaryUi?,
    job: SummaryJobState?,
    hasTranscript: Boolean,
    onGenerate: () -> Unit,
    onCancel: () -> Unit,
    onDismissError: () -> Unit
) {
    val context = LocalContext.current
    // The page shown on screen is also the one printed to PDF.
    var webView by remember { mutableStateOf<WebView?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        when (job) {
            is SummaryJobState.Queued, is SummaryJobState.Running -> SummaryProgressCard(job, onCancel)
            is SummaryJobState.Failed -> SummaryErrorCard(job.message, onRetry = onGenerate, onDismiss = onDismissError)
            null -> Unit
        }

        if (summary == null) {
            if (job == null || job is SummaryJobState.Failed) {
                SummaryEmptyState(hasTranscript = hasTranscript, onGenerate = onGenerate)
            }
            return@Column
        }

        SummaryActions(
            summary = summary,
            busy = job != null && job !is SummaryJobState.Failed,
            onMarkdown = {
                shareSummaryFile(context, summary.title, summary.markdown, "md", "text/plain")
            },
            onHtml = {
                shareSummaryFile(context, summary.title, summary.html, "html", "text/html")
            },
            onPdf = { webView?.let { printSummary(context, it, summary.title) } },
            onRegenerate = onGenerate
        )

        val background = MaterialTheme.colorScheme.background.toArgb()
        AndroidView(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            factory = { ctx ->
                WebView(ctx).apply {
                    // Static page: no scripts, no file or network access needed.
                    settings.javaScriptEnabled = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.blockNetworkLoads = true
                    setBackgroundColor(background)
                    webView = this
                }
            },
            update = { view ->
                if (view.tag != summary.html) {
                    view.tag = summary.html
                    view.loadDataWithBaseURL(null, summary.html, "text/html", "utf-8", null)
                }
            },
            onRelease = { view ->
                if (webView === view) webView = null
                view.destroy()
            }
        )
    }
}

@Composable
private fun SummaryActions(
    summary: MeetingSummaryUi,
    busy: Boolean,
    onMarkdown: () -> Unit,
    onHtml: () -> Unit,
    onPdf: () -> Unit,
    onRegenerate: () -> Unit
) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ExportButton(stringResource(R.string.summary_export_markdown), onMarkdown)
            ExportButton(stringResource(R.string.summary_export_html), onHtml)
            ExportButton(stringResource(R.string.summary_export_pdf), onPdf)
            Spacer(modifier = Modifier.weight(1f))
            IconButton(onClick = onRegenerate, enabled = !busy) {
                Icon(
                    imageVector = AppIcons.Refresh,
                    contentDescription = stringResource(R.string.summary_regenerate)
                )
            }
        }
        Text(
            text = stringResource(
                R.string.summary_written_by,
                summary.model,
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(summary.generatedAt))
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ExportButton(label: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Icon(imageVector = AppIcons.Share, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun SummaryProgressCard(job: SummaryJobState, onCancel: () -> Unit) {
    val text = when (job) {
        is SummaryJobState.Queued -> stringResource(R.string.summary_queued)
        is SummaryJobState.Running -> when (val p = job.progress) {
            null -> stringResource(R.string.summary_starting)
            is MeetingReportProgress.Cloud -> stringResource(R.string.summary_progress_cloud, p.label)
            is MeetingReportProgress.LocalPart -> stringResource(R.string.summary_progress_local_part, p.part, p.parts)
            is MeetingReportProgress.LocalOverview -> stringResource(R.string.summary_progress_local_overview)
        }
        is SummaryJobState.Failed -> ""
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(
                    stringResource(R.string.summary_progress_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onCancel) { Text(stringResource(R.string.summary_cancel)) }
        }
    }
}

@Composable
private fun SummaryErrorCard(message: String, onRetry: () -> Unit, onDismiss: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = AppIcons.Error,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    stringResource(R.string.summary_failed),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Row(modifier = Modifier.align(Alignment.End)) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.summary_dismiss)) }
                TextButton(onClick = onRetry) { Text(stringResource(R.string.summary_retry)) }
            }
        }
    }
}

@Composable
private fun SummaryEmptyState(hasTranscript: Boolean, onGenerate: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = AppIcons.Summarize,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(48.dp)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            stringResource(R.string.summary_empty_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            stringResource(if (hasTranscript) R.string.summary_empty_body else R.string.summary_no_transcript),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(onClick = onGenerate, enabled = hasTranscript) {
            Icon(imageVector = AppIcons.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.summary_generate))
        }
    }
}

// ─── Export ─────────────────────────────────────────────────────────────────

/** Writes the summary to the app cache and opens the share sheet with it. */
private fun shareSummaryFile(context: Context, title: String, content: String, extension: String, mimeType: String) {
    try {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "${exportFileName(title)}.$extension")
        file.writeText(content)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TITLE, file.name)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.summary_export_title)))
    } catch (e: Exception) {
        Toast.makeText(context, R.string.summary_export_failed, Toast.LENGTH_SHORT).show()
    }
}

/** Opens the system print dialog for the summary page ("Save as PDF" is built in). */
@SuppressLint("WebViewApiAvailability")
private fun printSummary(context: Context, webView: WebView, title: String) {
    try {
        val printManager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val jobName = context.getString(R.string.summary_print_job, title)
        printManager.print(
            jobName,
            webView.createPrintDocumentAdapter(jobName),
            PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build()
        )
    } catch (e: Exception) {
        Toast.makeText(context, R.string.summary_export_failed, Toast.LENGTH_SHORT).show()
    }
}

/** A safe file name from the meeting title, e.g. "Payments weekly sync - summary". */
internal fun exportFileName(title: String): String {
    val cleaned = title.replace(Regex("[^\\p{L}\\p{N} _.-]+"), " ").replace(Regex("\\s+"), " ").trim().take(60).trim()
    return if (cleaned.isEmpty()) "meeting-summary" else "$cleaned - summary"
}
