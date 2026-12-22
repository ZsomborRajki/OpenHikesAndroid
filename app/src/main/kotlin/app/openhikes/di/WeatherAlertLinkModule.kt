package app.openhikes.di

import app.openhikes.core.data.WeatherAlertAppLink
import app.openhikes.weather.AppWeatherAlertLink
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Gives the severe-weather notification in `:core:data` the app's icon and its way into the app. */
@Module
@InstallIn(SingletonComponent::class)
internal interface WeatherAlertLinkModule {
    @Binds
    fun bindWeatherAlertAppLink(impl: AppWeatherAlertLink): WeatherAlertAppLink
}
