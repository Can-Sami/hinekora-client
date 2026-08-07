package com.chattriggers.ctjs.api.world.pathfinding

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The knobs and the worker pool the cached world runs on.
 *
 * Upstream this was also the mod initializer, registering ChatTriggers' own
 * packet trigger and tick hook. Hinekora already owns both — its mixin sees
 * block updates and its client tick drives everything else — so only the shared
 * state survives here, and the wiring lives in NativePath on the Java side.
 */
object Swift {
  /** Chunks encoded per tick. The encode walks 4096 blocks, so this is a budget. */
  const val CHUNKS_PER_TICK = 8

  /** Chunks kept mirrored before the oldest are dropped. */
  const val MAXIMUM_CACHED_CHUNKS = 4096

  /** Searches run off-thread; a path that took a frame to find would be felt. */
  @JvmField
  val executor: ExecutorService = Executors.newCachedThreadPool { r ->
    Thread(r, "hinekora-pathfinder").apply {
      isDaemon = true
      priority = Thread.NORM_PRIORITY - 1
    }
  }
}
