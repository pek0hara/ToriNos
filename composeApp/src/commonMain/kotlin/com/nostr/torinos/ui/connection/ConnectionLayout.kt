package com.nostr.torinos.ui.connection

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** 図の中の位置（dp）。中心の人が原点。 */
internal data class LayoutPoint(val x: Float, val y: Float)

/**
 * 力学モデルの配置（docs/connection-map-design.md C10）。
 * 点同士は距離の2乗に反比例して反発し、糸はばねとして[springLength]へ引く。中心の人は原点に固定する。
 * [COLLISION_DISTANCE]より近い2点は、重なった分だけ強く押し返す（線が多く引き合う網の図でも重ならないように）。
 */
internal class ConnectionLayout(
    val springLength: Float = 110f,
    private val repulsion: Float = 9_000f,
    private val springStrength: Float = 0.04f,
    private val gravity: Float = 0.004f,
    private val damping: Float = 0.82f,
    private val maxSpeed: Float = 30f,
    /** [COLLISION_DISTANCE]より近い2点を押し返す強さ。重なりの深さに比例する（C10）。 */
    private val collisionStrength: Float = 0.5f,
) {
    private val positions = LinkedHashMap<String, LayoutPoint>()
    private val velocities = HashMap<String, LayoutPoint>()
    private var root: String? = null
    private var edges: List<ConnectionEdge> = emptyList()

    fun position(pubkey: String): LayoutPoint? = positions[pubkey]

    fun positions(): Map<String, LayoutPoint> = LinkedHashMap(positions)

    /** 図に合わせる。増えた人は、その人へ糸を伸ばした人のそば（中心から外向き）に置く。 */
    fun sync(graph: ConnectionGraph) {
        root = graph.root
        edges = graph.edges
        val alive = graph.nodes.toSet()
        positions.keys.retainAll(alive)
        velocities.keys.retainAll(alive)
        positions.getOrPut(graph.root) { LayoutPoint(0f, 0f) }
        graph.nodes.forEachIndexed { index, pubkey ->
            if (pubkey in positions) return@forEachIndexed
            val parent = graph.edges.firstOrNull { it.to == pubkey && it.from in positions }?.from
                ?: graph.edges.firstOrNull { it.from == pubkey && it.to in positions }?.to
            if (parent == null) {
                // 誰ともつながっていない人（検索から足した人、C15）は、中心から離して置く。順番で向きを変える。
                val angle = index * GOLDEN_ANGLE
                positions[pubkey] = LayoutPoint(
                    (springLength * ISLAND_DISTANCE * cos(angle)).toFloat(),
                    (springLength * ISLAND_DISTANCE * sin(angle)).toFloat(),
                )
                velocities[pubkey] = LayoutPoint(0f, 0f)
                return@forEachIndexed
            }
            val base = positions.getValue(parent)
            val siblings = graph.edges.filter { it.from == parent }.map { it.to }
            val order = siblings.indexOf(pubkey).coerceAtLeast(0)
            // 中心の人のまわりは全周に、それ以外は中心から外向きの扇に並べる。
            val angle = if (parent == graph.root) {
                2 * PI * order / siblings.size.coerceAtLeast(1) - PI / 2
            } else {
                val outward = atan2(base.y.toDouble(), base.x.toDouble())
                outward + (order - (siblings.size - 1) / 2.0) * (PI / 5)
            }
            // 同じ場所に重なると反発の向きが決まらないので、順番で少しずらす。
            val jitter = (index % 7) * 0.7f
            positions[pubkey] = LayoutPoint(
                base.x + (springLength * cos(angle)).toFloat() + jitter,
                base.y + (springLength * sin(angle)).toFloat() - jitter,
            )
            velocities[pubkey] = LayoutPoint(0f, 0f)
        }
    }

    /** 1こま進める。いちばん大きく動いた量（dp）を返す。 */
    fun step(): Float {
        val keys = positions.keys.toList()
        val force = HashMap<String, FloatArray>(keys.size)
        keys.forEach { force[it] = floatArrayOf(0f, 0f) }
        for (i in keys.indices) {
            val a = positions.getValue(keys[i])
            for (j in i + 1 until keys.size) {
                val b = positions.getValue(keys[j])
                var dx = a.x - b.x
                var dy = a.y - b.y
                var d2 = dx * dx + dy * dy
                if (d2 < 1f) {
                    dx = 1f; dy = 0.5f; d2 = 1.25f
                }
                val d = sqrt(d2)
                // 近すぎる2点は、反発に加えて重なった分だけ押し返す（アイコンと名前が重ならないように、C10）。
                val overlap = (COLLISION_DISTANCE - d).coerceAtLeast(0f)
                val f = repulsion / d2 + collisionStrength * overlap
                val fx = f * dx / d
                val fy = f * dy / d
                force.getValue(keys[i]).let { it[0] += fx; it[1] += fy }
                force.getValue(keys[j]).let { it[0] -= fx; it[1] -= fy }
            }
        }
        edges.forEach { edge ->
            val a = positions[edge.from] ?: return@forEach
            val b = positions[edge.to] ?: return@forEach
            val dx = b.x - a.x
            val dy = b.y - a.y
            val d = hypot(dx, dy).coerceAtLeast(0.01f)
            val f = springStrength * (d - springLength)
            val fx = f * dx / d
            val fy = f * dy / d
            force.getValue(edge.from).let { it[0] += fx; it[1] += fy }
            force.getValue(edge.to).let { it[0] -= fx; it[1] -= fy }
        }
        var maxMove = 0f
        keys.forEach { key ->
            if (key == root) return@forEach
            val p = positions.getValue(key)
            val f = force.getValue(key)
            f[0] -= gravity * p.x
            f[1] -= gravity * p.y
            val v = velocities[key] ?: LayoutPoint(0f, 0f)
            var vx = (v.x + f[0]) * damping
            var vy = (v.y + f[1]) * damping
            val speed = hypot(vx, vy)
            if (speed > maxSpeed) {
                vx *= maxSpeed / speed
                vy *= maxSpeed / speed
            }
            velocities[key] = LayoutPoint(vx, vy)
            positions[key] = LayoutPoint(p.x + vx, p.y + vy)
            maxMove = maxOf(maxMove, abs(vx), abs(vy))
        }
        return maxMove
    }

    companion object {
        /** これより動きが小さければ落ち着いたとみなし、こまを止める。 */
        const val SETTLED = 0.05f
        /** 点どうしがこれより近づかないようにする距離（dp、C10）。アイコンと名前が重ならない幅。 */
        const val COLLISION_DISTANCE = 80f
        private const val ISLAND_DISTANCE = 2.6
        private const val GOLDEN_ANGLE = 2.399963
    }
}
