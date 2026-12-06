package com.bigfish.dshpet.modules

import com.bigfish.dshpet.Collision
import com.bigfish.dshpet.CollisionBody
import com.bigfish.dshpet.ModuleIds
import com.bigfish.dshpet.PetHandle
import com.bigfish.dshpet.PetMode

/**
 * Pet-to-pet collision, the desktop's 多开碰撞. Off means pets pass through each
 * other; on, they push and bounce with the desktop's constants. A pet being
 * dragged is immovable, so the finger always wins; a real hit (the desktop's
 * `HIT_MIN_DV`) also plays the Q 弹 pulse, exactly like the desktop's overlay.
 */
class CollisionModule : HostBoundModule() {
    override val id = ModuleIds.COLLISION

    var hits = 0L
        private set
    var separations = 0L
        private set

    override fun onTick(dt: Double) {
        val pets = host.pets
        if (pets.size < 2) return
        val bodies = pets.mapNotNull { pet ->
            val ratio = host.scaleRatio(pet)
            if (!ratio.isFinite() || ratio <= 0.0) return@mapNotNull null
            // 世界坐标（见 WorldBox）：本体与分身唯一的共同空间，
            // 换算只有 host.worldBody 一处，碰撞和白饭用的是同一份。
            val world = host.worldBody(pet)
            CollisionBody(
                id = pet.id,
                left = world.left,
                top = world.top,
                width = world.width,
                height = world.height,
                vx = pet.engine.vx * ratio,
                vy = pet.engine.vy * ratio,
                mass = Collision.mass(ratio),
                immovable = pet.engine.mode == PetMode.DRAG || pet.engine.paused,
            )
        }
        if (bodies.size < 2) return
        val outcomes = Collision.solve(bodies, host.options.collisionRestitution.toDouble(), dt)
        for (outcome in outcomes) {
            if (!outcome.hit && !outcome.moved) continue
            val pet = pets.firstOrNull { it.id == outcome.id } ?: continue
            val ratio = host.scaleRatio(pet)
            if (!ratio.isFinite() || ratio <= 0.0) continue
            if (outcome.hit) {
                hits++
                pet.engine.nudge(outcome.dx / ratio, outcome.dy / ratio,
                    outcome.dvx / ratio, outcome.dvy / ratio)
                host.squash(pet)
            } else {
                separations++
                pet.engine.shift(outcome.dx / ratio, outcome.dy / ratio)
            }
        }
    }

    override fun diagnostics() = "collisionHits=$hits collisionPushes=$separations"
}
