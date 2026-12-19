package dev.serverloom.android

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FileJournalTest {
    private val host = Binding("test", "version1")

    @Test fun recoveryRecordsContainNoFileText() {
        val body = "original file content"
        val digest = bodyDigest(body)
        val record = FileReceipt(newId(), host, "/", "example", body.length.toLong(), digest)
        assertEquals("/example", record.target)
        val json = record.json().toString()
        assertFalse(body in json)
        assertEquals(record, FileReceipt.read(JSONObject(json)))
        assertEquals(digest, body.byteInputStream().readPrefix(body.length.toLong()))
        assertTrue(runCatching { body.byteInputStream().readPrefix(100) }.isFailure)
        val part = WriteReview("absent", "different", "", "", 5, "stage")
        assertTrue(part.resumable(record))
        assertFalse(part.copy(target = "matches").resumable(record))
        assertFalse(part.copy(partSize = record.size + 1).resumable(record))
        assertFalse(part.copy(revision = "").resumable(record))
        assertFalse(part.resumable(record.copy(before = bodyDigest("old"))))
        assertFalse(part.resumable(record.copy(recycleRevision = "file")))
        val download = record.copy(download = DownloadMark("snapshot", bodyDigest("uri"), 5))
        assertEquals(download, FileReceipt.read(download.json()))
        assertFalse(part.resumable(download))
        assertFalse("uri" in download.json().toString())
        assertFalse(part.restorable)
        assertTrue(part.copy(recycled = "matches").restorable)
    }

    @Test fun transferPreviewRefusesUnsafeNamesDuplicateEntriesAndOversizedTrees() {
        val root = TransferItem("configs", true)
        val child = TransferItem("configs/nginx", true)
        assertEquals(2, TransferPlan(host, "/etc", listOf(root, child)).items.size)
        for (bad in listOf("..","/etc","configs//item","configs/../test","a\\b"," x","x\u0000","a/b/c/d/e/f/g/h/i")) {
            assertTrue(bad, runCatching { TransferPlan(host, "/", listOf(root, child.copy(relative = bad))) }.isFailure)
        }
        assertTrue(runCatching { TransferPlan(host, "/", listOf(root, root)) }.isFailure)
        assertTrue(runCatching { TransferPlan(host, "/", listOf(child)) }.isFailure)
        assertTrue(runCatching { TransferPlan(host, "/", List(101) { TransferItem("row$it",true) }) }.isFailure)
    }
}
