package app.openhikes.di

import android.content.Context
import app.openhikes.core.location.HikeReminderResumeScreen
import app.openhikes.quicksettings.QuickSettingsCommand
import app.openhikes.quicksettings.QuickSettingsCommandActivity
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

/** Points *Resume* on a hike reminder at the trusted command activity, which `:core:location` cannot name. */
@Module
@InstallIn(SingletonComponent::class)
object HikeReminderResumeModule {
    @Provides
    fun provideHikeReminderResumeScreen(@ApplicationContext context: Context): HikeReminderResumeScreen =
        HikeReminderResumeScreen {
            QuickSettingsCommandActivity.createIntent(context, QuickSettingsCommand.RESUME_REMINDED)
        }
}
