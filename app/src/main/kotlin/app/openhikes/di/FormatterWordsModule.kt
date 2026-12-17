package app.openhikes.di

import android.content.Context
import app.openhikes.core.ui.format.PhotoPinWords
import app.openhikes.core.ui.format.ResourceFormatterWords
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

/**
 * The words view models put in what TalkBack reads, from `:core:ui`'s string resources. The
 * application's resources follow the app's language, and a phrase is read from them when it is
 * made, so a change of language reaches the next one.
 */
@Module
@InstallIn(SingletonComponent::class)
object FormatterWordsModule {
    @Provides
    fun providePhotoPinWords(@ApplicationContext context: Context): PhotoPinWords = ResourceFormatterWords(context)
}
