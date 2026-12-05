package dev.underdot.pocketmemory

import android.app.Application
import android.util.Log
import dev.underdot.pocketmemory.data.GraphStore
import dev.underdot.pocketmemory.data.InMemoryGraphStore
import dev.underdot.pocketmemory.data.RelateGraphStore
import dev.underdot.pocketmemory.data.seedDemoIfEmpty
import ai.relatedb.Database
import java.io.File

class PocketApplication : Application() {
    lateinit var store: GraphStore
        private set

    override fun onCreate() {
        super.onCreate()
        store = openStore()
        runCatching { seedDemoIfEmpty(store) }
            .onFailure { Log.w(TAG, "Demo seed failed", it) }
    }

    private fun openStore(): GraphStore {
        return try {
            val file = File(filesDir, "pocket.rl")
            RelateGraphStore(Database.open(file.absolutePath), file.absolutePath)
        } catch (t: Throwable) {
            Log.w(TAG, "Relate did not open; using the in-memory stub", t)
            InMemoryGraphStore()
        }
    }

    private companion object {
        const val TAG = "PocketMemory"
    }
}
