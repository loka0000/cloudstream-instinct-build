package com.lagradost.cloudstream3.network

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.lang.ref.WeakReference

/**
 * The activity that is actually in front of him right now.
 *
 * `CommonActivity.activity` is set by two activities only and never cleared, so a window opened on
 * it can land on a paused MainActivity behind the player: invisible, undismissable, and with a
 * blocked thread behind it. This follows the real lifecycle instead.
 */
object VisibleActivity {
    @Volatile
    private var resumed: WeakReference<Activity>? = null

    val current: Activity? get() = resumed?.get()

    fun install(application: Application) {
        application.registerActivityLifecycleCallbacks(object :
            Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                resumed = WeakReference(activity)
            }

            override fun onActivityPaused(activity: Activity) {
                if (resumed?.get() === activity) resumed = null
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                if (resumed?.get() === activity) resumed = null
            }
        })
    }
}
