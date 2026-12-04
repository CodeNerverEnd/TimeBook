package com.liubishchev.timebook.util

import com.liubishchev.timebook.data.ItemTag
import com.liubishchev.timebook.data.PlanDoc
import com.liubishchev.timebook.data.PlanTarget
import com.liubishchev.timebook.data.Tag
import com.liubishchev.timebook.data.TaskItem
import com.liubishchev.timebook.data.TimeRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 增量合并的口径测试。
 *
 * 重点验证「本机数据一条都不丢」这条铁律，以及与桌面版 mergeData 一致的去重规则。
 */
class BackupMergerTest {

    private fun tag(id: Long, name: String) = Tag(id = id, name = name, colorArgb = 0xFF2F6B4F.toInt())
    private fun item(id: Long, name: String) = TaskItem(id = id, name = name, colorArgb = 0xFF2F6B4F.toInt())
    private fun rec(id: Long, itemId: Long, start: Long, end: Long?, note: String = "") =
        TimeRecord(id = id, itemId = itemId, startAt = start, endAt = end, note = note)

    private fun incoming(
        tags: List<Tag> = emptyList(),
        items: List<TaskItem> = emptyList(),
        links: List<ItemTag> = emptyList(),
        records: List<ParsedRecord> = emptyList(),
        plans: List<PlanTarget> = emptyList(),
        docs: List<PlanDoc> = emptyList()
    ) = ParsedBackup(tags, items, links, records, plans, docs)

    /** 1. 同 id 同名 → 认作同一条，不新增。 */
    @Test
    fun sameIdSameName_isMatched() {
        val r = BackupMerger.merge(
            localTags = listOf(tag(1, "读书")),
            localItems = listOf(item(1, "三体")),
            localLinks = listOf(ItemTag(1, 1)),
            localRecords = emptyList(),
            localPlans = emptyList(),
            localDocs = emptyList(),
            incoming = incoming(
                tags = listOf(tag(1, "读书")),
                items = listOf(item(1, "三体")),
                links = listOf(ItemTag(1, 1))
            )
        )
        assertEquals(0, r.newTags.size)
        assertEquals(0, r.newItems.size)
        assertEquals(0, r.newLinks.size)
        assertEquals(1, r.report.tagsMatched)
        assertEquals(1, r.report.itemsMatched)
    }

    /** 2. id 撞了但不同名 → 按名字找；名字也没有才新建。 */
    @Test
    fun idCollisionDifferentName_fallsBackToName() {
        val r = BackupMerger.merge(
            localTags = listOf(tag(1, "读书"), tag(2, "运动")),
            localItems = emptyList(),
            localLinks = emptyList(),
            localRecords = emptyList(),
            localPlans = emptyList(),
            localDocs = emptyList(),
            incoming = incoming(tags = listOf(tag(1, "运动")))   // id=1 在本机是「读书」
        )
        assertEquals(0, r.newTags.size)
        assertEquals(1, r.report.tagsMatched)
    }

    /** 3. 名字相同（忽略大小写与空格）→ 同一条，即使 id 不同。 */
    @Test
    fun sameNameDifferentId_isMatched() {
        val r = BackupMerger.merge(
            localTags = listOf(tag(1, "读书")),
            localItems = emptyList(),
            localLinks = emptyList(),
            localRecords = emptyList(),
            localPlans = emptyList(),
            localDocs = emptyList(),
            incoming = incoming(tags = listOf(tag(99, "  读书 ")))
        )
        assertEquals(0, r.newTags.size)
        assertEquals(1, r.report.tagsMatched)
    }

    /** 4. 全新标签 → 新增，并给负数占位 id。 */
    @Test
    fun brandNewTag_isAddedWithPlaceholderId() {
        val r = BackupMerger.merge(
            localTags = listOf(tag(1, "读书")),
            localItems = emptyList(),
            localLinks = emptyList(),
            localRecords = emptyList(),
            localPlans = emptyList(),
            localDocs = emptyList(),
            incoming = incoming(tags = listOf(tag(5, "写作")))
        )
        assertEquals(1, r.newTags.size)
        assertTrue("新标签应使用负数占位 id", r.newTags[0].id < 0)
        assertEquals(1, r.report.tagsAdded)
    }

