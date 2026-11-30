package ca.heeney.t3usage

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.SizeF
import android.util.TypedValue
import android.widget.RemoteViews

class UsageWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { render(context, manager, it) }
        RefreshJob.ensurePeriodic(context)
        RefreshJob.ensureThemeWatcher(context)
        RefreshJob.fetchSoon(context, 0L)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        // Reset scroll to top on resize so the new row layout lands cleanly without half-overlapped rows.
        render(context, manager, id, options, resetScroll = true)
    }

    override fun onEnabled(context: Context) {
        RefreshJob.ensurePeriodic(context)
        RefreshJob.ensureThemeWatcher(context)
    }

    override fun onDisabled(context: Context) {
        RefreshJob.cancelAll(context)
        cancelTicker(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_REFRESH -> RefreshJob.fetchNow(context)
            ACTION_TICK -> updateAll(context)
        }
    }

    companion object {
        const val ACTION_REFRESH = "ca.heeney.t3usage.REFRESH"
        const val ACTION_TICK = "ca.heeney.t3usage.TICK"
        private const val TICK_MS = 60_000L
        /** Each size carries its own bitmaps; keep the update well under the binder limit. */
        private const val MAX_SIZES = 4
        private const val T3_PACKAGE = "com.t3tools.t3code"
        private const val T3_USAGE_DEEP_LINK = "t3code://settings/usage?tab=limits"

        fun hasWidgets(context: Context): Boolean =
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, UsageWidget::class.java))
                .isNotEmpty()

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, UsageWidget::class.java))
            if (ids.isEmpty()) {
                cancelTicker(context)
                return
            }
            ids.forEach { render(context, manager, it) }
        }

        /**
         * Re-render about once a minute so "RESETS 2H 37M" counts down from the cached data even when
         * no fetch happens. Inexact and non-wakeup: it never wakes the phone, and Doze defers it while
         * nobody is looking. Re-arming on every render also restores it after a reboot.
         */
        private fun ensureTicker(context: Context) {
            context.getSystemService(AlarmManager::class.java).setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME,
                SystemClock.elapsedRealtime() + TICK_MS,
                TICK_MS,
                tickIntent(context),
            )
        }

        private fun cancelTicker(context: Context) {
            context.getSystemService(AlarmManager::class.java).cancel(tickIntent(context))
        }

        private fun tickIntent(context: Context): PendingIntent {
            val intent = Intent(context, UsageWidget::class.java).setAction(ACTION_TICK)
            return PendingIntent.getBroadcast(
                context, 1, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        fun render(
            context: Context,
            manager: AppWidgetManager,
            id: Int,
            options: Bundle = manager.getAppWidgetOptions(id),
            resetScroll: Boolean = false,
        ) {
            val store = UsageStore(context)
            val snapshot = store.snapshot()
            val status = UsageRenderer.Status(store.fetchedAt, store.lastError, store.lastErrorAt)
            val renderer = UsageRenderer(context, store.showLeft)
            val background = NothingTheme.widgetBackground(context)
            val sizes = sizesFrom(options)
            val views = if (sizes.isNotEmpty()) {
                RemoteViews(sizes.associateWith { build(context, renderer, id, background, it.width, it.height, snapshot, status, resetScroll) })
            } else {
                val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 160)
                val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 280)
                build(context, renderer, id, background, width.toFloat(), height.toFloat(), snapshot, status, resetScroll)
            }
            store.saveSizes(sizes.joinToString(" | ") { "${it.width.toInt()}x${it.height.toInt()}dp" }.ifEmpty { "legacy" })
            manager.updateAppWidget(id, views)
            ensureTicker(context)
            RefreshJob.ensureThemeWatcher(context)
        }

        private fun build(
            context: Context, renderer: UsageRenderer, id: Int, background: NothingTheme.Background,
            widthDp: Float, heightDp: Float, snapshot: UsageSnapshot?, status: UsageRenderer.Status,
            resetScroll: Boolean,
        ): RemoteViews {
            val now = System.currentTimeMillis()
            val plan = if (snapshot == null || snapshot.providers.isEmpty()) null else renderer.plan(widthDp, heightDp, snapshot)
            if (snapshot == null || plan == null || plan.fitsAll) {
                val layers = renderer.render(widthDp, heightDp, snapshot, status, now)
                return RemoteViews(context.packageName, R.layout.usage_widget).apply {
                    applyBackground(this, background)
                    setImageViewBitmap(R.id.layer_mono, layers.mono)
                    setImageViewBitmap(R.id.layer_red, layers.red)
                    setContentDescription(R.id.root, renderer.describe(snapshot, now))
                    setOnClickPendingIntent(R.id.root, openIntent(context, id))
                    setOnClickPendingIntent(R.id.footer_tap, refreshIntent(context))
                }
            }

            // Doesn't fit on one screen: one continuous list (one header per provider), thin scrollbar,
            // and a pinned footer. Explicit dp heights keep the clean viewport cut intact on every launcher.
            val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
            plan.rows.forEachIndexed { index, row ->
                val layers = renderer.renderRow(plan, widthDp, row, now)
                val rowHeightDp = renderer.rowHeightDp(row, plan)
                items.addItem(index.toLong(), RemoteViews(context.packageName, R.layout.usage_widget_row).apply {
                    setImageViewBitmap(R.id.row_mono, layers.mono)
                    setImageViewBitmap(R.id.row_red, layers.red)
                    setViewLayoutHeight(R.id.row_mono, rowHeightDp, TypedValue.COMPLEX_UNIT_DIP)
                    setViewLayoutHeight(R.id.row_red, rowHeightDp, TypedValue.COMPLEX_UNIT_DIP)
                    setOnClickFillInIntent(R.id.row_root, Intent())
                })
            }
            val footer = renderer.renderFooter(plan, widthDp, snapshot, status)
            return RemoteViews(context.packageName, R.layout.usage_widget_list).apply {
                applyBackground(this, background)
                setRemoteAdapter(R.id.list, items.build())
                setPendingIntentTemplate(R.id.list, openTemplate(context, id))
                if (resetScroll) setScrollPosition(R.id.list, 0)
                setImageViewBitmap(R.id.footer_mono, footer.mono)
                setImageViewBitmap(R.id.footer_red, footer.red)
                setViewLayoutHeight(R.id.footer_mono, plan.footerHeightDp, TypedValue.COMPLEX_UNIT_DIP)
                setViewLayoutHeight(R.id.footer_red, plan.footerHeightDp, TypedValue.COMPLEX_UNIT_DIP)
                setContentDescription(R.id.root, renderer.describe(snapshot, now))
                setOnClickPendingIntent(R.id.root, openIntent(context, id))
                setOnClickPendingIntent(R.id.footer_tap, refreshIntent(context))
            }
        }

        private fun applyBackground(views: RemoteViews, background: NothingTheme.Background) {
            views.setColorStateList(
                R.id.root,
                "setBackgroundTintList",
                ColorStateList.valueOf(background.day),
                ColorStateList.valueOf(background.night),
            )
        }

        private fun sizesFrom(options: Bundle): List<SizeF> {
            @Suppress("DEPRECATION")
            val sizes: List<SizeF>? = if (Build.VERSION.SDK_INT >= 33) {
                options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF::class.java)
            } else {
                options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES)
            }
            return sizes.orEmpty().filter { it.width > 0f && it.height > 0f }.distinct().take(MAX_SIZES)
        }

        private fun openIntent(context: Context, id: Int): PendingIntent {
            val intent = Intent(context, OpenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return PendingIntent.getActivity(
                context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        /** List rows need a mutable template; each fills in an empty intent, so a tap opens T3. */
        private fun openTemplate(context: Context, id: Int): PendingIntent {
            val intent = Intent(context, OpenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return PendingIntent.getActivity(
                context, 10_000 + id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
        }

        private fun refreshIntent(context: Context): PendingIntent {
            val intent = Intent(context, UsageWidget::class.java).setAction(ACTION_REFRESH)
            return PendingIntent.getBroadcast(
                context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        /** T3 Code's usage screen, the same deep link its own widget opens. */
        fun t3UsageIntent(context: Context): Intent? =
            context.packageManager.getLaunchIntentForPackage(T3_PACKAGE)?.apply {
                action = Intent.ACTION_VIEW
                data = android.net.Uri.parse(T3_USAGE_DEEP_LINK)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
    }
}
