package io.github.jpzh

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // 服务可能被通知栏/系统单独拉起，这里统一初始化一次，避免 SharedPreferences 没准备好
        Prefs.init(this)
    }
}
