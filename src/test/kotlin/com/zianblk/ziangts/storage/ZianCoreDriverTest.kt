package com.zianblk.ziangts.storage

import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ZianCoreDriverTest {
    @TempDir lateinit var dir: Path

    @Test fun `driver arrives through Zian Core`() {
        StorageFiles.connect(dir.resolve("probe.db")).use { c ->
            c.createStatement().use { it.execute("create table t(v text)"); it.execute("insert into t values('ok')") }
            c.createStatement().use { s -> s.executeQuery("select v from t").use { r -> r.next(); assertEquals("ok", r.getString(1)) } }
        }
    }
}