    /** 5. 记录按 事项+开始+结束 去重；重复的跳过。 */
    @Test
    fun duplicateRecord_isSkipped() {
        val r = BackupMerger.merge(
            localTags = listOf(tag(1, "读书")),
            localItems = listOf(item(1, "三体")),
            localLinks = listOf(ItemTag(1, 1)),
            localRecords = listOf(rec(1, 1, 1000, 2000)),
            localPlans = emptyList(),
            localDocs = emptyList(),
            incoming = incoming(
                tags = listOf(tag(1, "读书")),
                items = listOf(item(1, "三体")),
                links = listOf(ItemTag(1, 1)),
                records = listOf(
                    ParsedRecord(rec(9, 1, 1000, 2000), emptyList()),   // 与本机重复
                    ParsedRecord(rec(10, 1, 3000, 4000), emptyList())   // 新记录
                )
            )
        )
        assertEquals(1, r.newRecords.size)
        assertEquals(3000L, r.newRecords[0].startAt)
        assertEquals(1, r.report.recordsSkipped)
        assertEquals(1, r.report.recordsAdded)
    }

    /** 6. 正在计时的记录不合并，避免本机出现两条同时在跑。 */
    @Test
    fun runningRecord_isSkipped() {
        val r = BackupMerger.merge(
            localTags = listOf(tag(1, "读书")),
            localItems = listOf(item(1, "三体")),
            localLinks = listOf(ItemTag(1, 1)),
            localRecords = emptyList(),
            localPlans = emptyList(),
            localDocs = emptyList(),
            incoming = incoming(
                tags = listOf(tag(1, "读书")),
                items = listOf(item(1, "三体")),
                links = listOf(ItemTag(1, 1)),
                records = listOf(ParsedRecord(rec(1, 1, 1000, null), emptyList()))
            )
        )
        assertEquals(0, r.newRecords.size)
        assertEquals(1, r.report.runningSkipped)
    }

    /** 7. 记录的手账图片跟着记录走，并记下对应下标。 */
    @Test
    fun photosFollowNewRecord() {
        val r = BackupMerger.merge(
            localTags = listOf(tag(1, "读书")),
            localItems = listOf(item(1, "三体")),
            localLinks = listOf(ItemTag(1, 1)),
            localRecords = emptyList(),
            localPlans = emptyList(),
            localDocs = emptyList(),
            incoming = incoming(
                tags = listOf(tag(1, "读书")),
                items = listOf(item(1, "三体")),
                links = listOf(ItemTag(1, 1)),
                records = listOf(
                    ParsedRecord(rec(1, 1, 1000, 2000), listOf("data:image/jpeg;base64,AAA"))
                )
            )
        )
        assertEquals(1, r.newRecords.size)
        assertEquals(listOf("data:image/jpeg;base64,AAA"), r.photosByNewRecord[0])
        assertEquals(1, r.report.photosAdded)
    }

    /** 8. 计划目标冲突默认保留本机；preferImport 时才列出覆盖项。 */
    @Test
    fun planConflict_keepsLocalByDefault() {
        val local = listOf(PlanTarget(1, PlanTarget.TYPE_TAG, "MONTH", "2026-12", 600))
        val inc = incoming(
            tags = listOf(tag(1, "读书")),
            plans = listOf(PlanTarget(1, PlanTarget.TYPE_TAG, "MONTH", "2026-12", 900))
        )
        val keep = BackupMerger.merge(
            listOf(tag(1, "读书")), emptyList(), emptyList(), emptyList(), local, emptyList(), inc
        )
        assertEquals(0, keep.newPlans.size)
        assertEquals(0, keep.plansToOverwrite.size)
        assertEquals(1, keep.report.plansConflict)

        val over = BackupMerger.merge(
            listOf(tag(1, "读书")), emptyList(), emptyList(), emptyList(), local, emptyList(),
            inc, preferImport = true
        )
        assertEquals(1, over.plansToOverwrite.size)
        assertEquals(900, over.plansToOverwrite[0].targetMinutes)
    }

    /** 9. 本机没有的计划目标补进来。 */
    @Test
    fun missingPlan_isAdded() {
        val r = BackupMerger.merge(
            listOf(tag(1, "读书")), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(),
            incoming(
                tags = listOf(tag(1, "读书")),
                plans = listOf(PlanTarget(1, PlanTarget.TYPE_TAG, "YEAR", "2026", 1200))
            )
        )
        assertEquals(1, r.newPlans.size)
        assertEquals(1, r.report.plansAdded)
    }

