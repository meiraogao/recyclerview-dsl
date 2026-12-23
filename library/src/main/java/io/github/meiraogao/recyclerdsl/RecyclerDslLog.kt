package io.github.meiraogao.recyclerdsl

import android.util.Log

/**
 * DSL 日志开关。
 *
 * 错误日志（注册冲突、类型未注册、布局未设置等）始终输出；
 * [debugEnabled] 打开后额外输出 submit、observe 等状态日志。
 * submit 在部分业务里频率很高，所以调试日志默认关闭，避免刷屏。
 */
object RecyclerDslLog {
    private const val TAG = "RecyclerDsl"

    @JvmStatic
    var debugEnabled: Boolean = false

    internal fun d(message: String) {
        if (debugEnabled) Log.d(TAG, message)
    }

    internal fun e(message: String, error: Throwable? = null) {
        if (error != null) Log.e(TAG, message, error) else Log.e(TAG, message)
    }
}
