package de.falkloewert.cameraapp.scan

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

private const val SNAPSHOT_NS = 250_000_000L

/**
 * Runs [RoomFusion] beside the camera. All public functions belong to the GL thread. While the worker is busy, depth
 * images are skipped: a late one is worth no more than the next.
 */
internal class FusionWorker {
    private val fusion = RoomFusion()
    private val frame = DepthFrame()
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "room-scan-fusion").apply { priority = Thread.NORM_PRIORITY - 1 }
    }
    @Volatile var idle = true
        private set
    @Volatile private var fading = false
    @Volatile private var failed = false
    private val levels = ConcurrentHashMap<Long, Float>()
    private var levelsChanged = false
    private val changes = ConcurrentLinkedQueue<PatchChange>()
    private val spare = ArrayBlockingQueue<MeshSnapshot>(2).apply { repeat(2) { add(MeshSnapshot()) } }
    private val latest = AtomicReference<MeshSnapshot?>()
    private var lastSnapshot = 0L
    private var frames = 0
    private var integrateNs = 0L
    private var snapshots = 0
    private var snapshotNs = 0L

    /** [fill] copies the depth image before it is closed. */
    fun offer(fill: (DepthFrame) -> Unit) {
        if (!idle) return
        fill(frame)
        run(true)
    }

    /** Lets light keep fading and new photos show up while the phone rests. */
    fun tick() {
        if (idle && (fading || levelsChanged)) run(false)
    }

    private fun run(integrate: Boolean) {
        val now = System.nanoTime()
        val snapshot = now - lastSnapshot >= SNAPSHOT_NS
        if (!integrate && !snapshot) return
        if (snapshot) levelsChanged = false
        idle = false
        executor.execute {
            try {
                if (integrate) {
                    fusion.integrate(frame)
                    frames++
                    integrateNs += System.nanoTime() - now
                }
                if (snapshot) publish(now)
            } catch (_: Throwable) {
                failed = true
            } finally {
                idle = true
            }
        }
    }

    private fun publish(now: Long) {
        val out = spare.poll()
        if (out == null) {
            fading = true // Both are still on their way to the GPU. Try again.
            return
        }
        val begin = System.nanoTime()
        val seconds = ((now - lastSnapshot) * 1e-9f).coerceAtMost(.35f)
        lastSnapshot = now
        fusion.snapshot(out, seconds, { levels[it] ?: 0f }, changes::add)
        fading = fusion.fading
        latest.getAndSet(out)?.let(spare::add)
        snapshots++
        snapshotNs += System.nanoTime() - begin
    }

    /** The newest mesh, at most once. Give it back with [recycle] after the upload. */
    fun take(): MeshSnapshot? {
        check(!failed) { "Fusion failed" }
        return latest.getAndSet(null)
    }

    fun recycle(snapshot: MeshSnapshot) {
        spare.add(snapshot)
    }

    fun drain(apply: (PatchChange) -> Unit) {
        while (true) apply(changes.poll() ?: return)
    }

    fun light(key: Long, value: Float?) {
        if ((if (value == null) levels.remove(key) else levels.put(key, value)) != value) levelsChanged = true
    }

    fun diagnostics() = "fusedFrames=$frames integrateMs=${integrateNs / 1_000_000 / maxOf(1, frames)} snapshots=$snapshots " +
        "snapshotMs=${snapshotNs / 1_000_000 / maxOf(1, snapshots)} blocks=${fusion.blockCount} vertices=${fusion.vertexCount}\n"

    fun close() {
        executor.shutdownNow()
        runCatching { executor.awaitTermination(2, TimeUnit.SECONDS) }
    }
}
