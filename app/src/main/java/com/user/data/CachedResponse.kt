package com.user.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "cached_responses")
data class CachedResponse(
    @PrimaryKey val cacheKey: String,
    val json: String,
    val cachedAt: Long
)
