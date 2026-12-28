package com.airswipe.app.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.airswipe.app.R
import com.airswipe.app.TileTrampolineActivity

object AccessibilityHelper {

    private const val BANK_CHANNEL_ID = "airswipe_bank_resume_channel"
    const val BANK_RESUME_NOTIFICATION_ID = 1002

    private const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_arg_key"
    private const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"

    /**
     * Major Vietnamese banking apps, digital banks, & VNeID that block usage while
     * any third-party AccessibilityService is bound.
     */
    val VIETNAM_BANKING_PACKAGES = setOf(
        "com.VCB",                          // Vietcombank VCB Digibank
        "com.mbmobile",                     // MB Bank
        "vn.com.techcombank.bb.app",        // Techcombank Mobile
        "com.techcombank.retail",
        "com.vnpay.bidv",                   // BIDV SmartBanking
        "com.vietinbank.ipay",              // VietinBank iPay
        "com.vnpay.Agribank3g",             // Agribank E-Mobile Banking
        "vn.agribank.plus",                 // Agribank Plus
        "com.vnpay.vpbankonline",           // VPBank NEO
        "mobile.acb.com.vn",                // ACB ONE
        "com.tpb.mb.gprsandroid",           // TPBank Mobile
        "src.com.sacombank",                // Sacombank mBanking
        "com.sacombank.ewallet",            // Sacombank Pay
        "com.vib.myvib2",                   // MyVIB
        "com.vn.vib.mobileapp",
        "com.vnpay.hdbank",                 // HDBank
        "vn.shb.mbanking",                  // SHB Mobile / SAHA
        "com.shb.smartbanking",
        "vn.com.msb.smartBanking",          // MSB mBank
        "com.ocb.omniextra",                // OCB OMNI
        "vn.com.ocb.awe",
        "vn.com.lpb.lienviet24h",           // LPBank
        "vn.com.seabank.mb1",               // SeAMobile
        "ops.namabank.com.vn",              // Nam A Bank
        "com.namabank.openbanking",
        "com.vnpay.eximbank",               // Eximbank EDigi
        "com.vnpay.abbank",                 // ABBank
        "com.pvcombank.smartbanking",       // PVcomBank
        "vn.bvbank.digimi",                 // BVBank Digimi
        "com.kienlongbank.mobilebanking",   // KienlongBank Plus
        "com.ncb.bank",                     // NCB iziMobile
        "com.vnpay.vietbank",               // Vietbank Digital
        "com.vnpay.vietabank",              // VietABank EzMobile
        "com.vnpay.baoviet",                // BAOVIET Smart
        "com.shinhan.global.vn.bank",       // Shinhan SOL Vietnam
        "vn.com.woori.smart",               // Woori WON Vietnam
        "xyz.be.cake",                      // Cake by VPBank
        "io.lifestyle.timo",                // Timo Digital Bank
        "vn.timo.plus",
        "vn.tnex.consumer",                 // TNEX
        "com.vnid"                          // VNeID
    )

    fun serviceComponent(context: Context): ComponentName =
        ComponentName(context, AirSwipeAccessibilityService::class.java)

    /**
     * Opens Android Accessibility Settings scrolled directly to and highlighting AirSwipe
     * on supported ROMs (AOSP, Samsung OneUI, Xiaomi HyperOS/MIUI, Oppo ColorOS, Pixel).
     */
    fun createHighlightedAccessibilityIntent(context: Context): Intent {
        val componentStr = serviceComponent(context).flattenToString()
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            val bundle = Bundle()
            bundle.putString(EXTRA_FRAGMENT_ARG_KEY, componentStr)
            putExtra(EXTRA_FRAGMENT_ARG_KEY, componentStr)
            putExtra(EXTRA_SHOW_FRAGMENT_ARGS, bundle)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
    }

    /**
     * If user ever granted WRITE_SECURE_SETTINGS via ADB/Shizuku, enables Accessibility in 0ms
     * with zero Settings screens. Returns false on normal non-ADB devices.
     */
    fun tryEnableViaSecureSettingsIfGranted(context: Context): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return try {
            val resolver = context.contentResolver
            val target = serviceComponent(context).flattenToString()
            val shortTarget = serviceComponent(context).flattenToShortString()
            val current = Settings.Secure.getString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            val items = current.split(':').filter { it.isNotBlank() }.toMutableList()
            if (items.none { it.equals(target, ignoreCase = true) || it.equals(shortTarget, ignoreCase = true) }) {
                items.add(target)
            }
            Settings.Secure.putString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                items.joinToString(":")
            )
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun postBankingResumeNotification(context: Context, autoTriggeredByBank: Boolean) {
        try {
            val manager = context.getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                BANK_CHANNEL_ID,
                "AirSwipe Chế độ Ngân hàng",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Thông báo bật lại nhanh AirSwipe sau khi dùng xong ứng dụng Ngân hàng"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)

            val resumeIntent = Intent(context, TileTrampolineActivity::class.java).apply {
                action = TileTrampolineActivity.ACTION_QUICK_RESUME
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val pendingResume = PendingIntent.getActivity(
                context,
                205,
                resumeIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val title = if (autoTriggeredByBank) {
                "🏦 Đã tự tắt Trợ năng để dùng Ngân hàng"
            } else {
                "🏦 Đã tắt Trợ năng AirSwipe (Sẵn sàng dùng Bank)"
            }
            val body = "Dùng Ngân hàng xong, chạm vào đây để bật lại nhanh AirSwipe."

            val notification = NotificationCompat.Builder(context, BANK_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_hand_wave)
                .setContentTitle(title)
                .setContentText(body)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pendingResume)
                .addAction(0, "⚡ Bật lại AirSwipe", pendingResume)
                .build()

            manager.notify(BANK_RESUME_NOTIFICATION_ID, notification)
        } catch (_: Exception) {
        }
    }

    fun cancelBankingResumeNotification(context: Context) {
        try {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.cancel(BANK_RESUME_NOTIFICATION_ID)
        } catch (_: Exception) {
        }
    }
}
