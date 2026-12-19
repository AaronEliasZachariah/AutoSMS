package com.elias.autosms.worker

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.utils.SmsScheduleManager
import com.google.common.util.concurrent.ListenableFuture
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

class SmsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    data class EnqueuedWork(val workId: UUID, val operation: Operation)

    companion object {
        private const val TAG = "SmsWorker"
        /** Total runs (first + retries) for non-transient failures before giving up. */
        const val MAX_ATTEMPTS = SmsDeliveryPolicy.NON_TRANSIENT_MAX_ATTEMPTS
        /** Brief gap between handing consecutive recipients to SmsManager (carrier throttling). */
        const val SEND_DELAY_MS = BatchSmsSender.DEFAULT_DISPATCH_DELAY_MS
        /** Overall timeout waiting for the radio's SENT callbacks across the whole batch. */
        const val SENT_CALLBACK_TIMEOUT_MS = BatchSmsSender.DEFAULT_OVERALL_TIMEOUT_MS

        const val KEY_SCHEDULE_ID = "scheduleId"
        const val KEY_CONTACT_NAME = "contactName"
        const val KEY_PHONE_NUMBER = "phoneNumber"
        const val KEY_SCHEDULED_TIME = "scheduled_time"
        const val KEY_INEXACT_ALARM = "inexact_alarm"
        const val KEY_SEND_RUN_ID = "send_run_id"
        const val KEY_RETRY_ATTEMPT = "retry_attempt"
        const val KEY_FIRST_ATTEMPT_TIME = "first_attempt_time"
        const val KEY_SKIP_LATENESS_CHECK = "skip_lateness_check"

        fun workName(scheduleId: Long): String = "sms_work_$scheduleId"

        fun enqueueImmediate(
                context: Context,
                scheduleId: Long,
                contactName: String,
                phoneNumber: String,
                scheduledTime: Long,
                wasInexactAlarm: Boolean,
                sendRunId: String = UUID.randomUUID().toString(),
                existingWorkPolicy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE,
                skipLatenessCheck: Boolean = false
        ): Operation {
            val inputData = workDataOf(
                    KEY_SCHEDULE_ID to scheduleId,
                    KEY_CONTACT_NAME to contactName,
                    KEY_PHONE_NUMBER to phoneNumber,
                    KEY_SCHEDULED_TIME to scheduledTime,
                    KEY_INEXACT_ALARM to wasInexactAlarm,
                    KEY_SEND_RUN_ID to sendRunId,
                    KEY_RETRY_ATTEMPT to 0,
                    KEY_FIRST_ATTEMPT_TIME to System.currentTimeMillis(),
                    KEY_SKIP_LATENESS_CHECK to skipLatenessCheck
            )
            val builder =
                    OneTimeWorkRequestBuilder<SmsWorker>()
                            .setInputData(inputData)
                            .addTag(SmsDeliveryPolicy.runIdTag(sendRunId))
            if (SmsDeliveryPolicy.shouldUseExpeditedWork(Build.VERSION.SDK_INT, initialDelayMs = 0L)) {
                builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            return WorkManager.getInstance(context)
                    .enqueueUniqueWork(workName(scheduleId), existingWorkPolicy, builder.build())
        }

        fun enqueueDelayedBackstop(
                context: Context,
                scheduleId: Long,
                contactName: String,
                phoneNumber: String,
                scheduledTime: Long,
                wasInexactAlarm: Boolean,
                sendRunId: String,
                delayMs: Long = SmsDeliveryPolicy.DIRECT_BACKSTOP_DELAY_MS,
                existingWorkPolicy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE,
                skipLatenessCheck: Boolean = true
        ): EnqueuedWork {
            val inputData = workDataOf(
                    KEY_SCHEDULE_ID to scheduleId,
                    KEY_CONTACT_NAME to contactName,
                    KEY_PHONE_NUMBER to phoneNumber,
                    KEY_SCHEDULED_TIME to scheduledTime,
                    KEY_INEXACT_ALARM to wasInexactAlarm,
                    KEY_SEND_RUN_ID to sendRunId,
                    KEY_RETRY_ATTEMPT to 0,
                    KEY_FIRST_ATTEMPT_TIME to System.currentTimeMillis(),
                    KEY_SKIP_LATENESS_CHECK to skipLatenessCheck
            )
            // Never setExpedited on delayed work: WorkManager throws IllegalArgumentException.
            val request =
                    OneTimeWorkRequestBuilder<SmsWorker>()
                            .setInputData(inputData)
                            .setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                            .addTag(SmsDeliveryPolicy.runIdTag(sendRunId))
                            .build()
            val op =
                    WorkManager.getInstance(context)
                            .enqueueUniqueWork(workName(scheduleId), existingWorkPolicy, request)
            return EnqueuedWork(workId = request.id, operation = op)
        }

        fun enqueueRetry(
                context: Context,
                scheduleId: Long,
                contactName: String,
                phoneNumber: String,
                scheduledTime: Long,
                wasInexactAlarm: Boolean,
                sendRunId: String,
                retryAttempt: Int,
                firstAttemptTime: Long,
                delayMs: Long,
                existingWorkPolicy: ExistingWorkPolicy
        ): Operation {
            val inputData = workDataOf(
                    KEY_SCHEDULE_ID to scheduleId,
                    KEY_CONTACT_NAME to contactName,
                    KEY_PHONE_NUMBER to phoneNumber,
                    KEY_SCHEDULED_TIME to scheduledTime,
                    KEY_INEXACT_ALARM to wasInexactAlarm,
                    KEY_SEND_RUN_ID to sendRunId,
                    KEY_RETRY_ATTEMPT to retryAttempt,
                    KEY_FIRST_ATTEMPT_TIME to firstAttemptTime,
                    KEY_SKIP_LATENESS_CHECK to true
            )
            val request =
                    OneTimeWorkRequestBuilder<SmsWorker>()
                            .setInputData(inputData)
                            .setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                            .addTag(SmsDeliveryPolicy.runIdTag(sendRunId))
                            .build()
            return WorkManager.getInstance(context)
                    .enqueueUniqueWork(workName(scheduleId), existingWorkPolicy, request)
        }

        suspend fun awaitOperation(
                op: Operation,
                timeoutMs: Long = SmsDeliveryPolicy.WORK_MANAGER_AWAIT_TIMEOUT_MS
        ): Boolean =
                SmsDeliveryPolicy.awaitBounded(
                        timeoutMs = timeoutMs,
                        onError = { msg, err ->
                            if (err != null) Log.w(TAG, msg, err) else Log.w(TAG, msg)
                        }
                ) {
                    op.await()
                } != null

        suspend fun getActiveWorkSummaries(
                context: Context,
                scheduleId: Long,
                timeoutMs: Long = SmsDeliveryPolicy.WORK_MANAGER_AWAIT_TIMEOUT_MS
        ): List<ActiveWorkSummary> {
            val infos =
                    SmsDeliveryPolicy.awaitBounded(
                            timeoutMs = timeoutMs,
                            onError = { msg, err ->
                                if (err != null) Log.w(TAG, msg, err) else Log.w(TAG, msg)
                            }
                    ) {
                        WorkManager.getInstance(context)
                                .getWorkInfosForUniqueWork(workName(scheduleId))
                                .awaitCancellable()
                    }
                            ?: return emptyList()
            return infos
                    .filter {
                        it.state == WorkInfo.State.ENQUEUED ||
                                it.state == WorkInfo.State.RUNNING ||
                                it.state == WorkInfo.State.BLOCKED
                    }
                    .map { info ->
                        ActiveWorkSummary(
                                isRunning = info.state == WorkInfo.State.RUNNING,
                                runId = info.tags.firstNotNullOfOrNull { SmsDeliveryPolicy.parseRunIdTag(it) }
                        )
                    }
        }

        private suspend fun <T> ListenableFuture<T>.awaitCancellable(): T {
            if (isDone) {
                try {
                    return get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
            }
            return suspendCancellableCoroutine { cont ->
                addListener(
                        Runnable {
                            try {
                                cont.resume(get())
                            } catch (e: ExecutionException) {
                                cont.resumeWithException(e.cause ?: e)
                            } catch (e: Throwable) {
                                cont.resumeWithException(e)
                            }
                        },
                        Executor { it.run() }
                )
                cont.invokeOnCancellation { cancel(false) }
            }
        }
    }

    override suspend fun doWork(): Result {
        val scheduleId = inputData.getLong(KEY_SCHEDULE_ID, -1)
        val scheduledTime = inputData.getLong(KEY_SCHEDULED_TIME, 0L)
        val wasInexactAlarm = inputData.getBoolean(KEY_INEXACT_ALARM, false)
        val sendRunId = inputData.getString(KEY_SEND_RUN_ID)?.takeIf { it.isNotEmpty() } ?: id.toString()
        val retryAttempt = inputData.getInt(KEY_RETRY_ATTEMPT, runAttemptCount)
        val firstAttemptTime = inputData.getLong(KEY_FIRST_ATTEMPT_TIME, System.currentTimeMillis())
        val skipInitialLatenessCheck = inputData.getBoolean(KEY_SKIP_LATENESS_CHECK, false)

        if (retryAttempt == 0 && scheduleId != -1L) {
            try {
                val schedule =
                        SmsScheduleDatabase.getDatabase(applicationContext)
                                .smsScheduleDao()
                                .getScheduleById(scheduleId)
                if (schedule != null && schedule.isEnabled && schedule.isRecurring) {
                    SmsScheduleManager(applicationContext).scheduleRepeatingWork(
                            schedule,
                            isRescheduleForNextInterval = true,
                            previousScheduledTime = scheduledTime
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SmsWorker", "Failed to pre-arm next alarm for schedule $scheduleId", e)
            }
        }

        return SmsSendRunner.execute(
                context = applicationContext,
                scheduleId = scheduleId,
                scheduledTime = scheduledTime,
                wasInexactAlarm = wasInexactAlarm,
                sendRunId = sendRunId,
                attemptIndex = retryAttempt,
                firstAttemptTime = firstAttemptTime,
                skipInitialLatenessCheck = skipInitialLatenessCheck,
                callbackTimeoutMs = SENT_CALLBACK_TIMEOUT_MS,
                fromWorker = true
        ).workerResult
    }
}
