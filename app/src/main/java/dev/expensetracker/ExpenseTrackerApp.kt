package dev.expensetracker

import android.app.Application
import dev.expensetracker.data.AppDatabase

class ExpenseTrackerApp : Application() {
    val database: AppDatabase by lazy { AppDatabase.create(this) }
}
