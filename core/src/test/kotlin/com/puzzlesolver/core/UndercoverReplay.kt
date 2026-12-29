package com.puzzlesolver.core

import com.puzzlesolver.core.puzzle.undercover.UndercoverScanner
import com.puzzlesolver.core.puzzle.undercover.UndercoverSolver
import java.io.File
import org.junit.Test

/**
 * Runs a scan saved on the phone back through [UndercoverScanner], so one that came out wrong
 * in the room can be looked at line by line at a desk.
 *
 * Not part of the test run: it does nothing unless pointed at a scan, or at a folder of them.
 * The app keeps every scan under `files/undercover/<date-time>/`. Link's scans, under
 * `files/link/`, are the same wall through the same lens and read just as well: their
 * `board.txt` has every panel checked against its twin, so the reading is held against that.
 *
 * ```
 * adb pull /sdcard/Android/data/com.puzzlesolver.app/files/undercover
 * ./gradlew :core:test --tests '*UndercoverReplay*' -Dundercover.frames=/path/to/undercover/20270105-190000
 * ```
 */
class UndercoverReplay {

    @Test
    fun `replay a saved scan`() {
        val given = System.getProperty("undercover.frames")
        if (given == null) {
            println("undercover.frames not set; not replaying (this is the normal case)")
            return
        }
        val root = File(given)
        val scans = if (File(root, "frames.txt").exists()) listOf(root) else root.listFiles()!!.filter { File(it, "frames.txt").exists() }.sorted()
        // Side by side: each has its own scanner, and a visit's scans are thousands of JPEGs.
        scans.parallelStream().map { replay(it, verbose = scans.size == 1) }.toList().forEach(::print)
    }

    private fun replay(dir: File, verbose: Boolean): String = buildString {
        val lines = ArrayList<String>()
        val scanner = UndercoverScanner(log = { if (verbose) appendLine("  $it") else lines.add(it) })
        var progress: UndercoverScanner.Progress? = null
        var nanos = 0L
        var frames = 0
        for (line in File(dir, "frames.txt").readLines().filter { it.isNotBlank() }) {
            val (name, stamp) = line.trim().split(' ')
            val file = File(dir, name)
            if (!file.exists()) continue
            val frame = SpotFixture.read(file)
            val started = System.nanoTime()
            progress = scanner.offer(frame, stamp.toLong())
            nanos += System.nanoTime() - started
            frames++
        }
        val wall = scanner.result()
        appendLine("${dir.name}: $frames frames, %.1f ms each, ended ${progress?.phase} -- ${progress?.message}".format(nanos / 1e6 / frames.coerceAtLeast(1)))
        if (!verbose) {
            appendLine("  not placed: ${lines.count { "not placed" in it }}, by colour: ${lines.count { "placed by colour" in it }}, nudged: ${lines.count { "nudged=0" !in it && "nudged=" in it }}")
        }
        if (wall == null) return@buildString
        val truth = File(dir, "board.txt").takeIf { it.exists() }?.readLines()?.drop(1)?.takeWhile { it.isNotBlank() && !it.startsWith("warning") }
        if (truth == null || verbose) append(wall.describe())
        if (truth != null) {
            val mine = wall.describe().trim().lines()
            appendLine("  ${truth[0].length}x${truth.size} against ${mine[0].length}x${mine.size}")
            if (mine.size == truth.size && mine[0].length == truth[0].length) {
                val wrong = truth.indices.sumOf { r -> truth[r].indices.count { truth[r][it] != mine[r][it] } }
                appendLine("  $wrong of ${truth.sumOf { r -> r.count { it != '.' } }} buttons differ")
            } else {
                append(wall.describe())
            }
        }
        UndercoverSolver.solve(wall)?.let { a -> appendLine("  shape ${a.shape}, ${a.fit}: ${a.finds}") }
    }
}
