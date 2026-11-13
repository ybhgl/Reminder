package com.ybhgl.reminder.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

/**
 * 小组件跨天刷新调度。
 *
 * 1x2 / 2x2 是静态 RemoteViews，天数只在 onUpdate 时重算；updatePeriodMillis 的周期广播与
 * DATE_CHANGED / USER_PRESENT 等隐式广播在 Doze 和 OEM 省电策略下经常收不到，跨天后会停留在
 * 前一天。4x2 是集合视图，每次 launcher 重绑都会在 getViewAt 里现算，所以掩盖了该问题。
 *
 * 这里用每日午夜的 AlarmManager 单次闹钟兜底：触发后走 updateAllWidgets 重算全部小组件，
 * 并立刻重挂下一天。进程冷启动（含开机、换时区后进程被拉起）也会重挂一次。
 */
object WidgetRefreshScheduler {

    const val ACTION_DAILY_REFRESH = "com.ybhgl.reminder.action.WIDGET_DAILY_REFRESH"
    private const val REQUEST_CODE = 10086

    /** 略过整点几秒，避免系统时钟恰好尚未完成日期翻转 */
    private const val MIDNIGHT_DELAY_SECONDS = 10L

    private val WIDGET_PROVIDERS = listOf(
        ReminderWidget1x2::class.java,
        ReminderWidget2x2::class.java,
        ReminderWidget4x2::class.java
    )

    fun scheduleNextMidnight(context: Context) {
        val appWidgetManager = AppWidgetManager.getInstance(context)
        val hasWidget = WIDGET_PROVIDERS.any {
            appWidgetManager.getAppWidgetIds(ComponentName(context, it)).isNotEmpty()
        }
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, WidgetRefreshReceiver::class.java).setAction(ACTION_DAILY_REFRESH),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (!hasWidget) {
            alarmManager.cancel(pendingIntent)
            return
        }
        val triggerAt = LocalDate.now()
            .plusDays(1)
            .atStartOfDay(ZoneId.systemDefault())
            .plusSeconds(MIDNIGHT_DELAY_SECONDS)
            .toInstant()
            .toEpochMilli()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                // 未授予精确闹钟权限时降级：仍允许在 Doze 中触发，只是时间可能有偏差
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            }
        } catch (e: SecurityException) {
            e.printStackTrace()
        }
    }
}

/** 每日午夜刷新小组件的闹钟接收器（显式 PendingIntent，无需静态 intent-filter） */
class WidgetRefreshReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != WidgetRefreshScheduler.ACTION_DAILY_REFRESH) return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                WidgetUpdateHelper.updateAllWidgets(context)
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                // 无论刷新成败都要重挂下一天，避免闹钟断链后再也不刷新
                WidgetRefreshScheduler.scheduleNextMidnight(context)
                pendingResult.finish()
            }
        }
    }
}
