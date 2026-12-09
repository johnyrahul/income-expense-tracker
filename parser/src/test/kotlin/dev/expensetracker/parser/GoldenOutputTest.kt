package dev.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards refactors: the parser's full output for every message in golden/corpus.txt (texts taken
 * from this module's tests) must match golden/expected.txt exactly. When a change is MEANT to
 * alter results, regenerate with `-Dgolden.update=true` and review the diff of expected.txt.
 *
 * With `-Dgolden.corpus=<file> -Dgolden.out=<file>`, also writes the output for a private corpus
 * (e.g. real emails from a phone) so two builds can be compared without committing that data.
 */
class GoldenOutputTest {
    private fun resource(name: String) = File("src/test/resources/golden/$name")

    @Test fun parserOutputIsUnchanged() {
        val actual = GoldenSnapshot.render(GoldenSnapshot.split(resource("corpus.txt").readText()))
        if (System.getProperty("golden.update") == "true") resource("expected.txt").writeText(actual)
        assertEquals(resource("expected.txt").readText(), actual)
    }

    /** At most one platform template reads any message, so the order they're tried in doesn't matter. */
    @Test fun platformTemplatesDontOverlap() {
        val corpora = listOfNotNull(resource("corpus.txt"), System.getProperty("golden.corpus")?.let { File(it) })
        for (m in corpora.flatMap { GoldenSnapshot.split(it.readText()) }) {
            assertTrue(m, PlatformEmails.matchCount(m) <= 1)
        }
    }

    @Test fun privateCorpus() {
        val corpus = System.getProperty("golden.corpus") ?: return
        val out = System.getProperty("golden.out") ?: return
        File(out).writeText(GoldenSnapshot.render(GoldenSnapshot.split(File(corpus).readText())))
    }
}
