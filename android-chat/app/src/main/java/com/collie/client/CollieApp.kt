package com.collie.client

import android.app.Application
import com.collie.client.data.CollieRepository

class CollieApp : Application() {
    lateinit var repository: CollieRepository
        private set

    override fun onCreate() {
        super.onCreate()
        repository = CollieRepository(applicationContext)
    }
}