    /** 10. 归档状态：本机未归档、文件已归档 → 以文件为准；本机已归档则不动。 */
    @Test
    fun archiveStatus_fileWinsOverLocalActive() {
        val closedDoc = PlanDoc("MONTH", "2026-11", PlanDoc.STATUS_CLOSED, "本月读完了", 123L, "{}")
        val activeDoc = PlanDoc("MONTH", "2026-11", PlanDoc.STATUS_ACTIVE, "", null, "")

        val toClosed = BackupMerger.merge(
            listOf(tag(1, "读书")), emptyList(), emptyList(), emptyList(), emptyList(),
            listOf(activeDoc),
            incoming(docs = listOf(closedDoc))
        )
        assertEquals(1, toClosed.docsToUpdate.size)
        assertTrue(toClosed.docsToUpdate[0].isClosed)

        val keepClosed = BackupMerger.merge(
            listOf(tag(1, "读书")), emptyList(), emptyList(), emptyList(), emptyList(),
            listOf(closedDoc),
            incoming(docs = listOf(activeDoc))
        )
        assertEquals(0, keepClosed.docsToUpdate.size)
        assertEquals(1, keepClosed.report.docsKept)
    }

    /** 11. 本机总结为空、文件有总结 → 只补文字，不改归档状态。 */
    @Test
    fun emptyLocalSummary_isFilledFromFile() {
        val local = PlanDoc("MONTH", "2026-11", PlanDoc.STATUS_CLOSED, "", 123L, "{}")
        val fromFile = PlanDoc("MONTH", "2026-11", PlanDoc.STATUS_CLOSED, "文件里的总结", 456L, "{}")
        val r = BackupMerger.merge(
            listOf(tag(1, "读书")), emptyList(), emptyList(), emptyList(), emptyList(), listOf(local),
            incoming(docs = listOf(fromFile))
        )
        assertEquals(1, r.docsToUpdate.size)
        assertEquals("文件里的总结", r.docsToUpdate[0].summary)
        // 本机的归档时间与快照不被文件覆盖
        assertEquals(123L, r.docsToUpdate[0].closedAt)
    }

    /** 12. 本机已写的总结不被文件覆盖。 */
    @Test
    fun existingLocalSummary_isNotOverwritten() {
        val local = PlanDoc("MONTH", "2026-11", PlanDoc.STATUS_CLOSED, "本机写的", 123L, "{}")
        val fromFile = PlanDoc("MONTH", "2026-11", PlanDoc.STATUS_CLOSED, "文件写的", 456L, "{}")
        val r = BackupMerger.merge(
            listOf(tag(1, "读书")), emptyList(), emptyList(), emptyList(), emptyList(), listOf(local),
            incoming(docs = listOf(fromFile))
        )
        assertEquals(0, r.docsToUpdate.size)
        assertEquals(1, r.report.docsKept)
    }

    /** 13. 关联去重：已有的不重复加。 */
    @Test
    fun existingLink_isNotDuplicated() {
        val r = BackupMerger.merge(
            localTags = listOf(tag(1, "读书")),
            localItems = listOf(item(1, "三体")),
            localLinks = listOf(ItemTag(1, 1)),
            localRecords = emptyList(),
            localPlans = emptyList(),
            localDocs = emptyList(),
            incoming = incoming(
                tags = listOf(tag(1, "读书")),
                items = listOf(item(1, "三体")),
                links = listOf(ItemTag(1, 1))
            )
        )
        assertEquals(0, r.newLinks.size)
        assertEquals(0, r.report.linksAdded)
    }

    /** 14. 铁律：合并结果里只有「新增」，本机原有数据一条都不出现在新增列表里。 */
    @Test
    fun localDataNeverAppearsInNewLists() {
        val localTags = listOf(tag(1, "读书"))
        val localItems = listOf(item(1, "三体"))
        val localRecords = listOf(rec(1, 1, 1000, 2000))
        val r = BackupMerger.merge(
            localTags, localItems, listOf(ItemTag(1, 1)), localRecords, emptyList(), emptyList(),
            incoming(
                tags = listOf(tag(1, "读书"), tag(2, "写作")),
                items = listOf(item(1, "三体"), item(2, "小说")),
                links = listOf(ItemTag(1, 1), ItemTag(2, 2)),
                records = listOf(
                    ParsedRecord(rec(1, 1, 1000, 2000), emptyList()),
                    ParsedRecord(rec(2, 2, 5000, 6000), emptyList())
                )
            )
        )
        // 新增的只有本机没有的那些
        assertEquals(listOf("写作"), r.newTags.map { it.name })
        assertEquals(listOf("小说"), r.newItems.map { it.name })
        assertEquals(1, r.newRecords.size)
        assertEquals(5000L, r.newRecords[0].startAt)
        // 新记录的 itemId 指向「新建事项的占位 id」，不是本机已有事项
        assertTrue(r.newRecords[0].itemId < 0)
    }
}
