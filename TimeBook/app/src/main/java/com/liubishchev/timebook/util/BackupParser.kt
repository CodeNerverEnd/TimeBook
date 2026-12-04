package com.liubishchev.timebook.util

import com.liubishchev.timebook.data.AppDatabase
import com.liubishchev.timebook.data.ItemTag
import com.liubishchev.timebook.data.PlanDoc
import com.liubishchev.timebook.data.PlanTarget
import com.liubishchev.timebook.data.Tag
import com.liubishchev.timebook.data.TaskItem
import com.liubishchev.timebook.data.TimeRecord
import org.json.JSONArray
import org.json.JSONObject

/** 备份里的一条记录 + 它带的手账图片（data URI，尚未落盘）。 */
data class ParsedRecord(
    val record: TimeRecord,
    val photos: List<String>
)

/** 备份文件的解析结果。覆盖导入与增量合并共用这一份，避免两处口径漂移。 */
data class ParsedBackup(
    val tags: List<Tag>,
    val items: List<TaskItem>,
    val links: List<ItemTag>,
    val records: List<ParsedRecord>,
    val plans: List<PlanTarget>,
    val docs: List<PlanDoc>
)

/**
 * 备份文件解析。
 *
 * 兼容旧版本：
 *  - v2：plans 里只有 `tagId`、没有 `targetType`，也没有 `planDocs`；
 *  - v3：有 `planDocs`，没有手账字段；
 *  - v4：记录多 `mood` 与 `photos`。
 * 缺的字段一律当空处理，绝不因为老备份没有新字段就整体拒绝。
 */
object BackupParser {

    fun parse(text: String): ParsedBackup {
        val root = JSONObject(text)
        if (root.optString("app").isNotEmpty() && root.optString("app") != "TimeBook") {
            throw IllegalArgumentException("不是 TimeBook 的备份文件")
        }
        val itemsArray = root.optJSONArray("items") ?: JSONArray()
        val recordsArray = root.optJSONArray("records") ?: JSONArray()
        val tagsArray = root.optJSONArray("tags") ?: JSONArray()
        val linksArray = root.optJSONArray("itemTags") ?: JSONArray()
        val plansArray = root.optJSONArray("plans") ?: JSONArray()
        val docsArray = root.optJSONArray("planDocs") ?: JSONArray()

        // 兼容 v2 备份（只有 tagId、没有 targetType）：一律按标签级目标导入
        val plans = ArrayList<PlanTarget>(plansArray.length())
        for (i in 0 until plansArray.length()) {
            val o = plansArray.getJSONObject(i)
            val type = o.optString("targetType", PlanTarget.TYPE_TAG)
            val periodKey = o.optString("periodKey")
            if (periodKey.isEmpty()) continue
            plans.add(
                PlanTarget(
                    refId = o.optLong("refId", o.optLong("tagId")),
                    targetType = if (type == PlanTarget.TYPE_ITEM) type else PlanTarget.TYPE_TAG,
                    periodType = o.optString("periodType"),
                    periodKey = periodKey,
                    targetMinutes = o.optInt("targetMinutes", 0)
                )
            )
        }

        // v3 才有计划档案；v2 备份里没有就跳过，计划目标照旧恢复
        val docs = ArrayList<PlanDoc>(docsArray.length())
        for (i in 0 until docsArray.length()) {
            val o = docsArray.getJSONObject(i)
            val periodKey = o.optString("periodKey")
            if (periodKey.isEmpty()) continue
            val snapshot = o.optJSONObject("snapshot")
            docs.add(
                PlanDoc(
                    periodType = o.optString("periodType"),
                    periodKey = periodKey,
                    status = o.optString("status", PlanDoc.STATUS_CLOSED),
                    summary = o.optString("summary"),
                    closedAt = if (o.isNull("closedAt")) null else o.optLong("closedAt"),
                    snapshotJson = snapshot?.toString().orEmpty()
                )
            )
        }

        val tags = ArrayList<Tag>(tagsArray.length())
        for (i in 0 until tagsArray.length()) {
            val o = tagsArray.getJSONObject(i)
            tags.add(
                Tag(
                    id = o.optLong("id"),
                    name = o.optString("name"),
                    colorArgb = o.optInt("colorArgb", AppDatabase.DEFAULT_TAG_COLOR),
                    note = o.optString("note"),
                    archived = o.optBoolean("archived", false),
                    createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                    sortOrder = o.optInt("sortOrder", 0)
                )
            )
        }

        val items = ArrayList<TaskItem>(itemsArray.length())
        for (i in 0 until itemsArray.length()) {
            val o = itemsArray.getJSONObject(i)
            items.add(
                TaskItem(
                    id = o.optLong("id"),
                    name = o.optString("name"),
                    colorArgb = o.optInt("colorArgb", DEFAULT_ITEM_COLOR),
                    note = o.optString("note"),
                    archived = o.optBoolean("archived", false),
                    createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                    sortOrder = o.optInt("sortOrder", 0),
                    targetMinutes = o.optInt("targetMinutes", 0)
                )
            )
        }

        // v4 备份才有 mood / photos；老备份里没有就当空，手账文字照旧恢复
        val records = ArrayList<ParsedRecord>(recordsArray.length())
        for (i in 0 until recordsArray.length()) {
            val o = recordsArray.getJSONObject(i)
            val endAt = if (o.isNull("endAt")) null else o.optLong("endAt")
            val remindAt = if (o.isNull("remindAt")) null else o.optLong("remindAt")
            val photosArray = o.optJSONArray("photos")
            val uris = ArrayList<String>()
            if (photosArray != null) {
                for (j in 0 until photosArray.length()) {
                    val uri = photosArray.optString(j)
                    if (uri.startsWith("data:image/")) uris.add(uri)
                }
            }
            records.add(
                ParsedRecord(
                    record = TimeRecord(
                        id = o.optLong("id"),
                        itemId = o.optLong("itemId"),
                        startAt = o.optLong("startAt"),
                        endAt = endAt,
                        note = o.optString("note"),
                        mood = o.optString("mood"),
                        targetMinutes = o.optInt("targetMinutes", 0),
                        remindAt = remindAt
                    ),
                    photos = uris.take(PhotoStore.MAX_PER_RECORD)
                )
            )
        }

        val links = ArrayList<ItemTag>(linksArray.length())
        for (i in 0 until linksArray.length()) {
            val o = linksArray.getJSONObject(i)
            links.add(ItemTag(o.optLong("itemId"), o.optLong("tagId")))
        }

        return ParsedBackup(tags, items, links, records, plans, docs)
    }

    /** 新建事项的默认色，与界面新建事项保持一致。 */
    const val DEFAULT_ITEM_COLOR = 0xFF2F6B4F.toInt()
}
