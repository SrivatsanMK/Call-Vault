package com.callvault.app.data.local.converter

import androidx.room.TypeConverter
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadStatus

class Converters {

    @TypeConverter
    fun fromFileStatus(value: FileStatus?): String? = value?.name

    @TypeConverter
    fun toFileStatus(value: String?): FileStatus? =
        value?.let { runCatching { FileStatus.valueOf(it) }.getOrDefault(FileStatus.DETECTED) }

    @TypeConverter
    fun fromSourceType(value: SourceType?): String? = value?.name

    @TypeConverter
    fun toSourceType(value: String?): SourceType? =
        value?.let { runCatching { SourceType.valueOf(it) }.getOrDefault(SourceType.MEDIASTORE) }

    @TypeConverter
    fun fromUploadStatus(value: UploadStatus?): String? = value?.name

    @TypeConverter
    fun toUploadStatus(value: String?): UploadStatus? =
        value?.let { runCatching { UploadStatus.valueOf(it) }.getOrDefault(UploadStatus.DETECTED) }
}
