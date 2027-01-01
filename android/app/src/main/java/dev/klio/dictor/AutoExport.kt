package dev.klio.dictor

import android.content.Context
import android.net.Uri
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import org.json.JSONException

internal object AutoExport {
    const val TAG = "wav-auto-export"
    const val ERROR = "error"
    private const val URI = "uri"
    private const val NAME = "name"
    private const val SIZE = "size"
    private const val ROUTE = "route"
    private const val REVISION = "revision"

    fun enqueue(context: Context, uri: Uri, name: String, size: Long, revisions: Map<ExportRoute, String>) {
        val preferences = ExportPreferences(context)
        for ((route, revision) in revisions) {
            if (preferences.revision(route) != revision) continue
            val request = OneTimeWorkRequest.Builder(ExportWorker::class.java)
                .addTag(TAG)
                .addTag(revision)
                .setInputData(workDataOf(URI to uri.toString(), NAME to name, SIZE to size,
                    ROUTE to route.name, REVISION to revision))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .keepResultsForAtLeast(2, TimeUnit.DAYS)
                .build()
            val unique = "$TAG:$revision:$name"
            val work = WorkManager.getInstance(context)
            if (work.getWorkInfosForUniqueWork(unique).get().isEmpty()) {
                work.enqueueUniqueWork(unique, ExistingWorkPolicy.KEEP, request).result.get()
            }
        }
    }

    class ExportWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
        override fun doWork(): Result {
            val route = inputData.getString(ROUTE)?.let(ExportRoute::valueOf) ?: return Result.failure()
            val revision = inputData.getString(REVISION) ?: return Result.failure()
            val uri = inputData.getString(URI)?.let(Uri::parse) ?: return Result.failure()
            val name = inputData.getString(NAME) ?: return Result.failure()
            val size = inputData.getLong(SIZE, -1)
            val preferences = ExportPreferences(applicationContext)
            val fields = try {
                preferences.fields(route, revision) ?: return Result.success()
            } catch (_: Exception) {
                return failed("Сохраните настройки отправки заново")
            }
            fun shouldStop() = isStopped || preferences.revision(route) != revision
            if (shouldStop()) return Result.success()
            return try {
                val source = applicationContext.contentResolver.openInputStream(uri)
                    ?: return failed("WAV недоступен")
                source.use { wav ->
                    when (route) {
                        ExportRoute.TELEGRAM -> ExportTransport.telegram(fields, name, size, wav, ::shouldStop)
                        ExportRoute.EMAIL -> ExportTransport.email(fields, name, wav, ::shouldStop)
                    }
                }
                Result.success()
            } catch (_: SecurityException) {
                failed("Android не разрешил открыть WAV")
            } catch (_: java.io.FileNotFoundException) {
                failed("WAV недоступен")
            } catch (_: SSLHandshakeException) {
                failed("Не удалось установить защищённое соединение")
            } catch (_: SSLPeerUnverifiedException) {
                failed("Не удалось установить защищённое соединение")
            } catch (error: DeliveryRejected) {
                failed(checkNotNull(error.message))
            } catch (_: IOException) {
                when {
                    shouldStop() -> Result.success()
                    runAttemptCount < 5 -> Result.retry()
                    else -> failed("Не удалось отправить WAV после нескольких попыток")
                }
            } catch (_: JSONException) {
                failed("Не удалось прочитать ответ Telegram")
            }
        }

        private fun failed(message: String) = Result.failure(workDataOf(ERROR to message))
    }
}
