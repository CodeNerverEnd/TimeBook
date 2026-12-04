package com.liubishchev.timebook.util

import com.liubishchev.timebook.data.ItemTag
import com.liubishchev.timebook.data.PlanDoc
import com.liubishchev.timebook.data.PlanTarget
import com.liubishchev.timebook.data.Tag
import com.liubishchev.timebook.data.TaskItem
import com.liubishchev.timebook.data.TimeRecord

/** 合并结果：只给出「要写进库的增量」，本机原有数据一条都不删。 */
data class MergeResult(
    /** 新标签（id 已重映射为负数占位，真正入库时由数据库分配）。 */
    val newTags: List<Tag>,
    val newItems: List<TaskItem>,
    val newLinks: List<ItemTag>,
    val newRecords: List<TimeRecord>,
    /** 待落盘的手账图片：key = newRecords 里的下标，value = data URI 列表。 */
    val photosByNewRecord: Map<Int, List<String>>,
    val newPlans: List<PlanTarget>,
    val newDocs: List<PlanDoc>,
    /** 冲突的计划目标：默认保留本机，这里列出被文件覆盖的那些（preferImport 时用）。 */
    val plansToOverwrite: List<PlanTarget>,
    /** 需要补总结 / 改成已归档的期档案。 */
    val docsToUpdate: List<PlanDoc>,
    val report: MergeReport
)

data class MergeReport(
    val tagsAdded: Int = 0,
    val tagsMatched: Int = 0,
    val itemsAdded: Int = 0,
    val itemsMatched: Int = 0,
    val recordsAdded: Int = 0,
    val recordsSkipped: Int = 0,
    val runningSkipped: Int = 0,
    val plansAdded: Int = 0,
    val plansConflict: Int = 0,
    val docsAdded: Int = 0,
    val docsUpdated: Int = 0,
    val docsKept: Int = 0,
    val linksAdded: Int = 0,
    val photosAdded: Int = 0
)

/**
 * 增量合并：把备份里的内容并进本机，**不删除、不覆盖本机已有数据**。
 *
 * 口径与桌面版 `TimeBook-Desktop/src/core.js` 的 `mergeData` 逐条对齐，两端行为一致：
 *  - 标签 / 事项：同 id 且同名 → 同一条；否则同名也算同一条（重新映射 id）；都没有才新建
 *  - 记录：同一事项 + 同一开始 + 同一结束 = 同一条，重复的跳过
 *  - 未结束的记录（导出时正在计时）不合并，避免出现两条同时在跑
 *  - 计划目标：同期同对象只有一条；数值冲突默认保留本机（[preferImport] 则以文件为准）
 *  - 已归档的期：本机没有就补进来；归档状态优先于未归档；文案只补空着的总结
 *  - 事项 ↔ 标签关联：缺的补上，已有的不动
 *
 * 注意：这是纯函数，不碰数据库、不碰文件，方便单测。id 重映射用「负数占位」表达，
 * 调用方入库拿到真实 id 后再替换（见 AppViewModel.importMerge）。
 */
object BackupMerger {

    /** 名称归一化：去首尾空格 + 忽略大小写，避免「读书」和「 读书 」被当成两个标签。 */
    private fun nameKey(s: String?): String = (s ?: "").trim().lowercase()

    private fun nextId(ids: Collection<Long>): Long = (ids.maxOrNull() ?: 0L) + 1L

    private fun maxSort(list: List<*>): Int {
        var m = -1
        list.forEach { any ->
            val v = when (any) {
                is Tag -> any.sortOrder
                is TaskItem -> any.sortOrder
                else -> 0
            }
            if (v > m) m = v
        }
        return m
    }

