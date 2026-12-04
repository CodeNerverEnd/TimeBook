package com.liubishchev.timebook.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 手账里贴的一张图片。
 *
 * 图片本身不进数据库，只把压缩后的 JPEG 存在 App 私有目录 journal_photos/，
 * 这里存文件名和顺序。好处是 Room 迁移和列表查询都不背大字段；
 * 导出备份时 [com.liubishchev.timebook.util.BackupJson] 会把文件读成 data URI 一起写进 JSON。
 */
@Entity(
    tableName = "record_photo",
    foreignKeys = [
        ForeignKey(
            entity = TimeRecord::class,
            parentColumns = ["id"],
            childColumns = ["recordId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("recordId")]
)
data class RecordPhoto(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val recordId: Long,
    val file: String,
    val sortOrder: Int = 0
)
