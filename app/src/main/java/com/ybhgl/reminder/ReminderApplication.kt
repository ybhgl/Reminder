package com.ybhgl.reminder

import android.app.Application
import com.ybhgl.reminder.data.AppContainer
import com.ybhgl.reminder.data.DefaultAppContainer
import com.ybhgl.reminder.util.CardBackgroundImageManager
import com.ybhgl.reminder.util.FontManager
import com.ybhgl.reminder.widget.WidgetRefreshScheduler
import com.ybhgl.reminder.widget.WidgetUpdateHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ReminderApplication : Application() {

    /**
     * AppContainer instance used by the rest of classes to obtain dependencies
     */
    lateinit var container: AppContainer

    override fun onCreate() {
        super.onCreate()
        container = DefaultAppContainer(this)
        // 启动时清理未被任何提醒引用的卡片背景图片（个性化/分享会话遗留的导入图、替换残留等）。
        // 进程冷启动时不可能存在进行中的个性化编辑会话，此时机清理不会误删使用中的图片
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            // 先重挂跨天刷新闹钟：进程随时可能被回收，避免后续耗时操作期间漏挂
            WidgetRefreshScheduler.scheduleNextMidnight(this@ReminderApplication)
            // 用含回收站的全表做引用集合：回收站事件保留背景图，恢复后仍可用
            val reminders = container.reminderRepository.getAllRemindersIncludingRecycleBinList()
            CardBackgroundImageManager.pruneOrphans(this@ReminderApplication, reminders)
            // 预热用户导入字体的 FontFamily 缓存，避免首帧渲染大数字时主线程读盘解析
            FontManager.preload(this@ReminderApplication)
            // 冷启动兜底补刷：闹钟万一被 OEM 拦截，用户打开 App 也能纠正停滞的天数
            WidgetUpdateHelper.updateAllWidgets(this@ReminderApplication)
        }
    }
}