    /**
     * @param localTags 本机现有标签（合并后不会被修改）
     * @param preferImport 计划目标冲突时是否以导入文件为准（默认 false = 保留本机）
     */
    fun merge(
        localTags: List<Tag>,
        localItems: List<TaskItem>,
        localLinks: List<ItemTag>,
        localRecords: List<TimeRecord>,
        localPlans: List<PlanTarget>,
        localDocs: List<PlanDoc>,
        incoming: ParsedBackup,
        preferImport: Boolean = false
    ): MergeResult {
        var report = MergeReport()

        /* ---------------- 标签 ---------------- */
        val newTags = ArrayList<Tag>()
        val tagById = HashMap<Long, Tag>()
        val tagByName = HashMap<String, Tag>()
        localTags.forEach { tagById[it.id] = it; tagByName[nameKey(it.name)] = it }

        var nextTagId = nextId(localTags.map { it.id })
        var tagSort = maxSort(localTags)
        /** 备份里的标签 id → 本机标签 id（新建的用负数占位）。 */
        val tagRemap = HashMap<Long, Long>()

        incoming.tags.forEach { t ->
            var hit = tagById[t.id]
            // id 撞了但不是同一个标签（不同设备各自新建，id 会撞）→ 退回到按名字找
            if (hit != null && nameKey(hit.name) != nameKey(t.name)) hit = null
            if (hit == null) hit = tagByName[nameKey(t.name)]
            if (hit != null) {
                tagRemap[t.id] = hit.id
                report = report.copy(tagsMatched = report.tagsMatched + 1)
                return@forEach
            }
            val placeholder = -nextTagId
            val copy = t.copy(id = placeholder, sortOrder = ++tagSort)
            nextTagId++
            newTags.add(copy)
            tagById[copy.id] = copy
            tagByName[nameKey(copy.name)] = copy
            tagRemap[t.id] = placeholder
            report = report.copy(tagsAdded = report.tagsAdded + 1)
        }

        /* ---------------- 事项 ---------------- */
        val newItems = ArrayList<TaskItem>()
        val itemById = HashMap<Long, TaskItem>()
        val itemByName = HashMap<String, TaskItem>()
        localItems.forEach { itemById[it.id] = it; itemByName[nameKey(it.name)] = it }

        var nextItemId = nextId(localItems.map { it.id })
        var itemSort = maxSort(localItems)
        val itemRemap = HashMap<Long, Long>()

        incoming.items.forEach { it ->
            var hit = itemById[it.id]
            if (hit != null && nameKey(hit.name) != nameKey(it.name)) hit = null
            if (hit == null) hit = itemByName[nameKey(it.name)]
            if (hit != null) {
                itemRemap[it.id] = hit.id
                report = report.copy(itemsMatched = report.itemsMatched + 1)
                return@forEach
            }
            val placeholder = -nextItemId
            val copy = it.copy(id = placeholder, sortOrder = ++itemSort)
            nextItemId++
            newItems.add(copy)
            itemById[copy.id] = copy
            itemByName[nameKey(copy.name)] = copy
            itemRemap[it.id] = placeholder
            report = report.copy(itemsAdded = report.itemsAdded + 1)
        }

        /* ---------------- 记录：按 事项+开始+结束 去重 ---------------- */
        val newRecords = ArrayList<TimeRecord>()
        val photosByNewRecord = HashMap<Int, List<String>>()
        val seen = HashSet<String>()
        localRecords.forEach { seen.add(recordKey(it.itemId, it.startAt, it.endAt)) }

        incoming.records.forEach { parsed ->
            val r = parsed.record
            // 导出时正在计时的那条不合并，否则本机会出现两条同时在跑
            if (r.endAt == null) {
                report = report.copy(runningSkipped = report.runningSkipped + 1)
                return@forEach
            }
            val itemId = itemRemap[r.itemId] ?: return@forEach
            val key = recordKey(itemId, r.startAt, r.endAt)
            if (seen.contains(key)) {
                report = report.copy(recordsSkipped = report.recordsSkipped + 1)
                return@forEach
            }
            seen.add(key)
            val index = newRecords.size
            newRecords.add(r.copy(id = 0L, itemId = itemId))
            if (parsed.photos.isNotEmpty()) {
                photosByNewRecord[index] = parsed.photos
                report = report.copy(photosAdded = report.photosAdded + parsed.photos.size)
            }
            report = report.copy(recordsAdded = report.recordsAdded + 1)
        }

        /* ---------------- 计划目标 ---------------- */
        val newPlans = ArrayList<PlanTarget>()
        val plansToOverwrite = ArrayList<PlanTarget>()
        val planMap = HashMap<String, PlanTarget>()
        localPlans.forEach { planMap[planKey(it)] = it }

        incoming.plans.forEach { p ->
            val refId = if (p.targetType == PlanTarget.TYPE_ITEM) itemRemap[p.refId] else tagRemap[p.refId]
            if (refId == null) return@forEach
            val cand = p.copy(refId = refId)
            val key = planKey(cand)
            val cur = planMap[key]
            if (cur == null) {
                newPlans.add(cand)
                planMap[key] = cand
                report = report.copy(plansAdded = report.plansAdded + 1)
                return@forEach
            }
            if (cur.targetMinutes == cand.targetMinutes) return@forEach
            report = report.copy(plansConflict = report.plansConflict + 1)
            if (preferImport) plansToOverwrite.add(cand)
        }

        /* ---------------- 归档与总结 ---------------- */
        val newDocs = ArrayList<PlanDoc>()
        val docsToUpdate = ArrayList<PlanDoc>()
        val docMap = HashMap<String, PlanDoc>()
        localDocs.forEach { docMap[docKey(it)] = it }

        incoming.docs.forEach { d ->
            val key = docKey(d)
            val cur = docMap[key]
            if (cur == null) {
                newDocs.add(d)
                docMap[key] = d
                report = report.copy(docsAdded = report.docsAdded + 1)
                return@forEach
            }
            // 本机还没归档、文件里已归档 → 以文件为准（归档是「已发生的事实」）
            if (!cur.isClosed && d.isClosed) {
                docsToUpdate.add(d)
                report = report.copy(docsUpdated = report.docsUpdated + 1)
                return@forEach
            }
            // 都已归档，只补本机空着的总结，不动本机已写的文字
            if (cur.isClosed && d.isClosed && cur.summary.isBlank() && d.summary.isNotBlank()) {
                docsToUpdate.add(cur.copy(summary = d.summary))
                report = report.copy(docsUpdated = report.docsUpdated + 1)
                return@forEach
            }
            report = report.copy(docsKept = report.docsKept + 1)
        }

        /* ---------------- 事项 ↔ 标签 ---------------- */
        val newLinks = ArrayList<ItemTag>()
        val seenLinks = HashSet<String>()
        localLinks.forEach { seenLinks.add("${it.itemId}|${it.tagId}") }

        incoming.links.forEach { l ->
            val itemId = itemRemap[l.itemId] ?: return@forEach
            val tagId = tagRemap[l.tagId] ?: return@forEach
            val key = "$itemId|$tagId"
            if (seenLinks.contains(key)) return@forEach
            seenLinks.add(key)
            newLinks.add(ItemTag(itemId, tagId))
            report = report.copy(linksAdded = report.linksAdded + 1)
        }

        // 旧版备份没有标签关联：新建的事项得挂上「未分类」，否则成了没标签的孤儿
        if (incoming.links.isEmpty() && newItems.isNotEmpty()) {
            val fallback = localTags.firstOrNull { nameKey(it.name) == "未分类" }
                ?: newTags.firstOrNull { nameKey(it.name) == "未分类" }
            if (fallback != null) {
                newItems.forEach { item ->
                    val key = "${item.id}|${fallback.id}"
                    if (!seenLinks.contains(key)) {
                        seenLinks.add(key)
                        newLinks.add(ItemTag(item.id, fallback.id))
                        report = report.copy(linksAdded = report.linksAdded + 1)
                    }
                }
            }
        }

        return MergeResult(
            newTags = newTags,
            newItems = newItems,
            newLinks = newLinks,
            newRecords = newRecords,
            photosByNewRecord = photosByNewRecord,
            newPlans = newPlans,
            newDocs = newDocs,
            plansToOverwrite = plansToOverwrite,
            docsToUpdate = docsToUpdate,
            report = report
        )
    }

    private fun recordKey(itemId: Long, startAt: Long, endAt: Long?): String =
        "$itemId|$startAt|${endAt ?: "run"}"

    private fun planKey(p: PlanTarget): String =
        "${p.periodType}|${p.periodKey}|${p.targetType}|${p.refId}"

    private fun docKey(d: PlanDoc): String = "${d.periodType}|${d.periodKey}"
}
